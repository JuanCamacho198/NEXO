package com.nexo.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.data.update.UpdateDownloader
import com.nexo.domain.update.CheckForUpdatesUseCase
import com.nexo.domain.update.UpdateCandidate
import com.nexo.domain.update.UpdateCheckOutcome
import com.nexo.domain.update.UpdateDownloadProgress
import com.nexo.domain.update.UpdateNetworkGate
import com.nexo.domain.update.UpdateSuppressionStore
import com.nexo.domain.update.UpdateUiState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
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

    private val mutableDownload = MutableStateFlow<UpdateDownloadProgress?>(null)

    /** The APK download in progress, or null when nothing is downloading. */
    val download: StateFlow<UpdateDownloadProgress?> = mutableDownload.asStateFlow()

    private var startupCheckDone = false
    private var progressJob: Job? = null

    fun isFeedEnabled(): Boolean = useCase.isFeedEnabled()

    fun checkAtStartup() {
        if (startupCheckDone) return
        startupCheckDone = true
        viewModelScope.launch(mainDispatcher) {
            when (val outcome = useCase.check(manual = false, installedVersionCode = installedVersionCode)) {
                is UpdateCheckOutcome.Available -> {
                    mutableState.value = UpdateUiState.Available(outcome.candidate)
                    announcementChannel.trySend(outcome.candidate)
                }
                else -> Unit
            }
        }
    }

    fun checkManually() {
        viewModelScope.launch(mainDispatcher) {
            mutableState.value = UpdateUiState.Checking
            when (val outcome = useCase.check(manual = true, installedVersionCode = installedVersionCode)) {
                is UpdateCheckOutcome.Available -> {
                    mutableState.value = UpdateUiState.Available(outcome.candidate)
                    mutablePromptVisible.value = true
                }
                is UpdateCheckOutcome.UpToDate -> mutableState.value = UpdateUiState.UpToDate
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
        if (mutableDownload.value != null) {
            // The download keeps going in the system; only the sheet goes away.
            mutablePromptVisible.value = false
            return
        }
        closePrompt()
    }

    fun updateNow() {
        val candidate = (mutableState.value as? UpdateUiState.Available)?.candidate ?: return
        if (!downloader.canInstallPackages()) {
            mutableInstallPermissionNeeded.value = true
            return
        }
        mutableInstallPermissionNeeded.value = false
        if (networkGate.isMetered()) {
            mutableMeteredConsent.value = true
            return
        }
        startDownload(candidate)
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
        if (mutableDownload.value != null) return
        val fileName = downloader.fileNameFor(candidate.version, candidate.assetUrl)
        val downloadId = downloader.enqueue(candidate.version, candidate.assetUrl)
        mutableDownload.value = UpdateDownloadProgress(downloadedBytes = 0, totalBytes = null)
        pollProgress(downloadId)
        downloader.awaitCompletion(downloadId, fileName) { installed ->
            progressJob?.cancel()
            mutableDownload.value = null
            closePrompt()
            if (!installed) mutableInstallGuidance.value = true
        }
    }

    /** Follows the system download so the sheet can show how far it got. */
    private fun pollProgress(downloadId: Long) {
        progressJob?.cancel()
        progressJob =
            viewModelScope.launch(mainDispatcher) {
                while (true) {
                    val progress = downloader.progress(downloadId) ?: break
                    mutableDownload.value = progress
                    val total = progress.totalBytes
                    if (total != null && progress.downloadedBytes >= total) break
                    delay(PROGRESS_POLL_MS)
                }
            }
    }

    private companion object {
        const val PROGRESS_POLL_MS = 500L
    }
}
