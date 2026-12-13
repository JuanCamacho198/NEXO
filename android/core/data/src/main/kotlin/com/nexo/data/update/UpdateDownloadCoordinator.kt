package com.nexo.data.update

import com.nexo.domain.update.UpdateDownloadState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the download worker and the screens meet: one state for the whole app. */
class UpdateDownloadCoordinator {
    private val mutableState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val state: StateFlow<UpdateDownloadState> = mutableState.asStateFlow()

    fun publish(state: UpdateDownloadState) {
        mutableState.value = state
    }
}
