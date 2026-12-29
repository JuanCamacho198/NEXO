package com.nexo.presentation.viewmodel.library

import com.nexo.domain.model.Book
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.domain.webarticle.RssFeedEntry
import com.nexo.domain.webarticle.RssFeedErrorCode
import com.nexo.domain.webarticle.RssFeedException
import com.nexo.domain.webarticle.RssFeedRepository
import com.nexo.domain.webarticle.RssFeedSubscription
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * UI state for the "RSS Feeds" tab inside the Save Web Article dialog.
 */
data class RssFeedsUiState(
    val feedUrlInput: String = "",
    val subscriptions: List<RssFeedSubscription> = emptyList(),
    val selectedFeedUrl: String? = null,
    val entries: List<RssFeedEntry> = emptyList(),
    val isSubscribing: Boolean = false,
    val isLoadingEntries: Boolean = false,
    val savingEntryUrl: String? = null,
    val feedErrorCode: RssFeedErrorCode? = null,
    val saveErrorCode: WebArticleErrorCode? = null,
)

/**
 * State holder for subscribing to RSS/Atom feeds, listing recent entries, and
 * saving any entry directly to EPUB 3 with one tap.
 */
class RssFeedsStateHolder(
    private val rssFeedRepository: RssFeedRepository,
    private val saveWebArticleUseCase: SaveWebArticleUseCase,
    private val activeUser: ActiveUserProvider,
    private val scope: CoroutineScope,
    private val onArticleSaved: (Book) -> Unit,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    private val _state =
        MutableStateFlow(
            RssFeedsUiState(
                subscriptions = rssFeedRepository.subscriptions.value,
                selectedFeedUrl =
                    rssFeedRepository.subscriptions.value
                        .firstOrNull()
                        ?.feedUrl,
            ),
        )
    val state: StateFlow<RssFeedsUiState> = _state.asStateFlow()

    private var feedJob: Job? = null
    private var saveJob: Job? = null

    init {
        scope.launch(mainDispatcher) {
            rssFeedRepository.subscriptions.collect { subs ->
                _state.update { current ->
                    val currentSelected = current.selectedFeedUrl
                    val validSelected =
                        currentSelected?.takeIf { sel -> subs.any { it.feedUrl == sel } }
                            ?: subs.firstOrNull()?.feedUrl
                    current.copy(
                        subscriptions = subs,
                        selectedFeedUrl = validSelected,
                        entries = if (validSelected == null) emptyList() else current.entries,
                    )
                }
            }
        }
    }

    fun onFeedUrlChanged(url: String) {
        val error =
            if (url.isBlank() || WebArticleUrlNormalizer.isValidInput(url)) {
                null
            } else {
                RssFeedErrorCode.INVALID_URL
            }
        _state.update { it.copy(feedUrlInput = url, feedErrorCode = error, saveErrorCode = null) }
    }

    fun ensureSelectedFeedLoaded() {
        val current = _state.value
        val selected = current.selectedFeedUrl ?: current.subscriptions.firstOrNull()?.feedUrl ?: return
        if (current.entries.isEmpty() && !current.isLoadingEntries && !current.isSubscribing) {
            loadFeedEntries(selected)
        }
    }

    fun subscribe() {
        val rawUrl = _state.value.feedUrlInput.trim()
        if (!WebArticleUrlNormalizer.isValidInput(rawUrl)) {
            _state.update { it.copy(feedErrorCode = RssFeedErrorCode.INVALID_URL) }
            return
        }
        feedJob?.cancel()
        _state.update { it.copy(isSubscribing = true, feedErrorCode = null, saveErrorCode = null) }
        feedJob =
            scope.launch(mainDispatcher) {
                val result = rssFeedRepository.subscribe(rawUrl)
                result.fold(
                    onSuccess = { parsed ->
                        _state.update {
                            it.copy(
                                feedUrlInput = "",
                                selectedFeedUrl = parsed.feedUrl,
                                entries = parsed.entries,
                                isSubscribing = false,
                                isLoadingEntries = false,
                                feedErrorCode = null,
                            )
                        }
                    },
                    onFailure = { err ->
                        val code = (err as? RssFeedException)?.code ?: RssFeedErrorCode.NETWORK
                        _state.update {
                            it.copy(
                                isSubscribing = false,
                                feedErrorCode = code,
                            )
                        }
                    },
                )
            }
    }

    fun selectFeed(feedUrl: String) {
        _state.update {
            it.copy(
                selectedFeedUrl = feedUrl,
                entries = emptyList(),
                feedErrorCode = null,
                saveErrorCode = null,
            )
        }
        loadFeedEntries(feedUrl)
    }

    fun refreshSelectedFeed() {
        val selected = _state.value.selectedFeedUrl ?: return
        loadFeedEntries(selected)
    }

    fun unsubscribe(feedUrl: String) {
        val wasSelected = _state.value.selectedFeedUrl == feedUrl
        scope.launch(mainDispatcher) {
            rssFeedRepository.unsubscribe(feedUrl)
            if (wasSelected) {
                val nextSelected = _state.value.selectedFeedUrl
                if (nextSelected != null) {
                    loadFeedEntries(nextSelected)
                }
            }
        }
    }

    fun saveEntry(
        entryUrl: String,
        includeImages: Boolean,
    ) {
        if (_state.value.savingEntryUrl != null) return
        if (activeUser.isAnonymous()) {
            _state.update { it.copy(saveErrorCode = WebArticleErrorCode.ANONYMOUS_USER) }
            return
        }
        saveJob?.cancel()
        _state.update { it.copy(savingEntryUrl = entryUrl, saveErrorCode = null) }
        saveJob =
            scope.launch(mainDispatcher) {
                val result =
                    saveWebArticleUseCase(
                        userId = activeUser.requireUserId(),
                        request =
                            SaveWebArticleRequest(
                                url = entryUrl,
                                includeImages = includeImages,
                            ),
                    )
                result.fold(
                    onSuccess = { book ->
                        _state.update { it.copy(savingEntryUrl = null, saveErrorCode = null) }
                        onArticleSaved(book)
                    },
                    onFailure = { err ->
                        val code =
                            (err as? WebArticleException)?.code
                                ?: WebArticleErrorCode.IMPORT_FAILED
                        _state.update { it.copy(savingEntryUrl = null, saveErrorCode = code) }
                    },
                )
            }
    }

    fun cancelActiveWork() {
        feedJob?.cancel()
        saveJob?.cancel()
        feedJob = null
        saveJob = null
        _state.update {
            it.copy(
                isSubscribing = false,
                isLoadingEntries = false,
                savingEntryUrl = null,
            )
        }
    }

    private fun loadFeedEntries(feedUrl: String) {
        feedJob?.cancel()
        _state.update { it.copy(isLoadingEntries = true, feedErrorCode = null, saveErrorCode = null) }
        feedJob =
            scope.launch(mainDispatcher) {
                val result = rssFeedRepository.fetchFeed(feedUrl)
                result.fold(
                    onSuccess = { parsed ->
                        _state.update {
                            it.copy(
                                selectedFeedUrl = parsed.feedUrl,
                                entries = parsed.entries,
                                isLoadingEntries = false,
                                feedErrorCode = null,
                            )
                        }
                    },
                    onFailure = { err ->
                        val code = (err as? RssFeedException)?.code ?: RssFeedErrorCode.NETWORK
                        _state.update {
                            it.copy(
                                isLoadingEntries = false,
                                feedErrorCode = code,
                            )
                        }
                    },
                )
            }
    }
}
