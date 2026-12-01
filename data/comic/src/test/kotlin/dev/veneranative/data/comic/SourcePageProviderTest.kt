package dev.veneranative.data.comic

import androidx.paging.PagingSource
import dev.veneranative.core.model.ChapterKey
import dev.veneranative.core.model.Chapter
import dev.veneranative.core.model.ChapterRef
import dev.veneranative.core.model.Comic
import dev.veneranative.core.model.ComicDetail
import dev.veneranative.core.model.ComicKey
import dev.veneranative.core.model.ExploreItem
import dev.veneranative.core.model.ImageSize
import dev.veneranative.core.model.InstalledSource
import dev.veneranative.core.model.PageImageSizer
import dev.veneranative.core.model.RemoteChapterId
import dev.veneranative.core.model.RemoteComicId
import dev.veneranative.core.model.SourceCapabilities
import dev.veneranative.core.model.SourceCapability
import dev.veneranative.core.model.SourceId
import dev.veneranative.core.model.SourcePage
import dev.veneranative.source.api.ExploreRequest
import dev.veneranative.source.api.SearchRequest
import dev.veneranative.source.api.SourceOutcome
import dev.veneranative.source.api.SourceRuntimeError
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How a source's chapter becomes pages the reader can lay out.
 *
 * The interesting part is the failure behaviour: a source answers with URLs, sizes come from the
 * image pipeline, and one unresolvable URL is the normal case rather than an exception. The
 * assertions below pin that failed pages retain their positions and can be resolved independently.
 */
class SourcePageProviderTest {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun `slow first image warm up does not block foreground chapter`() = runTest {
        val provider = SourcePageProvider(
            catalog = FakeCatalog(pages = listOf(SourcePage(0, "fixture://page"))),
            sizer = object : PageImageSizer {
                override suspend fun sizeOf(imageRef: String, sourceId: SourceId): ImageSize? {
                    kotlinx.coroutines.awaitCancellation()
                }
            },
        )
        val ref = dev.veneranative.core.model.ChapterRef.Remote(chapter)
        val warmUp = backgroundScope.launch { provider.prefetchChapter(ref) }
        runCurrent()
        val content = kotlinx.coroutines.withTimeout(100) { provider.loadChapter(ref) }
        assertEquals(1, content.pages.size)
        warmUp.cancel()
    }

    private val sourceId = SourceId("source-a")

    private val chapter = ChapterKey(
        comicKey = ComicKey(sourceId, RemoteComicId("comic-1")),
        remoteId = RemoteChapterId("chapter-1"),
    )

    @Test
    fun `pages are measured and keep the order the source listed them in`() = runTest {
        val provider = SourcePageProvider(
            catalog = FakeCatalog(
                pages = listOf(
                    SourcePage(index = 0, imageRef = "https://img/0"),
                    SourcePage(index = 1, imageRef = "https://img/1"),
                    SourcePage(index = 2, imageRef = "https://img/2"),
                ),
            ),
            sizer = FixedSizer(
                "https://img/0" to ImageSize(800, 1200),
                "https://img/1" to ImageSize(900, 1300),
                "https://img/2" to ImageSize(1000, 1400),
            ),
        )

        val content = provider.loadChapter(chapter)

        assertEquals(
            listOf("https://img/0", "https://img/1", "https://img/2"),
            content.pages.map { it.imageRef },
        )
        assertEquals(listOf(0, 1, 2), content.pages.map { it.index })
        assertEquals(dev.veneranative.core.model.PageSizeState.Pending, content.pages.first().sizeState)
        assertEquals(1200, provider.resolve(content.pages.first()).heightPx)
    }

    @Test
    fun `a broken page retains its stable position for retry`() = runTest {
        val provider = SourcePageProvider(
            catalog = FakeCatalog(
                pages = listOf(
                    SourcePage(index = 0, imageRef = "https://img/0"),
                    SourcePage(index = 1, imageRef = "https://img/broken"),
                    SourcePage(index = 2, imageRef = "https://img/2"),
                ),
            ),
            sizer = FixedSizer(
                "https://img/0" to ImageSize(800, 1200),
                "https://img/2" to ImageSize(1000, 1400),
            ),
        )

        val content = provider.loadChapter(chapter)

        assertEquals(listOf("https://img/0", "https://img/broken", "https://img/2"), content.pages.map { it.imageRef })
        // Failed images retain their position.
        assertEquals(listOf(0, 1, 2), content.pages.map { it.index })
    }

    @Test
    fun `unresolvable images remain retryable instead of becoming an empty chapter`() = runTest {
        val provider = SourcePageProvider(
            catalog = FakeCatalog(pages = listOf(SourcePage(index = 0, imageRef = "https://img/broken"))),
            sizer = FixedSizer(),
        )

        val content = provider.loadChapter(chapter)

        assertEquals(1, content.pages.size)
        assertTrue(runCatching { provider.resolve(content.pages.single()) }.isFailure)
    }

