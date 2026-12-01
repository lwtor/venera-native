package dev.veneranative.feature.sources

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.veneranative.core.model.SourceId
import dev.veneranative.data.source.InstallOutcome
import dev.veneranative.data.source.SourceInstallError
import dev.veneranative.data.source.SourceLoginCheckOutcome
import dev.veneranative.data.source.SourceRepository
import dev.veneranative.data.source.SourceCatalogRepository
import dev.veneranative.data.source.SourceCatalogEntry
import dev.veneranative.data.source.SourceCatalogResult
import dev.veneranative.data.source.defaultVeneraSourceCatalogUrl
import dev.veneranative.data.settings.ScreenPreferenceRepository
import dev.veneranative.data.comic.ComicCatalog
import dev.veneranative.data.comic.ComicAvailabilityReport
import dev.veneranative.data.comic.ComicAvailabilityRequest
import dev.veneranative.data.comic.ComicAvailabilityRow
import dev.veneranative.data.comic.ComicAvailabilityState
import dev.veneranative.data.comic.ComicScanPhase
import dev.veneranative.data.comic.CatalogComicMatch
import dev.veneranative.data.comic.CatalogProbeFailureStage
import dev.veneranative.data.comic.MAX_COMIC_ALIASES
import dev.veneranative.data.comic.TitleRelevance
import dev.veneranative.data.comic.aliasMemoryKey
import dev.veneranative.data.comic.parseComicAliases
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * Owns the source list: loading, installing, enabling and removing.
 *
 * Failures become product copy here, not in the data layer. Loading a list of locally stored
 * packages cannot realistically fail, so a load failure means the list is unreadable and the screen
 * offers a retry instead of an empty list — an empty list would claim the user has no sources.
 */
