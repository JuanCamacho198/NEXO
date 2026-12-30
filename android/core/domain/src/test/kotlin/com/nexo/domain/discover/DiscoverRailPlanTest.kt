package com.nexo.domain.discover

import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogMediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DiscoverRailPlanTest {
    private val gutendexId = "builtin:gutendex"

    private fun bookRail(
        id: String,
        sourceId: String,
        addonName: String? = null,
    ): DiscoverRailState.Loaded =
        DiscoverRailState.Loaded(
            sectionTitleRes = id.hashCode(),
            sort = null,
            sourceId = sourceId,
            books =
                listOf(
                    CatalogBook(
                        id = "$sourceId:$id",
                        provider = sourceId,
                        title = "Book $id",
                        authors = listOf("Author"),
                        coverUrl = "https://covers.example/$id.jpg",
                        languages = listOf("en"),
                        subjects = emptyList(),
                        downloadUrl = "https://example.org/$id.epub",
                        isPublicDomain = true,
                        mediaType = CatalogMediaType.BOOK,
                    ),
                ),
            totalCount = 1,
            addonName = addonName,
            isAudiobookRail = false,
        )

    private fun audioRail(
        id: String,
        sourceId: String = "builtin:librivox",
    ): DiscoverRailState.Loaded =
        DiscoverRailState.Loaded(
            sectionTitleRes = id.hashCode(),
            sort = null,
            sourceId = sourceId,
            books =
                listOf(
                    CatalogBook(
                        id = "$sourceId:$id",
                        provider = sourceId,
                        title = "Audio $id",
                        authors = listOf("Narrator"),
                        coverUrl = "https://covers.example/$id.jpg",
                        languages = listOf("es"),
                        subjects = emptyList(),
                        downloadUrl = null,
                        mediaType = CatalogMediaType.AUDIOBOOK,
                        durationSeconds = 3600,
                    ),
                ),
            totalCount = 1,
            isAudiobookRail = true,
        )

    @Test
    fun selectVisibleBookRails_picksBalancedTwoGutendexAndThreeOtherWhenAllLoad() {
        val pool =
            listOf(
                bookRail("g1", gutendexId),
                bookRail("g2", gutendexId),
                bookRail("g3", gutendexId),
                bookRail("se", "builtin:standard-ebooks"),
                bookRail("ia", "builtin:internet-archive-ebooks"),
                bookRail("opds", "builtin:gutenberg-opds"),
                bookRail("wiki", "builtin:wikisource"),
                bookRail("doab", "builtin:doab-oapen"),
            )

        val selected = selectVisibleBookRails(pool, gutendexId)

        assertEquals(MAX_VISIBLE_BOOK_RAILS, selected.size)
        assertEquals(
            listOf(
                gutendexId,
                gutendexId,
                "builtin:standard-ebooks",
                "builtin:internet-archive-ebooks",
                "builtin:gutenberg-opds",
            ),
            selected.map { it.sourceId },
        )
    }

    @Test
    fun selectVisibleBookRails_backfillsUpToFiveFromOtherSourcesWhenGutendexFails() {
        val pool =
            listOf(
                bookRail("se", "builtin:standard-ebooks"),
                bookRail("ia", "builtin:internet-archive-ebooks"),
                bookRail("opds", "builtin:gutenberg-opds"),
                bookRail("wiki", "builtin:wikisource"),
                bookRail("doab", "builtin:doab-oapen"),
            )

        val selected = selectVisibleBookRails(pool, gutendexId)

        assertEquals(5, selected.size)
        assertEquals(
            listOf(
                "builtin:standard-ebooks",
                "builtin:internet-archive-ebooks",
                "builtin:gutenberg-opds",
                "builtin:wikisource",
                "builtin:doab-oapen",
            ),
            selected.map { it.sourceId },
        )
    }

    @Test
    fun selectVisibleBookRails_backfillsFourOtherWhenOnlyOneGutendexLoads() {
        val pool =
            listOf(
                bookRail("g1", gutendexId),
                bookRail("se", "builtin:standard-ebooks"),
                bookRail("ia", "builtin:internet-archive-ebooks"),
                bookRail("opds", "builtin:gutenberg-opds"),
                bookRail("wiki", "builtin:wikisource"),
                bookRail("doab", "builtin:doab-oapen"),
            )

        val selected = selectVisibleBookRails(pool, gutendexId)

        assertEquals(5, selected.size)
        assertEquals(1, selected.count { it.sourceId == gutendexId })
        assertEquals(4, selected.count { it.sourceId != gutendexId })
    }

    @Test
    fun composeVisibleRails_interleavesBooksAndAudiobooksInAllViewAndSeparatesDedicatedViews() {
        val raw =
            listOf(
                bookRail("g1", gutendexId),
                bookRail("g2", gutendexId),
                bookRail("g3", gutendexId),
                bookRail("se", "builtin:standard-ebooks"),
                bookRail("ia", "builtin:internet-archive-ebooks"),
                bookRail("opds", "builtin:gutenberg-opds"),
                bookRail("wiki", "builtin:wikisource"),
                bookRail("doab", "builtin:doab-oapen"),
                audioRail("a1", "builtin:librivox"),
                audioRail("a2", "builtin:librivox"),
                audioRail("a3", "builtin:internet-archive"),
                audioRail("a4", "builtin:internet-archive"),
                bookRail("addon1", "addon:0123456789abcdef", addonName = "Custom"),
            )

        val allView = composeVisibleRails(raw, DiscoverMediaTypeFilter.ALL, gutendexId)
        val allLoaded = allView.filterIsInstance<DiscoverRailState.Loaded>()
        assertEquals(10, allLoaded.size)
        // First 9 alternate: Book, Audio, Book, Audio, Book, Audio, Book, Audio, Book
        assertEquals(
            listOf(false, true, false, true, false, true, false, true, false),
            allLoaded.take(9).map { it.isAudiobookRail },
        )
        assertEquals("Custom", allLoaded.last().addonName)

        val booksView = composeVisibleRails(raw, DiscoverMediaTypeFilter.BOOKS, gutendexId)
        val booksLoaded = booksView.filterIsInstance<DiscoverRailState.Loaded>()
        assertEquals(6, booksLoaded.size) // 5 built-in books + 1 addon
        assertTrue(booksLoaded.none { it.isAudiobookRail })

        val audioView = composeVisibleRails(raw, DiscoverMediaTypeFilter.AUDIOBOOKS, gutendexId)
        val audioLoaded = audioView.filterIsInstance<DiscoverRailState.Loaded>()
        assertEquals(4, audioLoaded.size)
        assertTrue(audioLoaded.all { it.isAudiobookRail })
    }

    @Test
    fun audiobookGenreFor_rotatesDailyAcrossAllFiveGenres() {
        val start = LocalDate.of(2026, 1, 1)
        val seen = (0 until AUDIOBOOK_GENRE_ROTATION.size).map { day -> audiobookGenreFor(start.plusDays(day.toLong())).term }
        assertEquals(
            listOf("science fiction", "mystery", "adventure", "short stories", "philosophy"),
            seen,
        )
        assertEquals(seen.first(), audiobookGenreFor(start.plusDays(AUDIOBOOK_GENRE_ROTATION.size.toLong())).term)
    }
}