    @Test
    fun `the chapter title comes from the caller, not from the source response`() = runTest {
        val provider = SourcePageProvider(
            catalog = FakeCatalog(pages = listOf(SourcePage(0, "https://img/0"))),
            sizer = FixedSizer(),
            chapterTitle = { key -> "Chapter ${key.remoteId.value}" },
        )

        assertEquals("Chapter chapter-1", provider.loadChapter(chapter).title)
    }

    @Test
    fun `the next chapter follows the source declared order`() = runTest {
        val previous = Chapter(
            key = chapter.copy(remoteId = RemoteChapterId("chapter-0")),
            title = "Chapter 0",
            index = 0,
        )
        val next = Chapter(
            key = chapter.copy(remoteId = RemoteChapterId("chapter-2")),
            title = "Chapter 2",
            index = 2,
        )
        val catalog = object : ComicCatalog by FakeCatalog(pages = listOf(SourcePage(0, "https://img/0"))) {
            override suspend fun detail(comicKey: ComicKey): SourceOutcome<ComicDetail> =
                SourceOutcome.Success(
                    ComicDetail(
                        comic = Comic(comicKey, "Comic"),
                        chapters = listOf(previous, Chapter(chapter, "Chapter 1", 1), next),
                    ),
                )
        }
        val content = SourcePageProvider(catalog, FixedSizer()).loadChapter(chapter)

        assertEquals(next.readerRef(), content.nextChapter)
        assertEquals(previous.readerRef(), content.previousChapter)
    }

    @Test
    fun `chapter navigation stays inside the selected source version`() = runTest {
        val versionOne = listOf(
            Chapter(chapter.copy(remoteId = RemoteChapterId("v1-1")), "Chapter 1", 0, "Version 1"),
            Chapter(chapter.copy(remoteId = RemoteChapterId("v1-2")), "Chapter 2", 1, "Version 1"),
        )
        val versionTwo = listOf(
            Chapter(chapter.copy(remoteId = RemoteChapterId("v2-1")), "Chapter 1", 2, "Version 2"),
            Chapter(chapter.copy(remoteId = RemoteChapterId("v2-2")), "Chapter 2", 3, "Version 2"),
        )
        val catalog = object : ComicCatalog by FakeCatalog(pages = listOf(SourcePage(0, "https://img/0"))) {
            override suspend fun detail(comicKey: ComicKey): SourceOutcome<ComicDetail> =
                SourceOutcome.Success(ComicDetail(
                    comic = Comic(comicKey, "Comic"),
                    chapters = versionOne + versionTwo,
                ))
        }
        val provider = SourcePageProvider(catalog, FixedSizer())

        val middle = provider.loadChapter(dev.veneranative.core.model.ChapterRef.Remote(
            versionOne.first().key,
            group = "Version 1",
        ))
        val last = provider.loadChapter(dev.veneranative.core.model.ChapterRef.Remote(
            versionOne.last().key,
            group = "Version 1",
        ))

        assertEquals(versionOne.last().readerRef(), middle.nextChapter)
        assertEquals(null, middle.previousChapter)
        assertEquals(null, last.nextChapter)
        assertEquals(versionOne.first().readerRef(), last.previousChapter)
    }

    @Test
    fun `prefetched next chapter is reused and its first page is warmed`() = runTest {
        val nextKey = chapter.copy(remoteId = RemoteChapterId("chapter-2"))
        var pageLoads = 0
        val catalog = object : ComicCatalog by FakeCatalog(
            pages = listOf(SourcePage(index = 0, imageRef = "https://img/next")),
        ) {
            override suspend fun pages(chapterKey: ChapterKey): SourceOutcome<List<SourcePage>> {
                pageLoads++
                return SourceOutcome.Success(listOf(SourcePage(index = 0, imageRef = "https://img/next")))
            }

            override suspend fun detail(comicKey: ComicKey): SourceOutcome<ComicDetail> =
                SourceOutcome.Success(
                    ComicDetail(
                        comic = Comic(comicKey, "Comic"),
                        chapters = listOf(
                            Chapter(chapter, "Chapter 1", 0),
                            Chapter(nextKey, "Chapter 2", 1),
                        ),
                    ),
                )
        }
        val provider = SourcePageProvider(
            catalog,
            FixedSizer("https://img/next" to ImageSize(900, 1400)),
        )

        provider.prefetchChapter(dev.veneranative.core.model.ChapterRef.Remote(nextKey))
        val opened = provider.loadChapter(dev.veneranative.core.model.ChapterRef.Remote(nextKey))

        assertEquals(1, pageLoads)
        assertEquals(dev.veneranative.core.model.PageSizeState.Ready, opened.pages.single().sizeState)
        assertEquals("Chapter 2", opened.title)
    }

