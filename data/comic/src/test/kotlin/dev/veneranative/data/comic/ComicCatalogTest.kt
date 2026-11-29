package dev.veneranative.data.comic

import dev.veneranative.source.api.CategoryRequest
import androidx.paging.PagingSource
import dev.veneranative.core.model.Chapter
import dev.veneranative.core.model.ChapterKey
import dev.veneranative.core.model.Comic
import dev.veneranative.core.model.ComicDetail
import dev.veneranative.core.model.ComicKey
import dev.veneranative.core.model.ExploreItem
import dev.veneranative.core.model.ImageSize
import dev.veneranative.core.model.InstalledSource
import dev.veneranative.core.model.PageCursor
import dev.veneranative.core.model.PageImageSizer
import dev.veneranative.core.model.PagedResult
import dev.veneranative.core.model.RemoteChapterId
import dev.veneranative.core.model.RemoteComicId
import dev.veneranative.core.model.SourceCapabilities
import dev.veneranative.core.model.SourceCapability
import dev.veneranative.core.model.SourceId
import dev.veneranative.core.model.SourcePage
import dev.veneranative.data.source.InstallOutcome
import dev.veneranative.data.source.SourceRepository
import dev.veneranative.data.source.SourceCatalogEntry
import dev.veneranative.source.api.SourcePackage
import dev.veneranative.source.api.SourceScriptRuntime
import dev.veneranative.source.api.SourceInstallResult
import dev.veneranative.source.api.SourceCall
import dev.veneranative.source.api.SourceResult
import dev.veneranative.source.api.ExploreRequest
import dev.veneranative.source.api.SearchRequest
import dev.veneranative.source.api.SourceCore
import dev.veneranative.source.api.SourceOutcome
import dev.veneranative.source.api.SourceRuntimeError
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The paging source is the part features never see, so its behaviour is pinned here: which cursor a
 * load asks for, what an end of list looks like, and that a failure arrives as a domain error rather
 * than as a string.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ComicCatalogTest {
    @Test fun `availability scan verifies chapters and first image per source`() = runTest {
        val first = source("source-a")
        val second = source("source-b")
        val core = FakeSourceCore(
            declaredCapabilities = mapOf(
                first.sourceId to capabilities(SourceCapability.SEARCH),
                second.sourceId to capabilities(SourceCapability.SEARCH),
            ),
        )
        val found = Comic(ComicKey(first.sourceId, RemoteComicId("1")), "Naruto")
        core.searchHandler = { request ->
            SourceOutcome.Success(
                PagedResult(
                    items = if (request.sourceId == first.sourceId && request.keyword == "Naruto") listOf(found) else emptyList(),
                ),
            )
        }
        core.detailHandler = { key ->
            SourceOutcome.Success(detailFor(Comic(key, "Naruto")))
        }
        core.pagesHandler = {
            SourceOutcome.Success(listOf(SourcePage(0, "https://img.test/1.jpg")))
        }
        val phases = mutableListOf<ComicScanPhase>()
        val streamed = mutableListOf<ComicAvailabilityRow>()
        val catalog = DefaultComicCatalog(
            sources = FakeSourceRepository(listOf(first, second)),
            core = core,
            pageImageSizer = FakeSizer(),
        )

        val report = catalog.scanComicAvailability(
            ComicAvailabilityRequest("Naruto"),
            onRow = streamed::add,
            onPhase = phases::add,
        )

        assertEquals(
            listOf(ComicScanPhase.Searching, ComicScanPhase.Verifying, ComicScanPhase.Complete),
            phases,
        )
        assertEquals(2, report.rows.size)
        val readable = report.rows.single { it.source.key == "source-a" }
        assertEquals(ComicAvailabilityState.Ready, readable.state)
        val candidate = readable.candidates.single()
        assertEquals(1.0, candidate.titleScore, 0.0)
        assertEquals(ComicVerificationState.Verified, candidate.chapterState)
        assertEquals(2, candidate.chapterCount)
        assertEquals(ComicVerificationState.Verified, candidate.pageState)
        assertTrue(readable.readableCandidates.isNotEmpty())
        val empty = report.rows.single { it.source.key == "source-b" }
        assertEquals(ComicAvailabilityState.Ready, empty.state)
        assertTrue(empty.candidates.isEmpty())
        assertTrue(streamed.any { row -> row.candidates.any { it.pageState == ComicVerificationState.Verified } })
    }

    @Test fun `availability scan retries aliases only after the primary misses`() = runTest {
        val only = source("source-a")
        val core = FakeSourceCore(
            declaredCapabilities = mapOf(only.sourceId to capabilities(SourceCapability.SEARCH)),
        )
        val translated = Comic(ComicKey(only.sourceId, RemoteComicId("1")), "航海王")
        core.searchHandler = { request ->
            SourceOutcome.Success(
                PagedResult(items = if (request.keyword == "航海王") listOf(translated) else emptyList()),
            )
        }
        core.detailHandler = { key -> SourceOutcome.Success(detailFor(Comic(key, "航海王"))) }
        core.pagesHandler = { SourceOutcome.Success(listOf(SourcePage(0, "https://img.test/1.jpg"))) }
        val catalog = DefaultComicCatalog(
            sources = FakeSourceRepository(listOf(only)),
            core = core,
            pageImageSizer = FakeSizer(),
        )

        val report = catalog.scanComicAvailability(
            ComicAvailabilityRequest("海贼王", aliases = listOf("航海王")),
        )

        assertEquals(listOf("海贼王", "航海王"), core.requests.map { it.keyword })
        val candidate = report.rows.single().candidates.single()
        assertEquals("航海王", candidate.matchedAlias)
        assertEquals(ComicTitleMatch.Strong, candidate.match)
        assertEquals(ComicVerificationState.Verified, candidate.pageState)
    }

    @Test fun `author anchor connects a translation with no title overlap`() = runTest {
        val first = source("source-a")
        val second = source("source-b")
        val core = FakeSourceCore(
            declaredCapabilities = mapOf(
                first.sourceId to capabilities(SourceCapability.SEARCH),
                second.sourceId to capabilities(SourceCapability.SEARCH),
            ),
        )
        val original = Comic(ComicKey(first.sourceId, RemoteComicId("1")), "海贼王", authors = listOf("尾田荣一郎"))
        val translated = Comic(ComicKey(second.sourceId, RemoteComicId("9")), "航海王", authors = listOf("尾田荣一郎"))
        core.searchHandler = { request ->
            val items = when {
                request.sourceId == first.sourceId && request.keyword == "海贼王" -> listOf(original)
                request.sourceId == second.sourceId && request.keyword == "尾田荣一郎" -> listOf(translated)
                else -> emptyList()
            }
            SourceOutcome.Success(PagedResult(items = items))
        }
        core.detailHandler = { key ->
            SourceOutcome.Success(detailFor(Comic(key, if (key.sourceId == second.sourceId) "航海王" else "海贼王")))
        }
        core.pagesHandler = { SourceOutcome.Success(listOf(SourcePage(0, "https://img.test/1.jpg"))) }
        val catalog = DefaultComicCatalog(
            sources = FakeSourceRepository(listOf(first, second)),
            core = core,
            pageImageSizer = FakeSizer(),
        )

        val report = catalog.scanComicAvailability(ComicAvailabilityRequest("海贼王"))

        assertEquals(listOf("尾田荣一郎"), report.authorAnchors)
        val row = report.rows.single { it.source.key == "source-b" }
        assertEquals(ComicResultQuality.AuthorMatched, row.resultQuality)
        val candidate = row.candidates.single()
        assertEquals("尾田荣一郎", candidate.authorAnchor)
        assertEquals("航海王", candidate.comic.title)
        assertEquals(ComicVerificationState.Verified, candidate.pageState)
    }

    @Test fun `catalog probes are unloaded and their private state is cleared`() = runTest {
        val repo = FakeSourceRepository(emptyList()).apply {
            probePackage = SourcePackage(SourceId("source-a"), "1", "fixture", "a".repeat(64))
        }
        val core = FakeSourceCore()
        core.searchHandler = { request ->
            SourceOutcome.Success(
                PagedResult(
                    items = listOf(
                        Comic(ComicKey(request.sourceId, RemoteComicId("1")), "Naruto"),
                    ),
                ),
            )
        }
        core.detailHandler = { key -> SourceOutcome.Success(detailFor(Comic(key, "Naruto"))) }
        core.pagesHandler = { SourceOutcome.Success(listOf(SourcePage(0, "https://img.test/1.jpg"))) }
        val runtime = RecordingProbeRuntime()
        val disposed = mutableListOf<SourceId>()
        val entry = SourceCatalogEntry("Source A", "source-a", "1", null, "https://example.test/source.js")
        val catalog = DefaultComicCatalog(
            sources = repo,
            core = core,
            probeRuntime = runtime,
            pageImageSizer = FakeSizer(),
            onProbeDisposed = { disposed += it },
        )

        val report = catalog.scanComicAvailability(
            ComicAvailabilityRequest("Naruto", catalogEntries = listOf(entry)),
        )

        val candidate = report.rows.single().candidates.single()
        assertEquals(SourceId("source-a"), candidate.comic.key.sourceId)
        assertEquals(ComicVerificationState.Verified, candidate.pageState)
        assertEquals(runtime.installed.toSet(), runtime.unloaded.toSet())
        assertEquals(runtime.installed.toSet(), disposed.toSet())
        assertEquals(runtime.installed.toSet(), repo.clearedProbeIds.toSet())
    }

    @Test fun `list metadata is cached together with tags`() = runTest {
        val source = source("copy_manga")
        val original = Comic(ComicKey(source.sourceId, RemoteComicId("comic")), "Work")
        val core = FakeSourceCore()
        core.listInfoHandler = { SourceOutcome.Success(it.copy(tags = listOf("Tag"),
            publicationStatus = dev.veneranative.core.model.ComicPublicationStatus.Completed)) }
        val catalog = DefaultComicCatalog(FakeSourceRepository(listOf(source)), core)
        val info = (catalog.comicListInfo(original) as SourceOutcome.Success).value
        assertEquals(dev.veneranative.core.model.ComicPublicationStatus.Completed, info.publicationStatus)
        catalog.comicListInfo(original)
        assertEquals(listOf("Tag"), (catalog.comicTags(original.key) as SourceOutcome.Success).value)
        assertEquals(1, core.listInfoCalls)
        assertEquals(0, core.detailCalls)
    }
    @Test fun `copy results merge cached tags without starting metadata requests`() = runTest {
        val id = SourceId("copy_manga")
        val core = FakeSourceCore()
        core.items = List(7) { Comic(ComicKey(id, RemoteComicId("c$it")), "Work", tags = if (it == 0) listOf("Existing") else emptyList()) }
        core.batchHandler = { keys ->
            kotlinx.coroutines.delay(500)
            SourceOutcome.Success(keys.associateWith { listOf("Adventure") })
        }
        val catalog = DefaultComicCatalog(FakeSourceRepository(listOf(source(id.value))), core)
        core.detailResponse = SourceOutcome.Success(ComicDetail(core.items[1], tagGroups = mapOf("标签" to listOf("Adventure"))))
        catalog.comicTags(core.items[1].key)
        val result = catalog.search(SearchRequest(id, "fixture")).load(refresh(PageKey.Start)) as PagingSource.LoadResult.Page
        assertEquals(listOf("Existing"), result.data[0].tags)
        assertEquals(listOf("Adventure"), result.data[1].tags)
        assertEquals(emptyList<String>(), result.data[6].tags)
        assertEquals(0, core.batchCalls.size)
        catalog.search(SearchRequest(id, "fixture")).load(refresh(PageKey.Start))
        assertEquals(0, core.batchCalls.size)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test fun `hung optional metadata never delays result publishing`() = runTest {
        val id = SourceId("copy_manga")
        val core = FakeSourceCore()
        core.items = listOf(Comic(ComicKey(id, RemoteComicId("c")), "Work"))
        core.batchHandler = { kotlinx.coroutines.awaitCancellation() }
        val catalog = DefaultComicCatalog(FakeSourceRepository(listOf(source(id.value))), core)
        val result = catalog.search(SearchRequest(id, "fixture")).load(refresh(PageKey.Start)) as PagingSource.LoadResult.Page
        assertEquals(core.items, result.data)
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(0, core.batchCalls.size)
    }
    @Test fun `content tag cache avoids repeated source reads and expires`() = runTest {
        var now = 0L
        val source = source("tag-source")
        val key = ComicKey(source.sourceId, RemoteComicId("comic"))
        val core = FakeSourceCore()
        core.detailResponse = SourceOutcome.Success(ComicDetail(Comic(key, "Work"), tagGroups = mapOf("作者" to listOf("Author"), "标签" to listOf("Adventure"))))
        val catalog = DefaultComicCatalog(FakeSourceRepository(listOf(source)), core, detailCacheTtlMillis = 1000, nowMillis = { now })
        assertEquals(listOf("Adventure"), (catalog.comicTags(key) as SourceOutcome.Success).value)
        catalog.comicTags(key)
        assertEquals(1, core.detailCalls)
        now = 1001
        catalog.comicTags(key)
        assertEquals(2, core.detailCalls)
    }
    @Test fun `category paging forwards target and next page without searching`() = runTest {
        val core = FakeSourceCore()
        core.next = PageCursor.Page(2)
        val request = CategoryRequest(SourceId("s"), "Author", "id", listOf("new"))
        val paging = CategoryPagingSource(core, request)
        val first = paging.load(PagingSource.LoadParams.Refresh<PageKey>(PageKey.Start, 30, false)) as PagingSource.LoadResult.Page
        assertEquals(PageKey.At(PageCursor.Page(2)), first.nextKey)
        core.next = null
        paging.load(PagingSource.LoadParams.Append(first.nextKey!!, 30, false))
        assertEquals(listOf(null, PageCursor.Page(2)), core.categoryRequests.map { it.cursor })
        assertTrue(core.requests.isEmpty())
        assertTrue(core.categoryRequests.all { it.category == "Author" && it.param == "id" && it.options == listOf("new") })
    }

    private val sourceId = SourceId("source-a")

    @Test
    fun `refreshing a search asks for the first page without inventing a cursor`() = runTest {
        val core = FakeSourceCore().apply { items = listOf(comic("c1")) }
        val paging = SearchPagingSource(core, SearchRequest(sourceId = sourceId, keyword = "x"))

        val result = paging.load(refresh(key = PageKey.Start))

        assertEquals(listOf("c1"), (result as PagingSource.LoadResult.Page).data.map { it.key.remoteId.value })
        assertNull(core.requests.single().cursor)
    }

    @Test
    fun `appending passes the cursor the source returned`() = runTest {
        val core = FakeSourceCore().apply {
            items = listOf(comic("c1"))
            next = PageCursor.Page(2)
        }
        val paging = SearchPagingSource(core, SearchRequest(sourceId = sourceId, keyword = "x"))

        val first = paging.load(refresh(key = PageKey.Start)) as PagingSource.LoadResult.Page
        val cursor = first.nextKey as PageKey.At
        core.next = null
        paging.load(append(key = cursor))

        assertEquals(PageCursor.Page(2), core.requests.last().cursor)
        assertEquals(2, core.requests.size)
    }

    @Test
    fun `the last page advertises no next key`() = runTest {
        val core = FakeSourceCore().apply { next = null }
        val paging = SearchPagingSource(core, SearchRequest(sourceId = sourceId, keyword = "x"))

        val result = paging.load(refresh(key = PageKey.Start)) as PagingSource.LoadResult.Page

        assertNull(result.nextKey)
        assertNull(result.prevKey)
    }

    @Test
    fun `a cursor source keeps its token through paging`() = runTest {
        val core = FakeSourceCore().apply { next = PageCursor.Token("t2") }
        val paging = SearchPagingSource(core, SearchRequest(sourceId = sourceId, keyword = "x"))

        val first = paging.load(refresh(key = PageKey.Start)) as PagingSource.LoadResult.Page
        val cursor = first.nextKey as PageKey.At
        paging.load(append(key = cursor))

        assertEquals(PageCursor.Token("t2"), core.requests.last().cursor)
    }

    @Test
    fun `a source failure becomes a load error carrying the domain error`() = runTest {
        val failure = SourceRuntimeError.Timeout(timeoutMillis = 10_000)
        val core = FakeSourceCore().apply { error = failure }
        val paging = SearchPagingSource(core, SearchRequest(sourceId = sourceId, keyword = "x"))

        val result = paging.load(refresh(key = PageKey.Start))

        val error = (result as PagingSource.LoadResult.Error).throwable
        assertEquals(failure, (error as SourceLoadException).error)
    }

    @Test
    fun `an explore source pages like a search`() = runTest {
        val core = FakeSourceCore().apply {
            exploreItems = listOf(ExploreItem.Comics(listOf(comic("c1"))))
            next = PageCursor.Page(2)
        }
        val paging = ExplorePagingSource(core, ExploreRequest(sourceId = sourceId, pageKey = "Popular"))

        val result = paging.load(refresh(key = PageKey.Start)) as PagingSource.LoadResult.Page

        assertEquals(1, result.data.size)
        assertEquals(PageKey.At(PageCursor.Page(2)), result.nextKey)
        assertNull(core.exploreRequests.single().cursor)
    }

    @Test
    fun `only installed, enabled and capable sources are offered`() = runTest {
        val searchable = source("searchable")
        val explorable = source("explorable")
        val disabled = source("disabled", enabled = false)
        val broken = source("broken")
        val core = FakeSourceCore(
            declaredCapabilities = mapOf(
                searchable.sourceId to capabilities(SourceCapability.SEARCH),
                explorable.sourceId to capabilities(SourceCapability.EXPLORE),
                disabled.sourceId to capabilities(SourceCapability.SEARCH),
                broken.sourceId to SourceOutcome.Failure(
                    SourceRuntimeError.SourceNotLoaded(broken.sourceId),
                ),
            ),
        )
        val catalog = DefaultComicCatalog(
            sources = FakeSourceRepository(listOf(searchable, explorable, disabled, broken)),
            core = core,
        )

        assertEquals(
            listOf(searchable.sourceId),
            catalog.searchableSources().map { it.sourceId },
        )
        assertEquals(
            listOf(explorable.sourceId),
            catalog.explorableSources().map { it.sourceId },
        )
    }

    @Test
    fun `successful source capabilities are reused and invalidated by version and ttl`() = runTest {
        var now = 1_000L
        val source = source("searchable")
        val repository = FakeSourceRepository(mutableListOf(source))
        val core = FakeSourceCore(
            declaredCapabilities = mapOf(source.sourceId to capabilities(SourceCapability.SEARCH)),
        )
        val catalog = DefaultComicCatalog(
            sources = repository,
            core = core,
            capabilityCacheTtlMillis = 1_000,
            nowMillis = { now },
        )

        catalog.searchableSources()
        catalog.searchableSources()
        assertEquals(1, core.capabilityCalls)

        repository.sources[0] = source.copy(version = "2")
        catalog.searchableSources()
        assertEquals(2, core.capabilityCalls)

        now += 1_001
        catalog.searchableSources()
        assertEquals(3, core.capabilityCalls)
    }

    @Test
    fun `same version source replacement invalidates capability and detail caches`() = runTest {
        val source = source("source-a")
        val repository = FakeSourceRepository(listOf(source))
        val core = FakeSourceCore(declaredCapabilities = mapOf(source.sourceId to capabilities(SourceCapability.SEARCH)))
        val detail = ComicDetail(comic = comic("c1"))
        core.detailResponse = SourceOutcome.Success(detail)
        val catalog = DefaultComicCatalog(repository, core)
        catalog.searchableSources()
        catalog.detail(detail.comic.key)
        repository.changes.value++
        catalog.searchableSources()
        catalog.detail(detail.comic.key)
        assertEquals(2, core.capabilityCalls)
        assertEquals(2, core.detailCalls)
    }

    @Test
    fun `details are passed through unchanged`() = runTest {
        val detail = ComicDetail(comic = comic("c1"), description = "desc")
        val core = FakeSourceCore().apply { detailResponse = SourceOutcome.Success(detail) }
        val catalog = DefaultComicCatalog(FakeSourceRepository(emptyList()), core)

        val outcome = catalog.detail(detail.comic.key)

        assertEquals(SourceOutcome.Success(detail), outcome)
    }

    @Test
    fun `details are shared briefly across reader chapter prefetches`() = runTest {
        var now = 1_000L
        val detail = ComicDetail(comic = comic("c1"), chapters = emptyList())
        val core = FakeSourceCore().apply { detailResponse = SourceOutcome.Success(detail) }
        val catalog = DefaultComicCatalog(
            sources = FakeSourceRepository(listOf(source("source-a"))),
            core = core,
            detailCacheTtlMillis = 10_000,
            nowMillis = { now },
        )

        assertEquals(SourceOutcome.Success(detail), catalog.detail(detail.comic.key))
        assertEquals(SourceOutcome.Success(detail), catalog.detail(detail.comic.key))
        assertEquals(1, core.detailCalls)

        catalog.refreshDetail(detail.comic.key)
        assertEquals(2, core.detailCalls)

        now += 10_001
        catalog.detail(detail.comic.key)
        assertEquals(3, core.detailCalls)
    }

    @Test
    fun `failed details are not cached`() = runTest {
        val detail = ComicDetail(comic = comic("c1"))
        val core = FakeSourceCore().apply {
            detailResponse = SourceOutcome.Failure(SourceRuntimeError.Timeout(10_000))
        }
        val catalog = DefaultComicCatalog(
            sources = FakeSourceRepository(listOf(source("source-a"))),
            core = core,
        )

        assertTrue(catalog.detail(detail.comic.key) is SourceOutcome.Failure)
        core.detailResponse = SourceOutcome.Success(detail)
        assertEquals(SourceOutcome.Success(detail), catalog.detail(detail.comic.key))
        assertEquals(2, core.detailCalls)
    }

    @Test
    fun `a source failure reaches the caller as the same domain error`() = runTest {
        val failure = SourceRuntimeError.UnsupportedCapability(SourceCapability.DETAIL)
        val core = FakeSourceCore().apply { detailResponse = SourceOutcome.Failure(failure) }
        val catalog = DefaultComicCatalog(FakeSourceRepository(emptyList()), core)

        assertEquals(SourceOutcome.Failure(failure), catalog.detail(comic("c1").key))
    }

    @Test
    fun `a disabled source is not a reachable source`() = runTest {
        val enabled = source("enabled")
        val disabled = source("disabled", enabled = false)
        val catalog = DefaultComicCatalog(
            sources = FakeSourceRepository(listOf(enabled, disabled)),
            core = FakeSourceCore(),
        )

        assertEquals(enabled, catalog.enabledSource(enabled.sourceId))
        assertNull(catalog.enabledSource(disabled.sourceId))
        assertNull(catalog.enabledSource(SourceId("never-installed")))
    }

    @Test
    fun `reachability is read from the installed list, not from the engine`() = runTest {
        // A source whose capabilities cannot be read is still installed: the screen needs to tell
        // "the source is gone" apart from "the source could not answer".
        val unreadable = source("unreadable")
        val catalog = DefaultComicCatalog(
            sources = FakeSourceRepository(listOf(unreadable)),
            core = FakeSourceCore(),
        )

        assertEquals(unreadable, catalog.enabledSource(unreadable.sourceId))
    }

    private fun source(id: String, enabled: Boolean = true) = InstalledSource(
        sourceId = SourceId(id),
        name = id,
        version = "1",
        enabled = enabled,
        origin = "/tmp/$id.js",
    )

    private fun capabilities(vararg capability: SourceCapability) =
        SourceOutcome.Success(SourceCapabilities(supported = capability.toSet()))

    private fun comic(id: String) = Comic(
        key = ComicKey(sourceId, RemoteComicId(id)),
        title = id,
    )

    private fun refresh(key: PageKey) = PagingSource.LoadParams.Refresh(
        key = key,
        loadSize = 20,
        placeholdersEnabled = false,
    )

    private fun append(key: PageKey) = PagingSource.LoadParams.Append(
        key = key,
        loadSize = 20,
        placeholdersEnabled = false,
    )

    private class FakeSourceRepository(sources: List<InstalledSource>) : SourceRepository {
        val sources: MutableList<InstalledSource> = sources.toMutableList()
        var probePackage: SourcePackage? = null
        var probeDelayMillis: Long = 0
        var probeDelays: Map<String, Long> = emptyMap()
        val clearedProbeIds = mutableListOf<SourceId>()
        val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
        override val revision: kotlinx.coroutines.flow.StateFlow<Long> = changes

        override suspend fun installed(): List<InstalledSource> = sources

        override suspend fun install(location: String): InstallOutcome =
            error("not used in these tests")

        override suspend fun packageForProbe(location: String): SourcePackage? {
            val delay = probeDelays[location] ?: probeDelayMillis
            if (delay > 0) kotlinx.coroutines.delay(delay)
            return probePackage
        }

        override suspend fun clearProbeState(sourceId: SourceId) { clearedProbeIds += sourceId }

        override suspend fun setEnabled(sourceId: SourceId, enabled: Boolean): Boolean = false

        override suspend fun uninstall(sourceId: SourceId): Boolean = false
    }

    private class RecordingProbeRuntime : SourceScriptRuntime {
        val installed = mutableListOf<SourceId>()
        val packages = mutableListOf<SourcePackage>()
        val unloaded = mutableListOf<SourceId>()
        override fun isSupported() = true
        override suspend fun install(source: SourcePackage): SourceInstallResult {
            installed += source.sourceId
            packages += source
            return SourceInstallResult.Installed(source.sourceId, source.version)
        }
        override suspend fun invoke(call: SourceCall): SourceResult = error("not used")
        override suspend fun cancel(callId: String) = Unit
        override suspend fun unload(sourceId: SourceId) { unloaded += sourceId }
        override suspend fun close() = Unit
    }

    private class FakeSourceCore(
        private val declaredCapabilities: Map<SourceId, SourceOutcome<SourceCapabilities>> = emptyMap(),
    ) : SourceCore {
        val requests = mutableListOf<SearchRequest>()
        val categoryRequests = mutableListOf<CategoryRequest>()
        override suspend fun category(request: CategoryRequest): SourceOutcome<PagedResult<Comic>> {
            categoryRequests += request
            return SourceOutcome.Success(PagedResult(items, next))
        }
        val exploreRequests = mutableListOf<ExploreRequest>()

        var items: List<Comic> = emptyList()
        var exploreItems: List<ExploreItem> = emptyList()
        var next: PageCursor? = null
        var error: SourceRuntimeError? = null
        var detailResponse: SourceOutcome<ComicDetail>? = null
        var detailCalls: Int = 0
        var capabilityCalls: Int = 0
        var listInfoCalls = 0
        var listInfoHandler: (suspend (Comic) -> SourceOutcome<Comic>)? = null
        var searchHandler: (suspend (SearchRequest) -> SourceOutcome<PagedResult<Comic>>)? = null
        var detailHandler: (suspend (ComicKey) -> SourceOutcome<ComicDetail>)? = null
        var pagesHandler: (suspend (ChapterKey) -> SourceOutcome<List<SourcePage>>)? = null
        override suspend fun comicListInfo(comic: Comic): SourceOutcome<Comic> {
            listInfoCalls++
            return listInfoHandler?.invoke(comic) ?: super<SourceCore>.comicListInfo(comic)
        }
        val batchCalls = mutableListOf<List<ComicKey>>()
        var batchHandler: (suspend (List<ComicKey>) -> SourceOutcome<Map<ComicKey, List<String>>>)? = null
        override suspend fun comicTagsBatch(keys: List<ComicKey>): SourceOutcome<Map<ComicKey, List<String>>> {
            batchCalls += keys
            return batchHandler?.invoke(keys) ?: super<SourceCore>.comicTagsBatch(keys)
        }

        override suspend fun capabilities(sourceId: SourceId): SourceOutcome<SourceCapabilities> {
            capabilityCalls++
            return declaredCapabilities[sourceId]
                ?: SourceOutcome.Failure(SourceRuntimeError.SourceNotLoaded(sourceId))
        }

        override suspend fun explore(request: ExploreRequest): SourceOutcome<PagedResult<ExploreItem>> {
            exploreRequests += request
            error?.let { return SourceOutcome.Failure(it) }
            return SourceOutcome.Success(PagedResult(items = exploreItems, next = next))
        }

        override suspend fun search(request: SearchRequest): SourceOutcome<PagedResult<Comic>> {
            requests += request
            searchHandler?.let { return it(request) }
            error?.let { return SourceOutcome.Failure(it) }
            return SourceOutcome.Success(PagedResult(items = items, next = next))
        }

        override suspend fun detail(comicKey: ComicKey): SourceOutcome<ComicDetail> {
            detailCalls++
            detailHandler?.let { return it(comicKey) }
            return detailResponse
                ?: SourceOutcome.Failure(SourceRuntimeError.SourceNotLoaded(comicKey.sourceId))
        }

        override suspend fun chapters(comicKey: ComicKey): SourceOutcome<List<Chapter>> =
            SourceOutcome.Failure(SourceRuntimeError.SourceNotLoaded(comicKey.sourceId))

        override suspend fun pages(chapterKey: ChapterKey): SourceOutcome<List<SourcePage>> {
            pagesHandler?.let { return it(chapterKey) }
            return SourceOutcome.Failure(
                SourceRuntimeError.SourceNotLoaded(chapterKey.comicKey.sourceId),
            )
        }
    }

    private class FakeSizer : PageImageSizer {
        override suspend fun sizeOf(imageRef: String, sourceId: SourceId): ImageSize =
            ImageSize(100, 200)
    }

    private fun detailFor(comic: Comic): ComicDetail {
        val chapters = listOf("第1话", "第2话").mapIndexed { index, title ->
            Chapter(
                key = ChapterKey(comic.key, RemoteChapterId("c$index")),
                title = title,
                index = index,
            )
        }
        return ComicDetail(comic = comic, chapters = chapters)
    }
}
