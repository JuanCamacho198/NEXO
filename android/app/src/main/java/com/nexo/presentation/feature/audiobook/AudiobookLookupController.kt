package com.nexo.presentation.feature.audiobook

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nexo.R
import com.nexo.data.session.DefinitionPreferences
import com.nexo.data.session.TranslationPreferences
import com.nexo.domain.definition.DefinableSelection
import com.nexo.domain.definition.DefinitionErrorCode
import com.nexo.domain.definition.DefinitionRequest
import com.nexo.domain.definition.DefinitionResult
import com.nexo.domain.definition.WordLanguage
import com.nexo.domain.repository.DefinitionRepository
import com.nexo.domain.repository.DictionaryRepository
import com.nexo.domain.repository.TranslationRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.domain.translation.NoTranslationReason
import com.nexo.domain.translation.TranslationLanguageSelection
import com.nexo.domain.translation.TranslationOutcome
import com.nexo.domain.translation.TranslationPolicy
import com.nexo.domain.translation.TranslationSettings
import com.nexo.presentation.viewmodel.reader.DefinitionPanelState
import com.nexo.presentation.viewmodel.reader.DeviceLocale
import com.nexo.presentation.viewmodel.reader.TranslationPanelState
import com.nexo.ui.components.molecules.LookupMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Drives the audiobook read-along Definition / Translate bottom sheet.
 *
 * Mirrors the reader's DefinitionManager and TranslationManager: definitions and
 * translations stay separate lookups, and only an explicit save writes to
 * `user_dictionary_words` — with the audiobook's `bookId` as the source book.
 */