    @Test
    fun `a source failure travels as a domain error so the reader can retry`() = runTest {
        val failure = SourceRuntimeError.Timeout(timeoutMillis = 10_000)
        val provider = SourcePageProvider(
            catalog = FakeCatalog(error = failure),
            sizer = FixedSizer(),
        )

        val thrown = runCatching { provider.loadChapter(chapter) }.exceptionOrNull()

        assertEquals(failure, (thrown as? SourceLoadException)?.error)
    }

    @Test
    fun `provider forwards final source failure without multiplying central retries`() = runTest {
        val references = listOf(SourcePage(index = 0, imageRef = "https://img/0"))
        var attempts = 0
        val catalog = object : ComicCatalog by FakeCatalog(pages = references) {
            override suspend fun pages(chapterKey: ChapterKey): SourceOutcome<List<SourcePage>> {
                attempts++
                return if (attempts == 1) {
                    SourceOutcome.Failure(SourceRuntimeError.Busy())
                } else {
                    SourceOutcome.Success(references)
                }
            }
        }
        val provider = SourcePageProvider(
            catalog = catalog,
            sizer = FixedSizer(),
        )

        assertTrue(runCatching { provider.loadChapter(chapter) }.exceptionOrNull() is SourceLoadException)
        assertEquals(1, attempts)
        val content = provider.loadChapter(chapter)

        assertEquals(2, attempts)
        assertEquals(references.single().imageRef, content.pages.single().imageRef)
    }

    @Test
    fun `a login-required page failure logs in with saved credentials and retries`() = runTest {
        val references = listOf(SourcePage(index = 0, imageRef = "https://img/0"))
        var attempts = 0
        var relogins = 0
        val catalog = object : ComicCatalog by FakeCatalog(pages = references) {
            override suspend fun pages(chapterKey: ChapterKey): SourceOutcome<List<SourcePage>> {
                attempts++
                return if (attempts == 1) {
                    SourceOutcome.Failure(SourceRuntimeError.ScriptExecution(LOGIN_REQUIRED_MESSAGE))
                } else {
                    SourceOutcome.Success(references)
                }
            }
        }
        val provider = SourcePageProvider(
            catalog,
            FixedSizer(),
            relogin = {
                relogins++
                true
            },
        )

        val content = provider.loadChapter(chapter)

        assertEquals(references.single().imageRef, content.pages.single().imageRef)
        assertEquals(2, attempts)
        assertEquals(1, relogins)
    }

    @Test
    fun `a login-required failure without saved credentials stays a failure`() = runTest {
        var relogins = 0
        val provider = SourcePageProvider(
            FakeCatalog(error = SourceRuntimeError.ScriptExecution(LOGIN_REQUIRED_MESSAGE)),
            FixedSizer(),
            relogin = {
                relogins++
                false
            },
        )

        val thrown = runCatching { provider.loadChapter(chapter) }.exceptionOrNull()

        assertTrue(thrown is SourceLoadException)
        assertEquals(LOGIN_REQUIRED_MESSAGE, (thrown as SourceLoadException).error.message)
        assertEquals(1, relogins)
    }

    @Test
    fun `a non-login source failure does not attempt a login`() = runTest {
        var relogins = 0
        val provider = SourcePageProvider(
            FakeCatalog(error = SourceRuntimeError.Busy()),
            FixedSizer(),
            relogin = {
                relogins++
                true
            },
        )

        assertTrue(runCatching { provider.loadChapter(chapter) }.exceptionOrNull() is SourceLoadException)

        assertEquals(0, relogins)
    }

    @Test
    fun `a retry that still requires login does not loop`() = runTest {
        var attempts = 0
        var relogins = 0
        val catalog = object : ComicCatalog by FakeCatalog() {
            override suspend fun pages(chapterKey: ChapterKey): SourceOutcome<List<SourcePage>> {
                attempts++
                return SourceOutcome.Failure(SourceRuntimeError.ScriptExecution(LOGIN_REQUIRED_MESSAGE))
            }
        }
        val provider = SourcePageProvider(
            catalog,
            FixedSizer(),
            relogin = {
                relogins++
                true
            },
        )

        assertTrue(runCatching { provider.loadChapter(chapter) }.exceptionOrNull() is SourceLoadException)

        assertEquals(2, attempts)
        assertEquals(1, relogins)
    }