class SourcesViewModel(
    private val repository: SourceRepository,
    private val catalogRepository: SourceCatalogRepository? = null,
    screenPreferences: ScreenPreferenceRepository? = null,
    private val comicCatalog: ComicCatalog? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(SourcesUiState())
    val state: StateFlow<SourcesUiState> = _state.asStateFlow()
    private var screenPreferences = screenPreferences
    /** True once this instance added or removed a catalog, so an attaching store must not overwrite it. */
    private var catalogListEdited = false
    private var catalogRestoreJob: Job? = null
    private val catalogJobs = mutableMapOf<String, Job>()
    private val catalogLoadSemaphore = Semaphore(MAX_PARALLEL_CATALOG_LOADS)
    private var comicSearchJob: Job? = null
    private var comicAliasMemoryJob: Job? = null
    private var comicAliasesEdited = false
    private var configurationGeneration = 0L
    private var settingsSaveJob: Job? = null

    /** Keys edited but not yet written, so a cancelled flush can be retried instead of lost. */
    private val pendingSettingChanges = linkedMapOf<String, String>()
    private var pendingSettingSourceId: SourceId? = null
    private val preferenceWriteMutex = Mutex()

    init {
        refresh()
        if (catalogRepository != null) {
            if (screenPreferences != null) restoreCatalogList() else useDefaultCatalog()
        }
    }

    fun onAction(action: SourcesAction) {
        when (action) {
            is SourcesAction.InstallLocationChanged ->
                _state.update { it.copy(installLocation = action.value) }

            SourcesAction.Install -> install()

            is SourcesAction.SetEnabled -> setEnabled(action.sourceId, action.enabled)

            is SourcesAction.ReorderSources -> reorder(action.sourceIds)

            is SourcesAction.Uninstall -> uninstall(action.sourceId)

            SourcesAction.Retry -> refresh()

            SourcesAction.RefreshInstalled -> refresh(showLoading = false)

            SourcesAction.SyncCatalog -> if (
                catalogRepository != null && screenPreferences != null &&
                !catalogListEdited && _state.value.catalogListLoaded
            ) syncCatalogList()

            SourcesAction.DismissMessage -> _state.update { it.copy(message = null) }

            is SourcesAction.AddCatalog -> addCatalog(action.location)

            is SourcesAction.RemoveCatalog -> removeCatalog(action.location)

            is SourcesAction.RefreshCatalogLocation -> refreshCatalog(action.location)

            SourcesAction.RefreshCatalog -> refreshAllCatalogs()

            is SourcesAction.InstallCatalogEntry -> installCatalogEntry(action.entry)

            is SourcesAction.DismissCatalogInstallError -> _state.update {
                it.copy(catalogInstallErrors = it.catalogInstallErrors - action.scriptUrl)
            }

            SourcesAction.UpdateAllOutdated -> updateAllOutdated()

            is SourcesAction.UpdateSource -> updateSource(action.sourceId)

            is SourcesAction.DismissSourceError ->
                _state.update { it.copy(sourceErrors = it.sourceErrors - action.sourceId) }

            is SourcesAction.ComicQueryChanged -> {
                comicSearchJob?.cancel()
                comicAliasMemoryJob?.cancel()
                comicAliasesEdited = false
                _state.update {
                    it.copy(
                        comicQuery = action.query,
                        comicAliases = "",
                        comicAliasesEdited = false,
                        comicAliasMemory = emptyList(),
                        comicSearchRows = emptyList(),
                        comicSearchLoading = false,
                        comicSearchPerformed = false,
                        comicScanPhase = null,
                        comicScanTimedOut = false,
                        comicAuthorSearchIncomplete = false,
                        comicScanAnchors = emptyList(),
                    )
                }
                loadComicAliasMemory(action.query.trim())
            }

            is SourcesAction.ComicAliasesChanged -> {
                comicAliasesEdited = true
                _state.update { it.copy(comicAliases = action.aliases, comicAliasesEdited = true) }
            }

            SourcesAction.SearchCatalogForComic -> searchComicAvailability()

            SourcesAction.EditCatalogComicSearch -> {
                comicSearchJob?.cancel()
                _state.update {
                    it.copy(comicSearchPerformed = false, comicSearchLoading = false, comicScanPhase = null)
                }
            }

            SourcesAction.CancelCatalogComicSearch -> cancelComicSearch()

            is SourcesAction.InstallComicMatch -> installComicMatch(action.match)

            is SourcesAction.OpenConfiguration -> openConfiguration(action.sourceId)

            SourcesAction.CloseConfiguration -> {
                configurationGeneration++
                // Leaving the settings page must not drop an edit still inside the debounce window:
                // the save job lives on the ViewModel scope, so let it finish instead of cancelling
                // it and clearing the queue. Only the displayed state goes away.
                _state.update {
                    it.copy(configuration = null, configurationLoading = false, settingsSaving = false, settingsMessage = null)
                }
            }

            is SourcesAction.SetSettingValue -> setSettingValue(action.sourceId, action.key, action.json)

            is SourcesAction.InvokeSettingCallback -> invokeSettingCallback(action.sourceId, action.key)

            is SourcesAction.Login -> login(action.sourceId, action.account, action.password)

            is SourcesAction.Relogin -> relogin(action.sourceId)

            is SourcesAction.CheckLogin -> checkLogin(action.sourceId, manual = true)

            is SourcesAction.Logout -> logout(action.sourceId)
        }
    }

    fun attachScreenPreferences(preferences: ScreenPreferenceRepository) {
        if (screenPreferences === preferences) return
        screenPreferences = preferences
        if (catalogRepository == null) return
        when {
            catalogListEdited -> persistCatalogList()
            _state.value.catalogListLoaded -> syncCatalogList()
            else -> restoreCatalogList()
        }
    }

    /**
     * Reads the catalogs added on any route and shows all of them at once.
     *
     * A missing key means the user never chose a list, so the default catalog is seeded; a stored
     * empty array means every catalog was removed on purpose and stays empty.
     */
    private fun restoreCatalogList() {
        catalogRestoreJob?.cancel()
        catalogRestoreJob = viewModelScope.launch {
            val stored = try {
                readStoredCatalogList()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update { it.copy(message = "无法读取已保存的来源目录，已恢复默认目录。") }
                null
            }
            if (catalogListEdited) return@launch
            applyCatalogList(stored ?: listOf(defaultVeneraSourceCatalogUrl()))
        }
    }

    /** Picks up catalogs added or removed on another route without dropping loaded entries. */
    private fun syncCatalogList() {
        catalogRestoreJob = viewModelScope.launch {
            val stored = try {
                readStoredCatalogList()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@launch
            } ?: return@launch
            if (catalogListEdited) return@launch
            if (stored == _state.value.catalogs.map { it.location }) return@launch
            // The scan rows and the alias field belong to the old entry set; keeping them would
            // show results the current catalogs can no longer explain.
            clearComicScanResults()
            applyCatalogList(stored)
        }
    }

    private suspend fun readStoredCatalogList(): List<String>? {
        val preferences = screenPreferences ?: return null
        val storedList = preferences.get(CATALOG_LIST_KEY)
        if (storedList != null) {
            decodeCatalogList(storedList)?.let { return it }
        }
        // Older builds saved a single location; treat it as the first added catalog.
        return preferences.get(CATALOG_LOCATION_KEY)?.trim()?.takeIf(String::isNotEmpty)?.let(::listOf)
    }

    private fun useDefaultCatalog() {
        if (_state.value.catalogListLoaded) return
        applyCatalogList(listOf(defaultVeneraSourceCatalogUrl()))
    }

    /**
     * Replaces the added-catalog list while keeping the loaded entries of catalogs that remain.
     *
     * Catalogs that are new start loading; removed ones have their in-flight request cancelled.
     * Nothing here touches installed sources: removing a catalog only stops update checks from it.
     */
    private fun applyCatalogList(locations: List<String>) {
        val normalized = locations
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
            .take(MAX_CATALOGS)
        val previous = _state.value.catalogs
        val previousByLocation = previous.associateBy { it.location }
        val kept = normalized.toSet()
        previous.forEach { catalog ->
            if (catalog.location !in kept) catalogJobs.remove(catalog.location)?.cancel()
        }
        val catalogs = normalized.map { location ->
            previousByLocation[location] ?: SourceCatalogUiState(location)
        }
        _state.update { it.copy(catalogs = catalogs, catalogListLoaded = true) }
        persistCatalogList()
        catalogs.forEach { if (it.status == CatalogStatus.Idle) refreshCatalog(it.location) }
    }

    private fun persistCatalogList() {
        if (screenPreferences == null) return
        viewModelScope.launch {
            preferenceWriteMutex.withLock {
                try {
                    val preferences = screenPreferences ?: return@withLock
                    preferences.put(
                        CATALOG_LIST_KEY,
                        encodeCatalogList(_state.value.catalogs.map { it.location }),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    _state.update { it.copy(message = "目录已更新，但列表保存失败，重启后可能无法恢复。") }
                }
            }
        }
    }

    private fun addCatalog(location: String) {
        val trimmed = location.trim()
        if (trimmed.isEmpty()) return
        if (!isHttpsCatalogLocation(trimmed)) {
            _state.update { it.copy(message = "来源目录地址必须以 https:// 开头。") }
            return
        }
        val current = _state.value
        if (current.catalogs.any { it.location == trimmed }) {
            refreshCatalog(trimmed)
            return
        }
        if (current.catalogs.size >= MAX_CATALOGS) {
            _state.update { it.copy(message = "最多只能添加 $MAX_CATALOGS 个来源目录。") }
            return
        }
        catalogListEdited = true
        clearComicScanResults()
        _state.update {
            it.copy(
                catalogs = listOf(SourceCatalogUiState(trimmed)) + it.catalogs,
                catalogListLoaded = true,
            )
        }
        persistCatalogList()
        refreshCatalog(trimmed)
    }

    private fun removeCatalog(location: String) {
        if (_state.value.catalogs.none { it.location == location }) return
        catalogListEdited = true
        catalogJobs.remove(location)?.cancel()
        clearComicScanResults()
        _state.update { current ->
            current.copy(
                catalogs = current.catalogs.filterNot { it.location == location },
                message = "已移除来源目录；已安装的漫画源不受影响。",
            )
        }
        persistCatalogList()
    }

    private fun openConfiguration(sourceId: SourceId) {
        val generation = ++configurationGeneration
        settingsSaveJob?.cancel()
        pendingSettingChanges.clear()
        pendingSettingSourceId = null
        _state.update { it.copy(configurationLoading = true, message = null, settingsMessage = null) }
        viewModelScope.launch {
            val configuration = runCatching { repository.configuration(sourceId) }.getOrNull()
            if (generation == configurationGeneration) {
                _state.update {
                    it.copy(
                        configurationLoading = false,
                        configuration = configuration,
                        loginCheckOutcome = null,
                        message = if (configuration == null) "无法读取该漫画源的设置。" else it.message,
                    )
                }
            }
            if (configuration?.supportsLoginValidation == true || configuration?.supportsPasswordLogin == true) {
                checkLogin(sourceId, manual = false)
            }
        }
    }

    private fun reorder(sourceIds: List<SourceId>) {
        if (sourceIds.size != _state.value.sources.size) return
        val previous = _state.value.sources
        val rank = sourceIds.withIndex().associate { it.value to it.index }
        // Apply optimistically: the list has already reordered on screen during the drag, so
        // waiting for the disk write would flash the old order back for one frame on release.
        _state.update { it.copy(sources = previous.sortedBy { rank[it.sourceId] ?: Int.MAX_VALUE }) }
        viewModelScope.launch {
            if (!runCatching { repository.reorder(sourceIds) }.getOrDefault(false)) {
                _state.update { it.copy(sources = previous) }
            }
        }
    }

    /**
     * Applies one setting immediately, then writes it once the user stops changing things.
     *
     * The screen has no save button, so the state has to move the moment the control does — a switch
     * that waits for a commit would look broken. Only the keys that actually changed are written,
     * one by one, so a burst of typing or a rapid series of toggles cannot overwrite an unrelated
     * value; a short quiet period folds a keystroke storm into a single write.
     */
    private fun setSettingValue(sourceId: SourceId, key: String, json: String) {
        val configuration = _state.value.configuration ?: return
        if (configuration.source.sourceId != sourceId) return
        if (configuration.settingValues[key] == json) return
        _state.update { current ->
            val target = current.configuration?.takeIf { it.source.sourceId == sourceId } ?: return@update current
            current.copy(
                configuration = target.copy(settingValues = target.settingValues + (key to json)),
                settingsMessage = null,
            )
        }
        if (pendingSettingSourceId != sourceId) {
            pendingSettingChanges.clear()
            pendingSettingSourceId = sourceId
        }
        pendingSettingChanges[key] = json
        settingsSaveJob?.cancel()
        settingsSaveJob = viewModelScope.launch {
            delay(SETTINGS_SAVE_QUIET_MILLIS)
            _state.update { it.copy(settingsSaving = true) }
            var failed = false
            for ((changedKey, changedJson) in pendingSettingChanges.toMap()) {
                val stored = runCatching { repository.updateSetting(sourceId, changedKey, changedJson) }
                    .getOrDefault(false)
                if (stored) {
                    pendingSettingChanges.remove(changedKey)
                } else {
                    failed = true
                    break
                }
            }
            if (failed) {
                // Put the controls back to what the repository still holds rather than leaving the
                // screen claiming a value that was never stored.
                pendingSettingChanges.clear()
                val stored = runCatching { repository.configuration(sourceId) }.getOrNull()
                _state.update {
                    it.copy(
                        settingsSaving = false,
                        configuration = stored ?: it.configuration,
                        settingsMessage = "这项设置没能保存，请重试。",
                    )
                }
            } else {
                _state.update { it.copy(settingsSaving = false) }
            }
        }
    }

    private fun invokeSettingCallback(sourceId: SourceId, key: String) {
        if (_state.value.accountActionInProgress) return
        _state.update { it.copy(accountActionInProgress = true, loginCheckOutcome = null, message = null) }
        viewModelScope.launch {
            val succeeded = runCatching { repository.invokeSettingCallback(sourceId, key) }.getOrDefault(false)
            _state.update { it.copy(accountActionInProgress = false, message = if (succeeded) "操作已完成。" else "来源设置操作失败。") }
        }
    }

    private fun login(sourceId: SourceId, account: String, password: String) {
        if (_state.value.accountActionInProgress) return
        _state.update { it.copy(accountActionInProgress = true, loginCheckOutcome = null, message = null) }
        viewModelScope.launch {
            val result = runCatching { repository.login(sourceId, account, password) }
                .getOrDefault(dev.veneranative.data.source.SourceLoginOutcome.Failed)
            val configuration = runCatching { repository.configuration(sourceId) }.getOrNull()
            val message = when (result) {
                dev.veneranative.data.source.SourceLoginOutcome.Success -> "登录成功。"
                dev.veneranative.data.source.SourceLoginOutcome.SuccessCredentialsNotSaved -> "登录成功，但无法安全保存账号信息；下次需要手动登录。"
                dev.veneranative.data.source.SourceLoginOutcome.Unsupported -> "该来源不支持账号密码登录。"
                dev.veneranative.data.source.SourceLoginOutcome.Failed -> "登录失败，请检查账号密码或网络。"
            }
            _state.update { it.copy(accountActionInProgress = false, configuration = configuration ?: it.configuration, message = message) }
            if (result == dev.veneranative.data.source.SourceLoginOutcome.Success ||
                result == dev.veneranative.data.source.SourceLoginOutcome.SuccessCredentialsNotSaved
            ) checkLogin(sourceId, manual = false)
        }
    }

    private fun relogin(sourceId: SourceId) {
        if (_state.value.accountActionInProgress) return
        _state.update { it.copy(accountActionInProgress = true, message = null) }
        viewModelScope.launch {
            val result = runCatching { repository.relogin(sourceId) }
                .getOrDefault(dev.veneranative.data.source.SourceLoginOutcome.Failed)
            val configuration = runCatching { repository.configuration(sourceId) }.getOrNull()
            val message = when (result) {
                dev.veneranative.data.source.SourceLoginOutcome.Success -> "已使用保存的账号信息重新登录。"
                dev.veneranative.data.source.SourceLoginOutcome.SuccessCredentialsNotSaved -> "已使用保存的账号信息重新登录。"
                dev.veneranative.data.source.SourceLoginOutcome.Unsupported -> "该来源不支持账号密码登录。"
                dev.veneranative.data.source.SourceLoginOutcome.Failed -> "自动登录失败，请检查网络或更新保存的账号信息。"
            }
            _state.update { it.copy(accountActionInProgress = false, configuration = configuration ?: it.configuration, message = message) }
            if (result == dev.veneranative.data.source.SourceLoginOutcome.Success) checkLogin(sourceId, manual = false)
        }
    }

    private fun checkLogin(sourceId: SourceId, manual: Boolean) {
        if (sourceId in _state.value.loginCheckInProgressSourceIds) {
            if (manual) _state.update { it.copy(manualLoginCheckSourceIds = it.manualLoginCheckSourceIds + sourceId) }
            return
        }
        _state.update { current -> current.copy(
            loginCheckInProgressSourceIds = current.loginCheckInProgressSourceIds + sourceId,
            manualLoginCheckSourceIds = if (manual) current.manualLoginCheckSourceIds + sourceId else current.manualLoginCheckSourceIds,
            loginCheckOutcomes = current.loginCheckOutcomes - sourceId,
            loginCheckOutcome = null,
        ) }
        viewModelScope.launch {
            val result = runCatching { repository.checkLogin(sourceId) }
                .getOrDefault(dev.veneranative.data.source.SourceLoginCheckOutcome.Failed)
            _state.update { current -> current.copy(
                loginCheckInProgressSourceIds = current.loginCheckInProgressSourceIds - sourceId,
                manualLoginCheckSourceIds = current.manualLoginCheckSourceIds - sourceId,
                loginCheckOutcomes = current.loginCheckOutcomes + (sourceId to result),
                loginCheckOutcome = result,
            ) }
            persistLoginHealth(sourceId, result)
        }
    }

    private fun logout(sourceId: SourceId) {
        if (_state.value.accountActionInProgress) return
        _state.update { it.copy(accountActionInProgress = true, message = null) }
        viewModelScope.launch {
            val result = runCatching { repository.logout(sourceId) }
                .getOrDefault(dev.veneranative.data.source.SourceLoginOutcome.Failed)
            val configuration = runCatching { repository.configuration(sourceId) }.getOrNull()
            val message = when (result) {
                dev.veneranative.data.source.SourceLoginOutcome.Success -> "已退出登录。"
                dev.veneranative.data.source.SourceLoginOutcome.SuccessCredentialsNotSaved -> "已退出登录。"
                dev.veneranative.data.source.SourceLoginOutcome.Unsupported -> "该来源不支持退出登录。"
                dev.veneranative.data.source.SourceLoginOutcome.Failed -> "退出登录失败。"
            }
            _state.update { it.copy(accountActionInProgress = false, configuration = configuration ?: it.configuration, message = message) }
            if (result == dev.veneranative.data.source.SourceLoginOutcome.Success ||
                result == dev.veneranative.data.source.SourceLoginOutcome.SuccessCredentialsNotSaved
            ) clearLoginHealth(sourceId)
        }
    }

    /**
     * Loads one added catalog.
     *
     * Each catalog owns its request and status, so one slow or broken directory never blocks the
     * others. A refresh keeps the entries from the last success while it runs, and a failure keeps
     * them too: the page should still be usable while a directory is temporarily unreachable.
     */
    private fun refreshCatalog(location: String) {
        val source = catalogRepository ?: return
        val trimmed = location.trim()
        if (trimmed.isEmpty()) return
        val existing = _state.value.catalogs.firstOrNull { it.location == trimmed } ?: return
        if (existing.status == CatalogStatus.Loading) return
        catalogJobs[trimmed]?.cancel()
        updateCatalog(trimmed) { it.copy(status = CatalogStatus.Loading) }
        val job = viewModelScope.launch {
            catalogLoadSemaphore.withPermit {
                when (val result = source.load(trimmed)) {
                    is SourceCatalogResult.Success -> updateCatalog(trimmed) {
                        it.copy(status = CatalogStatus.Ready, entries = result.entries, failure = null)
                    }
                    is SourceCatalogResult.Failure -> updateCatalog(trimmed) {
                        it.copy(status = CatalogStatus.Failed, failure = result.reason)
                    }
                }
            }
        }
        catalogJobs[trimmed] = job
        job.invokeOnCompletion {
            if (catalogJobs[trimmed] === job) catalogJobs.remove(trimmed)
        }
    }

    private fun refreshAllCatalogs() {
        _state.value.catalogs.forEach { refreshCatalog(it.location) }
    }

    private fun updateCatalog(
        location: String,
        transform: (SourceCatalogUiState) -> SourceCatalogUiState,
    ) {
        _state.update { current ->
            current.copy(
                catalogs = current.catalogs.map {
                    if (it.location == location) transform(it) else it
                },
            )
        }
    }

    /** A changed catalog set invalidates any scan rows that pointed at the old entries. */
    private fun clearComicScanResults() {
        cancelComicSearch()
        comicAliasMemoryJob?.cancel()
        comicAliasesEdited = false
        _state.update {
            it.copy(
                comicQuery = "",
                comicAliases = "",
                comicAliasesEdited = false,
                comicAliasMemory = emptyList(),
                comicSearchRows = emptyList(),
                comicSearchPerformed = false,
                comicScanTimedOut = false,
                comicAuthorSearchIncomplete = false,
                comicScanAnchors = emptyList(),
            )
        }
    }

    private fun cancelComicSearch() {
        comicSearchJob?.cancel()
        comicSearchJob = null
        _state.update {
            it.copy(
                comicSearchLoading = false,
                comicScanPhase = null,
                comicSearchRows = it.comicSearchRows.map { row ->
                    if (row.state == ComicAvailabilityState.Searching ||
                        row.state == ComicAvailabilityState.Verifying
                    ) {
                        row.copy(state = ComicAvailabilityState.Cancelled)
                    } else {
                        row
                    }
                },
            )
        }
    }

    private fun loadComicAliasMemory(title: String) {
        val key = aliasMemoryKey(title) ?: return
        comicAliasMemoryJob = viewModelScope.launch {
            delay(ALIAS_MEMORY_READ_DELAY_MILLIS)
            val remembered = readComicAliasMemoryByKey(key)
            if (_state.value.comicQuery.trim() == title && !comicAliasesEdited) {
                _state.update { it.copy(comicAliasMemory = remembered) }
            }
        }
    }

    /**
     * Runs the availability scan for the typed title.
     *
     * Remembered aliases are added only while the alias field was never edited: once the user has
     * changed it, the field is exactly what they asked for, including an empty field that should
     * forget the remembered aliases for this title.
     */
    private fun searchComicAvailability() {
        val query = _state.value.comicQuery.trim()
        val comicCatalog = comicCatalog ?: return
        if (query.isBlank() || _state.value.catalogStatus != CatalogStatus.Ready) return
        comicSearchJob?.cancel()
        comicAliasMemoryJob?.cancel()
        val entries = _state.value.catalogEntries
        val typedAliases = parseComicAliases(_state.value.comicAliases, query)
        val initialState = _state.value
        _state.update {
            it.copy(
                comicSearchLoading = true,
                comicSearchRows = entries.map { entry ->
                    ComicAvailabilityRow(
                        source = entry,
                        installed = initialState.installedSourceFor(entry) != null,
                    )
                },
                comicSearchPerformed = true,
                comicScanPhase = ComicScanPhase.Searching,
                comicScanTimedOut = false,
                comicAuthorSearchIncomplete = false,
                comicScanAnchors = emptyList(),
                message = null,
            )
        }
        comicSearchJob = viewModelScope.launch {
            val remembered = if (comicAliasesEdited) emptyList() else readComicAliasMemory(query)
            val aliases = mergeComicAliases(typedAliases, remembered, query)
            _state.update { current ->
                if (current.comicQuery.trim() != query) current
                else current.copy(
                    comicAliases = aliases.joinToString(" / "),
                    comicAliasMemory = remembered,
                )
            }
            persistComicAliases(query, aliases)
            val report = try {
                comicCatalog.scanComicAvailability(
                    request = ComicAvailabilityRequest(
                        title = query,
                        aliases = aliases,
                        catalogEntries = entries,
                    ),
                    onRow = { row ->
                        _state.update { current ->
                            if (current.comicQuery.trim() != query) current
                            else current.copy(comicSearchRows = current.comicSearchRows.upsert(row))
                        }
                    },
                    onPhase = { phase ->
                        _state.update { current ->
                            if (current.comicQuery.trim() != query) current
                            else current.copy(
                                comicScanPhase = phase,
                                comicSearchLoading = phase != ComicScanPhase.Complete,
                            )
                        }
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update { current ->
                    if (current.comicQuery.trim() != query) current
                    else current.copy(
                        comicSearchLoading = false,
                        comicScanPhase = ComicScanPhase.Complete,
                        comicSearchRows = current.comicSearchRows.map { row ->
                            if (row.state == ComicAvailabilityState.Searching ||
                                row.state == ComicAvailabilityState.Verifying
                            ) {
                                row.copy(
                                    state = ComicAvailabilityState.Failed,
                                    failureStage = CatalogProbeFailureStage.Search,
                                )
                            } else {
                                row
                            }
                        },
                    )
                }
                return@launch
            }
            _state.update { current ->
                if (current.comicQuery.trim() != query) current
                else current.copy(
                    comicSearchLoading = false,
                    comicSearchRows = report.rows,
                    comicScanPhase = report.phase,
                    comicScanTimedOut = report.timedOut,
                    comicAuthorSearchIncomplete = report.authorSearchIncomplete,
                    comicScanAnchors = report.authorAnchors,
                )
            }
        }
    }

    private suspend fun readComicAliasMemory(title: String): List<String> =
        readComicAliasMemoryByKey(aliasMemoryKey(title))

    private suspend fun readComicAliasMemoryByKey(key: String?): List<String> {
        if (key == null) return emptyList()
        val preferences = screenPreferences ?: return emptyList()
        val encoded = try {
            preferences.get(COMIC_ALIAS_KEY_PREFIX + key)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        return decodeComicAliases(encoded)
    }

    private suspend fun persistComicAliases(title: String, aliases: List<String>) {
        val key = aliasMemoryKey(title) ?: return
        preferenceWriteMutex.withLock {
            try {
                val preferences = screenPreferences ?: return@withLock
                if (aliases.isEmpty()) {
                    preferences.remove(COMIC_ALIAS_KEY_PREFIX + key)
                } else {
                    preferences.put(COMIC_ALIAS_KEY_PREFIX + key, encodeComicAliases(aliases))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Alias memory is an accelerant, not required for the scan that already started.
            }
        }
    }

    private fun List<ComicAvailabilityRow>.upsert(row: ComicAvailabilityRow): List<ComicAvailabilityRow> {
        val index = indexOfFirst {
            it.source.scriptUrl == row.source.scriptUrl && it.source.catalogLocation == row.source.catalogLocation
        }
        if (index < 0) return this + row
        return toMutableList().also { it[index] = row }
    }

    private fun installComicMatch(match: CatalogComicMatch) {
        val entry = match.source
        if (entry.catalogLocation == null || _state.value.installing) return
        val installed = _state.value.sources.firstOrNull { it.sourceId == match.comic.key.sourceId }
        if (installed != null && installed.catalogLocation == entry.catalogLocation && installed.version == entry.version) {
            _state.update { it.copy(message = "此漫画源已安装。请从已安装列表打开或切换来源。") }
            return
        }
        install(entry.scriptUrl, entry.catalogLocation, expectedSourceId = match.comic.key.sourceId)
    }

    private fun refresh(showLoading: Boolean = true) {
        if (!showLoading && _state.value.status == SourcesStatus.Loading) return
        if (showLoading) {
            _state.update { it.copy(status = SourcesStatus.Loading, message = null) }
        }
        viewModelScope.launch {
            runCatching { repository.installed() }
                .onSuccess { sources ->
                    // Login health is written by the settings page and survives leaving it. The home
                    // list never runs a login check itself, so this is the only way a broken login
                    // shows up before the user opens that source.
                    val health = loadLoginHealth()
                    val installedIds = sources.mapTo(mutableSetOf()) { it.sourceId }
                    _state.update {
                        it.copy(
                            status = SourcesStatus.Ready,
                            sources = sources,
                            loginCheckOutcomes = health.filterKeys(installedIds::contains),
                            sourceErrors = it.sourceErrors.filterKeys(installedIds::contains),
                        )
                    }
                }
                .onFailure {
                    _state.update { current ->
                        // A silent reload must not replace a readable list with a failure page.
                        if (!showLoading && current.sources.isNotEmpty()) {
                            current.copy(message = "无法刷新漫画源列表。")
                        } else {
                            current.copy(
                                status = SourcesStatus.Failed,
                                message = "无法读取漫画源列表。",
                            )
                        }
                    }
                }
        }
    }

    /** Broken login state is advisory, so storage problems must never block the source list. */
    private suspend fun loadLoginHealth(): Map<SourceId, SourceLoginCheckOutcome> {
        val preferences = screenPreferences ?: return emptyMap()
        return try {
            preferences.get(LOGIN_HEALTH_KEY)?.let(::decodeLoginHealth).orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private suspend fun persistLoginHealth(sourceId: SourceId, outcome: SourceLoginCheckOutcome) {
        val preferences = screenPreferences ?: return
        try {
            preferenceWriteMutex.withLock {
                val current = preferences.get(LOGIN_HEALTH_KEY)?.let(::decodeLoginHealth).orEmpty()
                val updated = when (outcome) {
                    SourceLoginCheckOutcome.Invalid, SourceLoginCheckOutcome.Failed ->
                        current + (sourceId to outcome)
                    SourceLoginCheckOutcome.Valid, SourceLoginCheckOutcome.Unsupported ->
                        current - sourceId
                }
                if (updated.isEmpty()) {
                    preferences.remove(LOGIN_HEALTH_KEY)
                } else {
                    preferences.put(LOGIN_HEALTH_KEY, encodeLoginHealth(updated))
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The current screen still shows the result; only the home badge is lost.
        }
    }

    private suspend fun clearLoginHealth(sourceId: SourceId) {
        val preferences = screenPreferences ?: return
        try {
            preferenceWriteMutex.withLock {
                val current = preferences.get(LOGIN_HEALTH_KEY)?.let(::decodeLoginHealth).orEmpty()
                if (sourceId in current) {
                    val updated = current - sourceId
                    if (updated.isEmpty()) {
                        preferences.remove(LOGIN_HEALTH_KEY)
                    } else {
                        preferences.put(LOGIN_HEALTH_KEY, encodeLoginHealth(updated))
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Health is advisory; a stale badge disappears on the next successful check.
        }
    }

    /**
     * Installs or updates one catalog entry.
     *
     * The busy marker is the entry's script URL, not the whole page: another row stays installable
     * and the source list keeps working. The repository serialises the actual writes, so a second
     * install simply waits for its turn.
     */
    private fun installCatalogEntry(entry: SourceCatalogEntry) {
        val current = _state.value
        if (entry.scriptUrl in current.installingCatalogUrls) return
        val catalogLocation = entry.catalogLocation
        if (catalogLocation.isNullOrBlank()) {
            _state.update {
                it.copy(catalogInstallErrors = it.catalogInstallErrors + (entry.scriptUrl to "此来源没有记录所属目录，无法安装。"))
            }
            return
        }
        val existing = current.installedSourceFor(entry)
        val switching = existing != null && existing.catalogLocation != entry.catalogLocation
        _state.update {
            it.copy(
                installingCatalogUrls = it.installingCatalogUrls + entry.scriptUrl,
                catalogInstallErrors = it.catalogInstallErrors - entry.scriptUrl,
                message = null,
            )
        }
        viewModelScope.launch {
            val outcome = runCatching {
                repository.installFromCatalog(entry.scriptUrl, catalogLocation)
            }.getOrNull()
            val sources = runCatching { repository.installed() }.getOrDefault(_state.value.sources)
            _state.update { state ->
                val error = when (outcome) {
                    is InstallOutcome.Success -> null
                    is InstallOutcome.Failure -> outcome.error.toMessage()
                    null -> "安装失败，请检查网络后重试。"
                }
                state.copy(
                    installingCatalogUrls = state.installingCatalogUrls - entry.scriptUrl,
                    sources = sources,
                    status = SourcesStatus.Ready,
                    catalogInstallErrors = if (error == null) {
                        state.catalogInstallErrors - entry.scriptUrl
                    } else {
                        state.catalogInstallErrors + (entry.scriptUrl to error)
                    },
                    message = if (error == null) {
                        val installed = (outcome as? InstallOutcome.Success)?.installed
                        val name = installed?.name ?: entry.name
                        when {
                            switching -> "$name 已切换到此目录。"
                            existing != null -> "$name 已更新至版本 ${installed?.version ?: entry.version.orEmpty()}。"
                            else -> "$name 已安装。"
                        }
                    } else {
                        state.message
                    },
                )
            }
        }
    }

    private fun install() {
        val location = _state.value.installLocation.trim()
        install(location)
    }

    private fun install(
        location: String,
        catalogLocation: String? = null,
        expectedSourceId: SourceId? = null,
    ) {
        if (location.isEmpty() || _state.value.installing ||
            _state.value.updatingAll || _state.value.updatingSourceIds.isNotEmpty()
        ) return

        val existing = _state.value.sources.firstOrNull {
            it.sourceId == expectedSourceId || (expectedSourceId == null && it.origin == location)
        }
        val switchingCatalog = existing != null && catalogLocation != null && existing.catalogLocation != catalogLocation
        _state.update { it.copy(installing = true, message = null) }
        viewModelScope.launch {
            val outcome = if (catalogLocation != null) {
                repository.installFromCatalog(location, catalogLocation)
            } else {
                repository.install(location)
            }
            val sources = runCatching { repository.installed() }.getOrDefault(_state.value.sources)
            _state.update { current ->
                when (outcome) {
                    is InstallOutcome.Success -> current.copy(
                        installing = false,
                        sources = sources,
                        status = SourcesStatus.Ready,
                        installLocation = if (current.installLocation.trim() == location) "" else current.installLocation,
                        message = if (switchingCatalog) {
                            "${outcome.installed.name} 已切换到此目录。"
                        } else if (existing != null) {
                            "${outcome.installed.name} 已更新至版本 ${outcome.installed.version}。"
                        } else {
                            "${outcome.installed.name} 已安装。"
                        },
                    )

                    is InstallOutcome.Failure -> current.copy(
                        installing = false,
                        sources = sources,
                        status = SourcesStatus.Ready,
                        message = outcome.error.toMessage(),
                    )
                }
            }
        }
    }

    /**
     * Updates one source from the catalog entry that matches it.
     *
     * Only this row is busy; reading the source list, toggling another source or opening settings
     * stays possible while the write is in flight. The repository serialises writes, so a row that
     * has to wait simply keeps its spinner until its turn.
     */
    private fun updateSource(sourceId: SourceId) {
        val current = _state.value
        if (current.updatingAll || current.installing) return
        if (sourceId in current.updatingSourceIds || sourceId in current.busySourceIds) return
        val source = current.sources.firstOrNull { it.sourceId == sourceId } ?: return
        val entry = current.catalogUpdateFor(source) ?: return
        val catalogLocation = entry.catalogLocation
        if (catalogLocation.isNullOrBlank()) {
            _state.update {
                it.copy(sourceErrors = it.sourceErrors + (sourceId to "此来源没有记录目录位置，无法更新。"))
            }
            return
        }
        _state.update {
            it.copy(
                updatingSourceIds = it.updatingSourceIds + sourceId,
                sourceErrors = it.sourceErrors - sourceId,
            )
        }
        viewModelScope.launch {
            val outcome = runCatching {
                repository.installFromCatalog(entry.scriptUrl, catalogLocation)
            }.getOrNull()
            val sources = runCatching { repository.installed() }.getOrDefault(_state.value.sources)
            _state.update { state ->
                state.copy(
                    updatingSourceIds = state.updatingSourceIds - sourceId,
                    sources = sources,
                    sourceErrors = when (outcome) {
                        is InstallOutcome.Success -> state.sourceErrors - sourceId
                        is InstallOutcome.Failure ->
                            state.sourceErrors + (sourceId to outcome.error.toMessage())
                        null -> state.sourceErrors + (sourceId to "更新失败，请检查网络后重试。")
                    },
                )
            }
        }
    }

    /**
     * Updates every installed source that has a newer catalog version, one at a time.
     *
     * Reuses the same catalog/install path as a single update so signature and catalog switching
     * behave identically. Each finished source leaves the queue immediately; a failure is recorded
     * on its row and does not abort the rest.
     */
    private fun updateAllOutdated() {
        val current = _state.value
        if (current.updatingAll || current.installing || current.updatingSourceIds.isNotEmpty()) return
        val targets = current.sources.mapNotNull { source ->
            val entry = current.catalogUpdateFor(source) ?: return@mapNotNull null
            val catalogLocation = entry.catalogLocation?.takeIf(String::isNotBlank)
                ?: return@mapNotNull null
            Triple(entry, catalogLocation, source.sourceId)
        }
        if (targets.isEmpty()) return
        val targetIds = targets.mapTo(mutableSetOf()) { it.third }
        _state.update {
            it.copy(
                updatingAll = true,
                updatingSourceIds = it.updatingSourceIds + targetIds,
                sourceErrors = it.sourceErrors - targetIds,
            )
        }
        viewModelScope.launch {
            var updated = 0
            var failed = 0
            for ((entry, catalogLocation, sourceId) in targets) {
                val outcome = runCatching {
                    repository.installFromCatalog(entry.scriptUrl, catalogLocation)
                }.getOrNull()
                if (outcome is InstallOutcome.Success) {
                    updated++
                } else {
                    failed++
                    val reason = (outcome as? InstallOutcome.Failure)?.error?.toMessage()
                        ?: "更新失败，请检查网络后重试。"
                    _state.update {
                        it.copy(sourceErrors = it.sourceErrors + (sourceId to reason))
                    }
                }
                _state.update { it.copy(updatingSourceIds = it.updatingSourceIds - sourceId) }
            }
            val sources = runCatching { repository.installed() }.getOrDefault(_state.value.sources)
            _state.update { state ->
                state.copy(
                    updatingAll = false,
                    updatingSourceIds = state.updatingSourceIds - targetIds,
                    sources = sources,
                    status = SourcesStatus.Ready,
                    message = buildString {
                        if (updated > 0) append("已更新 $updated 个来源。")
                        if (failed > 0) append("${if (updated > 0) " " else ""}$failed 个更新失败，请重试。")
                    },
                )
            }
        }
    }

    private fun setEnabled(sourceId: SourceId, enabled: Boolean) {
        if (sourceId in _state.value.busySourceIds) return

        _state.update { it.copy(busySourceIds = it.busySourceIds + sourceId, message = null) }
        viewModelScope.launch {
            val changed = repository.setEnabled(sourceId, enabled)
            val sources = runCatching { repository.installed() }.getOrDefault(_state.value.sources)
            _state.update { current ->
                current.copy(
                    busySourceIds = current.busySourceIds - sourceId,
                    sources = sources,
                    message = if (changed) null else "此漫画源已不在已安装列表中。",
                )
            }
        }
    }

    private fun uninstall(sourceId: SourceId) {
        if (sourceId in _state.value.busySourceIds) return

        _state.update { it.copy(busySourceIds = it.busySourceIds + sourceId, message = null) }
        viewModelScope.launch {
            val removed = repository.uninstall(sourceId)
            if (removed) clearLoginHealth(sourceId)
            val sources = runCatching { repository.installed() }.getOrDefault(_state.value.sources)
            _state.update { current ->
                current.copy(
                    busySourceIds = current.busySourceIds - sourceId,
                    sources = sources,
                    loginCheckOutcomes = current.loginCheckOutcomes - sourceId,
                    message = if (removed) "漫画源已移除。" else "此漫画源已不在已安装列表中。",
                )
            }
        }
    }
}

/** Added catalogs, stored as a JSON array; absent means first run, `[]` means all were removed. */
private const val CATALOG_LIST_KEY = "sources.catalog.history"

/** Legacy single-catalog setting, still read once to migrate older installs. */
private const val CATALOG_LOCATION_KEY = "sources.catalog.location"
private const val LOGIN_HEALTH_KEY = "sources.login.health"
private const val COMIC_ALIAS_KEY_PREFIX = "sources.comic.aliases."
private const val MAX_CATALOGS = 10

/** Enough parallelism to fill the page quickly without opening a dozen hosts at once. */
private const val MAX_PARALLEL_CATALOG_LOADS = 3

/** Long enough to fold a burst of typing into one write, short enough to feel immediate. */
private const val SETTINGS_SAVE_QUIET_MILLIS = 350L

/** Avoids probing storage for every keystroke while the title is still being typed. */
private const val ALIAS_MEMORY_READ_DELAY_MILLIS = 300L

private fun encodeCatalogList(locations: List<String>): String =
    JsonArray(locations.map(::JsonPrimitive)).toString()

/** Null means the stored value is not a readable list, so callers fall back instead of showing none. */
private fun decodeCatalogList(encoded: String): List<String>? = runCatching {
    Json.parseToJsonElement(encoded).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()
        .take(MAX_CATALOGS)
}.getOrNull()

private fun encodeLoginHealth(
    health: Map<SourceId, SourceLoginCheckOutcome>,
): String = JsonObject(
    health.mapNotNull { (sourceId, outcome) ->
        val value = when (outcome) {
            SourceLoginCheckOutcome.Invalid -> "invalid"
            SourceLoginCheckOutcome.Failed -> "failed"
            SourceLoginCheckOutcome.Valid, SourceLoginCheckOutcome.Unsupported -> return@mapNotNull null
        }
        sourceId.value to JsonPrimitive(value)
    }.toMap(),
).toString()

private fun decodeLoginHealth(encoded: String): Map<SourceId, SourceLoginCheckOutcome> = runCatching {
    Json.parseToJsonElement(encoded).jsonObject.mapNotNull { (sourceId, element) ->
        if (sourceId.isBlank()) return@mapNotNull null
        val outcome = when (element.jsonPrimitive.contentOrNull) {
            "invalid" -> SourceLoginCheckOutcome.Invalid
            "failed" -> SourceLoginCheckOutcome.Failed
            else -> return@mapNotNull null
        }
        SourceId(sourceId) to outcome
    }.toMap()
}.getOrDefault(emptyMap())

private fun mergeComicAliases(
    typed: List<String>,
    remembered: List<String>,
    primary: String,
): List<String> {
    val primaryKey = TitleRelevance.normalizeTitle(primary)
    return (typed + remembered)
        .map(String::trim)
        .filter(String::isNotEmpty)
        .filter { TitleRelevance.normalizeTitle(it) != primaryKey }
        .distinctBy(TitleRelevance::normalizeTitle)
        .take(MAX_COMIC_ALIASES)
}

private fun encodeComicAliases(aliases: List<String>): String =
    JsonArray(aliases.map(::JsonPrimitive)).toString()

private fun decodeComicAliases(encoded: String): List<String> = runCatching {
    Json.parseToJsonElement(encoded).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinctBy(TitleRelevance::normalizeTitle)
        .take(MAX_COMIC_ALIASES)
}.getOrDefault(emptyList())

/**
 * Maps a domain error to product copy.
 *
 * Each case exists because the user can do something different about it, which is also why this is
 * not a single "install failed" string.
 */
private fun SourceInstallError.toMessage(): String = when (this) {
    SourceInstallError.LocationUnreadable -> "该位置没有可用的漫画源脚本。"
    SourceInstallError.InvalidMetadata -> "此脚本未声明有效的漫画源。"
    SourceInstallError.EngineUnavailable -> "此设备暂时无法运行漫画源。"
    SourceInstallError.Rejected -> "漫画源校验未通过，未安装。"
    SourceInstallError.StorageFailed -> "无法将漫画源保存到此设备。"
}