@Stable
internal class AudiobookLookupController(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val definitionRepository: DefinitionRepository?,
    private val translationRepository: TranslationRepository?,
    private val dictionaryRepository: DictionaryRepository?,
    private val definitionPreferences: DefinitionPreferences?,
    private val translationPreferences: TranslationPreferences?,
    private val activeUserProvider: ActiveUserProvider,
    private val onMessage: (String) -> Unit,
) {
    var isOpen by mutableStateOf(false)
        private set

    var sourceText by mutableStateOf("")
        private set

    var mode by mutableStateOf(LookupMode.DEFINE)
        private set

    var definitionPanelState by mutableStateOf<DefinitionPanelState>(DefinitionPanelState.Idle)
        private set

    var definitionLanguage by mutableStateOf(resolveDefinitionLanguage())
        private set

    var translationPanelState by mutableStateOf<TranslationPanelState>(TranslationPanelState.Idle)
        private set

    private var bookId = ""
    private var bookTitle = ""
    private var bookAuthor: String? = null
    private var bookLanguage: String? = null
    private var inFlight: Job? = null

    fun open(
        text: String,
        bookId: String,
        bookTitle: String,
        bookAuthor: String?,
        bookLanguage: String?,
    ) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return
        sourceText = trimmed
        this.bookId = bookId
        this.bookTitle = bookTitle
        this.bookAuthor = bookAuthor
        this.bookLanguage = bookLanguage
        mode = LookupMode.DEFINE
        definitionPanelState = DefinitionPanelState.Idle
        translationPanelState = TranslationPanelState.Idle
        isOpen = true
        loadDefinition()
    }

    fun close() {
        inFlight?.cancel()
        inFlight = null
        isOpen = false
        definitionPanelState = DefinitionPanelState.Idle
        translationPanelState = TranslationPanelState.Idle
    }

    fun showDefine() {
        if (mode == LookupMode.DEFINE) return
        mode = LookupMode.DEFINE
        loadDefinition()
    }

    fun showTranslate() {
        if (mode == LookupMode.TRANSLATE) return
        mode = LookupMode.TRANSLATE
        loadTranslation()
    }

    fun onDefinitionLanguageChosen(language: String?) {
        definitionPreferences?.save(language)
        definitionLanguage = resolveDefinitionLanguage()
        loadDefinition()
    }

    fun onTranslationSourceChosen(language: String?) {
        if (bookId.isBlank()) return
        if (language.isNullOrBlank()) {
            translationPreferences?.clearBookSource(bookId)
        } else {
            translationPreferences?.saveBookSource(bookId, language)
        }
        loadTranslation()
    }

    fun onTranslationTargetChosen(language: String?) {
        val store = translationPreferences ?: return
        store.save(store.load().copy(targetLanguage = language))
        loadTranslation()
    }

    fun saveToDictionary() {
        val repo = dictionaryRepository ?: return
        val word = sourceText.trim().takeIf { it.isNotBlank() } ?: return
        val userId = activeUserProvider.currentUserId() ?: return
        val definition =
            (definitionPanelState as? DefinitionPanelState.Result)
                ?.result
                ?.definitions
                ?.joinToString("\n") { it.text }
                ?.takeIf { it.isNotBlank() }
        val translation =
            (translationPanelState as? TranslationPanelState.Result)
                ?.translated
                ?.takeIf { it.isNotBlank() }
        scope.launch {
            if (repo.exists(word, userId)) {
                onMessage(appContext.getString(R.string.dictionary_duplicate, word))
            } else {
                val result =
                    repo.save(
                        word = word,
                        userId = userId,
                        definition = definition,
                        sourceBookId = bookId.takeIf { it.isNotBlank() },
                        sourceBookTitle = bookTitle.takeIf { it.isNotBlank() },
                        sourceBookAuthor = bookAuthor,
                        translation = translation,
                    )
                result.fold(
                    onSuccess = { onMessage(appContext.getString(R.string.dictionary_added, word)) },
                    onFailure = { error ->
                        onMessage(error.message ?: appContext.getString(R.string.dictionary_snackbar_save_failed))
                    },
                )
            }
        }
    }

    private fun resolveDefinitionLanguage(): String =
        definitionPreferences?.resolve(DefinitionPreferences.appLocaleLanguage())
            ?: DefinitionPreferences.DEFAULT_LANGUAGE

    private fun loadDefinition() {
        val text = sourceText.trim()
        val wordLanguage = WordLanguage.fromOptional(bookLanguage)
        definitionLanguage = resolveDefinitionLanguage()
        if (!DefinableSelection.isDefinable(text)) {
            inFlight?.cancel()
            inFlight = null
            definitionPanelState =
                DefinitionPanelState.Empty(
                    word = text,
                    wordLanguage = wordLanguage.wordLanguage,
                    wordLanguageKnown = wordLanguage.known,
                )
            return
        }
        definitionPanelState =
            DefinitionPanelState.Loading(
                wordLanguage = wordLanguage.wordLanguage,
                wordLanguageKnown = wordLanguage.known,
            )
        val repo = definitionRepository
        if (repo == null) {
            definitionPanelState =
                DefinitionPanelState.Failure(
                    message = appContext.getString(R.string.definition_service_failed),
                    wordLanguage = wordLanguage.wordLanguage,
                    wordLanguageKnown = wordLanguage.known,
                )
            return
        }
        inFlight?.cancel()
        inFlight =
            scope.launch {
                val request =
                    DefinitionRequest(
                        word = text,
                        readerLanguage = definitionLanguage,
                        wordLanguage = wordLanguage,
                    )
                definitionPanelState = repo.define(request).toPanelState()
            }
    }

    private fun loadTranslation() {
        val text = sourceText.trim()
        if (text.isBlank()) return
        val target = DeviceLocale.languageTag(DeviceLocale.deviceLocales(appContext))
        val settings = translationPreferences?.load() ?: TranslationSettings()
        val resolution =
            TranslationPolicy.resolveLanguageResolution(
                settings = settings,
                bookLanguage = bookLanguage,
                systemLanguage = target,
                selectedText = text,
                bookSourceLanguage = translationPreferences?.bookSource(bookId),
            )
        val resolved = resolution.pair
        if (resolved == null) {
            inFlight?.cancel()
            inFlight = null
            translationPanelState =
                TranslationPanelState.NoTranslation(
                    reason = resolution.reason ?: NoTranslationReason.UNKNOWN_SOURCE,
                    languages = TranslationLanguageSelection.EMPTY,
                )
            return
        }
        val languages =
            TranslationLanguageSelection(
                pair = resolved,
                sourceOrigin = resolution.sourceOrigin,
            )
        if (!TranslationPolicy.isWorthTranslating(text)) {
            inFlight?.cancel()
            inFlight = null
            translationPanelState =
                TranslationPanelState.NoTranslation(
                    reason = NoTranslationReason.INVALID_SOURCE,
                    languages = languages,
                )
            return
        }
        translationPanelState = TranslationPanelState.Loading(languages)
        val repo = translationRepository
        if (repo == null) {
            translationPanelState =
                TranslationPanelState.Error(
                    message = appContext.getString(R.string.definition_service_failed),
                    languages = languages,
                )
            return
        }
        inFlight?.cancel()
        inFlight =
            scope.launch {
                translationPanelState =
                    when (val outcome = repo.translate(text, resolved.source, resolved.target)) {
                        is TranslationOutcome.Translated ->
                            TranslationPanelState.Result(
                                translated = outcome.text,
                                languages = languages,
                                savedOffline = outcome.savedOffline,
                            )
                        TranslationOutcome.NoTranslation ->
                            TranslationPanelState.NoTranslation(
                                reason = NoTranslationReason.UNKNOWN_SOURCE,
                                languages = languages,
                            )
                        TranslationOutcome.Offline -> TranslationPanelState.Offline(languages)
                        is TranslationOutcome.Error ->
                            TranslationPanelState.Error(message = outcome.message, languages = languages)
                    }
            }
    }
}

private fun DefinitionResult.toPanelState(): DefinitionPanelState {
    val currentFailure = failure
    return when {
        currentFailure?.code == DefinitionErrorCode.NETWORK ->
            DefinitionPanelState.Offline(
                wordLanguage = wordLanguage,
                wordLanguageKnown = wordLanguageKnown,
            )
        currentFailure != null ->
            DefinitionPanelState.Failure(
                message = currentFailure.message,
                wordLanguage = wordLanguage,
                wordLanguageKnown = wordLanguageKnown,
            )
        definitions.isNotEmpty() ->
            DefinitionPanelState.Result(
                result = this,
                wordLanguage = wordLanguage,
                wordLanguageKnown = wordLanguageKnown,
            )
        else ->
            DefinitionPanelState.Empty(
                word = word,
                wordLanguage = wordLanguage,
                wordLanguageKnown = wordLanguageKnown,
            )
    }
}
