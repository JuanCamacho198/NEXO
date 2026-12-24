package com.nexo.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppDatabaseMigrationTest {
    @get:Rule
    val helper =
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            AppDatabase::class.java,
        )

    private fun query(
        db: SupportSQLiteDatabase,
        sql: String,
    ): Long {
        db.query(sql).use { cursor ->
            cursor.moveToFirst()
            return cursor.getLong(0)
        }
    }

    private fun testDbPath(): String =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getDatabasePath("migration-26-27")
            .absolutePath

    private fun testDbPath27To28(): String =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getDatabasePath("migration-27-28")
            .absolutePath

    private fun testDbPath28To29(): String =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getDatabasePath("migration-28-29")
            .absolutePath

    private fun testDbPath29To30(): String =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getDatabasePath("migration-29-30")
            .absolutePath

    private fun testDbPath29To30VersionSkip(): String =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getDatabasePath("migration-29-30-version-skip")
            .absolutePath

    private fun testDbPath29To30NoOp(): String =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getDatabasePath("migration-29-30-noop")
            .absolutePath

    private fun testDbPath30To31(): String =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getDatabasePath("migration-30-31")
            .absolutePath

    private fun testDbPath31To32(): String =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getDatabasePath("migration-31-32")
            .absolutePath

    private fun testDbPath32To33(): String =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getDatabasePath("migration-32-33")
            .absolutePath

    private fun testDbPath33To34(): String =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getDatabasePath("migration-33-34")
            .absolutePath

    private fun testDbPath33To34Sessions(): String =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getDatabasePath("migration-33-34-sessions")
            .absolutePath

    private fun testDbPath33To34Dictionary(): String =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getDatabasePath("migration-33-34-dictionary")
            .absolutePath

    private fun columnNames(
        db: SupportSQLiteDatabase,
        table: String,
    ): List<String> {
        val names = mutableListOf<String>()
        db.query("PRAGMA table_info($table)").use { cursor ->
            while (cursor.moveToNext()) names.add(cursor.getString(1))
        }
        return names
    }

    private fun progressPercentage(
        db: SupportSQLiteDatabase,
        bookId: String,
    ): Float? {
        db.query("SELECT percentage FROM reading_progress WHERE book_id = '$bookId'").use { cursor ->
            return if (cursor.moveToFirst()) cursor.getFloat(0) else null
        }
    }

    /**
     * Seeds a pre-WU2b (v29) books row. `cacheAt == null` means the retired cache
     * column carried a NULL timestamp (unknown provenance).
     */
    private fun seedBook(
        db: SupportSQLiteDatabase,
        id: String,
        cachePct: Float,
        cacheAt: Long?,
    ) {
        db.execSQL(
            "INSERT INTO books (id, title, file_path, format, updated_at, reading_state, " +
                "progress_percentage, progress_updated_at, state_version, remote_lifecycle, remote_catalog_version) " +
                "VALUES ('$id', '$id', '/$id.epub', 'epub', 1000, 'reading', $cachePct, ${cacheAt ?: "NULL"}, 0, 'imported', 0)",
        )
    }

    private fun seedCanonical(
        db: SupportSQLiteDatabase,
        bookId: String,
        percentage: Float,
        updatedAt: Long,
    ) {
        db.execSQL(
            "INSERT INTO reading_progress (id, book_id, cfi_location, percentage, current_page, updated_at, locator_json) " +
                "VALUES ('progress-$bookId', '$bookId', '', $percentage, NULL, $updatedAt, NULL)",
        )
    }

    @Test
    fun `migration 26 to 27 creates installed_addons and preserves existing rows`() {
        val dbPath = testDbPath()
        val outboxBefore: Long
        helper.createDatabase(dbPath, 26).use { db ->
            db.execSQL(
                "INSERT INTO discover_cache (key, payload, fetched_at, ttl_s) " +
                    "VALUES ('p:test:q:1', '{\"n\":1}', 1000, 86400)",
            )
            outboxBefore = query(db, "SELECT COUNT(*) FROM sync_outbox")
        }

        val db = helper.runMigrationsAndValidate(dbPath, 27, true, AppDatabaseMigrations.MIGRATION_26_27)

        db.query("SELECT payload FROM discover_cache WHERE `key` = 'p:test:q:1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("{\"n\":1}", cursor.getString(0))
        }

        db.query("SELECT id, url, manifest_json, enabled, added_at FROM installed_addons").use { cursor ->
            assertEquals(0, cursor.count)
        }

        db.query("PRAGMA table_info(installed_addons)").use { cursor ->
            val names = mutableListOf<String>()
            while (cursor.moveToNext()) names.add(cursor.getString(1))
            assertEquals(listOf("id", "url", "manifest_json", "enabled", "added_at"), names)
        }

        val outboxAfter = query(db, "SELECT COUNT(*) FROM sync_outbox")
        assertEquals(outboxBefore, outboxAfter)
        db.close()
    }

    @Test
    fun `migration 27 to 28 adds the ten evidence columns and preserves existing rows`() {
        val dbPath = testDbPath27To28()
        val outboxBefore: Long
        helper.createDatabase(dbPath, 27).use { db ->
            db.execSQL(
                "INSERT INTO dictionary_words (id, word, addedAtEpochMillis, definition) " +
                    "VALUES ('dw-mig', 'efimero', 7000, 'pre-existing definition')",
            )
            db.execSQL(
                "INSERT INTO sync_outbox (id, entity_type, entity_id, operation, payload, created_at, retry_count) " +
                    "VALUES ('ob-mig', 'DICTIONARY_WORD', 'dw-mig', 'UPSERT', '{}', 1000, 0)",
            )
            outboxBefore = query(db, "SELECT COUNT(*) FROM sync_outbox")
        }

        val db = helper.runMigrationsAndValidate(dbPath, 28, true, AppDatabaseMigrations.MIGRATION_27_28)

        val evidenceColumns =
            listOf(
                "definition",
                "part_of_speech",
                "phonetic",
                "example",
                "quote",
                "source_book_id",
                "source_book_title",
                "source_book_author",
                "source_chapter",
                "source_locator",
            )
        val actualColumns = mutableListOf<String>()
        db.query("PRAGMA table_info(dictionary_words)").use { cursor ->
            while (cursor.moveToNext()) actualColumns.add(cursor.getString(1))
        }
        evidenceColumns.forEach { column ->
            assertTrue("dictionary_words is missing the evidence column $column", actualColumns.contains(column))
        }

        db
            .query(
                "SELECT word, definition, part_of_speech, phonetic, example, quote, " +
                    "source_book_id, source_book_title, source_book_author, source_chapter, source_locator " +
                    "FROM dictionary_words WHERE id = 'dw-mig'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("efimero", cursor.getString(0))
                assertEquals("pre-existing definition", cursor.getString(1))
                for (index in 2 until cursor.columnCount) {
                    assertTrue("evidence column at index $index should be NULL after migration", cursor.isNull(index))
                }
            }

        val outboxAfter = query(db, "SELECT COUNT(*) FROM sync_outbox")
        assertEquals(outboxBefore, outboxAfter)
        assertEquals(1L, outboxAfter)
        db.close()
    }

    @Test
    fun `migration 28 to 29 adds the LWW write clock backfilled from the added time`() {
        val dbPath = testDbPath28To29()
        helper.createDatabase(dbPath, 28).use { db ->
            db.execSQL(
                "INSERT INTO dictionary_words (id, word, addedAtEpochMillis, definition) " +
                    "VALUES ('dw-lww', 'efimero', 7000, 'kept')",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 29, true, AppDatabaseMigrations.MIGRATION_28_29)

        db
            .query(
                "SELECT addedAtEpochMillis, updated_at_epoch_millis, definition " +
                    "FROM dictionary_words WHERE id = 'dw-lww'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(7000L, cursor.getLong(0))
                assertEquals(7000L, cursor.getLong(1))
                assertEquals("kept", cursor.getString(2))
            }
        db.close()
    }

    @Test
    fun `migration 29 to 30 backfills every divergent position before dropping the cache column`() {
        val dbPath = testDbPath29To30()
        helper.createDatabase(dbPath, 29).use { db ->
            // Canonical newer: the stale cache value must NOT win.
            seedBook(db, "canonical-newer", cachePct = 10f, cacheAt = 1000L)
            seedCanonical(db, "canonical-newer", percentage = 50f, updatedAt = 5000L)
            // Cache newer: offline read only in the cache must be pushed to canonical.
            seedBook(db, "cache-newer", cachePct = 80f, cacheAt = 8000L)
            seedCanonical(db, "cache-newer", percentage = 20f, updatedAt = 3000L)
            // Cache-only: no canonical row at all.
            seedBook(db, "cache-only", cachePct = 33f, cacheAt = 2000L)
            // Canonical-only: cache carries no position.
            seedBook(db, "canonical-only", cachePct = 0f, cacheAt = null)
            seedCanonical(db, "canonical-only", percentage = 66f, updatedAt = 6000L)
            // NULL cache timestamp with real progress: unknown provenance, cache wins (W4).
            seedBook(db, "null-timestamp", cachePct = 55f, cacheAt = null)
            seedCanonical(db, "null-timestamp", percentage = 10f, updatedAt = 6000L)
            // Zero cache, no canonical: nothing to move.
            seedBook(db, "zero", cachePct = 0f, cacheAt = null)
        }

        val db = helper.runMigrationsAndValidate(dbPath, 30, true, AppDatabaseMigrations.MIGRATION_29_30)

        assertFalse("progress_percentage must be dropped", columnNames(db, "books").contains("progress_percentage"))
        assertEquals(50.0, progressPercentage(db, "canonical-newer")!!.toDouble(), 0.001)
        assertEquals(80.0, progressPercentage(db, "cache-newer")!!.toDouble(), 0.001)
        assertEquals(33.0, progressPercentage(db, "cache-only")!!.toDouble(), 0.001)
        assertEquals(66.0, progressPercentage(db, "canonical-only")!!.toDouble(), 0.001)
        assertEquals(55.0, progressPercentage(db, "null-timestamp")!!.toDouble(), 0.001)
        assertNull(progressPercentage(db, "zero"))
        assertEquals(5L, query(db, "SELECT COUNT(*) FROM reading_progress"))
        assertEquals(6L, query(db, "SELECT COUNT(*) FROM books"))
        db.close()
    }

    @Test
    fun `migration 29 to 30 is version-skip safe and needs no app-start backfill runner`() {
        val dbPath = testDbPath29To30VersionSkip()
        helper.createDatabase(dbPath, 29).use { db ->
            // A device jumping straight from a pre-WU2a build carries the only copy of
            // this position in the retired cache column; it was never backfilled.
            seedBook(db, "skip", cachePct = 42f, cacheAt = 2000L)
        }

        // Only the migration path runs: no ProgressBackfillRunner, no MainActivity and
        // no app lifecycle is involved, so the upgrade is self-sufficient.
        val db = helper.runMigrationsAndValidate(dbPath, 30, true, AppDatabaseMigrations.MIGRATION_29_30)

        assertFalse(columnNames(db, "books").contains("progress_percentage"))
        assertEquals(42.0, progressPercentage(db, "skip")!!.toDouble(), 0.001)
        db.close()
    }

    @Test
    fun `migration 29 to 30 is a no-op backfill when there is nothing to move`() {
        val dbPath = testDbPath29To30NoOp()
        helper.createDatabase(dbPath, 29).use { db ->
            seedBook(db, "untouched", cachePct = 0f, cacheAt = null)
        }

        val db = helper.runMigrationsAndValidate(dbPath, 30, true, AppDatabaseMigrations.MIGRATION_29_30)

        assertFalse(columnNames(db, "books").contains("progress_percentage"))
        assertNull(progressPercentage(db, "untouched"))
        assertEquals(0L, query(db, "SELECT COUNT(*) FROM reading_progress"))
        assertEquals(1L, query(db, "SELECT COUNT(*) FROM books"))
        db.close()
    }

    @Test
    fun `migration 30 to 31 backfills the indexed normalized key and adds both indexes`() {
        val dbPath = testDbPath30To31()
        helper.createDatabase(dbPath, 30).use { db ->
            // NFD stripping + case/space folding can only run in Kotlin, so the
            // backfill must reproduce the shared normalizer for existing rows.
            db.execSQL(
                "INSERT INTO dictionary_words (id, word, addedAtEpochMillis, definition, updated_at_epoch_millis) " +
                    "VALUES ('dw-norm', '  Café  ', 7000, 'coffee', 7000)",
            )
            db.execSQL(
                "INSERT INTO books (id, title, file_path, format, updated_at, reading_state, " +
                    "state_version, remote_lifecycle, remote_catalog_version) " +
                    "VALUES ('bk-norm', 'Book', '/b.epub', 'epub', 1000, 'reading', 0, 'imported', 0)",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 31, true, AppDatabaseMigrations.MIGRATION_30_31)

        db
            .query("SELECT word, word_normalized, definition FROM dictionary_words WHERE id = 'dw-norm'")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("  Café  ", cursor.getString(0))
                assertEquals("cafe", cursor.getString(1))
                assertEquals("coffee", cursor.getString(2))
            }

        val indexes =
            mutableListOf<String>()
        db
            .query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name IN ('dictionary_words','books')")
            .use { cursor ->
                while (cursor.moveToNext()) indexes.add(cursor.getString(0))
            }
        assertTrue(
            "expected index_dictionary_words_word_normalized, got $indexes",
            indexes.contains("index_dictionary_words_word_normalized"),
        )
        assertTrue("expected index_books_reading_state, got $indexes", indexes.contains("index_books_reading_state"))
        db.close()
    }

    @Test
    fun `migration 31 to 32 creates the notifications table with its index`() {
        val dbPath = testDbPath31To32()
        helper.createDatabase(dbPath, 31).use { db ->
            // Pre-existing data must survive the additive migration untouched.
            db.execSQL(
                "INSERT INTO installed_addons (id, url, manifest_json, enabled, added_at) " +
                    "VALUES ('ad-1', 'https://a.example.com/m.json', '{}', 1, 1000)",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 32, true, AppDatabaseMigrations.MIGRATION_31_32)

        assertEquals(
            listOf(
                "id",
                "created_at",
                "source",
                "category",
                "severity",
                "interruption",
                "i18n_key",
                "i18n_params",
                "target_kind",
                "target_id",
                "read_at",
                "dedup_key",
            ),
            columnNames(db, "notifications"),
        )
        assertEquals(0L, query(db, "SELECT COUNT(*) FROM notifications"))

        db.execSQL(
            "INSERT INTO notifications (id, created_at, source, category, severity, interruption, i18n_key, read_at) " +
                "VALUES ('n-1', 5000, 'SYNC', 'SYSTEM', 'INFO', 'IN_APP', 'notifications.event.sync.success', NULL)",
        )
        assertEquals(1L, query(db, "SELECT COUNT(*) FROM notifications"))

        val indexes = mutableListOf<String>()
        db
            .query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'notifications'")
            .use { cursor ->
                while (cursor.moveToNext()) indexes.add(cursor.getString(0))
            }
        assertTrue("expected index_notifications_created_at, got $indexes", indexes.contains("index_notifications_created_at"))

        assertEquals(1L, query(db, "SELECT COUNT(*) FROM installed_addons"))
        db.close()
    }

    @Test
    fun `migration 32 to 33 recreates the six account-scoped tables with user_id`() {
        val dbPath = testDbPath32To33()
        helper.createDatabase(dbPath, 32).use { db ->
            // Nothing is preserved (decision D1), so the pre-existing rows only need
            // to survive the DROP long enough for the recreate to run.
            db.execSQL(
                "INSERT INTO books (id, title, file_path, format, updated_at, reading_state, " +
                    "state_version, remote_lifecycle, remote_catalog_version) " +
                    "VALUES ('bk-33', 'Book', '/b.epub', 'epub', 1000, 'reading', 0, 'imported', 0)",
            )
            db.execSQL(
                "INSERT INTO dictionary_words (id, word, addedAtEpochMillis, updated_at_epoch_millis, word_normalized) " +
                    "VALUES ('dw-33', 'word', 1000, 1000, 'word')",
            )
            db.execSQL(
                "INSERT INTO sync_outbox (id, entity_type, entity_id, operation, payload, created_at, retry_count) " +
                    "VALUES ('so-33', 'BOOK', 'bk-33', 'CREATE', '{}', 1000, 0)",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 33, true, AppDatabaseMigrations.MIGRATION_32_33)

        val expectedUserIdIndexes =
            mapOf(
                "books" to "index_books_user_id_deleted_at_updated_at",
                "reading_progress" to "index_reading_progress_user_id_book_id",
                "highlights" to "index_highlights_user_id_book_id_deleted_at",
                "bookmarks" to "index_bookmarks_user_id_book_id_deleted_at",
                "dictionary_words" to "index_dictionary_words_word_normalized",
                "sync_outbox" to "index_sync_outbox_user_id",
            )

        for ((table, _) in expectedUserIdIndexes) {
            assertEquals("$table must gain a user_id column", "user_id", columnNames(db, table).last())
        }

        val indexes = mutableListOf<String>()
        db
            .query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name IN ('books','reading_progress','highlights','bookmarks','dictionary_words','sync_outbox')")
            .use { cursor ->
                while (cursor.moveToNext()) indexes.add(cursor.getString(0))
            }
        for ((_, index) in expectedUserIdIndexes) {
            assertTrue("expected $index, got $indexes", indexes.contains(index))
        }

        assertEquals(0L, query(db, "SELECT COUNT(*) FROM books"))
        assertEquals(0L, query(db, "SELECT COUNT(*) FROM dictionary_words"))
        assertEquals(0L, query(db, "SELECT COUNT(*) FROM sync_outbox"))
        db.close()
    }

    @Test
    fun `migration 33 to 34 gives reading_stats an owner-scoped primary key`() {
        val dbPath = testDbPath33To34()
        helper.createDatabase(dbPath, 33).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, file_path, format, updated_at, reading_state, " +
                    "state_version, remote_lifecycle, remote_catalog_version, user_id) " +
                    "VALUES ('bk-stats', 'Book', '/b.epub', 'epub', 1000, 'reading', 0, 'imported', 0, 'user-a')",
            )
            // The v33 primary key is `book_id` alone, so a second owner's row for
            // the same book cannot even be inserted here — that IS the defect.
            db.execSQL(
                "INSERT INTO reading_stats (book_id, totalMinutesRead, lastReadDateEpochMillis, sessionsCount, userId) " +
                    "VALUES ('bk-stats', 30, 2000, 2, 'user-a')",
            )
        }

        // No rows are carried over (decision: discard existing reading_stats).
        val db = helper.runMigrationsAndValidate(dbPath, 34, true, AppDatabaseMigrations.MIGRATION_33_34)

        assertEquals(0L, query(db, "SELECT COUNT(*) FROM reading_stats"))
        assertEquals(
            listOf("book_id", "totalMinutesRead", "lastReadDateEpochMillis", "sessionsCount", "user_id"),
            columnNames(db, "reading_stats"),
        )

        // Both owners can now hold stats for the same book simultaneously.
        db.execSQL(
            "INSERT INTO reading_stats (book_id, totalMinutesRead, lastReadDateEpochMillis, sessionsCount, user_id) " +
                "VALUES ('bk-stats', 30, 2000, 2, 'user-a')",
        )
        db.execSQL(
            "INSERT INTO reading_stats (book_id, totalMinutesRead, lastReadDateEpochMillis, sessionsCount, user_id) " +
                "VALUES ('bk-stats', 45, 3000, 3, 'user-b')",
        )
        assertEquals(2L, query(db, "SELECT COUNT(*) FROM reading_stats"))

        db
            .query(
                "SELECT totalMinutesRead FROM reading_stats WHERE book_id = 'bk-stats' AND user_id = 'user-a'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(30L, cursor.getLong(0))
            }
        db
            .query(
                "SELECT totalMinutesRead FROM reading_stats WHERE book_id = 'bk-stats' AND user_id = 'user-b'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(45L, cursor.getLong(0))
            }

        // A same-owner re-upsert still REPLACEs its own row, not the other's.
        db.execSQL(
            "INSERT OR REPLACE INTO reading_stats (book_id, totalMinutesRead, lastReadDateEpochMillis, sessionsCount, user_id) " +
                "VALUES ('bk-stats', 99, 4000, 4, 'user-a')",
        )
        assertEquals(2L, query(db, "SELECT COUNT(*) FROM reading_stats"))
        assertEquals(
            45L,
            query(db, "SELECT totalMinutesRead FROM reading_stats WHERE book_id = 'bk-stats' AND user_id = 'user-b'"),
        )

        db.close()
    }

    @Test
    fun `migration 33 to 34 renames the owner column on both reading tables`() {
        val dbPath = testDbPath33To34Sessions()
        helper.createDatabase(dbPath, 33).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, file_path, format, updated_at, reading_state, " +
                    "state_version, remote_lifecycle, remote_catalog_version, user_id) " +
                    "VALUES ('bk-sess', 'Book', '/b.epub', 'epub', 1000, 'reading', 0, 'imported', 0, 'user-a')",
            )
            db.execSQL(
                "INSERT INTO reading_sessions (id, book_id, start_time, duration_minutes, date, userId, updated_at_epoch_millis) " +
                    "VALUES ('rs-1', 'bk-sess', 500, 10, 20240101, 'user-a', 7000)",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 34, true, AppDatabaseMigrations.MIGRATION_33_34)

        assertFalse("reading_sessions.userId is gone", columnNames(db, "reading_sessions").contains("userId"))
        assertTrue("reading_sessions.user_id exists", columnNames(db, "reading_sessions").contains("user_id"))
        assertFalse("reading_stats.userId is gone", columnNames(db, "reading_stats").contains("userId"))
        assertTrue("reading_stats.user_id exists", columnNames(db, "reading_stats").contains("user_id"))

        // Existing sessions survive the recreate with their owner intact.
        db.query("SELECT user_id, duration_minutes FROM reading_sessions WHERE id = 'rs-1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("user-a", cursor.getString(0))
            assertEquals(10, cursor.getInt(1))
        }
        assertEquals(1L, query(db, "SELECT COUNT(*) FROM reading_sessions"))

        val indexes = mutableListOf<String>()
        db
            .query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'reading_sessions'")
            .use { cursor ->
                while (cursor.moveToNext()) indexes.add(cursor.getString(0))
            }
        assertTrue(
            "expected index_reading_sessions_date_user_id, got $indexes",
            indexes.contains("index_reading_sessions_date_user_id"),
        )

        db.close()
    }

    @Test
    fun `migration 33 to 34 deduplicates dictionary words before the unique index`() {
        val dbPath = testDbPath33To34Dictionary()
        helper.createDatabase(dbPath, 33).use { db ->
            // Three rows collapse to one: the newest write clock wins, and a tie
            // on the clock falls back to the newest "first added" time.
            db.execSQL(
                "INSERT INTO dictionary_words (id, word, addedAtEpochMillis, updated_at_epoch_millis, word_normalized, user_id) " +
                    "VALUES ('dw-old', 'cafe', 1000, 1000, 'cafe', 'user-a')",
            )
            db.execSQL(
                "INSERT INTO dictionary_words (id, word, addedAtEpochMillis, updated_at_epoch_millis, word_normalized, user_id) " +
                    "VALUES ('dw-new', 'café', 2000, 5000, 'cafe', 'user-a')",
            )
            db.execSQL(
                "INSERT INTO dictionary_words (id, word, addedAtEpochMillis, updated_at_epoch_millis, word_normalized, user_id) " +
                    "VALUES ('dw-tie', 'cafe', 3000, 5000, 'cafe', 'user-a')",
            )
            // A different owner keeps the same normalized word.
            db.execSQL(
                "INSERT INTO dictionary_words (id, word, addedAtEpochMillis, updated_at_epoch_millis, word_normalized, user_id) " +
                    "VALUES ('dw-other', 'cafe', 1500, 1500, 'cafe', 'user-b')",
            )
            // A different word is untouched.
            db.execSQL(
                "INSERT INTO dictionary_words (id, word, addedAtEpochMillis, updated_at_epoch_millis, word_normalized, user_id) " +
                    "VALUES ('dw-tea', 'tea', 1000, 1000, 'tea', 'user-a')",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 34, true, AppDatabaseMigrations.MIGRATION_33_34)

        assertEquals(3L, query(db, "SELECT COUNT(*) FROM dictionary_words"))
        db.query("SELECT id, word FROM dictionary_words WHERE user_id = 'user-a' AND word_normalized = 'cafe'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("dw-tie", cursor.getString(0))
            assertEquals("cafe", cursor.getString(1))
        }
        assertEquals(
            1L,
            query(db, "SELECT COUNT(*) FROM dictionary_words WHERE user_id = 'user-b' AND word_normalized = 'cafe'"),
        )

        // The index is now unique for (user_id, word_normalized).
        db.query("PRAGMA index_list(dictionary_words)").use { cursor ->
            val nameCol = cursor.getColumnIndex("name")
            val uniqueCol = cursor.getColumnIndex("unique")
            var found = false
            while (cursor.moveToNext()) {
                if (cursor.getString(nameCol) == "index_dictionary_words_user_id_word_normalized") {
                    found = true
                    assertEquals(1, cursor.getInt(uniqueCol))
                }
            }
            assertTrue("expected index_dictionary_words_user_id_word_normalized", found)
        }

        db.close()
    }

    @Test
    fun `migration 35 to 36 scopes the translation cache by account and discards the legacy rows`() {
        val dbPath =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext
                .getDatabasePath("migration-35-36")
                .absolutePath
        helper.createDatabase(dbPath, 35).use { db ->
            // A pre-T3 cache row has no owner. It cannot be attributed, so it must
            // not survive — keeping it is how account A's lookups reached account B.
            db.execSQL(
                "INSERT INTO translation_cache (id, original_text, word_normalized, lang_pair, translated_text, created_at) " +
                    "VALUES ('tc-1', 'reverberación', 'reverberacion', 'es|en', 'reverberation', 1000)",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 36, true, AppDatabaseMigrations.MIGRATION_35_36)

        assertEquals("legacy rows are discarded", 0L, query(db, "SELECT COUNT(*) FROM translation_cache"))
        assertEquals("user_id", columnNames(db, "translation_cache")[1])

        val indexes = mutableListOf<String>()
        db
            .query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'translation_cache'")
            .use { cursor ->
                while (cursor.moveToNext()) indexes.add(cursor.getString(0))
            }
        assertTrue(
            "expected index_translation_cache_user_id_lang_pair_word_normalized, got $indexes",
            indexes.contains("index_translation_cache_user_id_lang_pair_word_normalized"),
        )
        assertTrue(
            "expected index_translation_cache_user_id_created_at, got $indexes",
            indexes.contains("index_translation_cache_user_id_created_at"),
        )
        assertFalse(
            "the owner-less lookup index must be gone, got $indexes",
            indexes.contains("index_translation_cache_lang_pair_word_normalized"),
        )

        // The same word may now be cached for two owners without collision.
        db.execSQL(
            "INSERT INTO translation_cache (id, user_id, original_text, word_normalized, lang_pair, translated_text, created_at) " +
                "VALUES ('tc-a', 'user-a', 'reverberación', 'reverberacion', 'es|en', 'reverberation', 1000)",
        )
        db.execSQL(
            "INSERT INTO translation_cache (id, user_id, original_text, word_normalized, lang_pair, translated_text, created_at) " +
                "VALUES ('tc-b', 'user-b', 'reverberación', 'reverberacion', 'es|en', 'echo', 2000)",
        )
        assertEquals(2L, query(db, "SELECT COUNT(*) FROM translation_cache"))
        db
            .query("SELECT translated_text FROM translation_cache WHERE user_id = 'user-b'")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("echo", cursor.getString(0))
            }
        db.close()
    }

    @Test
    fun `migration 36 to 37 creates the definition cache with its scoped indexes`() {
        val dbPath =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext
                .getDatabasePath("migration-36-37")
                .absolutePath
        helper.createDatabase(dbPath, 36).use { db ->
            // Pre-existing data must survive the additive migration untouched.
            db.execSQL(
                "INSERT INTO translation_cache (id, user_id, original_text, word_normalized, lang_pair, translated_text, created_at) " +
                    "VALUES ('tc-keep', 'user-a', 'casa', 'casa', 'es|en', 'house', 1000)",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 37, true, AppDatabaseMigrations.MIGRATION_36_37)

        assertEquals(
            listOf(
                "key",
                "user_id",
                "word",
                "word_normalized",
                "word_language",
                "reader_language",
                "payload",
                "created_at",
            ),
            columnNames(db, "definition_cache"),
        )
        assertEquals(0L, query(db, "SELECT COUNT(*) FROM definition_cache"))
        assertEquals("translation_cache is untouched", 1L, query(db, "SELECT COUNT(*) FROM translation_cache"))

        val indexes = mutableListOf<String>()
        db
            .query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'definition_cache'")
            .use { cursor ->
                while (cursor.moveToNext()) indexes.add(cursor.getString(0))
            }
        assertTrue(
            "expected index_definition_cache_user_id_key, got $indexes",
            indexes.contains("index_definition_cache_user_id_key"),
        )
        assertTrue(
            "expected index_definition_cache_user_id_created_at, got $indexes",
            indexes.contains("index_definition_cache_user_id_created_at"),
        )

        // The key embeds the owner (SHA-256 of owner|reader|wordLanguage|word),
        // so two owners hold distinct keys and never collide.
        db.execSQL(
            "INSERT INTO definition_cache (`key`, user_id, word, word_normalized, word_language, reader_language, payload, created_at) " +
                "VALUES ('k-user-a', 'user-a', 'house', 'house', 'en', 'es', '{}', 1000)",
        )
        db.execSQL(
            "INSERT INTO definition_cache (`key`, user_id, word, word_normalized, word_language, reader_language, payload, created_at) " +
                "VALUES ('k-user-b', 'user-b', 'house', 'house', 'en', 'en', '{}', 2000)",
        )
        assertEquals(2L, query(db, "SELECT COUNT(*) FROM definition_cache"))

        // The unique (user_id, key) index makes a same-owner re-cache an
        // in-place REPLACE.
        db.execSQL(
            "INSERT OR REPLACE INTO definition_cache (`key`, user_id, word, word_normalized, word_language, reader_language, payload, created_at) " +
                "VALUES ('k-user-a', 'user-a', 'house', 'house', 'en', 'es', '{\"fresh\":true}', 3000)",
        )
        assertEquals(2L, query(db, "SELECT COUNT(*) FROM definition_cache"))
        db.query("SELECT payload FROM definition_cache WHERE user_id = 'user-a'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("{\"fresh\":true}", cursor.getString(0))
        }
        db.close()
    }

    @Test
    fun `migration 37 to 38 adds page and rect_json to highlights`() {
        val dbPath =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext
                .getDatabasePath("migration-37-38")
                .absolutePath
        helper.createDatabase(dbPath, 37).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, file_path, format, updated_at, reading_state, " +
                    "state_version, remote_lifecycle, remote_catalog_version, user_id) " +
                    "VALUES ('bk-38', 'Book', '/b.epub', 'epub', 1000, 'reading', 0, 'imported', 0, 'user-a')",
            )
            // An EPUB highlight as v37 could hold it: no geometry anywhere.
            db.execSQL(
                "INSERT INTO highlights (id, book_id, cfi_range, text_content, note, color, updated_at, " +
                    "deleted_at, locator_json, type, tag, user_id) " +
                    "VALUES ('hl-38', 'bk-38', 'epubcfi(/6/4!/4/2,/1:10,/1:30)', 'text', NULL, '#FACC15', " +
                    "1000, NULL, NULL, NULL, NULL, 'user-a')",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 38, true, AppDatabaseMigrations.MIGRATION_37_38)

        val columns = columnNames(db, "highlights")
        assertTrue("highlights must gain page, got $columns", columns.contains("page"))
        assertTrue("highlights must gain rect_json, got $columns", columns.contains("rect_json"))
        assertEquals("the migration is additive — nothing dropped", 14, columns.size)

        // The pre-existing row survives and reads as "no geometry".
        db.query("SELECT text_content, page, rect_json FROM highlights WHERE id = 'hl-38'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("text", cursor.getString(0))
            assertTrue("page must be NULL for an EPUB row", cursor.isNull(1))
            assertTrue("rect_json must be NULL for an EPUB row", cursor.isNull(2))
        }

        // The new columns take geometry without disturbing the rest of the row.
        db.execSQL(
            """UPDATE highlights SET page = 3, rect_json = '{"v":1,"rects":[{"left":1,"top":2,"width":3,"height":4}]}' WHERE id = 'hl-38'""",
        )
        db.query("SELECT cfi_range, page, rect_json FROM highlights WHERE id = 'hl-38'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("epubcfi(/6/4!/4/2,/1:10,/1:30)", cursor.getString(0))
            assertEquals(3L, cursor.getLong(1))
            assertEquals(
                """{"v":1,"rects":[{"left":1,"top":2,"width":3,"height":4}]}""",
                cursor.getString(2),
            )
        }
        db.close()
    }

    @Test
    fun `migration 38 to 39 adds last_used_at to both lookup caches, backfilled from created_at`() {
        val dbPath =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext
                .getDatabasePath("migration-38-39")
                .absolutePath
        helper.createDatabase(dbPath, 38).use { db ->
            db.execSQL(
                "INSERT INTO definition_cache (`key`, user_id, word, word_normalized, word_language, " +
                    "reader_language, payload, created_at) " +
                    "VALUES ('k1', 'user-a', 'House', 'house', 'en', 'es', '{}', 1234)",
            )
            db.execSQL(
                "INSERT INTO translation_cache (id, user_id, original_text, word_normalized, lang_pair, " +
                    "translated_text, created_at) VALUES ('t1', 'user-a', 'Hola', 'hola', 'es|en', 'Hello', 5678)",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 39, true, AppDatabaseMigrations.MIGRATION_38_39)

        assertTrue(columnNames(db, "definition_cache").contains("last_used_at"))
        assertTrue(columnNames(db, "translation_cache").contains("last_used_at"))
        assertEquals(1234L, query(db, "SELECT last_used_at FROM definition_cache WHERE `key` = 'k1'"))
        assertEquals(5678L, query(db, "SELECT last_used_at FROM translation_cache WHERE id = 't1'"))
        db.close()
    }

    @Test
    fun `migration 39 to 40 maps explicit status, stamps ratings and queues them for synced books`() {
        val dbPath =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext
                .getDatabasePath("migration-39-40")
                .absolutePath
        helper.createDatabase(dbPath, 39).use { db ->
            val insert =
                "INSERT INTO books (id, title, file_path, format, updated_at, reading_state, state_version, " +
                    "remote_lifecycle, remote_catalog_version, user_id, user_rating, status, remote_path) VALUES "
            // Chosen by the user: explicit status plus a rating, already in the cloud catalog.
            db.execSQL(insert + "('b-done', 'A', '/a.epub', 'epub', 1796896800000, 'reading', 0, 'imported', 0, 'u', 8, 'completed', 'drive/a')")
            db.execSQL(insert + "('b-plan', 'B', '/b.epub', 'epub', 1796896800000, 'to_read', 0, 'imported', 0, 'u', NULL, 'plan_to_read', NULL)")
            for ((id, rating) in listOf("r0" to "0", "r1" to "1", "r8" to "8", "r9" to "9", "r10" to "10", "rn" to "NULL")) {
                db.execSQL(insert + "('$id', '$id', '/$id.epub', 'epub', 1796896800000, 'to_read', 0, 'imported', 0, 'u', $rating, NULL, 'drive/$id')")
            }
            // Only progress-derived reading_state, nothing chosen: must stay automatic.
            db.execSQL(insert + "('b-auto', 'C', '/c.epub', 'epub', 1796896800000, 'completed', 0, 'imported', 0, 'u', NULL, NULL, 'drive/c')")
        }

        val db = helper.runMigrationsAndValidate(dbPath, 40, true, AppDatabaseMigrations.MIGRATION_39_40)

        db.query("SELECT id, reading_status, reading_status_updated_at, rating_updated_at, is_favorite, favorite_updated_at, status FROM books ORDER BY id").use { c ->
            val rows = mutableMapOf<String, List<String?>>()
            while (c.moveToNext()) {
                rows[c.getString(0)] = (1..6).map { if (c.isNull(it)) null else c.getString(it) }
            }
            assertEquals(listOf("completed", "1796896800000", "1796896800000", "0", null, null), rows.getValue("b-done"))
            assertEquals(listOf("to_read", "1796896800000", null, "0", null, null), rows.getValue("b-plan"))
            assertEquals(listOf(null, null, null, "0", null, null), rows.getValue("b-auto"))
        }
        db.query("SELECT id, user_rating FROM books WHERE id IN ('b-done','r0','r1','r8','r9','r10','rn') ORDER BY id").use { c ->
            val stored = mutableMapOf<String, Long?>()
            while (c.moveToNext()) stored[c.getString(0)] = if (c.isNull(1)) null else c.getLong(1)
            assertEquals(mapOf("b-done" to 8L, "r0" to null, "r1" to 1L, "r8" to 8L, "r9" to 9L, "r10" to 10L, "rn" to null), stored)
        }
        db.query("SELECT entity_id, payload FROM sync_outbox WHERE entity_type = 'BOOK_STATE' ORDER BY entity_id").use { c ->
            val queued = mutableMapOf<String, String>()
            while (c.moveToNext()) queued[c.getString(0)] = c.getString(1)
            assertEquals(setOf("b-done:rating", "b-done:readingStatus", "r1:rating", "r8:rating", "r9:rating", "r10:rating"), queued.keys)
            assertTrue(queued.getValue("r1:rating").contains("\"value\":0.5,"))
            assertTrue(queued.getValue("r8:rating").contains("\"value\":4.0,"))
            assertTrue(queued.getValue("r9:rating").contains("\"value\":4.5,"))
            assertTrue(queued.getValue("r10:rating").contains("\"value\":5.0,"))
            assertEquals(
                """{"bookId":"b-done","field":"rating","value":4.0,"updatedAt":"2026-12-10T10:00:00.000Z"}""",
                queued.getValue("b-done:rating"),
            )
            assertTrue(queued.getValue("b-done:readingStatus").contains(""""value":"completed""""))
        }
        db.close()
    }

    @Test
    fun `migration 40 to 41 creates empty collections and collection_books tables`() {
        val dbPath =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext
                .getDatabasePath("migration-40-41")
                .absolutePath
        helper.createDatabase(dbPath, 40).close()

        val db = helper.runMigrationsAndValidate(dbPath, 41, true, AppDatabaseMigrations.MIGRATION_40_41)

        assertEquals(
            listOf("id", "user_id", "name", "color", "created_at", "updated_at", "deleted_at"),
            columnNames(db, "collections"),
        )
        assertEquals(
            listOf("collection_id", "book_id", "user_id", "added_at", "updated_at", "deleted_at"),
            columnNames(db, "collection_books"),
        )
        db.execSQL("INSERT INTO collections (id, user_id, name, created_at, updated_at) VALUES ('c1', 'u', 'A', 1, 1)")
        db.execSQL("INSERT INTO collection_books (collection_id, book_id, user_id, added_at, updated_at) VALUES ('c1', 'b1', 'u', 1, 1)")
        assertEquals(1L, query(db, "SELECT COUNT(*) FROM collection_books"))
        db.close()
    }

    @Test
    fun `migration 41 to 42 adds the provenance columns and keeps existing rows NULL`() {
        val dbPath =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext
                .getDatabasePath("migration-41-42")
                .absolutePath
        helper.createDatabase(dbPath, 41).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, file_path, format, updated_at, reading_state, " +
                    "state_version, remote_lifecycle, remote_catalog_version, user_id) " +
                    "VALUES ('bk-prov', 'Existing', '/bk.epub', 'epub', 1000, 'reading', 0, 'imported', 0, 'u')",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 42, true, AppDatabaseMigrations.MIGRATION_41_42)

        val columns = columnNames(db, "books")
        listOf("source_addon_id", "source_item_id", "isbn13").forEach { column ->
            assertTrue("books is missing the provenance column $column", columns.contains(column))
        }

        db
            .query("SELECT title, source_addon_id, source_item_id, isbn13 FROM books WHERE id = 'bk-prov'")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Existing", cursor.getString(0))
                // Nothing is backfilled: guessing provenance would be wrong.
                for (index in 1 until cursor.columnCount) {
                    assertTrue("provenance column at index $index must stay NULL", cursor.isNull(index))
                }
            }

        val indexes = mutableListOf<String>()
        db
            .query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'books'")
            .use { cursor ->
                while (cursor.moveToNext()) indexes.add(cursor.getString(0))
            }
        assertTrue("expected index_books_source_item_id, got $indexes", indexes.contains("index_books_source_item_id"))

        var sourceItemIndexIsUnique = true
        db.query("PRAGMA index_list(books)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            val uniqueIndex = cursor.getColumnIndex("unique")
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex) == "index_books_source_item_id") {
                    sourceItemIndexIsUnique = cursor.getInt(uniqueIndex) != 0
                }
            }
        }
        assertFalse("index_books_source_item_id must be non-unique", sourceItemIndexIsUnique)

        assertEquals(1L, query(db, "SELECT COUNT(*) FROM books"))
        db.close()
    }

    @Test
    fun `migration 42 to 43 adds addon position and updated stamp and backfills deterministically`() {
        val dbPath =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext
                .getDatabasePath("migration-42-43")
                .absolutePath
        helper.createDatabase(dbPath, 42).use { db ->
            db.execSQL(
                "INSERT INTO installed_addons (id, url, manifest_json, enabled, added_at) VALUES " +
                    "('cccccccccccccccc', 'https://c.example/m.json', '{}', 1, 300), " +
                    "('bbbbbbbbbbbbbbbb', 'https://b.example/m.json', '{}', 1, 100), " +
                    "('aaaaaaaaaaaaaaaa', 'https://a.example/m.json', '{}', 0, 100)",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 43, true, AppDatabaseMigrations.MIGRATION_42_43)

        val columns = columnNames(db, "installed_addons")
        assertTrue("installed_addons is missing position", columns.contains("position"))
        assertTrue("installed_addons is missing updated_at_epoch_millis", columns.contains("updated_at_epoch_millis"))

        val rows = mutableListOf<Triple<String, Int, Long>>()
        db
            .query("SELECT id, position, updated_at_epoch_millis FROM installed_addons ORDER BY position ASC")
            .use { cursor ->
                while (cursor.moveToNext()) {
                    rows.add(Triple(cursor.getString(0), cursor.getInt(1), cursor.getLong(2)))
                }
            }
        assertEquals(
            listOf(
                Triple("aaaaaaaaaaaaaaaa", 0, 100L),
                Triple("bbbbbbbbbbbbbbbb", 1, 100L),
                Triple("cccccccccccccccc", 2, 300L),
            ),
            rows,
        )
        db.close()
    }

    @Test
    fun `migration 43 to 44 adds local manifest refresh and health columns with zero defaults`() {
        val dbPath =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext
                .getDatabasePath("migration-43-44")
                .absolutePath
        helper.createDatabase(dbPath, 43).use { db ->
            db.execSQL(
                "INSERT INTO installed_addons (id, url, manifest_json, enabled, added_at, position, updated_at_epoch_millis) " +
                    "VALUES ('aaaaaaaaaaaaaaaa', 'https://a.example/m.json', '{}', 1, 100, 2, 200)",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 44, true, AppDatabaseMigrations.MIGRATION_43_44)

        val columns = columnNames(db, "installed_addons")
        for (
        column in
        listOf(
            "manifest_etag",
            "manifest_checked_at",
            "last_error_code",
            "last_error_at",
            "last_ok_at",
        )
        ) {
            assertTrue("installed_addons is missing $column", columns.contains(column))
        }

        db
            .query(
                "SELECT manifest_etag, manifest_checked_at, last_error_code, last_error_at, last_ok_at, " +
                    "enabled, position, updated_at_epoch_millis FROM installed_addons",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue(cursor.isNull(0))
                assertEquals(0L, cursor.getLong(1))
                assertTrue(cursor.isNull(2))
                assertEquals(0L, cursor.getLong(3))
                assertEquals(0L, cursor.getLong(4))
                assertEquals(1, cursor.getInt(5))
                assertEquals(2, cursor.getInt(6))
                assertEquals(200L, cursor.getLong(7))
            }
        db.close()
    }

    @Test
    fun `migration 44 to 45 adds translation and SRS columns with defaults and preserves existing rows`() {
        val dbPath =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext
                .getDatabasePath("migration-44-45")
                .absolutePath
        helper.createDatabase(dbPath, 44).use { db ->
            db.execSQL(
                "INSERT INTO dictionary_words (id, word, addedAtEpochMillis, definition, updated_at_epoch_millis, word_normalized, user_id) " +
                    "VALUES ('dw-srs', 'Efímero', 7000, 'Que dura poco', 7500, 'efimero', 'user-a')",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 45, true, AppDatabaseMigrations.MIGRATION_44_45)

        val columns = columnNames(db, "dictionary_words")
        for (column in listOf("translation", "srs_stage", "next_review_at_epoch_millis", "last_reviewed_at_epoch_millis")) {
            assertTrue("dictionary_words is missing $column", columns.contains(column))
        }

        db
            .query(
                "SELECT word, definition, translation, srs_stage, next_review_at_epoch_millis, last_reviewed_at_epoch_millis " +
                    "FROM dictionary_words WHERE id = 'dw-srs'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Efímero", cursor.getString(0))
                assertEquals("Que dura poco", cursor.getString(1))
                assertTrue("translation must default to NULL", cursor.isNull(2))
                assertEquals(0, cursor.getInt(3))
                assertTrue("next_review_at_epoch_millis must default to NULL", cursor.isNull(4))
                assertTrue("last_reviewed_at_epoch_millis must default to NULL", cursor.isNull(5))
            }
        db.close()
    }

    @Test
    fun `migration 46 to 47 creates audiobook_tracks with unique index and cascade foreign key`() {
        val dbPath =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext
                .getDatabasePath("migration-46-47")
                .absolutePath
        helper.createDatabase(dbPath, 46).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, file_path, format, updated_at, reading_state, state_version, " +
                    "remote_lifecycle, remote_catalog_version, user_id) " +
                    "VALUES ('b-audio', 'Audio', '/b.m4b', 'audiobook', 1000, 'to_read', 0, 'imported', 0, 'user-a')",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 47, true, AppDatabaseMigrations.MIGRATION_46_47)

        val columns = columnNames(db, "audiobook_tracks")
        for (column in listOf("id", "book_id", "track_index", "title", "local_path", "remote_url", "duration_ms", "byte_size")) {
            assertTrue("audiobook_tracks is missing $column", columns.contains(column))
        }

        val indexSql =
            db
                .query(
                    "SELECT sql FROM sqlite_master WHERE type = 'index' AND name = 'index_audiobook_tracks_book_id_track_index'",
                ).use { cursor ->
                    assertTrue("unique index must exist", cursor.moveToFirst())
                    cursor.getString(0)
                }
        assertTrue("index must be unique", indexSql.uppercase().startsWith("CREATE UNIQUE INDEX"))

        db.execSQL(
            "INSERT INTO audiobook_tracks (id, book_id, track_index, title, duration_ms, byte_size) " +
                "VALUES ('t0', 'b-audio', 0, 'One', 1000, 2000)",
        )
        assertEquals(1L, query(db, "SELECT COUNT(*) FROM audiobook_tracks WHERE book_id = 'b-audio'"))
        db.close()
    }

    @Test
    fun `migration 45 to 46 adds image_url and image_attribution columns as null and preserves existing rows`() {
        val dbPath =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext
                .getDatabasePath("migration-45-46")
                .absolutePath
        helper.createDatabase(dbPath, 45).use { db ->
            db.execSQL(
                "INSERT INTO dictionary_words (id, word, addedAtEpochMillis, definition, updated_at_epoch_millis, " +
                    "word_normalized, user_id, translation, srs_stage) " +
                    "VALUES ('dw-img', 'Efímero', 7000, 'Que dura poco', 7500, 'efimero', 'user-a', 'Ephemeral', 2)",
            )
        }

        val db = helper.runMigrationsAndValidate(dbPath, 46, true, AppDatabaseMigrations.MIGRATION_45_46)

        val columns = columnNames(db, "dictionary_words")
        assertTrue("dictionary_words is missing image_url", columns.contains("image_url"))
        assertTrue("dictionary_words is missing image_attribution", columns.contains("image_attribution"))

        db
            .query(
                "SELECT word, definition, translation, srs_stage, image_url, image_attribution " +
                    "FROM dictionary_words WHERE id = 'dw-img'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Efímero", cursor.getString(0))
                assertEquals("Que dura poco", cursor.getString(1))
                assertEquals("Ephemeral", cursor.getString(2))
                assertEquals(2, cursor.getInt(3))
                assertTrue("image_url must default to NULL", cursor.isNull(4))
                assertTrue("image_attribution must default to NULL", cursor.isNull(5))
            }
        db.close()
    }
}
