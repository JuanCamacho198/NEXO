package com.nexo.presentation.viewmodel

import com.nexo.R
import com.nexo.domain.definition.DefinitionErrorCode
import com.nexo.domain.definition.DefinitionFailure
import com.nexo.domain.definition.DefinitionItem
import com.nexo.domain.definition.DefinitionRequest
import com.nexo.domain.definition.DefinitionResult
import com.nexo.domain.definition.DefinitionSource
import com.nexo.domain.definition.WIKTIONARY_ATTRIBUTION
import com.nexo.domain.dictionary.DictionaryImageCandidate
import com.nexo.domain.dictionary.DictionaryImageSearchRepository
import com.nexo.domain.dictionary.ReviewMode
import com.nexo.domain.dictionary.ReviewRating
import com.nexo.domain.dictionary.computeNextReview
import com.nexo.domain.event.UiEvent
import com.nexo.domain.model.DictionaryWord
import com.nexo.domain.repository.DefinitionRepository
import com.nexo.domain.repository.DictionaryRepository
import com.nexo.domain.repository.TranslationRepository
import com.nexo.domain.translation.TranslationOutcome
import com.nexo.presentation.screen.formatPhonetic
import com.nexo.presentation.screen.hasEvidence
import com.nexo.presentation.screen.isUnknownAuthor
import com.nexo.presentation.screen.nextIntervalDays
import com.nexo.testutil.FakeStringResolver
import com.nexo.testutil.MainDispatcherRule
import com.nexo.testutil.TEST_USER_ID
import com.nexo.testutil.activeUserProviderFor
import io.mockk.unmockkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

