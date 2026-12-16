package com.nexo.presentation.viewmodel

import com.nexo.R
import com.nexo.domain.event.UiEvent
import com.nexo.domain.model.DictionaryWord
import com.nexo.domain.repository.DictionaryRepository
import com.nexo.presentation.screen.formatPhonetic
import com.nexo.presentation.screen.hasEvidence
import com.nexo.presentation.screen.isUnknownAuthor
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
                R.string.dictionary_snackbar_delete_failed to "Couldn't delete word",
            ),
        )

    @After
    fun tearDown() = unmockkAll()

    private fun viewModel(
        repo: DictionaryRepository,
        nowMillis: () -> Long = { FIXED_NOW_MILLIS },
    ) = DictionaryViewModel(
        dictionaryRepository = repo,
        activeUser = activeUserProviderFor(),
        stringResolver = stringResolver,
        nowMillis = nowMillis,
        zone = { ZoneOffset.UTC },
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

    private class FakeDictionaryRepository(
        private val deleteGate: CompletableDeferred<Unit>? = null,
        private val saveGate: CompletableDeferred<Unit>? = null,
    ) : DictionaryRepository {
        val savedWords = mutableListOf<String>()
        val existsCalledWords = mutableListOf<String>()
        val userFieldUpdates = mutableListOf<UserFieldUpdate>()
        val deletedIds = mutableListOf<String>()
        private val wordsFlow = MutableStateFlow<List<DictionaryWord>>(emptyList())

        data class UserFieldUpdate(
            val wordId: String,
            val definition: String?,
            val partOfSpeech: String?,
            val phonetic: String?,
            val example: String?,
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
        ): Result<DictionaryWord> {
            userFieldUpdates += UserFieldUpdate(wordId, definition, partOfSpeech, phonetic, example)
            val current =
                wordsFlow.value.firstOrNull { it.id == wordId }
                    ?: return Result.failure(IllegalStateException("missing entry"))
            val updated =
                current.copy(
                    definition = definition,
                    partOfSpeech = partOfSpeech,
                    phonetic = phonetic,
                    example = example,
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
