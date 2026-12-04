package dev.veneranative.feature.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.cuculus.update.InstallResult
import dev.cuculus.update.ReleaseApiException
import dev.cuculus.update.ReleaseAsset
import dev.cuculus.update.ReleaseInfo
import dev.cuculus.update.UpdateCheck
import dev.cuculus.update.UpdateGateway
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AboutUpdatePhase {
    IDLE,
    CHECKING,
    DOWNLOADING,
    /** The APK is on disk; the inline install button hands it to the system installer. */
    READY,
    INSTALLING,
    /** The system installer was launched; the app process may be killed once the user confirms. */
    INSTALLED,
}

enum class AboutUpdateProblem { NETWORK, NO_RELEASE, NO_INSTALLABLE_APK, DOWNLOAD, INSTALL }

data class AboutUiState(
    val phase: AboutUpdatePhase = AboutUpdatePhase.IDLE,
    val release: ReleaseInfo? = null,
    val apk: ReleaseAsset? = null,
    val newVersionCode: Long = 0L,
    val upToDate: Boolean = false,
    /** True when already up to date but the APK is known, so a forced re-download is possible. */
    val forceDownloadAvailable: Boolean = false,
    /** The foreground download's progress as a fraction in `0f..1f`; null while unresolved. */
    val downloadProgress: Float? = null,
    /** The APK waiting for the install action; null until the download completes. */
    val downloadedApk: File? = null,
    val problem: AboutUpdateProblem? = null,
) {
    val newVersionName: String?
        get() = release?.tagName?.removePrefix("v")?.removePrefix("V")
}

sealed interface AboutAction {
    data object CheckForUpdate : AboutAction

    /** Downloads the known APK; also retries a failed download and forces a re-download. */
    data object StartDownload : AboutAction

    data object InstallUpdate : AboutAction
    data object CancelUpdate : AboutAction
}

class AboutViewModel(
    private val gateway: UpdateGateway,
    private val installedVersionCode: Long,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val mutableState = MutableStateFlow(AboutUiState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null

    fun onAction(action: AboutAction) {
        when (action) {
            AboutAction.CheckForUpdate -> checkForUpdate()
            AboutAction.StartDownload -> startDownload()
            AboutAction.InstallUpdate -> installUpdate()
            AboutAction.CancelUpdate -> cancel()
        }
    }

    private fun checkForUpdate() {
        if (job?.isActive == true) return
        // Published before the coroutine so the card shows the spinner in the tap frame.
        mutableState.value = AboutUiState(phase = AboutUpdatePhase.CHECKING)
        job = viewModelScope.launch {
            val check = try {
                withContext(workerDispatcher) { gateway.check(installedVersionCode) }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                mutableState.update { it.copy(phase = AboutUpdatePhase.IDLE, problem = problemOf(failure)) }
                return@launch
            }
            when (check) {
                is UpdateCheck.Available -> {
                    mutableState.update {
                        it.copy(
                            release = check.release,
                            apk = check.asset,
                            newVersionCode = check.versionCode,
                        )
                    }
                    // One tap: a found update downloads straight into the inline progress bar.
                    downloadToReady(check.asset, check.versionCode)
                }
                is UpdateCheck.UpToDate -> mutableState.update {
                    it.copy(
                        phase = AboutUpdatePhase.IDLE,
                        upToDate = true,
                        release = check.release,
                        apk = check.asset,
                        forceDownloadAvailable = true,
                    )
                }
                UpdateCheck.NoInstallableAsset ->
                    mutableState.update { it.copy(phase = AboutUpdatePhase.IDLE, problem = AboutUpdateProblem.NO_INSTALLABLE_APK) }
            }
        }
    }

    private fun startDownload() {
        if (job?.isActive == true) return
        val apk = state.value.apk ?: return
        val versionCode = state.value.newVersionCode
        job = viewModelScope.launch { downloadToReady(apk, versionCode) }
    }

    /** Runs inside the active job: resolves a cached APK first, then the foreground worker. */
    private suspend fun CoroutineScope.downloadToReady(apk: ReleaseAsset, versionCode: Long) {
        // The lookup touches the file system (APK header check), so run it off the main thread.
        val cached = withContext(workerDispatcher) { gateway.cachedApk(versionCode) }
        if (cached != null) {
            mutableState.update {
                it.copy(phase = AboutUpdatePhase.READY, downloadedApk = cached, downloadProgress = null, problem = null)
            }
            return
        }
        mutableState.update {
            it.copy(phase = AboutUpdatePhase.DOWNLOADING, downloadProgress = null, problem = null)
        }
        // The worker reports progress as a fraction; mirror it into the UI while it runs.
        val progressJob = launch {
            gateway.observeForegroundProgress().collect { fraction ->
                mutableState.update { current -> current.copy(downloadProgress = fraction) }
            }
        }
        val file = try {
            gateway.downloadInForeground(apk)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            progressJob.cancel()
            mutableState.update {
                it.copy(phase = AboutUpdatePhase.IDLE, downloadProgress = null, problem = AboutUpdateProblem.DOWNLOAD)
            }
            return
        }
        progressJob.cancel()
        mutableState.update {
            it.copy(phase = AboutUpdatePhase.READY, downloadedApk = file, downloadProgress = null, problem = null)
        }
    }

    private fun installUpdate() {
        if (job?.isActive == true) return
        val file = state.value.downloadedApk ?: return
        mutableState.update { it.copy(phase = AboutUpdatePhase.INSTALLING, problem = null) }
        job = viewModelScope.launch {
            try {
                when (gateway.install(file)) {
                    InstallResult.Launched -> mutableState.update { it.copy(phase = AboutUpdatePhase.INSTALLED) }
                    is InstallResult.Failure -> mutableState.update {
                        it.copy(phase = AboutUpdatePhase.READY, problem = AboutUpdateProblem.INSTALL)
                    }
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                mutableState.update { it.copy(phase = AboutUpdatePhase.READY, problem = AboutUpdateProblem.INSTALL) }
            }
        }
    }

    private fun cancel() {
        gateway.cancelForegroundDownload()
        job?.cancel()
        job = null
        mutableState.value = AboutUiState()
    }

    private fun problemOf(failure: Exception): AboutUpdateProblem =
        if (failure is ReleaseApiException && failure.statusCode == 404) {
            AboutUpdateProblem.NO_RELEASE
        } else {
            AboutUpdateProblem.NETWORK
        }
}
