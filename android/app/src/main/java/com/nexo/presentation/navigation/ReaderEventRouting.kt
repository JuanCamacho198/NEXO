package com.nexo.presentation.navigation

import com.nexo.domain.event.UiEvent

internal object ReaderEventRouting {
    fun isHandledByReaderScreen(event: UiEvent): Boolean = event is UiEvent.ShowSnackbar || event is UiEvent.ShowToast || event is UiEvent.ShareText
}