    @Test
    fun `repeated login-required loads do not re-login inside the cooldown`() = runTest {
        var now = 1_000L
        var attempts = 0
        var relogins = 0
        val catalog = object : ComicCatalog by FakeCatalog() {
            override suspend fun pages(chapterKey: ChapterKey): SourceOutcome<List<SourcePage>> {
                attempts++
                return SourceOutcome.Failure(SourceRuntimeError.ScriptExecution(LOGIN_REQUIRED_MESSAGE))
            }
        }
        val provider = SourcePageProvider(
            catalog,
            FixedSizer(),
            relogin = {
                relogins++
                true
            },
            reloginCooldownMillis = 30_000L,
            clock = { now },
        )

        runCatching { provider.loadChapter(chapter) }
        now += 1_000L
        runCatching { provider.loadChapter(chapter) }
        assertEquals(1, relogins)
        assertEquals(3, attempts)

        now += 30_000L
        runCatching { provider.loadChapter(chapter) }

        assertEquals(2, relogins)
        assertEquals(5, attempts)
    }

    @Test
    fun `failed directory keeps the pages readable and a later load recovers the neighbours`() = runTest {
        val next = Chapter(chapter.copy(remoteId = RemoteChapterId("chapter-2")), "Chapter 2", 1)
        var detailAttempts = 0
        val catalog = object : ComicCatalog by FakeCatalog(pages = listOf(SourcePage(0, "https://img/0"))) {
            override suspend fun detail(comicKey: ComicKey): SourceOutcome<ComicDetail> {
                detailAttempts++
                return if (detailAttempts == 1) {
                    SourceOutcome.Failure(SourceRuntimeError.Timeout(5_000))
                } else {
                    SourceOutcome.Success(ComicDetail(
                        comic = Comic(comicKey, "Comic"),
                        chapters = listOf(Chapter(chapter, "Chapter 1", 0), next),
                    ))
                }
            }
        }
        val provider = SourcePageProvider(catalog, FixedSizer())

        val first = provider.loadChapter(chapter)
        assertEquals(1, first.pages.size)
        assertFalse(first.neighborsResolved)
        assertNull(first.nextChapter)

        val content = provider.loadChapter(chapter)
        assertEquals(2, detailAttempts)
        assertEquals(next.readerRef(), content.nextChapter)
        assertTrue(content.neighborsResolved)
    }

    @Test
    fun `detail failure keeps readable pages and reports neighbours as unresolved`() = runTest {
        var detailAttempts = 0
        val catalog = object : ComicCatalog by FakeCatalog(pages = listOf(SourcePage(0, "https://img/0"))) {
            override suspend fun detail(comicKey: ComicKey): SourceOutcome<ComicDetail> {
                detailAttempts++
                return SourceOutcome.Failure(SourceRuntimeError.Timeout(5_000))
            }
        }
        val provider = SourcePageProvider(catalog, FixedSizer())

        val content = provider.loadChapter(chapter)

        // Pages are the payload: a metadata failure must not discard an already loaded chapter.
        // This is the copy_manga shape — its chapter-order request refetches the whole comic plus
        // every version group, so the rate limiter rejects it long before the page call fails.
        assertEquals(1, detailAttempts)
        assertEquals("https://img/0", content.pages.single().imageRef)
        assertNull(content.nextChapter)
        assertFalse(content.neighborsResolved)
    }

    /** Only the sizes it was given; every other reference is "could not be resolved". */
    private class FixedSizer(
        vararg known: Pair<String, ImageSize>,
    ) : PageImageSizer {

        private val sizes: Map<String, ImageSize> = known.toMap()

        override suspend fun sizeOf(imageRef: String, sourceId: SourceId): ImageSize? = sizes[imageRef]
    }

    private class FakeCatalog(
        private val pages: List<SourcePage> = emptyList(),
        private val error: SourceRuntimeError? = null,
    ) : ComicCatalog {

        override suspend fun searchableSources(): List<InstalledSource> = emptyList()

        override suspend fun explorableSources(): List<InstalledSource> = emptyList()

        override suspend fun capabilities(sourceId: SourceId): SourceOutcome<SourceCapabilities> =
            SourceOutcome.Failure(SourceRuntimeError.SourceNotLoaded(sourceId))

        override suspend fun detail(comicKey: ComicKey): SourceOutcome<ComicDetail> =
            SourceOutcome.Failure(SourceRuntimeError.UnsupportedCapability(SourceCapability.DETAIL))

        override suspend fun enabledSource(sourceId: SourceId): InstalledSource? = null

        override fun explore(request: ExploreRequest): PagingSource<PageKey, ExploreItem> =
            error("not used by these tests")

        override fun search(request: SearchRequest): PagingSource<PageKey, Comic> =
            error("not used by these tests")

        override suspend fun pages(chapterKey: ChapterKey): SourceOutcome<List<SourcePage>> =
            error?.let { failure -> SourceOutcome.Failure(failure) } ?: SourceOutcome.Success(pages)
    }

}

private const val LOGIN_REQUIRED_MESSAGE = "该章节需要登录后阅读，请在漫画源设置中登录账号"

private fun Chapter.readerRef(): ChapterRef.Remote = ChapterRef.Remote(key, group)
