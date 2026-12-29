package com.nexo.presentation.viewmodel.library

import com.nexo.domain.model.Book
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.domain.webarticle.SaveWebArticleRequest
import com.nexo.domain.webarticle.SaveWebArticleUseCase
import com.nexo.domain.webarticle.WebArticleErrorCode
import com.nexo.domain.webarticle.WebArticleException
import com.nexo.domain.webarticle.WebArticleUrlNormalizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * UI state for the "Save web article" dialog.
 */
sealed interface SaveWebArticleUiState {
    data object Hidden : SaveWebArticleUiState

    data class Editing(
        val url: String = "",
        val includeImages: Boolean = true,
        val errorCode: WebArticleErrorCode? = null,
    ) : SaveWebArticleUiState

    data class Saving(
        val url: String,
        val includeImages: Boolean,
    ) : SaveWebArticleUiState
}

/**
 * State holder for the "Save web article" modal flow.
 *
 * Performs immediate client-side URL validation before launching the coroutine,
 * enforces signed-in account gating (D5), and notifies the caller with the
 * saved [Book] so the UI can open it directly in the reader.
 */
class WebArticleSaveStateHolder(
    private val saveWebArticleUseCase: SaveWebArticleUseCase,
    private val activeUser: ActiveUserProvider,
    private val scope: CoroutineScope,
    private val onArticleSaved: (Book) -> Unit,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    private val _state = MutableStateFlow<SaveWebArticleUiState>(SaveWebArticleUiState.Hidden)
    val state: StateFlow<SaveWebArticleUiState> = _state.asStateFlow()

    private var activeJob: Job? = null

    fun open(initialUrl: String = "") {
        activeJob?.cancel()
        activeJob = null
        val trimmed = initialUrl.trim()
        val initialError =
            if (trimmed.isNotEmpty() && !WebArticleUrlNormalizer.isValidInput(trimmed)) {
                WebArticleErrorCode.INVALID_URL
            } else {
                null
            }
        _state.value =
            SaveWebArticleUiState.Editing(
                url = trimmed,
                includeImages = true,
                errorCode = initialError,
            )
    }

    fun dismiss() {
        activeJob?.cancel()
        activeJob = null
        _state.value = SaveWebArticleUiState.Hidden
    }

    fun onUrlChanged(url: String) {
        val current = _state.value as? SaveWebArticleUiState.Editing ?: return
        val error =
            if (url.isBlank()) {
                null
            } else if (!WebArticleUrlNormalizer.isValidInput(url)) {
                WebArticleErrorCode.INVALID_URL
            } else {
                null
            }
        _state.value = current.copy(url = url, errorCode = error)
    }

    fun onIncludeImagesChanged(includeImages: Boolean) {
        val current = _state.value as? SaveWebArticleUiState.Editing ?: return
        _state.value = current.copy(includeImages = includeImages)
    }

    fun submit() {
        val current = _state.value as? SaveWebArticleUiState.Editing ?: return
        if (activeUser.isAnonymous()) {
            _state.value = current.copy(errorCode = WebArticleErrorCode.ANONYMOUS_USER)
            return
        }

        val normalizedUrl =
            try {
                WebArticleUrlNormalizer.normalize(current.url)
            } catch (err: WebArticleException) {
                _state.value = current.copy(errorCode = err.code)
                return
            }

        _state.value =
            SaveWebArticleUiState.Saving(
                url = normalizedUrl,
                includeImages = current.includeImages,
            )

        activeJob =
            scope.launch(mainDispatcher) {
                val result =
                    saveWebArticleUseCase(
                        userId = activeUser.requireUserId(),
                        request =
                            SaveWebArticleRequest(
                                url = normalizedUrl,
                                includeImages = current.includeImages,
                            ),
                    )
                result.fold(
                    onSuccess = { book ->
                        _state.value = SaveWebArticleUiState.Hidden
                        onArticleSaved(book)
                    },
                    onFailure = { error ->
                        val code =
                            (error as? WebArticleException)?.code
                                ?: WebArticleErrorCode.IMPORT_FAILED
                        _state.value =
                            SaveWebArticleUiState.Editing(
                                url = current.url,
                                includeImages = current.includeImages,
                                errorCode = code,
                            )
                    },
                )
            }
    }
}
