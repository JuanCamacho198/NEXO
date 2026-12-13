package com.nexo.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.data.update.UpdateDownloadCoordinator
import com.nexo.data.update.UpdateDownloader
import com.nexo.domain.update.CheckForUpdatesUseCase
import com.nexo.domain.update.UpdateCandidate
import com.nexo.domain.update.UpdateCheckOutcome
import com.nexo.domain.update.UpdateDownloadState
import com.nexo.domain.update.UpdateNetworkGate
import com.nexo.domain.update.UpdateSettingsStore
import com.nexo.domain.update.UpdateSuppressionStore
import com.nexo.domain.update.UpdateUiState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * The app's update flow. A launch check never interrupts: it only announces the
 * version through [announcements] (a snackbar whose action calls [showPrompt]).
 * The update sheet opens when the reader asks for it — that action, or a manual
 * check in Settings > About.
 */
class UpdateViewModel(
    private val useCase: CheckForUpdatesUseCase,
    private val suppression: UpdateSuppressionStore,
    private val networkGate: UpdateNetworkGate,
    private val downloader: UpdateDownloader,
    private val coordinator: UpdateDownloadCoordinator,
    private val settings: UpdateSettingsStore,
    private val installedVersionCode: Int,
    private val mainDispatcher: CoroutineDispatcher,
    private val nowEpochMs: () -> Long,
) : ViewModel() {
    private val mutableState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val uiState: StateFlow<UpdateUiState> = mutableState.asStateFlow()

    private val mutablePromptVisible = MutableStateFlow(false)

    /** True while the update sheet is on screen. */
    val promptVisible: StateFlow<Boolean> = mutablePromptVisible.asStateFlow()

    // A channel, not a SharedFlow: the launch check can finish before the UI
    // starts collecting, and the announcement must wait for it instead of being
    // dropped. Conflated: only the latest version matters.
    private val announcementChannel = Channel<UpdateCandidate>(Channel.CONFLATED)

    /** A version found by the launch check, to announce once without interrupting. */
    val announcements: Flow<UpdateCandidate> = announcementChannel.receiveAsFlow()

    private val mutableMeteredConsent = MutableStateFlow(false)
    val meteredConsentPending: StateFlow<Boolean> = mutableMeteredConsent.asStateFlow()

    private val mutableInstallGuidance = MutableStateFlow(false)
    val installGuidanceVisible: StateFlow<Boolean> = mutableInstallGuidance.asStateFlow()

    private val mutableInstallPermissionNeeded = MutableStateFlow(false)

    /** Android does not let NEXO install apps yet; the sheet explains and links the switch. */
    val installPermissionNeeded: StateFlow<Boolean> = mutableInstallPermissionNeeded.asStateFlow()

    /** The APK download, shared with the foreground work that performs it. */
    val download: StateFlow<UpdateDownloadState> = coordinator.state

    private val mutableWifiBlocked = MutableStateFlow(false)

    /** Wi-Fi-only downloads are on and the connection is metered: nothing was started. */
    val wifiBlocked: StateFlow<Boolean> = mutableWifiBlocked.asStateFlow()

    private val mutableAutoCheck = MutableStateFlow(settings.autoCheckEnabled)
    val autoCheckEnabled: StateFlow<Boolean> = mutableAutoCheck.asStateFlow()

    private val mutableWifiOnly = MutableStateFlow(settings.wifiOnlyDownloads)
    val wifiOnlyDownloads: StateFlow<Boolean> = mutableWifiOnly.asStateFlow()

    private val mutableInstallGranted = MutableStateFlow(downloader.canInstallPackages())

    /** Whether Android currently lets NEXO install apps; refreshed by [onResume]. */
    val installPermissionGranted: StateFlow<Boolean> = mutableInstallGranted.asStateFlow()

    private val mutableLastCheckedAt = MutableStateFlow<Long?>(null)
    val lastCheckedAtEpochMs: StateFlow<Long?> = mutableLastCheckedAt.asStateFlow()

    private var installRequested = false

    private var startupCheckDone = false

    init {
        viewModelScope.launch(mainDispatcher) {
            coordinator.state.collect { state ->
                if (state is UpdateDownloadState.Ready && installRequested) installReady(state)
            }
        }
    }

    fun isFeedEnabled(): Boolean = useCase.isFeedEnabled()

    fun setAutoCheck(enabled: Boolean) {
        settings.autoCheckEnabled = enabled
        mutableAutoCheck.value = enabled
    }

    fun setWifiOnly(enabled: Boolean) {
        settings.wifiOnlyDownloads = enabled
        mutableWifiOnly.value = enabled
        if (!enabled) mutableWifiBlocked.value = false
    }

    /**
     * The app came back to the foreground, maybe from the "install unknown apps"
     * switch: re-read the permission and carry on with a pending install.
     */
    fun onResume() {
        val granted = downloader.canInstallPackages()
        mutableInstallGranted.value = granted
        if (!granted) return
        mutableInstallPermissionNeeded.value = false
        val state = coordinator.state.value
        if (installRequested && state is UpdateDownloadState.Ready) installReady(state)
    }

    fun checkAtStartup() {
        if (startupCheckDone || !settings.autoCheckEnabled) return
        startupCheckDone = true
        viewModelScope.launch(mainDispatcher) {
            when (val outcome = useCase.check(manual = false, installedVersionCode = installedVersionCode)) {
                is UpdateCheckOutcome.Available -> {
                    mutableLastCheckedAt.value = nowEpochMs()
                    mutableState.value = UpdateUiState.Available(outcome.candidate)
                    restoreDownload(outcome.candidate)
                    announcementChannel.trySend(outcome.candidate)
                }
                is UpdateCheckOutcome.UpToDate -> mutableLastCheckedAt.value = nowEpochMs()
                else -> Unit
            }
        }
    }

    fun checkManually(openPrompt: Boolean = true) {
        viewModelScope.launch(mainDispatcher) {
            mutableState.value = UpdateUiState.Checking
            when (val outcome = useCase.check(manual = true, installedVersionCode = installedVersionCode)) {
                is UpdateCheckOutcome.Available -> {
                    mutableLastCheckedAt.value = nowEpochMs()
                    mutableState.value = UpdateUiState.Available(outcome.candidate)
                    restoreDownload(outcome.candidate)
                    if (openPrompt) mutablePromptVisible.value = true
                }
                is UpdateCheckOutcome.UpToDate -> {
                    mutableLastCheckedAt.value = nowEpochMs()
                    mutableState.value = UpdateUiState.UpToDate
                }
                is UpdateCheckOutcome.Error -> mutableState.value = UpdateUiState.Error(outcome.kind)
                is UpdateCheckOutcome.Disabled -> mutableState.value = UpdateUiState.Idle
                is UpdateCheckOutcome.Deferred -> mutableState.value = UpdateUiState.Idle
            }
        }
    }

    /**
     * The reader tapped an update notification: open the sheet for the update
     * already found, or look now if this launch has not found it yet.
     */
    fun requestPrompt() {
        if (mutableState.value is UpdateUiState.Available) showPrompt() else checkManually()
    }

    /** Opens the sheet for the update already found, if any. */
    fun showPrompt() {
        if (mutableState.value is UpdateUiState.Available) mutablePromptVisible.value = true
    }

    fun remindLater() {
        val candidate = (mutableState.value as? UpdateUiState.Available)?.candidate ?: return
        suppression.remindLater(candidate.version, nowEpochMs())
        closePrompt()
    }

    fun dismiss() {
        if (coordinator.state.value is UpdateDownloadState.Downloading) {
            // The download keeps going in the background; only the sheet goes away.
            mutablePromptVisible.value = false
            return
        }
        closePrompt()
    }

    /** "Download and install": starts the download; the install follows by itself. */
    fun updateNow() {
        val candidate = (mutableState.value as? UpdateUiState.Available)?.candidate ?: return
        mutableInstallGranted.value = downloader.canInstallPackages()
        mutableWifiBlocked.value = false
        val state = coordinator.state.value
        if (state is UpdateDownloadState.Downloading) return
        if (state is UpdateDownloadState.Ready) {
            installNow()
            return
        }
        if (networkGate.isMetered()) {
            if (settings.wifiOnlyDownloads) {
                mutableWifiBlocked.value = true
                return
            }
            mutableMeteredConsent.value = true
            return
        }
        startDownload(candidate)
    }

    /** "Retry" after a stall or failure; resumes where the file left off. */
    fun retryDownload() {
        val candidate = (mutableState.value as? UpdateUiState.Available)?.candidate ?: return
        mutableWifiBlocked.value = false
        if (settings.wifiOnlyDownloads && networkGate.isMetered()) {
            mutableWifiBlocked.value = true
            return
        }
        startDownload(candidate)
    }

    fun cancelDownload() {
        installRequested = false
        downloader.cancel()
    }

    /** "Install now" on a finished download. */
    fun installNow() {
        installRequested = true
        val state = coordinator.state.value
        if (state is UpdateDownloadState.Ready) installReady(state)
    }

    fun openInstallPermissionSettings() = downloader.openInstallPermissionSettings()

    fun confirmMeteredDownload() {
        mutableMeteredConsent.value = false
        val candidate = (mutableState.value as? UpdateUiState.Available)?.candidate ?: return
        startDownload(candidate)
    }

    fun dismissMeteredConsent() {
        mutableMeteredConsent.value = false
    }

    fun dismissInstallGuidance() {
        mutableInstallGuidance.value = false
    }

    private fun closePrompt() {
        mutablePromptVisible.value = false
        mutableInstallPermissionNeeded.value = false
        mutableState.value = UpdateUiState.Idle
    }

    private fun startDownload(candidate: UpdateCandidate) {
        installRequested = true
        val started =
            downloader.start(
                version = candidate.version,
                assetUrl = candidate.assetUrl,
                sizeBytes = candidate.sizeBytes,
                sha256 = candidate.sha256,
                wifiOnly = settings.wifiOnlyDownloads,
            )
        if (!started) installRequested = false
    }

    private fun restoreDownload(candidate: UpdateCandidate) {
        if (coordinator.state.value !is UpdateDownloadState.Idle) return
        downloader.existingDownload(candidate.version, candidate.assetUrl, candidate.sizeBytes)?.let(coordinator::publish)
    }

    private fun installReady(ready: UpdateDownloadState.Ready) {
        val granted = downloader.canInstallPackages()
        mutableInstallGranted.value = granted
        if (!granted) {
            mutableInstallPermissionNeeded.value = true
            return
        }
        mutableInstallPermissionNeeded.value = false
        installRequested = false
        if (!downloader.installDownloadedApk(ready.fileName)) mutableInstallGuidance.value = true
    }
}
