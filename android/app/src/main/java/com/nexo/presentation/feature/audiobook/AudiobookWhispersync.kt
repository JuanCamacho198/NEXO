package com.nexo.presentation.feature.audiobook

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nexo.data.epub.EpubTextChapter
import com.nexo.data.epub.EpubTextExtractor
import com.nexo.data.local.dao.AudiobookEpubLinkDao
import com.nexo.data.local.entity.AudiobookEpubLinkEntity
import com.nexo.domain.model.Book
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.session.ActiveUserProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.floor

/** Proportional chapter + paragraph position inside a linked EPUB's extracted text. */
internal data class WhispersyncPosition(
    val chapterIndex: Int,
    val paragraphIndex: Int,
    val chapter: EpubTextChapter,
)

/** Maps playback progress (0..1) onto the linked EPUB's chapters and paragraphs. */
internal fun whispersyncPosition(
    chapters: List<EpubTextChapter>,
    progress: Float,
): WhispersyncPosition? {
    if (chapters.isEmpty()) return null
    val clamped = progress.coerceIn(0f, 1f)
    val chapterFloat = clamped * chapters.size
    val chapterIndex = floor(chapterFloat).toInt().coerceIn(0, chapters.lastIndex)
    val chapter = chapters[chapterIndex]
    if (chapter.paragraphs.isEmpty()) return WhispersyncPosition(chapterIndex, 0, chapter)
    val within = (chapterFloat - chapterIndex).coerceIn(0f, 1f)
    val paragraphIndex = floor(within * chapter.paragraphs.size).toInt().coerceIn(0, chapter.paragraphs.lastIndex)
    return WhispersyncPosition(chapterIndex, paragraphIndex, chapter)
}

/** Sorts library EPUBs by how closely their title matches the audiobook title. */
internal fun sortEpubsByTitleMatch(
    epubs: List<Book>,
    audiobookTitle: String,
): List<Book> {
    val audiobookTitleNormalized = normalizeTitle(audiobookTitle)
    val audiobookTokens = titleTokens(audiobookTitleNormalized)
    return epubs.sortedWith(
        compareBy<Book>(
            { matchRank(normalizeTitle(it.title), audiobookTitleNormalized) },
            { -sharedTokenCount(titleTokens(normalizeTitle(it.title)), audiobookTokens) },
            { it.title.lowercase() },
            { it.id },
        ),
    )
}

private fun normalizeTitle(raw: String): String =
    raw
        .trim()
        .lowercase()
        .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()

private fun titleTokens(normalized: String): Set<String> = normalized.split(' ').filter { it.length >= 2 }.toSet()

private fun sharedTokenCount(
    candidate: Set<String>,
    target: Set<String>,
): Int = candidate.count { it in target }

private fun matchRank(
    candidateTitle: String,
    audiobookTitle: String,
): Int =
    when {
        candidateTitle.isEmpty() || audiobookTitle.isEmpty() -> 3
        candidateTitle == audiobookTitle -> 0
        candidateTitle.startsWith(audiobookTitle) || audiobookTitle.startsWith(candidateTitle) -> 1
        candidateTitle.contains(audiobookTitle) || audiobookTitle.contains(candidateTitle) -> 2
        else -> 3
    }

private fun isEpubBook(book: Book): Boolean = book.format.equals("epub", ignoreCase = true) || book.filePath.endsWith(".epub", ignoreCase = true)

/**
 * Whispersync state for one audiobook: the library EPUB picker list, the linked
 * EPUB's extracted chapters, and link/unlink persistence through
 * [AudiobookEpubLinkDao]. Fails closed when the DAO/repository is absent.
 */
@Stable
internal class AudiobookWhispersyncStore(
    private val scope: CoroutineScope,
    private val bookId: String,
    private val audiobookTitle: String,
    private val libraryRepository: LibraryRepository?,
    private val activeUserProvider: ActiveUserProvider?,
    private val linkDao: AudiobookEpubLinkDao?,
) {
    var libraryEpubs by mutableStateOf<List<Book>>(emptyList())
        private set

    var linkedBook by mutableStateOf<Book?>(null)
        private set

    var chapters by mutableStateOf<List<EpubTextChapter>>(emptyList())
        private set

    var loadingText by mutableStateOf(false)
        private set

    var loadingLibrary by mutableStateOf(false)
        private set

    var statusMessage by mutableStateOf<String?>(null)

    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            loadLibrary()
            refreshLink()
        }
    }

    fun refresh() {
        scope.launch {
            loadLibrary()
            refreshLink()
        }
    }

    fun link(epub: Book) {
        val dao = linkDao ?: return
        scope.launch {
            runCatching {
                dao.upsert(
                    AudiobookEpubLinkEntity(
                        audiobookId = bookId,
                        epubBookId = epub.id,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }.onFailure {
                statusMessage = it.message
                return@launch
            }
            linkedBook = epub
            extractText(epub)
        }
    }

    fun unlink() {
        val dao = linkDao ?: return
        scope.launch {
            runCatching { dao.deleteLink(bookId) }
            linkedBook = null
            chapters = emptyList()
            statusMessage = null
        }
    }

    private suspend fun loadLibrary() {
        val repository = libraryRepository ?: return
        val userId = activeUserProvider?.currentUserId() ?: return
        loadingLibrary = true
        try {
            val books = runCatching { repository.observeLibrary(userId).first() }.getOrDefault(emptyList())
            libraryEpubs =
                sortEpubsByTitleMatch(
                    epubs = books.filter(::isEpubBook),
                    audiobookTitle = audiobookTitle,
                )
        } finally {
            loadingLibrary = false
        }
    }

    private suspend fun refreshLink() {
        val dao = linkDao ?: return
        val entity = runCatching { dao.getLink(bookId) }.getOrNull()
        if (entity == null) {
            linkedBook = null
            chapters = emptyList()
            return
        }
        val userId = activeUserProvider?.currentUserId() ?: return
        val book =
            runCatching { libraryRepository?.getBookById(entity.epubBookId, userId) }.getOrNull()
                ?: libraryEpubs.firstOrNull { it.id == entity.epubBookId }
        if (book == null) {
            linkedBook = null
            chapters = emptyList()
            return
        }
        linkedBook = book
        extractText(book)
    }

    private suspend fun extractText(book: Book) {
        loadingText = true
        statusMessage = null
        try {
            chapters =
                withContext(Dispatchers.IO) {
                    EpubTextExtractor.extract(File(book.filePath))
                }
        } finally {
            loadingText = false
        }
    }
}