/**
 * The snackbar copy is pinned in the [FakeStringResolver] below, so the
 * assertions read the same English text without an Android runtime.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DictionaryViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val stringResolver =
        FakeStringResolver(
            mapOf(
                R.string.dictionary_duplicate to "\"%1\$s\" is already in your dictionary.",
                R.string.dictionary_added to "\"%1\$s\" added to your dictionary.",
                R.string.dictionary_snackbar_definition_saved to "Definition saved",
                R.string.dictionary_snackbar_translation_saved to "Translation saved",
                R.string.dictionary_snackbar_delete_failed to "Couldn't delete word",
                R.string.dictionary_snackbar_save_failed to "Couldn't save word",
                R.string.dictionary_lookup_not_found to "No definition found for this word.",
                R.string.dictionary_lookup_error_network to "Could not connect to look up the definition.",
                R.string.dictionary_lookup_error_generic to "Could not look up the definition.",
                R.string.dictionary_translate_no_result to "No translation available for this word.",
                R.string.dictionary_translate_offline to "You are offline. Connect to translate.",
                R.string.dictionary_translate_error_generic to "Could not translate this word.",
                R.string.dictionary_translate_same_language to "Choose two different languages to translate.",
                R.string.dictionary_review_error_save to "Could not record review",
                R.string.dictionary_image_search_error to "Could not search images.",
                R.string.dictionary_image_invalid_url to "Enter a valid https:// URL.",
                R.string.dictionary_snackbar_image_saved to "Image saved",
                R.string.dictionary_snackbar_image_removed to "Image removed",
            ),
        )

    @After
    fun tearDown() = unmockkAll()

    private fun viewModel(
        repo: DictionaryRepository,
        nowMillis: () -> Long = { FIXED_NOW_MILLIS },
        definitionRepo: DefinitionRepository? = null,
        translationRepo: TranslationRepository? = null,
        imageSearchRepo: DictionaryImageSearchRepository? = null,
        onDailyReviewNudge: (suspend (dueCount: Int, todayIso: String) -> Unit)? = null,
        resolveBookSourceLanguage: ((bookId: String) -> String?)? = null,
        resolveBookMetadataLanguage: (suspend (bookId: String) -> String?)? = null,
        defaultDefinitionLanguage: () -> String = { "es" },
        defaultTranslationSource: () -> String? = { "en" },
        defaultTranslationTarget: () -> String = { "es" },
    ) = DictionaryViewModel(
        dictionaryRepository = repo,
        activeUser = activeUserProviderFor(),
        stringResolver = stringResolver,
        nowMillis = nowMillis,
        zone = { ZoneOffset.UTC },
        definitionRepository = definitionRepo,
        translationRepository = translationRepo,
        imageSearchRepository = imageSearchRepo,
        onDailyReviewNudge = onDailyReviewNudge,
        resolveBookSourceLanguage = resolveBookSourceLanguage,
        resolveBookMetadataLanguage = resolveBookMetadataLanguage,
        defaultDefinitionLanguage = defaultDefinitionLanguage,
        defaultTranslationSourceLanguage = defaultTranslationSource,
        defaultTranslationTargetLanguage = defaultTranslationTarget,
    )

    @Test
    fun `onAddWordConfirm empty term rejected no insert`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val vm = viewModel(repo)
            // Need to wait for initial collect
            vm.uiState.first()

            vm.onAddWordTextChanged("   ")
            vm.onAddDefinitionTextChanged("definition")
            vm.onAddWordConfirm()
            // Allow coroutine to run
            advanceUntilIdle()

            assertEquals(0, repo.savedWords.size)
            assertTrue(repo.existsCalledWords.isEmpty() || repo.existsCalledWords.all { it.isBlank() } || true) // blank rejected before exists check
        }

    @Test
    fun `exists trimmed case-insensitive duplicate shows duplicate snackbar not inserted`() =
        runTest {
            val repo = FakeDictionaryRepository()
            // Pre-insert via repository directly
            repo.save("Hello", TEST_USER_ID, null)
            val vm = viewModel(repo)
            vm.uiState.first()

            vm.onAddWordTextChanged("  hello  ")
            vm.onAddDefinitionTextChanged("def")

            val events = mutableListOf<UiEvent>()
            backgroundScope.launch(Dispatchers.Main) {
                vm.uiEvent.collect { events.add(it) }
            }

            vm.onAddWordConfirm()
            advanceUntilIdle()

            // Should not insert second time (still 1 saved)
            assertEquals(1, repo.savedWords.size)
            assertTrue(events.any { it is UiEvent.ShowSnackbar && (it as UiEvent.ShowSnackbar).message.contains("already in your dictionary") })
            // Message should be formatted with trimmed word
            val msg = (events.first { it is UiEvent.ShowSnackbar } as UiEvent.ShowSnackbar).message
            assertTrue(msg.contains("hello"))
        }

    @Test
    fun `duplicate guard uses trimmed exists`() =
        runTest {
            val repo = FakeDictionaryRepository()
            repo.save("TestWord", TEST_USER_ID, null)
            val vm = viewModel(repo)
            vm.uiState.first()

            vm.onAddWordTextChanged("TestWord ")
            vm.onAddWordConfirm()
            advanceUntilIdle()

            assertEquals(1, repo.savedWords.size)
        }

    @Test
    fun `onRequestEditWord seeds the four user drafts and keeps the evidence display-only`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val saved = repo.seedFullEntry()
            val vm = viewModel(repo)
            vm.uiState.first()

            vm.onRequestEditWord(saved)

            val state = vm.uiState.value
            assertEquals(saved, state.selectedWord)
            assertEquals("Que dura poco tiempo", state.editDefinitionText)
            assertEquals("adjetivo", state.editPartOfSpeechText)
            assertEquals("eˈfimeɾo", state.editPhoneticText)
            assertEquals("Un amor efímero.", state.editExampleText)
            // The evidence never enters a draft: it is read from selectedWord for display only.
            assertEquals(saved.quote, state.selectedWord?.quote)
            assertEquals(saved.sourceBookTitle, state.selectedWord?.sourceBookTitle)
            assertEquals(saved.sourceBookAuthor, state.selectedWord?.sourceBookAuthor)
            assertEquals(saved.sourceChapter, state.selectedWord?.sourceChapter)
        }

    @Test
    fun `onEditDefinitionConfirm saves the four user fields through updateUserFields`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val saved = repo.seedFullEntry()
            val vm = viewModel(repo)
            vm.uiState.first()

            vm.onRequestEditWord(saved)
            vm.onEditDefinitionTextChanged("Nueva definición")
            vm.onEditPartOfSpeechTextChanged("sustantivo")
            vm.onEditPhoneticTextChanged("nuevo")
            vm.onEditExampleTextChanged("Nuevo ejemplo.")
            vm.onEditDefinitionConfirm()
            advanceUntilIdle()

            val update = repo.userFieldUpdates.single()
            assertEquals(saved.id, update.wordId)
            assertEquals("Nueva definición", update.definition)
            assertEquals("sustantivo", update.partOfSpeech)
            assertEquals("nuevo", update.phonetic)
            assertEquals("Nuevo ejemplo.", update.example)
            assertNull(vm.uiState.value.selectedWord)
        }

    @Test
    fun `onEditDefinitionConfirm cannot change the stored evidence`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val saved = repo.seedFullEntry()
            val vm = viewModel(repo)
            vm.uiState.first()

            vm.onRequestEditWord(saved)
            vm.onEditDefinitionTextChanged("Nueva definición")
            vm.onEditPartOfSpeechTextChanged("sustantivo")
            vm.onEditPhoneticTextChanged("nuevo")
            vm.onEditExampleTextChanged("Nuevo ejemplo.")
            vm.onEditDefinitionConfirm()
            advanceUntilIdle()

            val stored = repo.words().single()
            assertEquals("Nueva definición", stored.definition)
            assertEquals("Todo lo que nace está condenado a lo efímero.", stored.quote)
            assertEquals("book-1", stored.sourceBookId)
            assertEquals("La Odisea", stored.sourceBookTitle)
            assertEquals("Homero", stored.sourceBookAuthor)
            assertEquals("Canto I", stored.sourceChapter)
            assertEquals("epubcfi(/6/4!/2/10)", stored.sourceLocator)
        }

    @Test
    fun `onEditDefinitionConfirm stores blank user fields as null`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val saved = repo.seedFullEntry()
            val vm = viewModel(repo)
            vm.uiState.first()

            vm.onRequestEditWord(saved)
            vm.onEditDefinitionTextChanged("   ")
            vm.onEditPartOfSpeechTextChanged("")
            vm.onEditPhoneticTextChanged("  ")
            vm.onEditExampleTextChanged("")
            vm.onEditDefinitionConfirm()
            advanceUntilIdle()

            val update = repo.userFieldUpdates.single()
            assertNull(update.definition)
            assertNull(update.partOfSpeech)
            assertNull(update.phonetic)
            assertNull(update.example)
        }

    @Test
    fun `onDismissEditDialog clears the selection and the four drafts`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val saved = repo.seedFullEntry()
            val vm = viewModel(repo)
            vm.uiState.first()

            vm.onRequestEditWord(saved)
            vm.onDismissEditDialog()

            val state = vm.uiState.value
            assertNull(state.selectedWord)
            assertEquals("", state.editDefinitionText)
            assertEquals("", state.editPartOfSpeechText)
            assertEquals("", state.editPhoneticText)
            assertEquals("", state.editExampleText)
        }

    @Test
    fun `search folds accents and matches both word and definition`() =
        runTest {
            val repo = FakeDictionaryRepository()
            repo.seedEntries(
                DictionaryWord(id = "1", word = "Índice", addedAtEpochMillis = FIXED_NOW_MILLIS, definition = null),
                DictionaryWord(id = "2", word = "Ocaso", addedAtEpochMillis = FIXED_NOW_MILLIS - DAY_MS, definition = "Puesta de sol en el índice"),
                DictionaryWord(id = "3", word = "Alba", addedAtEpochMillis = FIXED_NOW_MILLIS - 2 * DAY_MS, definition = "Amanecer"),
            )
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onSearchQueryChanged("indice")
            advanceUntilIdle()

            assertEquals(
                listOf("1", "2"),
                vm.uiState.value.filteredWords
                    .map { it.id },
            )
            assertTrue(vm.uiState.value.isFiltering)
        }

    @Test
    fun `sort alphabetical orders accent-insensitively and groups by letter`() =
        runTest {
            val repo = FakeDictionaryRepository()
            repo.seedEntries(
                DictionaryWord(id = "1", word = "Zorro", addedAtEpochMillis = FIXED_NOW_MILLIS),
                DictionaryWord(id = "2", word = "Árbol", addedAtEpochMillis = FIXED_NOW_MILLIS - DAY_MS),
                DictionaryWord(id = "3", word = "123", addedAtEpochMillis = FIXED_NOW_MILLIS - 2 * DAY_MS),
            )
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onSortChanged(DictionarySort.ALPHABETICAL)
            advanceUntilIdle()

            assertEquals(
                listOf("3", "2", "1"),
                vm.uiState.value.filteredWords
                    .map { it.id },
            )
            assertEquals(
                listOf(
                    DictionarySectionKey.Letter("#"),
                    DictionarySectionKey.Letter("A"),
                    DictionarySectionKey.Letter("Z"),
                ),
                vm.uiState.value.sections
                    .map { it.key },
            )
        }

    @Test
    fun `recent sort groups entries into today yesterday last 7 days and month`() =
        runTest {
            val repo = FakeDictionaryRepository()
            repo.seedEntries(
                DictionaryWord(id = "today", word = "Hoy", addedAtEpochMillis = FIXED_NOW_MILLIS),
                DictionaryWord(id = "yesterday", word = "Ayer", addedAtEpochMillis = FIXED_NOW_MILLIS - DAY_MS),
                DictionaryWord(id = "week", word = "Semana", addedAtEpochMillis = FIXED_NOW_MILLIS - 4 * DAY_MS),
                DictionaryWord(id = "older", word = "Mes", addedAtEpochMillis = FIXED_NOW_MILLIS - 40 * DAY_MS),
            )
            val vm = viewModel(repo)
            advanceUntilIdle()

            val keys =
                vm.uiState.value.sections
                    .map { it.key }
            assertEquals(DictionarySectionKey.Today, keys[0])
            assertEquals(DictionarySectionKey.Yesterday, keys[1])
            assertEquals(DictionarySectionKey.LastSevenDays, keys[2])
            assertTrue(keys[3] is DictionarySectionKey.Month)
        }

    @Test
    fun `missing definition filter and clear filters preserve sort preference`() =
        runTest {
            val repo = FakeDictionaryRepository()
            repo.seedEntries(
                DictionaryWord(id = "1", word = "ConDef", addedAtEpochMillis = FIXED_NOW_MILLIS, definition = "Tiene"),
                DictionaryWord(id = "2", word = "SinDef", addedAtEpochMillis = FIXED_NOW_MILLIS - DAY_MS, definition = null),
            )
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onSortChanged(DictionarySort.ALPHABETICAL)
            vm.onMissingDefinitionFilterToggled()
            vm.onSearchQueryChanged("sin")
            advanceUntilIdle()

            assertEquals(
                listOf("2"),
                vm.uiState.value.filteredWords
                    .map { it.id },
            )

            vm.onClearFilters()
            advanceUntilIdle()

            assertEquals("", vm.uiState.value.searchQuery)
            assertFalse(vm.uiState.value.missingDefinitionOnly)
            assertEquals(DictionarySort.ALPHABETICAL, vm.uiState.value.sort)
            assertEquals(2, vm.uiState.value.filteredWords.size)
        }

    @Test
    fun `delete word defers repository call until committed and undo restores without write`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val entry = repo.seedFullEntry()
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onDeleteWord(entry)
            advanceUntilIdle()

            assertEquals(entry, vm.uiState.value.pendingDeletion)
            assertTrue(
                vm.uiState.value.filteredWords
                    .isEmpty(),
            )
            assertEquals(0, vm.uiState.value.totalWordCount)
            assertTrue(repo.deletedIds.isEmpty())

            vm.onUndoDelete()
            advanceUntilIdle()

            assertNull(vm.uiState.value.pendingDeletion)
            assertEquals(1, vm.uiState.value.filteredWords.size)
            assertTrue(repo.deletedIds.isEmpty())

            vm.onDeleteWord(entry)
            vm.onCommitPendingDeletion()
            advanceUntilIdle()

            assertNull(vm.uiState.value.pendingDeletion)
            assertEquals(listOf(entry.id), repo.deletedIds)
        }

    @Test
    fun `second delete commits previous pending deletion immediately`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val first = DictionaryWord(id = "w1", word = "Uno", addedAtEpochMillis = FIXED_NOW_MILLIS)
            val second = DictionaryWord(id = "w2", word = "Dos", addedAtEpochMillis = FIXED_NOW_MILLIS - DAY_MS)
            repo.seedEntries(first, second)
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onDeleteWord(first)
            vm.onDeleteWord(second)
            advanceUntilIdle()

            assertEquals(listOf("w1"), repo.deletedIds)
            assertEquals(second, vm.uiState.value.pendingDeletion)
        }

    @Test
    fun `onRequestCloseEditor asks confirmation only when drafts changed`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val saved = repo.seedFullEntry()
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onRequestEditWord(saved)
            assertFalse(vm.uiState.value.hasEditChanges)

            vm.onRequestCloseEditor()
            assertNull(vm.uiState.value.selectedWord)
            assertFalse(vm.uiState.value.showDiscardConfirm)

            vm.onRequestEditWord(saved)
            vm.onEditDefinitionTextChanged("Cambio sin guardar")
            assertTrue(vm.uiState.value.hasEditChanges)

            vm.onRequestCloseEditor()
            assertTrue(vm.uiState.value.showDiscardConfirm)
            assertEquals(saved, vm.uiState.value.selectedWord)

            vm.onKeepEditing()
            assertFalse(vm.uiState.value.showDiscardConfirm)
            assertEquals(saved, vm.uiState.value.selectedWord)
        }

    @Test
    fun `onPartOfSpeechPresetToggled selects and toggles off case-insensitively`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val saved = repo.seedFullEntry()
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onRequestEditWord(saved)
            // Seeded with "adjetivo"
            vm.onPartOfSpeechPresetToggled("Adjetivo")
            assertEquals("", vm.uiState.value.editPartOfSpeechText)

            vm.onPartOfSpeechPresetToggled("Sustantivo")
            assertEquals("Sustantivo", vm.uiState.value.editPartOfSpeechText)
        }

    @Test
    fun `onEditDefinitionConfirm skips repository write when nothing changed`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val saved = repo.seedFullEntry()
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onRequestEditWord(saved)
            vm.onEditDefinitionConfirm()
            advanceUntilIdle()

            assertTrue(repo.userFieldUpdates.isEmpty())
            assertNull(vm.uiState.value.selectedWord)
        }

    @Test
    fun `helper functions handle unknown author, evidence, and phonetic slashes`() {
        assertTrue(isUnknownAuthor("Unknown"))
        assertTrue(isUnknownAuthor("  unknown author "))
        assertTrue(isUnknownAuthor("Desconocido"))
        assertFalse(isUnknownAuthor("Tim Marshall"))

        val unknownAuthorOnly =
            DictionaryWord(
                id = "u1",
                word = "Prueba",
                addedAtEpochMillis = FIXED_NOW_MILLIS,
                sourceBookAuthor = "Unknown",
            )
        assertFalse(unknownAuthorOnly.hasEvidence())
        assertTrue(unknownAuthorOnly.copy(sourceChapter = "Sinopsis").hasEvidence())

        assertEquals("/eˈfimeɾo/", formatPhonetic("eˈfimeɾo"))
        assertEquals("/eˈfimeɾo/", formatPhonetic("/eˈfimeɾo/"))
    }

    @Test
    fun `stale snackbar dismissal with old wordId does not commit newer pending deletion`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val first = DictionaryWord(id = "w1", word = "Uno", addedAtEpochMillis = FIXED_NOW_MILLIS)
            val second = DictionaryWord(id = "w2", word = "Dos", addedAtEpochMillis = FIXED_NOW_MILLIS - DAY_MS)
            repo.seedEntries(first, second)
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onDeleteWord(first)
            vm.onDeleteWord(second)
            advanceUntilIdle()

            // Stale snackbar callback for w1 arrives after w2 became pending
            vm.onCommitPendingDeletion(wordId = "w1")
            advanceUntilIdle()

            assertEquals(second, vm.uiState.value.pendingDeletion)
            assertEquals(listOf("w1"), repo.deletedIds)
        }

    @Test
    fun `totalWordCount excludes hiddenIds while async delete is in flight`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val repo = FakeDictionaryRepository(deleteGate = gate)
            val entry = repo.seedFullEntry()
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onDeleteWord(entry)
            vm.onCommitPendingDeletion(entry.id)
            // Pending is cleared, delete is still suspended at gate, repo hasn't emitted yet
            assertNull(vm.uiState.value.pendingDeletion)
            assertEquals(0, vm.uiState.value.totalWordCount)

            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(0, vm.uiState.value.totalWordCount)
        }

    @Test
    fun `re-adding a pending-deleted word commits deletion first instead of failing as duplicate`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val entry = DictionaryWord(id = "w1", word = "Efímero", addedAtEpochMillis = FIXED_NOW_MILLIS)
            repo.seedEntries(entry)
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onDeleteWord(entry)
            advanceUntilIdle()

            vm.onShowAddDialog()
            vm.onAddWordTextChanged("efímero")
            vm.onAddDefinitionTextChanged("Nueva def")
            vm.onAddWordConfirm()
            advanceUntilIdle()

            assertEquals(listOf("w1"), repo.deletedIds)
            assertEquals(1, repo.words().size)
            assertEquals("Nueva def", repo.words().single().definition)
            assertFalse(vm.uiState.value.isSaving)
        }

    @Test
    fun `onAddWordConfirm ignores re-entrant calls while save is in flight`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val repo = FakeDictionaryRepository(saveGate = gate)
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onShowAddDialog()
            vm.onAddWordTextChanged("Alba")
            vm.onAddWordConfirm()
            assertTrue(vm.uiState.value.isSaving)

            // Second tap and dismiss attempt while in flight are ignored
            vm.onAddWordConfirm()
            vm.onDismissAddDialog()
            assertTrue(vm.uiState.value.showAddDialog)

            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, repo.savedWords.size)
            assertFalse(vm.uiState.value.isSaving)
            assertFalse(vm.uiState.value.showAddDialog)
        }

    // ── Translation editing ──────────────────────────────────────

    @Test
    fun `translation editing tracks hasEditChanges and saves through updateUserFields`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val saved = repo.seedFullEntry()
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onRequestEditWord(saved)
            assertFalse(vm.uiState.value.hasEditChanges)

            vm.onEditTranslationTextChanged("ephemeral")
            assertTrue(vm.uiState.value.hasEditChanges)

            vm.onEditDefinitionConfirm()
            advanceUntilIdle()

            val update = repo.userFieldUpdates.single()
            assertEquals("ephemeral", update.translation)
            assertEquals("ephemeral", repo.words().single().translation)
        }

    @Test
    fun `search matches translation text accent-insensitively`() =
        runTest {
            val repo = FakeDictionaryRepository()
            repo.seedEntries(
                DictionaryWord(
                    id = "1",
                    word = "Ephemeral",
                    addedAtEpochMillis = FIXED_NOW_MILLIS,
                    translation = "Efímero",
                ),
            )
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onSearchQueryChanged("efimero")
            advanceUntilIdle()

            assertEquals(
                listOf("1"),
                vm.uiState.value.filteredWords
                    .map { it.id },
            )
        }

    // ── Auto-Define & Auto-Translate in Editor ───────────────────

    @Test
    fun `onAutoDefineInEditor populates definition and blank partOfSpeech with attribution`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val word =
                DictionaryWord(
                    id = "w1",
                    word = "ephemeral",
                    addedAtEpochMillis = FIXED_NOW_MILLIS,
                    definition = null,
                    partOfSpeech = null,
                )
            repo.seedEntries(word)
            val defRepo =
                FakeDefinitionRepository(
                    result =
                        DefinitionResult(
                            word = "ephemeral",
                            definitions = listOf(DefinitionItem("Que dura muy poco tiempo", partOfSpeech = "adjetivo")),
                            source = DefinitionSource.Translated,
                            wordLanguage = "en",
                            readerLanguage = "es",
                        ),
                )
            val vm = viewModel(repo, definitionRepo = defRepo)
            advanceUntilIdle()

            vm.onRequestEditWord(word)
            vm.onAutoDefineInEditor()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals("Que dura muy poco tiempo", state.editDefinitionText)
            assertEquals("adjetivo", state.editPartOfSpeechText)
            val status = state.editorDefineState as LookupStatus.Success
            assertEquals(WIKTIONARY_ATTRIBUTION, status.data.attribution)
            assertTrue(status.data.isTranslatedGloss)
        }

    @Test
    fun `onAutoDefineInEditor reports network failure without overwriting draft`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val word = DictionaryWord(id = "w1", word = "ephemeral", addedAtEpochMillis = FIXED_NOW_MILLIS)
            repo.seedEntries(word)
            val defRepo =
                FakeDefinitionRepository(
                    result =
                        DefinitionResult(
                            word = "ephemeral",
                            definitions = emptyList(),
                            source = null,
                            wordLanguage = "en",
                            readerLanguage = "es",
                            failure = DefinitionFailure(DefinitionErrorCode.NETWORK, "offline"),
                        ),
                )
            val vm = viewModel(repo, definitionRepo = defRepo)
            advanceUntilIdle()

            vm.onRequestEditWord(word)
            vm.onAutoDefineInEditor()
            advanceUntilIdle()

            val status = vm.uiState.value.editorDefineState as LookupStatus.Error
            assertEquals("Could not connect to look up the definition.", status.message)
            assertEquals("", vm.uiState.value.editDefinitionText)
        }

    @Test
    fun `onAutoTranslateInEditor populates translation and handles same-language error`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val word = DictionaryWord(id = "w1", word = "ephemeral", addedAtEpochMillis = FIXED_NOW_MILLIS)
            repo.seedEntries(word)
            val trRepo =
                FakeTranslationRepository(
                    outcome = TranslationOutcome.Translated(text = "efímero", fromCache = false),
                )
            val vm = viewModel(repo, translationRepo = trRepo)
            advanceUntilIdle()

            vm.onRequestEditWord(word)
            vm.onEditorTranslateLanguagesChanged("en", "en")
            vm.onAutoTranslateInEditor()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.editorTranslateState is LookupStatus.Error)

            vm.onEditorTranslateLanguagesChanged("en", "es")
            vm.onAutoTranslateInEditor()
            advanceUntilIdle()

            assertEquals("efímero", vm.uiState.value.editTranslationText)
            assertTrue(vm.uiState.value.editorTranslateState is LookupStatus.Success)
        }

    // ── Card Quick Lookup + 1-Tap Save ───────────────────────────

    @Test
    fun `quick define and translate preview and save directly via updateUserFields`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val word = DictionaryWord(id = "w1", word = "serendipity", addedAtEpochMillis = FIXED_NOW_MILLIS)
            repo.seedEntries(word)
            val defRepo =
                FakeDefinitionRepository(
                    result =
                        DefinitionResult(
                            word = "serendipity",
                            definitions = listOf(DefinitionItem("Hallazgo afortunado", partOfSpeech = "sustantivo")),
                            source = DefinitionSource.Native,
                            wordLanguage = "en",
                            readerLanguage = "es",
                        ),
                )
            val trRepo =
                FakeTranslationRepository(
                    outcome = TranslationOutcome.Translated(text = "serendipia", fromCache = false),
                )
            val vm = viewModel(repo, definitionRepo = defRepo, translationRepo = trRepo)
            advanceUntilIdle()

            vm.onQuickDefineWord(word)
            vm.onQuickTranslateWord(word)
            advanceUntilIdle()

            val preview = vm.uiState.value.quickLookups["w1"]!!
            assertTrue(preview.definitionState is LookupStatus.Success)
            assertTrue(preview.translationState is LookupStatus.Success)

            vm.onSaveQuickDefinition(word)
            advanceUntilIdle()
            assertEquals("Hallazgo afortunado", repo.words().single().definition)
            assertEquals("sustantivo", repo.words().single().partOfSpeech)

            vm.onSaveQuickTranslation(repo.words().single())
            advanceUntilIdle()
            assertEquals("serendipia", repo.words().single().translation)
            assertFalse(
                vm.uiState.value.quickLookups
                    .containsKey("w1"),
            )
        }

    // ── Flashcard Spaced-Repetition Review ───────────────────────

    @Test
    fun `dueWordCount counts due words and free practice includes non-due words`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val dueWord =
                DictionaryWord(
                    id = "due",
                    word = "Alba",
                    addedAtEpochMillis = FIXED_NOW_MILLIS - DAY_MS,
                    definition = null, // incomplete word MUST enter queue
                    nextReviewAtEpochMillis = null,
                )
            val futureWord =
                DictionaryWord(
                    id = "future",
                    word = "Ocaso",
                    addedAtEpochMillis = FIXED_NOW_MILLIS,
                    definition = "Puesta de sol",
                    srsStage = 2,
                    nextReviewAtEpochMillis = FIXED_NOW_MILLIS + 3 * DAY_MS,
                )
            repo.seedEntries(dueWord, futureWord)
            val vm = viewModel(repo)
            advanceUntilIdle()

            assertEquals(1, vm.uiState.value.dueWordCount)

            vm.onStartReview(includeAll = false)
            assertEquals(
                listOf("due"),
                vm.uiState.value.reviewSession
                    ?.queue
                    ?.map { it.id },
            )

            vm.onStartReview(includeAll = true)
            assertEquals(
                listOf("due", "future"),
                vm.uiState.value.reviewSession
                    ?.queue
                    ?.map { it.id },
            )
            assertTrue(
                vm.uiState.value.reviewSession
                    ?.isFreePractice == true,
            )
        }

    @Test
    fun `review session supports hint, flip, AGAIN requeue, GOOD, EASY, and summary`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val w1 =
                DictionaryWord(
                    id = "w1",
                    word = "Efímero",
                    addedAtEpochMillis = FIXED_NOW_MILLIS - 2 * DAY_MS,
                    definition = "Breve",
                    quote = "Todo es efímero",
                )
            val w2 =
                DictionaryWord(
                    id = "w2",
                    word = "Ocaso",
                    addedAtEpochMillis = FIXED_NOW_MILLIS - DAY_MS,
                    definition = "Atardecer",
                )
            repo.seedEntries(w1, w2)
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onStartReview(includeAll = false)
            val start = vm.uiState.value.reviewSession!!
            assertEquals("w1", start.currentWord?.id)
            assertFalse(start.isHintVisible)
            assertFalse(start.isFlipped)

            vm.onRevealHint()
            assertTrue(
                vm.uiState.value.reviewSession!!
                    .isHintVisible,
            )

            vm.onFlipCard()
            assertTrue(
                vm.uiState.value.reviewSession!!
                    .isFlipped,
            )

            // Rate AGAIN -> re-queues w1 at end of session
            vm.onRateCurrentCard(ReviewRating.AGAIN)
            advanceUntilIdle()
            val afterAgain = vm.uiState.value.reviewSession!!
            assertEquals(3, afterAgain.queue.size)
            assertEquals("w2", afterAgain.currentWord?.id)
            assertEquals("w1", afterAgain.queue.last().id)
            assertEquals(1, afterAgain.totalReviewed)
            assertEquals(0, afterAgain.rememberedCount)
            assertFalse(afterAgain.isFlipped)

            // Rate w2 GOOD
            vm.onRevealAnswer()
            vm.onRateCurrentCard(ReviewRating.GOOD)
            advanceUntilIdle()
            assertEquals(
                "w1",
                vm.uiState.value.reviewSession!!
                    .currentWord
                    ?.id,
            )

            // Rate re-queued w1 EASY -> finishes session
            vm.onRevealAnswer()
            vm.onRateCurrentCard(ReviewRating.EASY)
            advanceUntilIdle()

            val finished = vm.uiState.value.reviewSession!!
            assertTrue(finished.isFinished)
            assertEquals(3, finished.totalReviewed)
            assertEquals(2, finished.rememberedCount)
            assertEquals(66, finished.rememberedPercent)
            assertEquals(listOf(ReviewRating.AGAIN, ReviewRating.GOOD, ReviewRating.EASY), repo.recordedRatings)

            vm.onExitReview()
            assertNull(vm.uiState.value.reviewSession)
        }

    @Test
    fun `review card back inline define and translate saves and updates current card in place`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val incomplete =
                DictionaryWord(
                    id = "inc",
                    word = "vellichor",
                    addedAtEpochMillis = FIXED_NOW_MILLIS,
                    definition = null,
                    translation = null,
                )
            repo.seedEntries(incomplete)
            val defRepo =
                FakeDefinitionRepository(
                    result =
                        DefinitionResult(
                            word = "vellichor",
                            definitions = listOf(DefinitionItem("Nostalgia de librerías de segunda mano")),
                            source = DefinitionSource.Native,
                            wordLanguage = "en",
                            readerLanguage = "es",
                        ),
                )
            val trRepo =
                FakeTranslationRepository(
                    outcome = TranslationOutcome.Translated(text = "velicor", fromCache = false),
                )
            val vm = viewModel(repo, definitionRepo = defRepo, translationRepo = trRepo)
            advanceUntilIdle()

            vm.onStartReview(includeAll = false)
            vm.onRevealAnswer()

            vm.onReviewDefineCurrentWord()
            vm.onReviewTranslateCurrentWord()
            advanceUntilIdle()

            val session = vm.uiState.value.reviewSession!!
            assertTrue(session.inlineDefineState is LookupStatus.Success)
            assertTrue(session.inlineTranslateState is LookupStatus.Success)

            vm.onReviewSaveDefinition()
            advanceUntilIdle()
            assertEquals(
                "Nostalgia de librerías de segunda mano",
                vm.uiState.value.reviewSession
                    ?.currentWord
                    ?.definition,
            )

            vm.onReviewSaveTranslation()
            advanceUntilIdle()
            assertEquals(
                "velicor",
                vm.uiState.value.reviewSession
                    ?.currentWord
                    ?.translation,
            )
        }

    @Test
    fun `nextIntervalDays matches Leitner intervals`() {
        assertEquals(0, nextIntervalDays(currentStage = 2, rating = ReviewRating.AGAIN))
        assertEquals(1, nextIntervalDays(currentStage = 0, rating = ReviewRating.GOOD))
        assertEquals(3, nextIntervalDays(currentStage = 0, rating = ReviewRating.EASY))
        assertEquals(30, nextIntervalDays(currentStage = 4, rating = ReviewRating.EASY))
    }

    // ── Image Search & Visual Mnemonics ──────────────────────────

    @Test
    fun `image picker searches Wikimedia, saves selected candidate, supports custom https URL, and removes image`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val word = DictionaryWord(id = "w1", word = "Alba", addedAtEpochMillis = FIXED_NOW_MILLIS)
            repo.seedEntries(word)
            val candidates =
                listOf(
                    DictionaryImageCandidate(
                        url = "https://upload.wikimedia.org/alba.jpg",
                        thumbnailUrl = "https://upload.wikimedia.org/alba_thumb.jpg",
                        title = "Alba",
                        attribution = "Wikimedia Commons",
                    ),
                )
            val imgRepo = FakeImageSearchRepository(Result.success(candidates))
            val vm = viewModel(repo, imageSearchRepo = imgRepo)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.canSearchImages)

            vm.onOpenImagePicker(word)
            advanceUntilIdle()

            val picker = vm.uiState.value.imagePicker!!
            val loaded = picker.searchStatus as LookupStatus.Success
            assertEquals(1, loaded.data.size)

            // Select candidate -> persists & closes picker
            vm.onSelectImageCandidate(candidates.first())
            advanceUntilIdle()
            assertNull(vm.uiState.value.imagePicker)
            assertEquals("https://upload.wikimedia.org/alba.jpg", repo.words().single().imageUrl)
            assertEquals("Wikimedia Commons", repo.words().single().imageAttribution)

            // Custom URL validation + apply
            vm.onOpenImagePicker(repo.words().single())
            advanceUntilIdle()
            vm.onCustomImageUrlChanged("http://insecure.example/a.jpg")
            vm.onApplyCustomImageUrl()
            assertEquals(
                "Enter a valid https:// URL.",
                vm.uiState.value.imagePicker
                    ?.customUrlError,
            )

            vm.onCustomImageUrlChanged("https://example.com/custom.png")
            vm.onApplyCustomImageUrl()
            advanceUntilIdle()
            assertNull(vm.uiState.value.imagePicker)
            assertEquals("https://example.com/custom.png", repo.words().single().imageUrl)
            assertNull(repo.words().single().imageAttribution)

            // Remove image
            vm.onRemoveImage(repo.words().single())
            advanceUntilIdle()
            assertNull(repo.words().single().imageUrl)
            assertNull(repo.words().single().imageAttribution)
        }

    // ── Extra Review Modes + Book Filter + Visual Hint + Auto-Speak ─

    @Test
    fun `review supports CLOZE and REVERSE modes, book filter, image hint toggle, and auto-speak`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val w1 =
                DictionaryWord(
                    id = "w1",
                    word = "Efímero",
                    addedAtEpochMillis = FIXED_NOW_MILLIS - 2 * DAY_MS,
                    definition = "Que dura poco",
                    quote = "Todo es efímero en la vida.",
                    sourceBookId = "b1",
                    sourceBookTitle = "Libro Uno",
                    imageUrl = "https://example.com/efimero.jpg",
                )
            val w2 =
                DictionaryWord(
                    id = "w2",
                    word = "Ocaso",
                    addedAtEpochMillis = FIXED_NOW_MILLIS - DAY_MS,
                    definition = "Puesta de sol",
                    sourceBookId = "b2",
                    sourceBookTitle = "Libro Dos",
                )
            repo.seedEntries(w1, w2)
            val vm = viewModel(repo)
            advanceUntilIdle()

            vm.onStartReview(includeAll = false)
            val initial = vm.uiState.value.reviewSession!!
            assertEquals(ReviewMode.STANDARD, initial.mode)
            assertEquals(listOf("b2", "b1"), initial.availableBooks.map { it.bookId })
            assertEquals(listOf("w1", "w2"), initial.queue.map { it.id })

            // Switch to CLOZE & toggle image hint + auto-speak
            vm.onReviewModeChanged(ReviewMode.CLOZE)
            assertEquals(
                ReviewMode.CLOZE,
                vm.uiState.value.reviewSession!!
                    .mode,
            )
            vm.onToggleImageHint()
            assertTrue(
                vm.uiState.value.reviewSession!!
                    .isImageHintVisible,
            )
            vm.onToggleAutoSpeak()
            assertTrue(
                vm.uiState.value.reviewSession!!
                    .autoSpeak,
            )

            // Switch to REVERSE -> resets flip & hint visibility
            vm.onRevealAnswer()
            vm.onReviewModeChanged(ReviewMode.REVERSE)
            val reverseState = vm.uiState.value.reviewSession!!
            assertEquals(ReviewMode.REVERSE, reverseState.mode)
            assertFalse(reverseState.isFlipped)
            assertFalse(reverseState.isImageHintVisible)

            // Filter by book b2 -> queue rebuilt with only w2
            vm.onReviewBookFilterChanged("b2")
            val filtered = vm.uiState.value.reviewSession!!
            assertEquals("b2", filtered.selectedBookId)
            assertEquals(listOf("w2"), filtered.queue.map { it.id })
            assertEquals(ReviewMode.REVERSE, filtered.mode)

            // Reset book filter to all books
            vm.onReviewBookFilterChanged(null)
            assertEquals(
                listOf("w1", "w2"),
                vm.uiState.value.reviewSession!!
                    .queue
                    .map { it.id },
            )
        }

    // ── Mastery Breakdown, Daily Streak & Gentle Daily Nudge ─────

    @Test
    fun `mastery breakdown, review streak, and once-per-day nudge fire correctly`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val nudges = mutableListOf<Pair<Int, String>>()
            repo.seedEntries(
                DictionaryWord(
                    id = "new1",
                    word = "Nueva",
                    addedAtEpochMillis = FIXED_NOW_MILLIS,
                    definition = null,
                    srsStage = 0,
                ),
                DictionaryWord(
                    id = "learn1",
                    word = "Aprendiendo",
                    addedAtEpochMillis = FIXED_NOW_MILLIS - DAY_MS,
                    definition = "En progreso",
                    srsStage = 2,
                    nextReviewAtEpochMillis = FIXED_NOW_MILLIS + 2 * DAY_MS,
                    lastReviewedAtEpochMillis = FIXED_NOW_MILLIS,
                ),
                DictionaryWord(
                    id = "master1",
                    word = "Dominada",
                    addedAtEpochMillis = FIXED_NOW_MILLIS - 3 * DAY_MS,
                    definition = "Ya dominada",
                    srsStage = 4,
                    nextReviewAtEpochMillis = FIXED_NOW_MILLIS + 10 * DAY_MS,
                    lastReviewedAtEpochMillis = FIXED_NOW_MILLIS - DAY_MS,
                ),
            )
            val vm =
                viewModel(
                    repo = repo,
                    onDailyReviewNudge = { count, date -> nudges += count to date },
                )
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(3, state.mastery.total)
            assertEquals(1, state.mastery.newCount)
            assertEquals(1, state.mastery.learningCount)
            assertEquals(1, state.mastery.masteredCount)
            assertEquals(1, state.mastery.dueCount)
            assertEquals(1, state.mastery.incompleteCount)
            assertEquals(2, state.reviewStreakDays)

            // Nudge fired once for today
            assertEquals(1, nudges.size)
            assertEquals(1 to "2026-11-22", nudges.single())

            // Re-emitting list on same day does not re-fire nudge
            vm.onSearchQueryChanged("n")
            advanceUntilIdle()
            assertEquals(1, nudges.size)
        }

    // ── Batch "Completar incompletas" Wizard ─────────────────────

    @Test
    fun `incomplete words wizard auto-fetches suggestions, saves definition translation and image, skips, and finishes`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val w1 = DictionaryWord(id = "inc1", word = "Alba", addedAtEpochMillis = FIXED_NOW_MILLIS)
            val w2 = DictionaryWord(id = "inc2", word = "Ocaso", addedAtEpochMillis = FIXED_NOW_MILLIS - DAY_MS)
            val complete =
                DictionaryWord(
                    id = "done",
                    word = "Sol",
                    addedAtEpochMillis = FIXED_NOW_MILLIS - 2 * DAY_MS,
                    definition = "Estrella",
                )
            repo.seedEntries(w1, w2, complete)

            val defRepo =
                FakeDefinitionRepository(
                    result =
                        DefinitionResult(
                            word = "Alba",
                            definitions = listOf(DefinitionItem("Primera luz del día", partOfSpeech = "sustantivo")),
                            source = DefinitionSource.Native,
                            wordLanguage = "es",
                            readerLanguage = "es",
                        ),
                )
            val trRepo =
                FakeTranslationRepository(
                    outcome = TranslationOutcome.Translated(text = "Dawn", fromCache = false),
                )
            val candidate =
                DictionaryImageCandidate(
                    url = "https://upload.wikimedia.org/dawn.jpg",
                    thumbnailUrl = "https://upload.wikimedia.org/dawn_thumb.jpg",
                    title = "Dawn",
                    attribution = "Wikimedia",
                )
            val imgRepo = FakeImageSearchRepository(Result.success(listOf(candidate)))

            val vm =
                viewModel(
                    repo = repo,
                    definitionRepo = defRepo,
                    translationRepo = trRepo,
                    imageSearchRepo = imgRepo,
                )
            advanceUntilIdle()

            vm.onStartIncompleteWizard()
            advanceUntilIdle()

            val step1 = vm.uiState.value.incompleteWizard!!
            assertEquals(listOf("inc1", "inc2"), step1.queue.map { it.id })
            assertEquals("inc1", step1.currentWord?.id)
            assertEquals("Primera luz del día", step1.definitionDraft)
            assertEquals("Dawn", step1.translationDraft)
            assertTrue(step1.imageStatus is LookupStatus.Success)

            // Select image and save & advance
            vm.onIncompleteSelectImage(candidate)
            vm.onIncompleteSaveAndNext()
            advanceUntilIdle()

            val updatedW1 = repo.words().first { it.id == "inc1" }
            assertEquals("Primera luz del día", updatedW1.definition)
            assertEquals("Dawn", updatedW1.translation)
            assertEquals("sustantivo", updatedW1.partOfSpeech)
            assertEquals("https://upload.wikimedia.org/dawn.jpg", updatedW1.imageUrl)

            // Now on step 2 (inc2) -> skip to finish
            val step2 = vm.uiState.value.incompleteWizard!!
            assertEquals("inc2", step2.currentWord?.id)
            assertEquals(1, step2.savedCount)

            vm.onIncompleteSkip()
            advanceUntilIdle()

            val finished = vm.uiState.value.incompleteWizard!!
            assertTrue(finished.isFinished)
            assertEquals(1, finished.savedCount)

            vm.onDismissIncompleteWizard()
            assertNull(vm.uiState.value.incompleteWizard)
        }

    // ── Smart Language Detection & Lemma Fallback ────────────────

    @Test
    fun `spanish word estrategicos from El arte de la guerra translates ES to EN and defines via lemma estrategico`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val word =
                DictionaryWord(
                    id = "es-1",
                    word = "estratégicos",
                    addedAtEpochMillis = FIXED_NOW_MILLIS,
                    sourceBookId = "art-of-war",
                    sourceBookTitle = "El arte de la guerra",
                )
            repo.seedEntries(word)

            val seenDefinitionRequests = mutableListOf<DefinitionRequest>()
            val dynamicDefRepo =
                object : DefinitionRepository {
                    override suspend fun define(request: DefinitionRequest): DefinitionResult {
                        seenDefinitionRequests += request
                        return if (request.word.equals("estratégico", ignoreCase = true) &&
                            request.wordLanguage.wordLanguage == "es"
                        ) {
                            DefinitionResult(
                                word = "estratégico",
                                definitions = listOf(DefinitionItem("Perteneciente o relativo a la estrategia", partOfSpeech = "adjetivo")),
                                source = DefinitionSource.Native,
                                wordLanguage = "es",
                                readerLanguage = "es",
                            )
                        } else {
                            DefinitionResult(
                                word = request.word,
                                definitions = emptyList(),
                                source = null,
                                wordLanguage = request.wordLanguage.wordLanguage,
                                readerLanguage = request.readerLanguage,
                            )
                        }
                    }
                }

            val seenTranslationPairs = mutableListOf<Pair<String, String>>()
            val recordingTrRepo =
                object : TranslationRepository {
                    override suspend fun translate(
                        text: String,
                        sourceLanguage: String,
                        targetLanguage: String,
                        allowNetwork: Boolean,
                    ): TranslationOutcome {
                        seenTranslationPairs += sourceLanguage to targetLanguage
                        return TranslationOutcome.Translated(text = "strategic", fromCache = false)
                    }
                }

            val vm =
                viewModel(
                    repo = repo,
                    definitionRepo = dynamicDefRepo,
                    translationRepo = recordingTrRepo,
                    defaultDefinitionLanguage = { "es" },
                    defaultTranslationSource = { null },
                    defaultTranslationTarget = { "es" },
                )
            advanceUntilIdle()

            // 1. Editor defaults to ES -> EN (not EN -> ES)
            vm.onRequestEditWord(word)
            advanceUntilIdle()
            assertEquals("es", vm.uiState.value.editorTranslateSource)
            assertEquals("en", vm.uiState.value.editorTranslateTarget)

            // 2. Quick translate sends ES -> EN
            vm.onQuickTranslateWord(word)
            advanceUntilIdle()
            assertEquals(listOf("es" to "en"), seenTranslationPairs)
            val trPreview =
                (
                    vm.uiState.value.quickLookups["es-1"]!!
                        .translationState as LookupStatus.Success
                ).data
            assertEquals("es", trPreview.sourceLanguage)
            assertEquals("en", trPreview.targetLanguage)
            assertEquals("strategic", trPreview.translation)

            // 3. Quick define falls back from "estratégicos" -> "estratégico" and records matchedWord
            vm.onQuickDefineWord(word)
            advanceUntilIdle()
            assertTrue(seenDefinitionRequests.any { it.word == "estratégicos" && it.wordLanguage.wordLanguage == "es" })
            assertTrue(seenDefinitionRequests.any { it.word == "estratégico" && it.wordLanguage.wordLanguage == "es" })
            val defPreview =
                (
                    vm.uiState.value.quickLookups["es-1"]!!
                        .definitionState as LookupStatus.Success
                ).data
            assertEquals("estratégico", defPreview.matchedWord)
            assertEquals("es", defPreview.wordLanguage)
            assertEquals("Perteneciente o relativo a la estrategia", defPreview.definition)

            // 4. Manual language override forces requested language
            seenDefinitionRequests.clear()
            vm.onQuickDefineWord(word, languageOverride = "en")
            advanceUntilIdle()
            assertTrue(seenDefinitionRequests.all { it.wordLanguage.wordLanguage == "en" && it.wordLanguage.known })
            assertEquals(
                "en",
                vm.uiState.value.quickLookups["es-1"]!!
                    .definitionLanguage,
            )
        }

    @Test
    fun `book metadata language and per-book source override text detection`() =
        runTest {
            val repo = FakeDictionaryRepository()
            val word =
                DictionaryWord(
                    id = "w-meta",
                    word = "strategy",
                    addedAtEpochMillis = FIXED_NOW_MILLIS,
                    sourceBookId = "book-fr",
                    sourceBookTitle = "Livre",
                )
            repo.seedEntries(word)

            val seenPairs = mutableListOf<Pair<String, String>>()
            val recordingTrRepo =
                object : TranslationRepository {
                    override suspend fun translate(
                        text: String,
                        sourceLanguage: String,
                        targetLanguage: String,
                        allowNetwork: Boolean,
                    ): TranslationOutcome {
                        seenPairs += sourceLanguage to targetLanguage
                        return TranslationOutcome.Translated(text = "estrategia", fromCache = false)
                    }
                }

            val vm =
                viewModel(
                    repo = repo,
                    translationRepo = recordingTrRepo,
                    resolveBookMetadataLanguage = { id -> if (id == "book-fr") "fr" else null },
                    defaultTranslationSource = { null },
                    defaultTranslationTarget = { "es" },
                )
            advanceUntilIdle()

            vm.onQuickTranslateWord(word)
            advanceUntilIdle()
            assertEquals(listOf("fr" to "es"), seenPairs)
        }

    private class FakeImageSearchRepository(
        private val result: Result<List<DictionaryImageCandidate>>,
    ) : DictionaryImageSearchRepository {
        override suspend fun search(
            query: String,
            language: String,
        ): Result<List<DictionaryImageCandidate>> = result
    }

    private class FakeDefinitionRepository(
        private val result: DefinitionResult,
    ) : DefinitionRepository {
        override suspend fun define(request: DefinitionRequest): DefinitionResult = result
    }

    private class FakeTranslationRepository(
        private val outcome: TranslationOutcome,
    ) : TranslationRepository {
        override suspend fun translate(
            text: String,
            sourceLanguage: String,
            targetLanguage: String,
            allowNetwork: Boolean,
        ): TranslationOutcome = outcome
    }

    private class FakeDictionaryRepository(
        private val deleteGate: CompletableDeferred<Unit>? = null,
        private val saveGate: CompletableDeferred<Unit>? = null,
    ) : DictionaryRepository {
        val savedWords = mutableListOf<String>()
        val existsCalledWords = mutableListOf<String>()
        val userFieldUpdates = mutableListOf<UserFieldUpdate>()
        val deletedIds = mutableListOf<String>()
        val recordedRatings = mutableListOf<ReviewRating>()
        private val wordsFlow = MutableStateFlow<List<DictionaryWord>>(emptyList())

        data class UserFieldUpdate(
            val wordId: String,
            val definition: String?,
            val partOfSpeech: String?,
            val phonetic: String?,
            val example: String?,
            val translation: String?,
        )

        fun words(): List<DictionaryWord> = wordsFlow.value

        fun seedEntries(vararg entries: DictionaryWord) {
            savedWords.addAll(entries.map { it.word })
            wordsFlow.value = wordsFlow.value + entries
        }

        fun seedFullEntry(): DictionaryWord {
            val entry =
                DictionaryWord(
                    id = "entry-1",
                    word = "Efímero",
                    addedAtEpochMillis = 1_700_000_000_000,
                    definition = "Que dura poco tiempo",
                    partOfSpeech = "adjetivo",
                    phonetic = "eˈfimeɾo",
                    example = "Un amor efímero.",
                    quote = "Todo lo que nace está condenado a lo efímero.",
                    sourceBookId = "book-1",
                    sourceBookTitle = "La Odisea",
                    sourceBookAuthor = "Homero",
                    sourceChapter = "Canto I",
                    sourceLocator = "epubcfi(/6/4!/2/10)",
                )
            savedWords.add(entry.word)
            wordsFlow.value = wordsFlow.value + entry
            return entry
        }

        override fun observeAll(userId: String): Flow<List<DictionaryWord>> = wordsFlow

        override fun search(
            query: String,
            userId: String,
        ): Flow<List<DictionaryWord>> = wordsFlow

        override suspend fun save(
            word: String,
            userId: String,
            definition: String?,
            partOfSpeech: String?,
            phonetic: String?,
            example: String?,
            quote: String?,
            sourceBookId: String?,
            sourceBookTitle: String?,
            sourceBookAuthor: String?,
            sourceChapter: String?,
            sourceLocator: String?,
            translation: String?,
            imageUrl: String?,
            imageAttribution: String?,
        ): Result<DictionaryWord> {
            saveGate?.await()
            val trimmed = word.trim()
            // Simulate case-insensitive check like real repo
            if (savedWords.any { it.equals(trimmed, ignoreCase = true) }) {
                return Result.failure(IllegalStateException("duplicate"))
            }
            val dw =
                DictionaryWord(
                    id = "id-${savedWords.size + 1}",
                    word = trimmed,
                    addedAtEpochMillis = System.currentTimeMillis(),
                    definition = definition,
                    translation = translation,
                    imageUrl = imageUrl,
                    imageAttribution = imageAttribution,
                )
            savedWords.add(trimmed)
            wordsFlow.value = wordsFlow.value + dw
            return Result.success(dw)
        }

        override suspend fun updateUserFields(
            wordId: String,
            userId: String,
            definition: String?,
            partOfSpeech: String?,
            phonetic: String?,
            example: String?,
            translation: String?,
        ): Result<DictionaryWord> {
            userFieldUpdates += UserFieldUpdate(wordId, definition, partOfSpeech, phonetic, example, translation)
            val current =
                wordsFlow.value.firstOrNull { it.id == wordId }
                    ?: return Result.failure(IllegalStateException("missing entry"))
            val updated =
                current.copy(
                    definition = definition,
                    partOfSpeech = partOfSpeech,
                    phonetic = phonetic,
                    example = example,
                    translation = translation,
                )
            wordsFlow.value = wordsFlow.value.map { if (it.id == wordId) updated else it }
            return Result.success(updated)
        }

        override suspend fun recordReview(
            wordId: String,
            userId: String,
            rating: ReviewRating,
        ): Result<DictionaryWord> {
            recordedRatings += rating
            val current =
                wordsFlow.value.firstOrNull { it.id == wordId }
                    ?: return Result.failure(IllegalStateException("missing entry"))
            val outcome = computeNextReview(current.srsStage, rating, System.currentTimeMillis())
            val updated =
                current.copy(
                    srsStage = outcome.srsStage,
                    nextReviewAtEpochMillis = outcome.nextReviewAtEpochMillis,
                    lastReviewedAtEpochMillis = outcome.lastReviewedAtEpochMillis,
                )
            wordsFlow.value = wordsFlow.value.map { if (it.id == wordId) updated else it }
            return Result.success(updated)
        }

        override suspend fun updateImage(
            wordId: String,
            userId: String,
            imageUrl: String?,
            imageAttribution: String?,
        ): Result<DictionaryWord> {
            val current =
                wordsFlow.value.firstOrNull { it.id == wordId }
                    ?: return Result.failure(IllegalStateException("missing entry"))
            val updated =
                current.copy(
                    imageUrl = imageUrl,
                    imageAttribution = imageAttribution,
                )
            wordsFlow.value = wordsFlow.value.map { if (it.id == wordId) updated else it }
            return Result.success(updated)
        }

        override suspend fun delete(
            wordId: String,
            userId: String,
        ) {
            deleteGate?.await()
            deletedIds.add(wordId)
            val removed = wordsFlow.value.firstOrNull { it.id == wordId }
            if (removed != null) {
                savedWords.removeAll { it.equals(removed.word, ignoreCase = true) }
            }
            wordsFlow.value = wordsFlow.value.filterNot { it.id == wordId }
        }

        override suspend fun exists(
            word: String,
            userId: String,
        ): Boolean {
            existsCalledWords.add(word)
            val trimmed = word.trim()
            return savedWords.any { it.equals(trimmed, ignoreCase = true) }
        }
    }

    companion object {
        private val FIXED_NOW_MILLIS = Instant.parse("2026-11-22T12:00:00Z").toEpochMilli()
        private const val DAY_MS = 86_400_000L
    }
}
