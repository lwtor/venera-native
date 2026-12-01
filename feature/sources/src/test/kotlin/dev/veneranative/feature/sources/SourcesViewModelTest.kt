package dev.veneranative.feature.sources

import dev.veneranative.core.model.InstalledSource
import dev.veneranative.core.model.SourceId
import androidx.paging.PagingSource
import dev.veneranative.core.model.ChapterKey
import dev.veneranative.core.model.Comic
import dev.veneranative.core.model.ComicDetail
import dev.veneranative.core.model.ComicKey
import dev.veneranative.core.model.ExploreItem
import dev.veneranative.core.model.SourceCapabilities
import dev.veneranative.core.model.SourcePage
import dev.veneranative.data.comic.ComicAvailabilityReport
import dev.veneranative.data.comic.ComicAvailabilityRequest
import dev.veneranative.data.comic.ComicAvailabilityRow
import dev.veneranative.data.comic.ComicAvailabilityState
import dev.veneranative.data.comic.ComicCatalog
import dev.veneranative.data.comic.ComicScanPhase
import dev.veneranative.data.comic.PageKey
import dev.veneranative.data.source.InstallOutcome
import dev.veneranative.data.source.SourceInstallError
import dev.veneranative.data.source.SourceRepository
import dev.veneranative.data.source.SourceCatalogEntry
import dev.veneranative.data.source.SourceCatalogFailure
import dev.veneranative.data.source.SourceCatalogRepository
import dev.veneranative.data.source.SourceCatalogResult
import dev.veneranative.data.source.defaultVeneraSourceCatalogUrl
import dev.veneranative.data.source.SourceLoginOutcome
import dev.veneranative.data.source.SourceLoginCheckOutcome
import dev.veneranative.data.settings.ScreenPreferenceRepository
import dev.veneranative.source.api.ExploreRequest
import dev.veneranative.source.api.SearchRequest
import dev.veneranative.source.api.SourceOutcome
import dev.veneranative.source.api.SourceRuntimeError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SourcesViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val repository = FakeSourceRepository()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `installed sources are loaded into the ready state`() = runTest(dispatcher) {
        repository.sources = listOf(source("a"), source("b"))

        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()

        assertEquals(SourcesStatus.Ready, viewModel.state.value.status)
        assertEquals(listOf("a", "b"), viewModel.state.value.sources.map { it.sourceId.value })
    }

    @Test
    fun `expansion checks login in background and manual retry joins the same request`() = runTest(dispatcher) {
        val installed = source("a")
        repository.sources = listOf(installed)
        repository.configurationResult = dev.veneranative.core.model.InstalledSourceConfiguration(
            source = installed,
            settings = emptyList(),
            settingValues = emptyMap(),
            supportsPasswordLogin = true,
            supportsLogout = false,
            supportsLoginValidation = true,
            registerWebsite = null,
            loggedIn = true,
        )
        val gate = CompletableDeferred<SourceLoginCheckOutcome>()
        repository.loginCheckGate = gate
        val viewModel = SourcesViewModel(repository)
        runCurrent()

        viewModel.onAction(SourcesAction.OpenConfiguration(installed.sourceId))
        runCurrent()
        assertEquals(1, repository.loginCheckCalls)
        assertTrue(installed.sourceId in viewModel.state.value.loginCheckInProgressSourceIds)

        viewModel.onAction(SourcesAction.CheckLogin(installed.sourceId))
        runCurrent()
        assertEquals(1, repository.loginCheckCalls)
        assertTrue(installed.sourceId in viewModel.state.value.manualLoginCheckSourceIds)

        gate.complete(SourceLoginCheckOutcome.Invalid)
        advanceUntilIdle()
        assertEquals(SourceLoginCheckOutcome.Invalid, viewModel.state.value.loginCheckOutcomes[installed.sourceId])
        assertTrue(installed.sourceId !in viewModel.state.value.loginCheckInProgressSourceIds)
    }

    @Test
    fun `a broken login remembered on disk is shown on the source list`() = runTest(dispatcher) {
        repository.sources = listOf(source("a"))
        val preferences = FakePreferences()
        preferences.put("sources.login.health", """{"a":"invalid"}""")

        val viewModel = SourcesViewModel(repository = repository, screenPreferences = preferences)
        advanceUntilIdle()

        assertEquals(
            SourceLoginCheckOutcome.Invalid,
            viewModel.state.value.loginCheckOutcomes[SourceId("a")],
        )
    }

    @Test
    fun `a broken login check is remembered until a later check says it is valid`() = runTest(dispatcher) {
        val installed = source("a")
        repository.sources = listOf(installed)
        repository.configurationResult = dev.veneranative.core.model.InstalledSourceConfiguration(
            source = installed,
            settings = emptyList(),
            settingValues = emptyMap(),
            supportsPasswordLogin = true,
            supportsLogout = false,
            supportsLoginValidation = true,
            registerWebsite = null,
            loggedIn = true,
        )
        repository.loginCheckOutcome = SourceLoginCheckOutcome.Invalid
        val preferences = FakePreferences()
        val viewModel = SourcesViewModel(repository = repository, screenPreferences = preferences)
        advanceUntilIdle()

        viewModel.onAction(SourcesAction.OpenConfiguration(installed.sourceId))
        advanceUntilIdle()
        assertTrue(preferences.get("sources.login.health").orEmpty().contains("\"a\":\"invalid\""))

        repository.loginCheckOutcome = SourceLoginCheckOutcome.Valid
        viewModel.onAction(SourcesAction.CheckLogin(installed.sourceId))
        advanceUntilIdle()
        assertNull(preferences.get("sources.login.health"))
    }

    @Test
    fun `a setting change shows at once and is written after the quiet period`() = runTest(dispatcher) {
        val installed = source("a")
        repository.sources = listOf(installed)
        repository.configurationResult = dev.veneranative.core.model.InstalledSourceConfiguration(
            source = installed,
            settings = emptyList(),
            settingValues = mapOf("quality" to "\"sd\""),
            supportsPasswordLogin = false,
            supportsLogout = false,
            supportsLoginValidation = false,
            registerWebsite = null,
            loggedIn = false,
        )
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()
        viewModel.onAction(SourcesAction.OpenConfiguration(installed.sourceId))
        advanceUntilIdle()

        viewModel.onAction(SourcesAction.SetSettingValue(installed.sourceId, "quality", "\"hd\""))

        // No save button: the control's value has to be true immediately.
        assertEquals("\"hd\"", viewModel.state.value.configuration?.settingValues?.get("quality"))
        assertTrue(repository.writtenSettings.isEmpty())

        advanceUntilIdle()
        assertEquals(listOf("quality" to "\"hd\""), repository.writtenSettings.map { it.second to it.third })
        assertTrue(!viewModel.state.value.settingsSaving)
    }

    @Test
    fun `a burst of edits writes each key once, with the last value`() = runTest(dispatcher) {
        val installed = source("a")
        repository.sources = listOf(installed)
        repository.configurationResult = dev.veneranative.core.model.InstalledSourceConfiguration(
            source = installed,
            settings = emptyList(),
            settingValues = mapOf("quality" to "\"sd\"", "interval" to "\"500\""),
            supportsPasswordLogin = false,
            supportsLogout = false,
            supportsLoginValidation = false,
            registerWebsite = null,
            loggedIn = false,
        )
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()
        viewModel.onAction(SourcesAction.OpenConfiguration(installed.sourceId))
        advanceUntilIdle()

        viewModel.onAction(SourcesAction.SetSettingValue(installed.sourceId, "quality", "\"h\""))
        viewModel.onAction(SourcesAction.SetSettingValue(installed.sourceId, "quality", "\"hd\""))
        viewModel.onAction(SourcesAction.SetSettingValue(installed.sourceId, "interval", "\"800\""))
        advanceUntilIdle()

        assertEquals(
            listOf("quality" to "\"hd\"", "interval" to "\"800\""),
            repository.writtenSettings.map { it.second to it.third },
        )
    }

    @Test
    fun `a refused write puts the control back and says so in place`() = runTest(dispatcher) {
        val installed = source("a")
        repository.sources = listOf(installed)
        repository.configurationResult = dev.veneranative.core.model.InstalledSourceConfiguration(
            source = installed,
            settings = emptyList(),
            settingValues = mapOf("quality" to "\"sd\""),
            supportsPasswordLogin = false,
            supportsLogout = false,
            supportsLoginValidation = false,
            registerWebsite = null,
            loggedIn = false,
        )
        repository.settingWriteResult = false
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()
        viewModel.onAction(SourcesAction.OpenConfiguration(installed.sourceId))
        advanceUntilIdle()

        viewModel.onAction(SourcesAction.SetSettingValue(installed.sourceId, "quality", "\"hd\""))
        advanceUntilIdle()

        assertEquals("\"sd\"", viewModel.state.value.configuration?.settingValues?.get("quality"))
        assertEquals("这项设置没能保存，请重试。", viewModel.state.value.settingsMessage)
    }

    @Test
    fun `an install without a location does nothing`() = runTest(dispatcher) {
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()

        viewModel.onAction(SourcesAction.Install)
        advanceUntilIdle()

        assertTrue(repository.installLocations.isEmpty())
        assertTrue(!viewModel.state.value.installing)
    }

    @Test
    fun `a successful install clears the field and names the installed source`() = runTest(dispatcher) {
        repository.outcome = InstallOutcome.Success(source("a", name = "Source A"))
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()
        viewModel.onAction(SourcesAction.InstallLocationChanged("/tmp/source.js"))

        viewModel.onAction(SourcesAction.Install)
        advanceUntilIdle()

        assertEquals(listOf("/tmp/source.js"), repository.installLocations)
        assertEquals("", viewModel.state.value.installLocation)
        assertEquals("Source A 已安装。", viewModel.state.value.message)
        assertTrue(!viewModel.state.value.installing)
    }

    @Test
    fun `a failed install keeps what the user typed and shows product copy`() = runTest(dispatcher) {
        repository.outcome = InstallOutcome.Failure(
            error = SourceInstallError.InvalidMetadata,
            detail = "com.example.Failure: missing key at line 3",
        )
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()
        viewModel.onAction(SourcesAction.InstallLocationChanged("/tmp/source.js"))

        viewModel.onAction(SourcesAction.Install)
        advanceUntilIdle()

        assertEquals("/tmp/source.js", viewModel.state.value.installLocation)
        // The lower layer's detail must not reach the user.
        assertEquals("此脚本未声明有效的漫画源。", viewModel.state.value.message)
    }

    @Test
    fun `a list failure offers a retry that recovers`() = runTest(dispatcher) {
        repository.listFailure = IllegalStateException("storage unreadable")
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()

        assertEquals(SourcesStatus.Failed, viewModel.state.value.status)
        assertEquals("无法读取漫画源列表。", viewModel.state.value.message)

        repository.listFailure = null
        repository.sources = listOf(source("a"))
        viewModel.onAction(SourcesAction.Retry)
        advanceUntilIdle()

        assertEquals(SourcesStatus.Ready, viewModel.state.value.status)
        assertEquals(1, viewModel.state.value.sources.size)
    }

    @Test
    fun `enabling a source reloads the list with the new state`() = runTest(dispatcher) {
        repository.sources = listOf(source("a", enabled = true))
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()

        viewModel.onAction(SourcesAction.SetEnabled(SourceId("a"), enabled = false))
        advanceUntilIdle()

        assertEquals(listOf(SourceId("a") to false), repository.enabledChanges)
        assertTrue(!viewModel.state.value.sources.single().enabled)
        assertTrue(viewModel.state.value.busySourceIds.isEmpty())
    }

    @Test
    fun `uninstalling drops the source and reports it`() = runTest(dispatcher) {
        repository.sources = listOf(source("a"))
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()

        viewModel.onAction(SourcesAction.Uninstall(SourceId("a")))
        advanceUntilIdle()

        assertEquals(listOf(SourceId("a")), repository.uninstalled)
        assertTrue(viewModel.state.value.sources.isEmpty())
        assertEquals("漫画源已移除。", viewModel.state.value.message)
    }

    @Test
    fun `acting on a source that is gone reports it instead of pretending success`() = runTest(dispatcher) {
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()

        viewModel.onAction(SourcesAction.SetEnabled(SourceId("missing"), enabled = true))
        advanceUntilIdle()

        assertEquals("此漫画源已不在已安装列表中。", viewModel.state.value.message)
    }

    @Test
    fun `dismissing a message clears it`() = runTest(dispatcher) {
        repository.sources = listOf(source("a"))
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()
        viewModel.onAction(SourcesAction.Uninstall(SourceId("a")))
        advanceUntilIdle()

        viewModel.onAction(SourcesAction.DismissMessage)

        assertNull(viewModel.state.value.message)
    }

    @Test
    fun `login success is reported while the configuration remains open`() = runTest(dispatcher) {
        repository.loginOutcome = SourceLoginOutcome.Success
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()

        viewModel.onAction(SourcesAction.Login(SourceId("a"), "reader", "secret"))
        advanceUntilIdle()

        assertEquals("登录成功。", viewModel.state.value.message)
        assertTrue(!viewModel.state.value.accountActionInProgress)
    }

    @Test
    fun `login failure is reported while the configuration remains open`() = runTest(dispatcher) {
        repository.loginOutcome = SourceLoginOutcome.Failed
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()

        viewModel.onAction(SourcesAction.Login(SourceId("a"), "reader", "wrong"))
        advanceUntilIdle()

        assertEquals("登录失败，请检查账号密码或网络。", viewModel.state.value.message)
        assertTrue(!viewModel.state.value.accountActionInProgress)
    }

    @Test
    fun `login validity check reports a source confirmed expired session`() = runTest(dispatcher) {
        repository.loginCheckOutcome = SourceLoginCheckOutcome.Invalid
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()

        viewModel.onAction(SourcesAction.CheckLogin(SourceId("a")))
        advanceUntilIdle()

        assertEquals(SourceLoginCheckOutcome.Invalid, viewModel.state.value.loginCheckOutcome)
        // The result is now carried by the outcome the "登录状态" row renders as a chip; a banner
        // message on top of it said the same thing twice.
        assertNull(viewModel.state.value.message)
        assertTrue(!viewModel.state.value.accountActionInProgress)
    }

    @Test
    fun `the default catalog loads on first launch and installs by script URL`() = runTest(dispatcher) {
        val entry = SourceCatalogEntry(
            "MangaDex", "manga_dex", "1.2.0", null, "https://cdn.example/manga_dex.js", defaultVeneraSourceCatalogUrl(),
        )
        val catalog = FakeSourceCatalogRepository(SourceCatalogResult.Success(listOf(entry)))
        repository.outcome = InstallOutcome.Success(source("manga_dex", "MangaDex"))
        val viewModel = SourcesViewModel(repository, catalog)
        advanceUntilIdle()

        assertEquals(CatalogStatus.Ready, viewModel.state.value.catalogStatus)
        assertEquals(listOf(entry), viewModel.state.value.catalogEntries)
        assertEquals(listOf(defaultVeneraSourceCatalogUrl()), catalog.locations)
        assertTrue(viewModel.state.value.catalogListLoaded)

        viewModel.onAction(SourcesAction.InstallCatalogEntry(entry))
        advanceUntilIdle()

        assertEquals(listOf(entry.scriptUrl), repository.installLocations)
        assertEquals("MangaDex 已安装。", viewModel.state.value.message)
    }

    @Test
    fun `catalog version differences are shown and can update an installed source`() = runTest(dispatcher) {
        val installed = source("manga_dex", name = "MangaDex", version = "1.0.0")
            .copy(catalogLocation = defaultVeneraSourceCatalogUrl())
        repository.sources = listOf(installed)
        val update = SourceCatalogEntry(
            "MangaDex", "manga_dex", "2.0.0", null, "https://cdn.example/manga_dex.js", defaultVeneraSourceCatalogUrl(),
        )
        val catalog = FakeSourceCatalogRepository(SourceCatalogResult.Success(listOf(update)))
        val viewModel = SourcesViewModel(repository, catalog)
        repository.outcome = InstallOutcome.Success(installed.copy(version = "2.0.0"))
        advanceUntilIdle()

        assertEquals(update, viewModel.state.value.catalogUpdateFor(installed))
        assertEquals(1, viewModel.state.value.catalogUpdateCount)

        viewModel.onAction(SourcesAction.InstallCatalogEntry(update))
        advanceUntilIdle()

        assertEquals(listOf(update.scriptUrl), repository.installLocations)
        assertEquals(listOf(update.catalogLocation), repository.catalogInstallLocations.map { it.second })
        assertEquals("2.0.0", viewModel.state.value.sources.single().version)
        assertEquals("MangaDex 已更新至版本 2.0.0。", viewModel.state.value.message)
    }

    @Test
    fun `installing one catalog entry only marks that row busy`() = runTest(dispatcher) {
        val catalog = defaultVeneraSourceCatalogUrl()
        val entry = SourceCatalogEntry("A", "a", "1.0.0", null, "https://cdn.example/a.js", catalog)
        val catalogRepo = FakeSourceCatalogRepository(SourceCatalogResult.Success(listOf(entry)))
        val viewModel = SourcesViewModel(repository, catalogRepo)
        advanceUntilIdle()
        repository.outcome = InstallOutcome.Success(source("a", name = "A"))
        val gate = CompletableDeferred<Unit>()
        repository.installGate = gate

        viewModel.onAction(SourcesAction.InstallCatalogEntry(entry))
        runCurrent()

        assertTrue(entry.scriptUrl in viewModel.state.value.installingCatalogUrls)
        // The global install flag is for the single manual/link path; a catalog row must not lock it.
        assertTrue(!viewModel.state.value.installing)

        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(entry.scriptUrl !in viewModel.state.value.installingCatalogUrls)
        assertTrue(viewModel.state.value.catalogInstallErrors.isEmpty())
    }

    @Test
    fun `a failed catalog install keeps the failure on its own row`() = runTest(dispatcher) {
        val catalog = defaultVeneraSourceCatalogUrl()
        val entry = SourceCatalogEntry("A", "a", "1.0.0", null, "https://cdn.example/a.js", catalog)
        val catalogRepo = FakeSourceCatalogRepository(SourceCatalogResult.Success(listOf(entry)))
        val viewModel = SourcesViewModel(repository, catalogRepo)
        advanceUntilIdle()
        repository.outcome = InstallOutcome.Failure(SourceInstallError.LocationUnreadable)

        viewModel.onAction(SourcesAction.InstallCatalogEntry(entry))
        advanceUntilIdle()

        assertTrue(viewModel.state.value.catalogInstallErrors.containsKey(entry.scriptUrl))
        assertTrue(entry.scriptUrl !in viewModel.state.value.installingCatalogUrls)

        viewModel.onAction(SourcesAction.DismissCatalogInstallError(entry.scriptUrl))
        assertTrue(viewModel.state.value.catalogInstallErrors.isEmpty())
    }

    @Test
    fun `update all updates outdated sources from every added catalog`() = runTest(dispatcher) {
        val first = "https://catalog.example/first/index.json"
        val second = "https://catalog.example/second/index.json"
        val a = source("a", name = "A", version = "1.0.0").copy(catalogLocation = first)
        val b = source("b", name = "B", version = "1.0.0").copy(catalogLocation = second)
        repository.sources = listOf(a, b)
        repository.outcome = InstallOutcome.Success(a.copy(version = "2.0.0"))
        val catalogRepo = FakeSourceCatalogRepository().apply {
            results[first] = SourceCatalogResult.Success(listOf(
                SourceCatalogEntry("A", "a", "2.0.0", null, "https://cdn.example/a.js", first),
            ))
            results[second] = SourceCatalogResult.Success(listOf(
                SourceCatalogEntry("B", "b", "2.0.0", null, "https://cdn.example/b.js", second),
            ))
        }
        val preferences = FakePreferences().apply {
            put("sources.catalog.history", """["$first","$second"]""")
        }
        val viewModel = SourcesViewModel(repository, catalogRepo, preferences)
        advanceUntilIdle()
        assertEquals(2, viewModel.state.value.catalogUpdateCount)

        viewModel.onAction(SourcesAction.UpdateAllOutdated)
        advanceUntilIdle()

        assertEquals(
            listOf("https://cdn.example/a.js" to first, "https://cdn.example/b.js" to second),
            repository.catalogInstallLocations,
        )
        assertTrue(!viewModel.state.value.installing)
        assertEquals("已更新 2 个来源。", viewModel.state.value.message)
    }

    @Test
    fun `update all ignores stale installs and aborts when nothing is outdated`() = runTest(dispatcher) {
        val catalog = defaultVeneraSourceCatalogUrl()
        repository.sources = listOf(source("a", version = "1.0.0").copy(catalogLocation = catalog))
        val catalogRepo = FakeSourceCatalogRepository(SourceCatalogResult.Success(emptyList()))
        val viewModel = SourcesViewModel(repository, catalogRepo)
        advanceUntilIdle()
        assertEquals(0, viewModel.state.value.catalogUpdateCount)

        viewModel.onAction(SourcesAction.UpdateAllOutdated)
        advanceUntilIdle()

        assertTrue(repository.catalogInstallLocations.isEmpty())
        assertTrue(!viewModel.state.value.installing)
    }

    @Test
    fun `same source in another catalog offers a switch instead of an update`() = runTest(dispatcher) {
        val firstCatalog = "https://catalog.example/first/index.json"
        val secondCatalog = "https://catalog.example/second/index.json"
        val installed = source("manga_dex", name = "MangaDex", version = "1.0.0").copy(catalogLocation = firstCatalog)
        repository.sources = listOf(installed)
        val firstCopy = SourceCatalogEntry(
            "MangaDex", "manga_dex", "1.0.0", null, "https://cdn.example/first/manga_dex.js", firstCatalog,
        )
        val otherCatalogCopy = SourceCatalogEntry(
            "MangaDex", "manga_dex", "3.0.0", null, "https://cdn.example/second/manga_dex.js", secondCatalog,
        )
        val catalog = FakeSourceCatalogRepository().apply {
            results[firstCatalog] = SourceCatalogResult.Success(listOf(firstCopy))
            results[secondCatalog] = SourceCatalogResult.Success(listOf(otherCatalogCopy))
        }
        val preferences = FakePreferences().apply {
            put("sources.catalog.history", """["$firstCatalog","$secondCatalog"]""")
        }
        val viewModel = SourcesViewModel(repository, catalog, preferences)
        advanceUntilIdle()

        assertNull(viewModel.state.value.catalogUpdateFor(installed))
        assertEquals(0, viewModel.state.value.catalogUpdateCount)
        assertTrue(viewModel.state.value.isFromDifferentCatalog(otherCatalogCopy))
        assertEquals(1, viewModel.state.value.catalogSourceGroups().size)

        repository.outcome = InstallOutcome.Success(source("manga_dex", name = "MangaDex", version = "3.0.0"))
        viewModel.onAction(SourcesAction.InstallCatalogEntry(otherCatalogCopy))
        advanceUntilIdle()

        assertEquals(listOf(secondCatalog), repository.catalogInstallLocations.map { it.second })
        assertEquals(secondCatalog, viewModel.state.value.sources.single().catalogLocation)
        assertEquals("MangaDex 已切换到此目录。", viewModel.state.value.message)
    }

    @Test
    fun `the same source in two catalogs is grouped with one entry per catalog`() {
        val firstUrl = "https://catalog.example/first/index.json"
        val secondUrl = "https://catalog.example/second/index.json"
        val firstCopy = SourceCatalogEntry(
            "MangaDex", "manga_dex", "1.0.0", "公共来源", "https://cdn.example/first.js", firstUrl,
        )
        val secondCopy = SourceCatalogEntry(
            "MangaDex", "manga_dex", "2.0.0", null, "https://cdn.example/second.js", secondUrl,
        )
        val other = SourceCatalogEntry(
            "Other", "other", "1.0.0", null, "https://cdn.example/other.js", secondUrl,
        )
        val installed = source("manga_dex", name = "MangaDex", version = "1.0.0")
            .copy(catalogLocation = firstUrl)
        val state = SourcesUiState(
            status = SourcesStatus.Ready,
            sources = listOf(installed),
            catalogs = listOf(
                SourceCatalogUiState(
                    location = firstUrl,
                    status = CatalogStatus.Ready,
                    entries = listOf(firstCopy),
                ),
                SourceCatalogUiState(
                    location = secondUrl,
                    status = CatalogStatus.Ready,
                    entries = listOf(secondCopy, other),
                ),
            ),
            catalogListLoaded = true,
        )

        val groups = state.catalogSourceGroups()

        assertEquals(listOf("manga_dex", "other"), groups.map { it.identity })
        assertEquals(listOf(firstCopy, secondCopy), groups.first().entries)
        assertEquals("MangaDex", groups.first().name)
        assertEquals(listOf(secondCopy), state.catalogSourceGroups(secondUrl).first().entries)
        assertEquals(CatalogEntryAvailability.Installed, state.catalogEntryAvailability(firstCopy))
        assertEquals(CatalogEntryAvailability.OtherCatalog, state.catalogEntryAvailability(secondCopy))
        assertEquals(CatalogEntryAvailability.NotInstalled, state.catalogEntryAvailability(other))
        assertNull(state.catalogUpdateFor(installed))
    }

    @Test
    fun `added catalogs are restored and all load after recreation`() = runTest(dispatcher) {
        val preferences = FakePreferences()
        val catalog = FakeSourceCatalogRepository(SourceCatalogResult.Success(emptyList()))
        val model = SourcesViewModel(repository, catalog, preferences)
        advanceUntilIdle()
        val firstUrl = "https://example.com/first/index.json"
        val secondUrl = "https://example.com/second/index.json"

        model.onAction(SourcesAction.AddCatalog(firstUrl))
        advanceUntilIdle()
        model.onAction(SourcesAction.AddCatalog(secondUrl))
        advanceUntilIdle()

        assertEquals(
            listOf(secondUrl, firstUrl, defaultVeneraSourceCatalogUrl()),
            model.state.value.catalogs.map { it.location },
        )
        assertTrue(preferences.get("sources.catalog.history").orEmpty().contains(secondUrl))

        val restored = SourcesViewModel(repository, catalog, preferences)
        advanceUntilIdle()

        assertEquals(
            model.state.value.catalogs.map { it.location },
            restored.state.value.catalogs.map { it.location },
        )
        assertTrue(catalog.locations.containsAll(listOf(secondUrl, firstUrl)))
        assertEquals(CatalogStatus.Ready, restored.state.value.catalogStatus)
    }

    @Test
    fun `a single saved catalog location is migrated as the first catalog`() = runTest(dispatcher) {
        val legacyUrl = "https://example.com/legacy/index.json"
        val preferences = FakePreferences().apply { put("sources.catalog.location", legacyUrl) }
        val catalog = FakeSourceCatalogRepository(SourceCatalogResult.Success(emptyList()))

        val model = SourcesViewModel(repository, catalog, preferences)
        advanceUntilIdle()

        assertEquals(listOf(legacyUrl), model.state.value.catalogs.map { it.location })
        assertEquals(listOf(legacyUrl), catalog.locations)
        assertTrue(preferences.get("sources.catalog.history").orEmpty().contains(legacyUrl))
    }

    @Test
    fun `removing a catalog keeps installed sources and saves the shorter list`() = runTest(dispatcher) {
        val firstUrl = "https://example.com/first/index.json"
        val secondUrl = "https://example.com/second/index.json"
        val installed = source("a").copy(catalogLocation = firstUrl)
        repository.sources = listOf(installed)
        val preferences = FakePreferences().apply {
            put("sources.catalog.history", """["$firstUrl","$secondUrl"]""")
        }
        val catalog = FakeSourceCatalogRepository(SourceCatalogResult.Success(emptyList()))
        val model = SourcesViewModel(repository, catalog, preferences)
        advanceUntilIdle()

        model.onAction(SourcesAction.RemoveCatalog(firstUrl))
        advanceUntilIdle()

        assertEquals(listOf(secondUrl), model.state.value.catalogs.map { it.location })
        assertEquals(listOf(installed), model.state.value.sources)
        val stored = preferences.get("sources.catalog.history").orEmpty()
        assertTrue(secondUrl in stored && firstUrl !in stored)
        assertTrue("已移除来源目录" in model.state.value.message.orEmpty())
    }

    @Test
    fun `removing every catalog stays empty after recreation`() = runTest(dispatcher) {
        val url = "https://example.com/only/index.json"
        val preferences = FakePreferences().apply {
            put("sources.catalog.history", """["$url"]""")
        }
        val catalog = FakeSourceCatalogRepository(SourceCatalogResult.Success(emptyList()))
        val model = SourcesViewModel(repository, catalog, preferences)
        advanceUntilIdle()
        assertEquals(listOf(url), catalog.locations)

        model.onAction(SourcesAction.RemoveCatalog(url))
        advanceUntilIdle()
        assertEquals("[]", preferences.get("sources.catalog.history"))
        val loadsAfterRemoval = catalog.locations.size

        val restored = SourcesViewModel(repository, catalog, preferences)
        advanceUntilIdle()

        assertTrue(restored.state.value.catalogs.isEmpty())
        assertTrue(restored.state.value.catalogListLoaded)
        assertEquals(loadsAfterRemoval, catalog.locations.size)
    }

    @Test
    fun `a failed catalog refresh keeps its last entries and reports the reason`() = runTest(dispatcher) {
        val url = "https://example.com/catalog/index.json"
        val entries = listOf(
            SourceCatalogEntry("A", "a", "1.0.0", null, "https://cdn.example/a.js", url),
        )
        val preferences = FakePreferences().apply {
            put("sources.catalog.history", """["$url"]""")
        }
        val catalog = FakeSourceCatalogRepository(SourceCatalogResult.Success(entries))
        val model = SourcesViewModel(repository, catalog, preferences)
        advanceUntilIdle()

        catalog.result = SourceCatalogResult.Failure(SourceCatalogFailure.Network)
        model.onAction(SourcesAction.RefreshCatalogLocation(url))
        advanceUntilIdle()

        val state = model.state.value
        val single = state.catalogs.single()
        assertEquals(CatalogStatus.Failed, single.status)
        assertEquals(SourceCatalogFailure.Network, single.failure)
        assertEquals(entries, single.entries)
        assertEquals(entries, state.catalogEntries)
    }

    @Test
    fun `adding an invalid or duplicate catalog leaves the list usable`() = runTest(dispatcher) {
        val preferences = FakePreferences()
        val catalog = FakeSourceCatalogRepository(SourceCatalogResult.Success(emptyList()))
        val model = SourcesViewModel(repository, catalog, preferences)
        advanceUntilIdle()
        val before = model.state.value.catalogs.map { it.location }

        model.onAction(SourcesAction.AddCatalog("http://example.com/index.json"))
        advanceUntilIdle()
        assertEquals(before, model.state.value.catalogs.map { it.location })
        assertTrue("https://" in model.state.value.message.orEmpty())

        model.onAction(SourcesAction.AddCatalog(defaultVeneraSourceCatalogUrl()))
        advanceUntilIdle()
        assertEquals(before, model.state.value.catalogs.map { it.location })
        assertEquals(2, catalog.locations.count { it == defaultVeneraSourceCatalogUrl() })
    }

    @Test
    fun `returning home picks up a catalog added on another route`() = runTest(dispatcher) {
        val firstUrl = "https://example.com/first/index.json"
        val secondUrl = "https://example.com/second/index.json"
        val preferences = FakePreferences().apply {
            put("sources.catalog.history", """["$firstUrl"]""")
        }
        val catalog = FakeSourceCatalogRepository(SourceCatalogResult.Success(emptyList()))
        val home = SourcesViewModel(repository, catalog, preferences)
        advanceUntilIdle()

        preferences.put("sources.catalog.history", """["$firstUrl","$secondUrl"]""")
        home.onAction(SourcesAction.SyncCatalog)
        advanceUntilIdle()

        assertEquals(listOf(firstUrl, secondUrl), home.state.value.catalogs.map { it.location })
        assertEquals(CatalogStatus.Ready, home.state.value.catalogs.last().status)
        assertEquals(CatalogStatus.Ready, home.state.value.catalogStatus)
    }

    @Test
    fun `the scan page revives after a catalog is added on another route`() = runTest(dispatcher) {
        val addedUrl = "https://example.com/added/index.json"
        val entry = SourceCatalogEntry(
            name = "Demo One",
            key = "one",
            version = "2.0.0",
            description = null,
            scriptUrl = "https://cdn.example/one.js",
            catalogLocation = addedUrl,
        )
        val preferences = FakePreferences().apply {
            put("sources.catalog.history", "[]")
        }
        val catalog = FakeSourceCatalogRepository(SourceCatalogResult.Success(listOf(entry)))
        val scan = SourcesViewModel(repository, catalog, preferences)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), scan.state.value.catalogs.map { it.location })
        assertEquals(CatalogStatus.Idle, scan.state.value.catalogStatus)
        scan.onAction(SourcesAction.ComicQueryChanged("one piece"))
        advanceUntilIdle()

        // Discovery edits the saved list while this instance stays alive.
        preferences.put("sources.catalog.history", """["$addedUrl"]""")
        scan.onAction(SourcesAction.SyncCatalog)
        advanceUntilIdle()

        assertEquals(listOf(addedUrl), scan.state.value.catalogs.map { it.location })
        assertEquals(CatalogStatus.Ready, scan.state.value.catalogStatus)
        assertEquals(listOf(entry), scan.state.value.catalogEntries)
        // The old query and alias state belonged to the empty list and must not survive the sync.
        assertEquals("", scan.state.value.comicQuery)
    }

    @Test
    fun `late preferences do not overwrite a catalog list edited in this instance`() = runTest(dispatcher) {
        val preferences = FakePreferences()
        preferences.put("sources.catalog.location", "https://example.com/saved.json")
        val catalog = FakeSourceCatalogRepository(SourceCatalogResult.Success(emptyList()))
        val model = SourcesViewModel(repository, catalog)
        advanceUntilIdle()

        model.onAction(SourcesAction.RemoveCatalog(defaultVeneraSourceCatalogUrl()))
        advanceUntilIdle()
        model.attachScreenPreferences(preferences)
        advanceUntilIdle()

        assertTrue(model.state.value.catalogs.isEmpty())
        assertEquals("[]", preferences.get("sources.catalog.history"))
    }

    @Test
    fun `catalogs added before preferences attach are saved when they attach`() = runTest(dispatcher) {
        val preferences = FakePreferences()
        val catalog = FakeSourceCatalogRepository(SourceCatalogResult.Success(emptyList()))
        val model = SourcesViewModel(repository, catalog)
        advanceUntilIdle()
        val customUrl = "https://example.com/new.json"
        model.onAction(SourcesAction.AddCatalog(customUrl))
        advanceUntilIdle()

        model.attachScreenPreferences(preferences)
        advanceUntilIdle()

        assertTrue(customUrl in preferences.get("sources.catalog.history").orEmpty())
        val restored = SourcesViewModel(repository, catalog, preferences)
        advanceUntilIdle()
        assertEquals(
            listOf(customUrl, defaultVeneraSourceCatalogUrl()),
            restored.state.value.catalogs.map { it.location },
        )
    }

    @Test
    fun `comic availability uses remembered aliases until the alias field is edited`() = runTest(dispatcher) {
        val preferences = FakePreferences()
        val entry = SourceCatalogEntry(
            "Manga", "m1", "1", null, "https://cdn.example/m1.js", "https://catalog.example/index.json",
        )
        val catalogRepo = FakeSourceCatalogRepository(SourceCatalogResult.Success(listOf(entry)))
        val comicCatalog = FakeComicCatalog().apply {
            report = ComicAvailabilityReport(
                rows = listOf(ComicAvailabilityRow(source = entry, state = ComicAvailabilityState.Ready)),
            )
        }
        preferences.put("sources.comic.aliases.海贼王", """["航海王"]""")
        val model = SourcesViewModel(repository, catalogRepo, preferences, comicCatalog)
        advanceUntilIdle()

        model.onAction(SourcesAction.ComicQueryChanged("海贼王"))
        advanceUntilIdle()
        assertEquals(listOf("航海王"), model.state.value.comicAliasMemory)

        model.onAction(SourcesAction.SearchCatalogForComic)
        advanceUntilIdle()
        assertEquals(listOf("航海王"), comicCatalog.requests.last().aliases)
        assertEquals("航海王", model.state.value.comicAliases)
        assertEquals("""["航海王"]""", preferences.get("sources.comic.aliases.海贼王"))

        model.onAction(SourcesAction.ComicAliasesChanged("路飞传"))
        model.onAction(SourcesAction.SearchCatalogForComic)
        advanceUntilIdle()
        assertEquals(listOf("路飞传"), comicCatalog.requests.last().aliases)
        assertEquals("""["路飞传"]""", preferences.get("sources.comic.aliases.海贼王"))

        model.onAction(SourcesAction.ComicAliasesChanged(""))
        model.onAction(SourcesAction.SearchCatalogForComic)
        advanceUntilIdle()
        assertTrue(comicCatalog.requests.last().aliases.isEmpty())
        assertNull(preferences.get("sources.comic.aliases.海贼王"))
    }

    @Test
    fun `cancelling a running comic scan marks unfinished rows cancelled`() = runTest(dispatcher) {
        val entry = SourceCatalogEntry(
            "Manga", "m1", "1", null, "https://cdn.example/m1.js", "https://catalog.example/index.json",
        )
        val catalogRepo = FakeSourceCatalogRepository(SourceCatalogResult.Success(listOf(entry)))
        val gate = CompletableDeferred<Unit>()
        val comicCatalog = FakeComicCatalog().apply {
            this.gate = gate
            streamRows = listOf(ComicAvailabilityRow(source = entry, state = ComicAvailabilityState.Searching))
        }
        val model = SourcesViewModel(repository, catalogRepo, FakePreferences(), comicCatalog)
        advanceUntilIdle()
        model.onAction(SourcesAction.ComicQueryChanged("海贼王"))
        advanceUntilIdle()
        model.onAction(SourcesAction.SearchCatalogForComic)
        runCurrent()

        assertEquals(1, comicCatalog.requests.size)
        assertTrue(model.state.value.comicSearchLoading)
        assertEquals(ComicScanPhase.Searching, model.state.value.comicScanPhase)
        assertEquals(ComicAvailabilityState.Searching, model.state.value.comicSearchRows.single().state)

        model.onAction(SourcesAction.CancelCatalogComicSearch)
        advanceUntilIdle()

        assertTrue(!model.state.value.comicSearchLoading)
        assertNull(model.state.value.comicScanPhase)
        assertEquals(ComicAvailabilityState.Cancelled, model.state.value.comicSearchRows.single().state)
    }

    @Test
    fun `comic search requests entries from every added catalog`() = runTest(dispatcher) {
        val firstUrl = "https://catalog.example/first/index.json"
        val secondUrl = "https://catalog.example/second/index.json"
        val firstEntry = SourceCatalogEntry("First", "first", "1", null, "https://cdn.example/first.js", firstUrl)
        val secondEntry = SourceCatalogEntry("Second", "second", "1", null, "https://cdn.example/second.js", secondUrl)
        val preferences = FakePreferences().apply {
            put("sources.catalog.history", """["$firstUrl","$secondUrl"]""")
        }
        val catalogRepo = FakeSourceCatalogRepository().apply {
            results[firstUrl] = SourceCatalogResult.Success(listOf(firstEntry))
            results[secondUrl] = SourceCatalogResult.Success(listOf(secondEntry))
        }
        val comicCatalog = FakeComicCatalog()
        val model = SourcesViewModel(repository, catalogRepo, preferences, comicCatalog)
        advanceUntilIdle()

        model.onAction(SourcesAction.ComicQueryChanged("海贼王"))
        model.onAction(SourcesAction.SearchCatalogForComic)
        advanceUntilIdle()

        assertEquals(
            listOf(firstEntry, secondEntry),
            comicCatalog.requests.last().catalogEntries,
        )
    }

    private class FakeComicCatalog : ComicCatalog {
        val requests = mutableListOf<ComicAvailabilityRequest>()
        var report = ComicAvailabilityReport()
        var streamRows: List<ComicAvailabilityRow> = emptyList()
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun scanComicAvailability(
            request: ComicAvailabilityRequest,
            onRow: (ComicAvailabilityRow) -> Unit,
            onPhase: (ComicScanPhase) -> Unit,
        ): ComicAvailabilityReport {
            requests += request
            onPhase(ComicScanPhase.Searching)
            streamRows.forEach(onRow)
            gate?.await()
            onPhase(ComicScanPhase.Complete)
            return report
        }

        override suspend fun searchableSources(): List<InstalledSource> = emptyList()
        override suspend fun explorableSources(): List<InstalledSource> = emptyList()
        override suspend fun capabilities(sourceId: SourceId): SourceOutcome<SourceCapabilities> =
            SourceOutcome.Failure(SourceRuntimeError.SourceNotLoaded(sourceId))

        override suspend fun detail(comicKey: ComicKey): SourceOutcome<ComicDetail> =
            SourceOutcome.Failure(SourceRuntimeError.SourceNotLoaded(comicKey.sourceId))

        override suspend fun pages(chapterKey: ChapterKey): SourceOutcome<List<SourcePage>> =
            SourceOutcome.Failure(SourceRuntimeError.SourceNotLoaded(chapterKey.comicKey.sourceId))

        override suspend fun enabledSource(sourceId: SourceId): InstalledSource? = null
        override fun explore(request: ExploreRequest): PagingSource<PageKey, ExploreItem> =
            error("not used in these tests")

        override fun search(request: SearchRequest): PagingSource<PageKey, Comic> =
            error("not used in these tests")
    }

    private class FakePreferences : ScreenPreferenceRepository {
        private val values = mutableMapOf<String, String>()
        override suspend fun get(key: String): String? = values[key]
        override suspend fun put(key: String, value: String) { values[key] = value }
        override suspend fun remove(key: String) { values.remove(key) }
    }

    @Test
    fun `reorder applies to state before the disk write completes`() = runTest(dispatcher) {
        repository.sources = listOf(source("a"), source("b"), source("c"))
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()

        viewModel.onAction(
            SourcesAction.ReorderSources(listOf(SourceId("b"), SourceId("a"), SourceId("c"))),
        )

        // Optimistic: the order is visible immediately, without waiting for the write.
        assertEquals(
            listOf("b", "a", "c"),
            viewModel.state.value.sources.map { it.sourceId.value },
        )
        advanceUntilIdle()
        assertEquals(
            listOf(SourceId("b"), SourceId("a"), SourceId("c")),
            repository.reorderRequests.single(),
        )
    }

    @Test
    fun `a failed reorder restores the previous order`() = runTest(dispatcher) {
        repository.sources = listOf(source("a"), source("b"))
        val viewModel = SourcesViewModel(repository)
        advanceUntilIdle()
        repository.reorderResult = false

        viewModel.onAction(SourcesAction.ReorderSources(listOf(SourceId("b"), SourceId("a"))))
        advanceUntilIdle()

        assertEquals(listOf("a", "b"), viewModel.state.value.sources.map { it.sourceId.value })
    }

    private fun source(
        id: String,
        name: String = "Source $id",
        enabled: Boolean = true,
        version: String = "1.0.0",
    ) = InstalledSource(
        sourceId = SourceId(id),
        name = name,
        version = version,
        enabled = enabled,
        origin = "/tmp/$id.js",
    )

    private class FakeSourceRepository : SourceRepository {
        var sources: List<InstalledSource> = emptyList()
        var reorderResult = true
        val reorderRequests = mutableListOf<List<SourceId>>()
        var outcome: InstallOutcome = InstallOutcome.Failure(SourceInstallError.LocationUnreadable)
        var installGate: CompletableDeferred<Unit>? = null
        var listFailure: Throwable? = null
        var loginOutcome: SourceLoginOutcome = SourceLoginOutcome.Unsupported
        var loginCheckOutcome: SourceLoginCheckOutcome = SourceLoginCheckOutcome.Unsupported
        var configurationResult: dev.veneranative.core.model.InstalledSourceConfiguration? = null
        var loginCheckGate: CompletableDeferred<SourceLoginCheckOutcome>? = null
        var loginCheckCalls = 0
        val installLocations = mutableListOf<String>()
        val catalogInstallLocations = mutableListOf<Pair<String, String>>()
        val enabledChanges = mutableListOf<Pair<SourceId, Boolean>>()
        val uninstalled = mutableListOf<SourceId>()

        override suspend fun installed(): List<InstalledSource> {
            listFailure?.let { throw it }
            return sources
        }

        override suspend fun reorder(sourceIds: List<SourceId>): Boolean {
            reorderRequests += sourceIds
            return reorderResult
        }

        override suspend fun configuration(sourceId: SourceId) = configurationResult

        var settingWriteResult = true
        val writtenSettings = mutableListOf<Triple<SourceId, String, String>>()

        override suspend fun updateSetting(sourceId: SourceId, key: String, valueJson: String): Boolean {
            writtenSettings += Triple(sourceId, key, valueJson)
            return settingWriteResult
        }

        override suspend fun install(location: String): InstallOutcome {
            installGate?.await()
            installLocations += location
            (outcome as? InstallOutcome.Success)?.let { installed ->
                sources = sources.filterNot { it.sourceId == installed.installed.sourceId } + installed.installed
            }
            return outcome
        }

        override suspend fun installFromCatalog(location: String, catalogLocation: String): InstallOutcome {
            catalogInstallLocations += location to catalogLocation
            val result = install(location)
            if (result is InstallOutcome.Success) {
                val installed = result.installed.copy(catalogLocation = catalogLocation)
                sources = sources.filterNot { it.sourceId == installed.sourceId } + installed
                return InstallOutcome.Success(installed)
            }
            return result
        }

        override suspend fun setEnabled(sourceId: SourceId, enabled: Boolean): Boolean {
            enabledChanges += sourceId to enabled
            val exists = sources.any { it.sourceId == sourceId }
            sources = sources.map { if (it.sourceId == sourceId) it.copy(enabled = enabled) else it }
            return exists
        }

        override suspend fun uninstall(sourceId: SourceId): Boolean {
            uninstalled += sourceId
            val exists = sources.any { it.sourceId == sourceId }
            sources = sources.filterNot { it.sourceId == sourceId }
            return exists
        }

        override suspend fun login(sourceId: SourceId, account: String, password: String) = loginOutcome
        override suspend fun checkLogin(sourceId: SourceId): SourceLoginCheckOutcome {
            loginCheckCalls++
            return loginCheckGate?.await() ?: loginCheckOutcome
        }
    }

    private class FakeSourceCatalogRepository(
        var result: SourceCatalogResult = SourceCatalogResult.Success(emptyList()),
    ) : SourceCatalogRepository {
        val locations = mutableListOf<String>()
        val results = mutableMapOf<String, SourceCatalogResult>()
        override suspend fun load(location: String): SourceCatalogResult {
            locations += location
            return results[location] ?: result
        }
    }
}
