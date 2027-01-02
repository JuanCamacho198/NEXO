package com.nexo.domain.event

/** What a snackbar is confirming, so the surface can mark it: done, for your information, warning, or failed. */
enum class NoticeTone { SUCCESS, INFO, WARNING, ERROR }

sealed interface UiEvent {
    data class ShowSnackbar(
        val message: String,
        val tone: NoticeTone = NoticeTone.INFO,
    ) : UiEvent

    data class ShowToast(
        val message: String,
        val tone: NoticeTone = NoticeTone.INFO,
    ) : UiEvent

    /** Emitted when the user taps Share in the context menu.
     *  [ReaderScreen] handles the intent launch. */
    data class ShareText(
        val text: String,
    ) : UiEvent

    /** Emitted to share a book file (EPUB/PDF) via ACTION_SEND.
     *  The host resolves the FileProvider URI and launches the chooser. */
    data class ShareFile(
        val filePath: String,
        val mimeType: String,
    ) : UiEvent

    data class CopyToClipboard(
        val text: String,
    ) : UiEvent

    data class OpenBookAtLocation(
        val bookId: String,
        val cfiRange: String,
    ) : UiEvent
}
