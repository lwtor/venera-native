package dev.veneranative.feature.profile

import dev.veneranative.data.update.ApkInstallResult
import dev.veneranative.data.update.GitHubRelease
import dev.veneranative.data.update.GitHubReleaseAsset
import dev.veneranative.data.update.GitHubReleaseException
import dev.veneranative.data.update.SelfUpdateCheck
import dev.veneranative.data.update.SelfUpdateGateway
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AboutViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun cleanup() { Dispatchers.resetMain() }

    @Test fun checkingPhaseIsPublishedInTheTapFrame() = runTest(dispatcher) {
        val model = AboutViewModel(FakeGateway(check = SelfUpdateCheck.UpToDate(RELEASE, APK)), 1_005_000, dispatcher)
        model.onAction(AboutAction.CheckForUpdate)
        assertEquals(AboutUpdatePhase.CHECKING, model.state.value.phase)
    }

    @Test fun checkDownloadsImmediatelyAndStopsAtReady() = runTest(dispatcher) {
        val gateway = FakeGateway(check = SelfUpdateCheck.Available(RELEASE, APK, 1_006_000))
        val model = AboutViewModel(gateway, installedVersionCode = 1_005_000, workerDispatcher = dispatcher)
        model.onAction(AboutAction.CheckForUpdate)
        runCurrent()
        val state = model.state.value
        assertEquals(AboutUpdatePhase.READY, state.phase)
        assertEquals(RELEASE, state.release)
        assertEquals(APK, state.apk)
        assertEquals("1.6.0", state.newVersionName)
        assertEquals(1_006_000, state.newVersionCode)
        assertNotNull(state.downloadedApk)
        assertEquals(1, gateway.checks)
        assertEquals(1, gateway.foregroundDownloads)
        // Downloading alone never launches the system installer.
        assertEquals(0, gateway.installs)
    }

    @Test fun checkReportsUpToDate() = runTest(dispatcher) {
        val model = AboutViewModel(FakeGateway(check = SelfUpdateCheck.UpToDate(RELEASE, APK)), 1_005_000, dispatcher)
        model.onAction(AboutAction.CheckForUpdate)
        runCurrent()
        assertEquals(AboutUpdatePhase.IDLE, model.state.value.phase)
        assertTrue(model.state.value.upToDate)
        // Already up to date but the APK is known, so a forced re-download stays possible.
        assertTrue(model.state.value.forceDownloadAvailable)
        assertEquals(APK, model.state.value.apk)
    }

    @Test fun forceDownloadFromUpToDateDownloadsThenWaitsForInstall() = runTest(dispatcher) {
        val gateway = FakeGateway(check = SelfUpdateCheck.UpToDate(RELEASE, APK))
        val model = AboutViewModel(gateway, 1_006_000, dispatcher)
        model.onAction(AboutAction.CheckForUpdate)
        runCurrent()
        model.onAction(AboutAction.StartDownload)
        runCurrent()
        assertEquals(AboutUpdatePhase.READY, model.state.value.phase)
        assertEquals(1, gateway.foregroundDownloads)
        assertEquals(0, gateway.installs)

        model.onAction(AboutAction.InstallUpdate)
        runCurrent()
        assertEquals(AboutUpdatePhase.INSTALLED, model.state.value.phase)
        assertEquals(1, gateway.installs)
    }

    @Test fun checkMapsMissingReleaseAndNetworkErrorsToDistinctProblems() = runTest(dispatcher) {
        val missing = AboutViewModel(
            FakeGateway(check = GitHubReleaseException(404, "no published release")), 1_005_000, dispatcher,
        )
        missing.onAction(AboutAction.CheckForUpdate)
        runCurrent()
        assertEquals(AboutUpdateProblem.NO_RELEASE, missing.state.value.problem)

        val unreachable = AboutViewModel(
            FakeGateway(check = java.io.IOException("offline")), 1_005_000, dispatcher,
        )
        unreachable.onAction(AboutAction.CheckForUpdate)
        runCurrent()
        assertEquals(AboutUpdateProblem.NETWORK, unreachable.state.value.problem)
        assertEquals(AboutUpdatePhase.IDLE, unreachable.state.value.phase)
    }

    @Test fun checkMapsReleaseWithoutUsableApkToProblem() = runTest(dispatcher) {
        val model = AboutViewModel(FakeGateway(check = SelfUpdateCheck.NoInstallableApk), 1_005_000, dispatcher)
        model.onAction(AboutAction.CheckForUpdate)
        runCurrent()
        assertEquals(AboutUpdateProblem.NO_INSTALLABLE_APK, model.state.value.problem)
    }

    @Test fun installButtonLaunchesTheInstallerFromTheReadyApk() = runTest(dispatcher) {
        val gateway = FakeGateway(check = SelfUpdateCheck.Available(RELEASE, APK, 1_006_000))
        val model = AboutViewModel(gateway, 1_005_000, dispatcher)
        model.onAction(AboutAction.CheckForUpdate)
        runCurrent()
        model.onAction(AboutAction.InstallUpdate)
        runCurrent()
        val state = model.state.value
        assertEquals(AboutUpdatePhase.INSTALLED, state.phase)
        assertEquals(1, gateway.installs)
    }

    @Test fun installWithoutADownloadedApkIsIgnored() = runTest(dispatcher) {
        val gateway = FakeGateway(check = SelfUpdateCheck.UpToDate(RELEASE, APK))
        val model = AboutViewModel(gateway, 1_005_000, dispatcher)
        model.onAction(AboutAction.InstallUpdate)
        runCurrent()
        assertEquals(AboutUpdatePhase.IDLE, model.state.value.phase)
        assertEquals(0, gateway.installs)
    }

    @Test fun aCachedApkGoesStraightToReadyWithoutDownloading() = runTest(dispatcher) {
        val cached = File("cached.apk")
        val gateway = FakeGateway(check = SelfUpdateCheck.Available(RELEASE, APK, 1_006_000), cachedFile = cached)
        val model = AboutViewModel(gateway, 1_005_000, dispatcher)
        model.onAction(AboutAction.CheckForUpdate)
        runCurrent()
        assertEquals(AboutUpdatePhase.READY, model.state.value.phase)
        assertEquals(cached, model.state.value.downloadedApk)
        assertEquals(0, gateway.foregroundDownloads)
    }

    @Test fun downloadFailureKeepsTheReleaseSoRetryCanResume() = runTest(dispatcher) {
        val gateway = FakeGateway(
            check = SelfUpdateCheck.Available(RELEASE, APK, 1_006_000),
            downloadError = java.io.IOException("reset"),
        )
        val model = AboutViewModel(gateway, 1_005_000, dispatcher)
        model.onAction(AboutAction.CheckForUpdate)
        runCurrent()
        val failed = model.state.value
        assertEquals(AboutUpdatePhase.IDLE, failed.phase)
        assertEquals(AboutUpdateProblem.DOWNLOAD, failed.problem)
        assertEquals(APK, failed.apk)
        assertNull(failed.downloadedApk)

        gateway.downloadError = null
        model.onAction(AboutAction.StartDownload)
        runCurrent()
        assertEquals(AboutUpdatePhase.READY, model.state.value.phase)
        assertEquals(2, gateway.foregroundDownloads)
    }

    @Test fun installFailureReturnsToReadySoTheButtonCanRetry() = runTest(dispatcher) {
        val gateway = FakeGateway(
            check = SelfUpdateCheck.Available(RELEASE, APK, 1_006_000),
            installResult = ApkInstallResult.Failure("no installer available"),
        )
        val model = AboutViewModel(gateway, 1_005_000, dispatcher)
        model.onAction(AboutAction.CheckForUpdate)
        runCurrent()
        model.onAction(AboutAction.InstallUpdate)
        runCurrent()
        assertEquals(AboutUpdatePhase.READY, model.state.value.phase)
        assertEquals(AboutUpdateProblem.INSTALL, model.state.value.problem)
        assertNotNull(model.state.value.downloadedApk)

        gateway.installResult = ApkInstallResult.Launched
        model.onAction(AboutAction.InstallUpdate)
        runCurrent()
        assertEquals(AboutUpdatePhase.INSTALLED, model.state.value.phase)
        assertEquals(2, gateway.installs)
    }

    @Test fun cancelDuringDownloadResetsAndAllowsRechecking() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val gateway = FakeGateway(
            check = SelfUpdateCheck.Available(RELEASE, APK, 1_006_000),
            downloadGate = gate,
        )
        val model = AboutViewModel(gateway, 1_005_000, dispatcher)
        model.onAction(AboutAction.CheckForUpdate)
        runCurrent()
        assertEquals(AboutUpdatePhase.DOWNLOADING, model.state.value.phase)

        model.onAction(AboutAction.CancelUpdate)
        runCurrent()
        assertEquals(AboutUpdatePhase.IDLE, model.state.value.phase)
        assertEquals(1, gateway.cancels)
        assertNull(model.state.value.release)
        assertFalse(model.state.value.upToDate)

        gateway.check = SelfUpdateCheck.UpToDate(RELEASE, APK)
        model.onAction(AboutAction.CheckForUpdate)
        runCurrent()
        assertTrue(model.state.value.upToDate)
    }

    @Test fun startDownloadWithoutAKnownApkIsIgnored() = runTest(dispatcher) {
        val gateway = FakeGateway(check = SelfUpdateCheck.UpToDate(RELEASE, APK))
        val model = AboutViewModel(gateway, 1_005_000, dispatcher)
        model.onAction(AboutAction.StartDownload)
        runCurrent()
        assertEquals(AboutUpdatePhase.IDLE, model.state.value.phase)
        assertEquals(0, gateway.foregroundDownloads)
    }

    private companion object {
        val APK = GitHubReleaseAsset(
            name = "venera-native-v1.6.0-1006000.apk",
            downloadUrl = "https://example.com/venera-native-v1.6.0-1006000.apk",
            sizeBytes = 3072,
            contentType = "application/vnd.android.package-archive",
        )
        val RELEASE = GitHubRelease(
            tagName = "v1.6.0",
            name = "Venera Native 1.6.0",
            notes = "Self-updates.",
            publishedAt = "2026-11-14T03:00:00Z",
            assets = listOf(APK),
        )
    }

    private class FakeGateway(
        var check: Any,
        var installResult: ApkInstallResult = ApkInstallResult.Launched,
        var downloadError: Exception? = null,
        var cachedFile: File? = null,
        var downloadGate: CompletableDeferred<Unit>? = null,
    ) : SelfUpdateGateway {
        var checks = 0
        var installs = 0
        var foregroundDownloads = 0
        var cancels = 0

        override fun cachedApk(versionCode: Long): File? = cachedFile

        override suspend fun checkForUpdate(installedVersionCode: Long): SelfUpdateCheck {
            checks++
            return when (val value = check) {
                is SelfUpdateCheck -> value
                is Throwable -> throw value
                else -> error("unsupported fake check: $value")
            }
        }

        override suspend fun downloadInForeground(apk: GitHubReleaseAsset): File {
            foregroundDownloads++
            downloadGate?.await()
            downloadError?.let { throw it }
            return File("update.apk")
        }

        override fun observeDownloadProgress(): Flow<Float?> = flowOf(1f)

        override fun cancelDownload() {
            cancels++
        }

        override suspend fun download(apk: GitHubReleaseAsset, onProgress: (dev.veneranative.data.update.ApkDownloadProgress) -> Unit): File {
            return File("update.apk")
        }

        override fun install(apk: File): ApkInstallResult {
            installs++
            return installResult
        }
    }
}
