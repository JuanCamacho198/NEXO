package com.nexo.data.local

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

object AppDatabaseMigrations {
    // No-op migrations for historically missing migration paths
    // These prevent fallbackToDestructiveMigration() on clean installs from old backups
    val MIGRATION_1_2 =
        object : Migration(1, 2) {
            override fun migrate(connection: SQLiteConnection) {
                // No-op: schema unchanged between v1 and v2
            }
        }

    val MIGRATION_2_3 =
        object : Migration(2, 3) {
            override fun migrate(connection: SQLiteConnection) {
                // No-op: schema unchanged between v2 and v3
            }
        }

    val MIGRATION_3_4 =
        object : Migration(3, 4) {
            override fun migrate(connection: SQLiteConnection) {
                // No-op: schema unchanged between v3 and v4
            }
        }

    val MIGRATION_15_16 =
        object : Migration(15, 16) {
            override fun migrate(connection: SQLiteConnection) {
                // ── Phase 1: Recreate reading_stats (FK + column rename bookId→book_id) ──
                connection.execSQL("PRAGMA foreign_key_checks = OFF")

                // Row count verification
                val readingStatsCount =
                    connection
                        .prepare(
                            "SELECT COUNT(*) FROM reading_stats",
                        ).use { statement ->
                            check(statement.step()) { "count query returned no row: SELECT COUNT(*) FROM reading_stats" }
                            statement.getLong(0)
                        }

                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS reading_stats_new (
                        book_id TEXT NOT NULL PRIMARY KEY REFERENCES books(id) ON DELETE CASCADE,
                        totalMinutesRead INTEGER NOT NULL DEFAULT 0,
                        lastReadDateEpochMillis INTEGER NOT NULL DEFAULT 0,
                        sessionsCount INTEGER NOT NULL DEFAULT 0,
                        userId TEXT NOT NULL DEFAULT ''
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    INSERT INTO reading_stats_new (book_id, totalMinutesRead, lastReadDateEpochMillis, sessionsCount, userId)
                    SELECT bookId, totalMinutesRead, lastReadDateEpochMillis, sessionsCount, userId FROM reading_stats
                    """.trimIndent(),
                )
                connection.execSQL("DROP TABLE reading_stats")
                connection.execSQL("ALTER TABLE reading_stats_new RENAME TO reading_stats")

                val newReadingStatsCount =
                    connection
                        .prepare(
                            "SELECT COUNT(*) FROM reading_stats",
                        ).use { statement ->
                            check(statement.step()) { "count query returned no row: SELECT COUNT(*) FROM reading_stats" }
                            statement.getLong(0)
                        }
                if (newReadingStatsCount != readingStatsCount) {
                    throw IllegalStateException(
                        "reading_stats row count mismatch: before=$readingStatsCount after=$newReadingStatsCount",
                    )
                }

                // ── Phase 2: Recreate sync_file_mappings (add FK) ──
                val syncFileMappingCount =
                    connection
                        .prepare(
                            "SELECT COUNT(*) FROM sync_file_mappings",
                        ).use { statement ->
                            check(statement.step()) { "count query returned no row: SELECT COUNT(*) FROM sync_file_mappings" }
                            statement.getLong(0)
                        }

                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS sync_file_mappings_new (
                        drive_file_id TEXT NOT NULL PRIMARY KEY,
                        user_id TEXT NOT NULL,
                        book_id TEXT NOT NULL REFERENCES books(id) ON DELETE CASCADE,
                        local_path TEXT NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                connection.execSQL("INSERT INTO sync_file_mappings_new SELECT * FROM sync_file_mappings")
                connection.execSQL("DROP TABLE sync_file_mappings")
                connection.execSQL("ALTER TABLE sync_file_mappings_new RENAME TO sync_file_mappings")

                val newSyncFileMappingCount =
                    connection
                        .prepare(
                            "SELECT COUNT(*) FROM sync_file_mappings",
                        ).use { statement ->
                            check(statement.step()) { "count query returned no row: SELECT COUNT(*) FROM sync_file_mappings" }
                            statement.getLong(0)
                        }
                if (newSyncFileMappingCount != syncFileMappingCount) {
                    throw IllegalStateException(
                        "sync_file_mappings row count mismatch: before=$syncFileMappingCount after=$newSyncFileMappingCount",
                    )
                }

                // ── Phase 3: Recreate sync_outbox (add FK with SET NULL) ──
                val syncOutboxCount =
                    connection
                        .prepare(
                            "SELECT COUNT(*) FROM sync_outbox",
                        ).use { statement ->
                            check(statement.step()) { "count query returned no row: SELECT COUNT(*) FROM sync_outbox" }
                            statement.getLong(0)
                        }

                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS sync_outbox_new (
                        id TEXT NOT NULL PRIMARY KEY,
                        entity_type TEXT NOT NULL,
                        entity_id TEXT REFERENCES books(id) ON DELETE SET NULL,
                        operation TEXT NOT NULL,
                        payload TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        retry_count INTEGER NOT NULL DEFAULT 0,
                        last_error TEXT
                    )
                    """.trimIndent(),
                )
                connection.execSQL("INSERT INTO sync_outbox_new SELECT * FROM sync_outbox")
                connection.execSQL("DROP TABLE sync_outbox")
                connection.execSQL("ALTER TABLE sync_outbox_new RENAME TO sync_outbox")

                val newSyncOutboxCount =
                    connection
                        .prepare(
                            "SELECT COUNT(*) FROM sync_outbox",
                        ).use { statement ->
                            check(statement.step()) { "count query returned no row: SELECT COUNT(*) FROM sync_outbox" }
                            statement.getLong(0)
                        }
                if (newSyncOutboxCount != syncOutboxCount) {
                    throw IllegalStateException(
                        "sync_outbox row count mismatch: before=$syncOutboxCount after=$newSyncOutboxCount",
                    )
                }

                // ── Phase 4: Composite indexes ──
                connection.execSQL("DROP INDEX IF EXISTS index_highlights_book_id")
                connection.execSQL("DROP INDEX IF EXISTS index_bookmarks_book_id")

                // 16.json (and every schema from v16 on) declares index_reading_stats_book_id,
                // but nothing created it before MIGRATION_33_34. Every validation between v16
                // and v33 therefore expected an index that did not exist.
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_reading_stats_book_id ON reading_stats(book_id)")

                connection.execSQL("CREATE INDEX IF NOT EXISTS index_books_deleted_at_updated_at ON books(deleted_at, updated_at DESC)")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_highlights_book_id_deleted_at ON highlights(book_id, deleted_at)")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_book_id_deleted_at ON bookmarks(book_id, deleted_at)")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_reading_sessions_date_userId ON reading_sessions(date, userId)")

                // ── Phase 5: FTS5 virtual table + triggers for dictionary_words ──
                connection.execSQL(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS dictionary_words_fts USING fts5(
                        word, definition, content=dictionary_words, content_rowid=rowid
                    )
                    """.trimIndent(),
                )

                connection.execSQL("DROP TRIGGER IF EXISTS dict_ai")
                connection.execSQL("DROP TRIGGER IF EXISTS dict_ad")
                connection.execSQL("DROP TRIGGER IF EXISTS dict_au")

                connection.execSQL(
                    """
                    CREATE TRIGGER dict_ai AFTER INSERT ON dictionary_words BEGIN
                        INSERT INTO dictionary_words_fts(rowid, word, definition)
                        VALUES (new.rowid, new.word, new.definition);
                    END
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    CREATE TRIGGER dict_ad AFTER DELETE ON dictionary_words BEGIN
                        INSERT INTO dictionary_words_fts(dictionary_words_fts, rowid, word, definition)
                        VALUES ('delete', old.rowid, old.word, old.definition);
                    END
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    CREATE TRIGGER dict_au AFTER UPDATE ON dictionary_words BEGIN
                        INSERT INTO dictionary_words_fts(dictionary_words_fts, rowid, word, definition)
                        VALUES ('delete', old.rowid, old.word, old.definition);
                        INSERT INTO dictionary_words_fts(rowid, word, definition)
                        VALUES (new.rowid, new.word, new.definition);
                    END
                    """.trimIndent(),
                )

                connection.execSQL("PRAGMA foreign_key_checks = ON")
            }
        }

    val MIGRATION_16_17 =
        object : Migration(16, 17) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE books ADD COLUMN content_hash TEXT DEFAULT NULL")
            }
        }

    val MIGRATION_17_18 =
        object : Migration(17, 18) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE books ADD COLUMN reading_state TEXT NOT NULL DEFAULT 'to_read'")
                connection.execSQL("ALTER TABLE books ADD COLUMN started_at INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE books ADD COLUMN completed_at INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE books ADD COLUMN progress_percentage REAL NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE books ADD COLUMN progress_updated_at INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE books ADD COLUMN state_version INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("UPDATE books SET reading_state = CASE WHEN status = 'completed' THEN 'completed' WHEN status = 'reading' THEN 'reading' ELSE 'to_read' END")
            }
        }

    val MIGRATION_18_19 =
        object : Migration(18, 19) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE books ADD COLUMN remote_file_id TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE books ADD COLUMN remote_path TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE books ADD COLUMN remote_lifecycle TEXT NOT NULL DEFAULT 'imported'")
                connection.execSQL("ALTER TABLE books ADD COLUMN remote_catalog_version INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE books ADD COLUMN remote_cover_ref TEXT DEFAULT NULL")
            }
        }

    val MIGRATION_19_20 =
        object : Migration(19, 20) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE books ADD COLUMN remote_provider TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE books ADD COLUMN remote_protocol_version INTEGER DEFAULT NULL")
            }
        }

    val MIGRATION_20_21 =
        object : Migration(20, 21) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_sync_outbox_entity_id ON sync_outbox(entity_id)")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_sync_file_mappings_book_id ON sync_file_mappings(book_id)")
            }
        }

    /**
     * Orphan cleanup: reading_progress/bookmarks/highlights/reading_stats can
     * reference a book_id that no longer exists in books (e.g. the local copy
     * was removed while cloud progress remained, or a stale sync mapping).
     * Those rows violate the FK and crash the app at startup when remote
     * progress is applied (SQLiteConstraintException). This migration deletes
     * the orphans so a corrupt DB self-heals without requiring reinstall.
     */
    val MIGRATION_21_22 =
        object : Migration(21, 22) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("DELETE FROM reading_progress WHERE book_id NOT IN (SELECT id FROM books)")
                connection.execSQL("DELETE FROM bookmarks WHERE book_id NOT IN (SELECT id FROM books)")
                connection.execSQL("DELETE FROM highlights WHERE book_id NOT IN (SELECT id FROM books)")
                connection.execSQL("DELETE FROM reading_stats WHERE book_id NOT IN (SELECT id FROM books)")
                connection.execSQL("DELETE FROM reading_sessions WHERE book_id NOT IN (SELECT id FROM books)")
                // Sync outbox references may point to a removed book — drop those too.
                connection.execSQL("DELETE FROM sync_outbox WHERE entity_id NOT IN (SELECT id FROM books) AND entity_type IN ('READING_PROGRESS','BOOKMARK','HIGHLIGHT')")
            }
        }

    /**
     * Additive LWW write clock for reading_sessions (REQ-reading-sessions-sync-2).
     * `updated_at_epoch_millis` is the local write clock compared against the
     * remote `updated_at` during sync; `start_time` is immutable so it can't
     * serve as the clock. Additive, no data loss.
     */
    val MIGRATION_22_23 =
        object : Migration(22, 23) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE reading_sessions ADD COLUMN updated_at_epoch_millis INTEGER NOT NULL DEFAULT 0")
            }
        }

    /**
     * Book metadata extension (REQ-data-model-1/3): add the 5 new metadata
     * columns (genre/language/publisher/tags/published_date) and reinterpret
     * `user_rating` as half-units 0..10 (D1: 10=5.0 … 1=0.5, null=unrated).
     * The ×2 UPDATE runs exactly once because this is a single-step migration
     * (23 → 24). Additive; no destructive fallback.
     */
    val MIGRATION_23_24 =
        object : Migration(23, 24) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE books ADD COLUMN genre TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE books ADD COLUMN language TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE books ADD COLUMN publisher TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE books ADD COLUMN tags TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE books ADD COLUMN published_date TEXT DEFAULT NULL")
                connection.execSQL("UPDATE books SET user_rating = user_rating * 2 WHERE user_rating IS NOT NULL")
            }
        }

    val MIGRATION_14_15 =
        object : Migration(14, 15) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE books ADD COLUMN status TEXT DEFAULT NULL")
            }
        }

    val MIGRATION_13_14 =
        object : Migration(13, 14) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN definition TEXT DEFAULT NULL")
            }
        }

    val MIGRATION_12_13 =
        object : Migration(12, 13) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE highlights ADD COLUMN tag TEXT DEFAULT NULL")
            }
        }

    val MIGRATION_11_12 =
        object : Migration(11, 12) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE reading_stats ADD COLUMN userId TEXT NOT NULL DEFAULT ''")
                connection.execSQL("ALTER TABLE reading_sessions ADD COLUMN userId TEXT NOT NULL DEFAULT ''")
                connection.execSQL(
                    """
                CREATE TABLE IF NOT EXISTS dictionary_words (
                    id TEXT PRIMARY KEY NOT NULL,
                    word TEXT NOT NULL,
                    addedAtEpochMillis INTEGER NOT NULL
                )
            """,
                )
            }
        }

    val MIGRATION_10_11 =
        object : Migration(10, 11) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE sync_file_mappings RENAME COLUMN remote_path TO drive_file_id")
            }
        }

    val MIGRATION_9_10 =
        object : Migration(9, 10) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE highlights ADD COLUMN type TEXT DEFAULT NULL")
            }
        }

    val MIGRATION_8_9 =
        object : Migration(8, 9) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE books ADD COLUMN chapter_count INTEGER DEFAULT NULL")
            }
        }

    val MIGRATION_4_5 =
        object : Migration(4, 5) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE books ADD COLUMN deleted_at INTEGER")

                // The v5 schema (5.json) declares these four tables, but the migration chain
                // never created them. A v4 database upgraded through this migration therefore
                // lacked highlights/bookmarks/sync_outbox/sync_file_mappings, and every
                // runMigrationsAndValidate at v5+ failed with "Migration didn't properly
                // handle: highlights". These are the v5 shapes, not the current ones:
                // later migrations (6, 9, 10, 11, 15, ...) reshape them further.
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `highlights` (`id` TEXT NOT NULL, `book_id` TEXT NOT NULL, `cfi_range` TEXT NOT NULL, `text_content` TEXT NOT NULL, `note` TEXT, `color` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`book_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )
                    """.trimIndent(),
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_highlights_book_id ON highlights(book_id)",
                )

                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `bookmarks` (`id` TEXT NOT NULL, `book_id` TEXT NOT NULL, `cfi_location` TEXT NOT NULL, `title_or_snippet` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`book_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )
                    """.trimIndent(),
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_bookmarks_book_id ON bookmarks(book_id)",
                )

                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_outbox` (`id` TEXT NOT NULL, `entity_type` TEXT NOT NULL, `entity_id` TEXT NOT NULL, `operation` TEXT NOT NULL, `payload` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `retry_count` INTEGER NOT NULL, `last_error` TEXT, PRIMARY KEY(`id`))
                    """.trimIndent(),
                )

                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_file_mappings` (`remote_path` TEXT NOT NULL, `user_id` TEXT NOT NULL, `book_id` TEXT NOT NULL, `local_path` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`remote_path`))
                    """.trimIndent(),
                )
            }
        }

    val MIGRATION_5_6 =
        object : Migration(5, 6) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE books ADD COLUMN total_pages INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE books ADD COLUMN user_rating INTEGER DEFAULT NULL")
                connection.execSQL("ALTER TABLE reading_progress ADD COLUMN current_page INTEGER DEFAULT NULL")
            }
        }

    val MIGRATION_6_7 =
        object : Migration(6, 7) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE highlights ADD COLUMN locator_json TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE bookmarks ADD COLUMN locator_json TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE reading_progress ADD COLUMN locator_json TEXT DEFAULT NULL")
            }
        }

    val MIGRATION_7_8 =
        object : Migration(7, 8) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE books ADD COLUMN description TEXT DEFAULT NULL")
            }
        }

    /**
     * PR4 — Drop FK on sync_outbox.entity_id (breaks coalescing & offline queue after book delete)
     * and add composite index (entity_type, entity_id) for LWW coalescing lookup.
     * Previous FK SET NULL caused outbox loss when book deleted; cold backup path is FK-ordered
     * at Supabase level, local outbox must survive book deletion (payload carries bookId).
     */
    val MIGRATION_24_25 =
        object : Migration(24, 25) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("PRAGMA foreign_keys = OFF")
                val count =
                    connection
                        .prepare("SELECT COUNT(*) FROM sync_outbox")
                        .use { statement ->
                            check(statement.step()) { "count query returned no row: SELECT COUNT(*) FROM sync_outbox" }
                            statement.getLong(0)
                        }
                connection.execSQL(
                    """
                    CREATE TABLE sync_outbox_new (
                        id TEXT NOT NULL PRIMARY KEY,
                        entity_type TEXT NOT NULL,
                        entity_id TEXT,
                        operation TEXT NOT NULL,
                        payload TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        retry_count INTEGER NOT NULL DEFAULT 0,
                        last_error TEXT
                    )
                    """.trimIndent(),
                )
                connection.execSQL("INSERT INTO sync_outbox_new (id, entity_type, entity_id, operation, payload, created_at, retry_count, last_error) SELECT id, entity_type, entity_id, operation, payload, created_at, retry_count, last_error FROM sync_outbox")
                connection.execSQL("DROP TABLE sync_outbox")
                connection.execSQL("ALTER TABLE sync_outbox_new RENAME TO sync_outbox")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_sync_outbox_entity_id ON sync_outbox(entity_id)")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_sync_outbox_entity_type_entity_id ON sync_outbox(entity_type, entity_id)")
                val newCount =
                    connection
                        .prepare("SELECT COUNT(*) FROM sync_outbox")
                        .use { statement ->
                            check(statement.step()) { "count query returned no row: SELECT COUNT(*) FROM sync_outbox" }
                            statement.getLong(0)
                        }
                if (newCount != count) throw IllegalStateException("sync_outbox row count mismatch after FK removal: before=$count after=$newCount")
                connection.execSQL("PRAGMA foreign_keys = ON")
            }
        }

    /**
     * Discover catalog cache (PR3): isolated `discover_cache` table keyed by
     * query+page+provider (24h pages) and id+provider (7d details).
     * Additive only — user_books/outbox untouched.
     */
    /**
     * Addon registry (PR1): isolated installed_addons table keyed by
     * sha256(url)[0..16]. Mirrors desktop migration 0017. Additive only.
     */
    val MIGRATION_26_27 =
        object : Migration(26, 27) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS installed_addons (
                        id TEXT NOT NULL PRIMARY KEY,
                        url TEXT NOT NULL,
                        manifest_json TEXT NOT NULL,
                        enabled INTEGER NOT NULL DEFAULT 1,
                        added_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_installed_addons_url ON installed_addons(url)",
                )
            }
        }

    val MIGRATION_25_26 =
        object : Migration(25, 26) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS discover_cache (
                        `key` TEXT NOT NULL PRIMARY KEY,
                        payload TEXT NOT NULL,
                        fetched_at INTEGER NOT NULL,
                        ttl_s INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_discover_cache_fetched_at ON discover_cache(fetched_at)")
            }
        }

    /**
     * Dictionary rich entries (REQ-DRE-011, REQ-DRE-013): nine additive nullable
     * evidence columns on dictionary_words, mirroring desktop migration 0019.
     * `definition` already exists on Android, so nine of the ten shared evidence
     * columns are added here. No default, no backfill. Declared above `ALL` so
     * Kotlin initialises it before `ALL` hard-references it.
     */
    val MIGRATION_27_28 =
        object : Migration(27, 28) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN part_of_speech TEXT")
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN phonetic TEXT")
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN example TEXT")
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN quote TEXT")
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN source_book_id TEXT")
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN source_book_title TEXT")
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN source_book_author TEXT")
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN source_chapter TEXT")
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN source_locator TEXT")
            }
        }

    /**
     * Dictionary sync LWW write clock (FR-09). `updated_at_epoch_millis` is the
     * local write clock compared against the remote `updated_at` during merge;
     * `addedAtEpochMillis` means "when the word was first added", is read by the
     * list ordering and the UI date, and therefore cannot double as the clock.
     * Backfilled from `addedAtEpochMillis` so pre-existing rows keep their prior
     * LWW rank. Additive; no data loss.
     */
    val MIGRATION_28_29 =
        object : Migration(28, 29) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN updated_at_epoch_millis INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("UPDATE dictionary_words SET updated_at_epoch_millis = addedAtEpochMillis")
            }
        }

    /**
     * WU2b (storage-layout-and-sync / FR-10): drop the retired
     * `books.progress_percentage` cache, but only after folding every position it
     * still holds into canonical `reading_progress`.
     *
     * A version-skip upgrade (a device jumping straight from a pre-WU2a build to
     * this one) opens the database and runs migrations during open, BEFORE
     * `MainActivity.onCreate` could schedule any app-start backfill. The backfill
     * therefore lives INSIDE this migration: seed cache-only positions, let the
     * cache win where it is newer (or where a NULL timestamp carries real
     * divergent progress — the WU2a verify-W4 semantics), verify zero divergence,
     * and only then recreate `books` without the column. A failed verification
     * throws, so Room rolls the whole transaction back and the column (still the
     * only copy of an unmigrated position) survives.
     */
    val MIGRATION_29_30 =
        object : Migration(29, 30) {
            override fun migrate(connection: SQLiteConnection) {
                // (1) Cache-only positions: seed a canonical row.
                connection.execSQL(
                    """
                    INSERT OR IGNORE INTO reading_progress
                        (id, book_id, cfi_location, percentage, current_page, updated_at, locator_json)
                    SELECT 'progress-' || b.id, b.id, '', b.progress_percentage, NULL,
                           COALESCE(b.progress_updated_at, b.updated_at), NULL
                    FROM books b
                    WHERE b.progress_percentage > 0
                      AND NOT EXISTS (SELECT 1 FROM reading_progress rp WHERE rp.book_id = b.id)
                    """.trimIndent(),
                )

                // (2) Cache wins: a known cache timestamp strictly newer, or a NULL
                // timestamp carrying real divergent progress. Copy value and clock.
                connection.execSQL(
                    """
                    UPDATE reading_progress
                    SET percentage = (SELECT b.progress_percentage FROM books b WHERE b.id = reading_progress.book_id),
                        updated_at = (SELECT COALESCE(b.progress_updated_at, b.updated_at) FROM books b WHERE b.id = reading_progress.book_id)
                    WHERE EXISTS (
                        SELECT 1 FROM books b
                        WHERE b.id = reading_progress.book_id
                          AND b.progress_percentage > 0
                          AND (
                            (b.progress_updated_at IS NOT NULL AND b.progress_updated_at > reading_progress.updated_at)
                            OR (b.progress_updated_at IS NULL AND b.progress_percentage <> reading_progress.percentage)
                          )
                    )
                    """.trimIndent(),
                )

                // (3) Verify zero loss before dropping the only remaining copy.
                val divergent =
                    connection
                        .prepare(
                            """
                            SELECT COUNT(*) FROM books b
                            LEFT JOIN reading_progress rp ON rp.book_id = b.id
                            WHERE b.progress_percentage > 0
                              AND (
                                rp.id IS NULL
                                OR (b.progress_updated_at IS NOT NULL AND b.progress_updated_at > rp.updated_at)
                                OR (b.progress_updated_at IS NULL AND rp.percentage <> b.progress_percentage)
                              )
                            """.trimIndent(),
                        ).use { statement ->
                            check(statement.step()) { "divergence count query returned no row" }
                            statement.getLong(0)
                        }
                if (divergent != 0L) {
                    throw IllegalStateException(
                        "progress backfill incomplete before dropping books.progress_percentage: $divergent divergent row(s)",
                    )
                }

                // (4) Recreate `books` without the retired column.
                connection.execSQL("PRAGMA defer_foreign_keys = ON")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS books_new (
                        id TEXT NOT NULL,
                        title TEXT NOT NULL,
                        author TEXT,
                        cover_path TEXT,
                        file_path TEXT NOT NULL,
                        format TEXT NOT NULL,
                        total_pages INTEGER,
                        chapter_count INTEGER,
                        description TEXT,
                        user_rating INTEGER,
                        updated_at INTEGER NOT NULL,
                        deleted_at INTEGER,
                        status TEXT,
                        content_hash TEXT,
                        reading_state TEXT NOT NULL,
                        started_at INTEGER,
                        completed_at INTEGER,
                        progress_updated_at INTEGER,
                        state_version INTEGER NOT NULL,
                        remote_file_id TEXT,
                        remote_path TEXT,
                        remote_lifecycle TEXT NOT NULL,
                        remote_catalog_version INTEGER NOT NULL,
                        remote_cover_ref TEXT,
                        remote_provider TEXT,
                        remote_protocol_version INTEGER,
                        genre TEXT,
                        language TEXT,
                        publisher TEXT,
                        tags TEXT,
                        published_date TEXT,
                        PRIMARY KEY(id)
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    INSERT INTO books_new
                        (id, title, author, cover_path, file_path, format, total_pages, chapter_count,
                         description, user_rating, updated_at, deleted_at, status, content_hash, reading_state,
                         started_at, completed_at, progress_updated_at, state_version, remote_file_id, remote_path,
                         remote_lifecycle, remote_catalog_version, remote_cover_ref, remote_provider,
                         remote_protocol_version, genre, language, publisher, tags, published_date)
                    SELECT
                        id, title, author, cover_path, file_path, format, total_pages, chapter_count,
                        description, user_rating, updated_at, deleted_at, status, content_hash, reading_state,
                        started_at, completed_at, progress_updated_at, state_version, remote_file_id, remote_path,
                        remote_lifecycle, remote_catalog_version, remote_cover_ref, remote_provider,
                        remote_protocol_version, genre, language, publisher, tags, published_date
                    FROM books
                    """.trimIndent(),
                )
                connection.execSQL("DROP TABLE books")
                connection.execSQL("ALTER TABLE books_new RENAME TO books")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_books_deleted_at_updated_at ON books(deleted_at, updated_at DESC)")
                connection.execSQL("PRAGMA defer_foreign_keys = OFF")
            }
        }

    /**
     * WU3 (storage-layout-and-sync / FR-11, FR-12): index the dictionary
     * lookups and the library `reading_state` filter.
     *
     * - `dictionary_words.word_normalized` is the shared
     *   [DictionaryNormalizer] key (trim, lowercase, NFD, strip combining
     *   marks). SQL cannot reproduce NFD stripping, so existing rows are
     *   backfilled row-by-row in Kotlin before the index is created. The
     *   column/index are additive and `IF NOT EXISTS`-safe.
     * - `index_books_reading_state` serves the `observeReadingBooks` filter.
     */
    val MIGRATION_30_31 =
        object : Migration(30, 31) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN word_normalized TEXT NOT NULL DEFAULT ''")

                val backfill = mutableListOf<Pair<String, String>>()
                connection.prepare("SELECT id, word FROM dictionary_words").use { statement ->
                    while (statement.step()) {
                        backfill += statement.getText(0) to DictionaryNormalizer.normalize(statement.getText(1))
                    }
                }
                for ((id, normalized) in backfill) {
                    connection.prepare("UPDATE dictionary_words SET word_normalized = ? WHERE id = ?").use { statement ->
                        statement.bindText(1, normalized)
                        statement.bindText(2, id)
                        statement.step()
                    }
                }

                connection.execSQL("CREATE INDEX IF NOT EXISTS index_dictionary_words_word_normalized ON dictionary_words(word_normalized)")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_books_reading_state ON books(reading_state)")
            }
        }

    /**
     * Notification history (NOTIF-02): isolated `notifications` table mirroring
     * desktop migration 0021. Additive only — nothing else is touched. Enums are
     * stored as their names and the sealed target is flattened into
     * `target_kind` + `target_id`; `i18n_params` is the escaped `k=v` encoding
     * from [NotificationConverters]. The `created_at` index serves the
     * newest-first history read and the retention cutoff delete.
     */
    val MIGRATION_31_32 =
        object : Migration(31, 32) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS notifications (
                        id TEXT NOT NULL PRIMARY KEY,
                        created_at INTEGER NOT NULL,
                        source TEXT NOT NULL,
                        category TEXT NOT NULL,
                        severity TEXT NOT NULL,
                        interruption TEXT NOT NULL,
                        i18n_key TEXT NOT NULL,
                        i18n_params TEXT,
                        target_kind TEXT,
                        target_id TEXT,
                        read_at INTEGER,
                        dedup_key TEXT
                    )
                    """.trimIndent(),
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_notifications_created_at ON notifications(created_at)")
            }
        }

    /**
     * Per-account isolation (decision D1): every user-owned table gains a
     * `user_id` column so a second Google account on the same device stops
     * seeing the first account's library.
     *
     * This project has no user table and explicitly does not preserve data, so
     * each affected table is dropped and recreated with the new column plus its
     * `user_id`-leading index. `sync_outbox` is recreated from its current
     * definition (v26 shape) and `books` from the v29→v30 shape; the remaining
     * tables are recreated from their current entity definitions so the
     * exported schema matches exactly.
     */
    val MIGRATION_32_33 =
        object : Migration(32, 33) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("PRAGMA defer_foreign_keys = ON")

                connection.execSQL("DROP TABLE IF EXISTS books")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS books (
                        id TEXT NOT NULL,
                        title TEXT NOT NULL,
                        author TEXT,
                        cover_path TEXT,
                        file_path TEXT NOT NULL,
                        format TEXT NOT NULL,
                        total_pages INTEGER,
                        chapter_count INTEGER,
                        description TEXT,
                        user_rating INTEGER,
                        updated_at INTEGER NOT NULL,
                        deleted_at INTEGER,
                        status TEXT,
                        content_hash TEXT,
                        reading_state TEXT NOT NULL,
                        started_at INTEGER,
                        completed_at INTEGER,
                        progress_updated_at INTEGER,
                        state_version INTEGER NOT NULL,
                        remote_file_id TEXT,
                        remote_path TEXT,
                        remote_lifecycle TEXT NOT NULL,
                        remote_catalog_version INTEGER NOT NULL,
                        remote_cover_ref TEXT,
                        remote_provider TEXT,
                        remote_protocol_version INTEGER,
                        genre TEXT,
                        language TEXT,
                        publisher TEXT,
                        tags TEXT,
                        published_date TEXT,
                        user_id TEXT NOT NULL,
                        PRIMARY KEY(id)
                    )
                    """.trimIndent(),
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_books_reading_state ON books(reading_state)")
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_books_user_id_deleted_at_updated_at " +
                        "ON books(user_id, deleted_at, updated_at DESC)",
                )

                connection.execSQL("DROP TABLE IF EXISTS reading_progress")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS reading_progress (
                        id TEXT NOT NULL,
                        book_id TEXT NOT NULL,
                        cfi_location TEXT NOT NULL,
                        percentage REAL NOT NULL,
                        current_page INTEGER,
                        updated_at INTEGER NOT NULL,
                        locator_json TEXT,
                        user_id TEXT NOT NULL,
                        PRIMARY KEY(id),
                        FOREIGN KEY(book_id) REFERENCES books(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_reading_progress_user_id_book_id " +
                        "ON reading_progress(user_id, book_id)",
                )

                connection.execSQL("DROP TABLE IF EXISTS highlights")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS highlights (
                        id TEXT NOT NULL,
                        book_id TEXT NOT NULL,
                        cfi_range TEXT NOT NULL,
                        text_content TEXT NOT NULL,
                        note TEXT,
                        color TEXT NOT NULL,
                        updated_at INTEGER NOT NULL,
                        deleted_at INTEGER,
                        locator_json TEXT,
                        type TEXT,
                        tag TEXT,
                        user_id TEXT NOT NULL,
                        PRIMARY KEY(id),
                        FOREIGN KEY(book_id) REFERENCES books(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_highlights_user_id_book_id_deleted_at " +
                        "ON highlights(user_id, book_id, deleted_at)",
                )

                connection.execSQL("DROP TABLE IF EXISTS bookmarks")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS bookmarks (
                        id TEXT NOT NULL,
                        book_id TEXT NOT NULL,
                        cfi_location TEXT NOT NULL,
                        title_or_snippet TEXT NOT NULL,
                        updated_at INTEGER NOT NULL,
                        deleted_at INTEGER,
                        locator_json TEXT,
                        user_id TEXT NOT NULL,
                        PRIMARY KEY(id),
                        FOREIGN KEY(book_id) REFERENCES books(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_bookmarks_user_id_book_id_deleted_at " +
                        "ON bookmarks(user_id, book_id, deleted_at)",
                )

                connection.execSQL("DROP TABLE IF EXISTS dictionary_words")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS dictionary_words (
                        id TEXT NOT NULL,
                        word TEXT NOT NULL,
                        addedAtEpochMillis INTEGER NOT NULL,
                        definition TEXT,
                        part_of_speech TEXT,
                        phonetic TEXT,
                        example TEXT,
                        quote TEXT,
                        source_book_id TEXT,
                        source_book_title TEXT,
                        source_book_author TEXT,
                        source_chapter TEXT,
                        source_locator TEXT,
                        updated_at_epoch_millis INTEGER NOT NULL DEFAULT 0,
                        word_normalized TEXT NOT NULL,
                        user_id TEXT NOT NULL,
                        PRIMARY KEY(id)
                    )
                    """.trimIndent(),
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_dictionary_words_user_id ON dictionary_words(user_id)")
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_dictionary_words_word_normalized " +
                        "ON dictionary_words(word_normalized)",
                )

                connection.execSQL("DROP TABLE IF EXISTS sync_outbox")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS sync_outbox (
                        id TEXT NOT NULL,
                        entity_type TEXT NOT NULL,
                        entity_id TEXT,
                        operation TEXT NOT NULL,
                        payload TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        retry_count INTEGER NOT NULL,
                        last_error TEXT,
                        user_id TEXT NOT NULL,
                        PRIMARY KEY(id)
                    )
                    """.trimIndent(),
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_sync_outbox_entity_id ON sync_outbox(entity_id)")
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_sync_outbox_entity_type_entity_id " +
                        "ON sync_outbox(entity_type, entity_id)",
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_sync_outbox_user_id ON sync_outbox(user_id)")

                connection.execSQL("PRAGMA defer_foreign_keys = OFF")
            }
        }

    /**
     * Integrity fixes for the account-scoped tables, all in one migration
     * because they overlap on `reading_stats`:
     *
     * 1. `reading_stats` primary key becomes `(user_id, book_id)`. It was
     *    `book_id` alone, so `@Insert(REPLACE)` made a second account's stats
     *    for the same book delete the first account's row. The table is
     *    recreated empty — no production users, no rows to carry over.
     * 2. `dictionary_words` gains a UNIQUE `(user_id, word_normalized)` index.
     *    Supabase declares `unique (user_id, normalized_word)` and Rust creates
     *    `CREATE UNIQUE INDEX idx_dict_user_norm`; Android had plain indexes, so
     *    it could persist a duplicate only to have the remote upsert reject it.
     *    Existing duplicates are collapsed to the newest row per key (by
     *    `updated_at_epoch_millis`, then `addedAtEpochMillis`) so the index
     *    cannot fail on a dirty table.
     * 3. `reading_sessions.userId` and `reading_stats.userId` are renamed to
     *    `user_id` (SQLite cannot rename a column in place, so both tables are
     *    recreated). They were the only two of nine owner columns left in
     *    camelCase, added as `userId` by MIGRATION_25_26.
     *
     * The `(user_id, book_id)` primary key covers every DAO query, which always
     * supplies both columns. It does NOT cover the `book_id`-only lookup SQLite
     * runs for the FK cascade: measured on SQLite 3.35, `DELETE FROM books`
     * resolves child rows via `SEARCH reading_stats USING COVERING INDEX
     * index_reading_stats_book_id (book_id=?)`. Without that index the cascade
     * degrades to a full table scan. It is kept, and is not redundant.
     */
    val MIGRATION_33_34 =
        object : Migration(33, 34) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("PRAGMA defer_foreign_keys = ON")

                // ── Fix 1 + Fix 3: reading_stats — new PK, renamed owner column ──
                connection.execSQL("DROP TABLE IF EXISTS reading_stats")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS reading_stats (
                        book_id TEXT NOT NULL,
                        totalMinutesRead INTEGER NOT NULL,
                        lastReadDateEpochMillis INTEGER NOT NULL,
                        sessionsCount INTEGER NOT NULL,
                        user_id TEXT NOT NULL,
                        PRIMARY KEY(user_id, book_id),
                        FOREIGN KEY(book_id) REFERENCES books(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_reading_stats_book_id ON reading_stats(book_id)",
                )

                // ── Fix 3: reading_sessions — renamed owner column ──
                connection.execSQL("ALTER TABLE reading_sessions RENAME TO reading_sessions_old")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS reading_sessions (
                        id TEXT NOT NULL,
                        book_id TEXT NOT NULL,
                        start_time INTEGER NOT NULL,
                        duration_minutes INTEGER NOT NULL,
                        date INTEGER NOT NULL,
                        user_id TEXT NOT NULL,
                        updated_at_epoch_millis INTEGER NOT NULL,
                        PRIMARY KEY(id),
                        FOREIGN KEY(book_id) REFERENCES books(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    "INSERT INTO reading_sessions (id, book_id, start_time, duration_minutes, date, user_id, updated_at_epoch_millis) " +
                        "SELECT id, book_id, start_time, duration_minutes, date, userId, updated_at_epoch_millis " +
                        "FROM reading_sessions_old",
                )
                connection.execSQL("DROP TABLE reading_sessions_old")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_reading_sessions_book_id ON reading_sessions(book_id)")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_reading_sessions_date ON reading_sessions(date)")
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_reading_sessions_date_user_id ON reading_sessions(date, user_id)",
                )

                // ── Fix 2: dictionary_words — collapse duplicates, then enforce uniqueness ──
                // No window function here: ROW_NUMBER() OVER (...) needs SQLite 3.25
                // (2018), but minSdk = 26 (Android 8.0) ships SQLite 3.18, where the
                // same statement is a syntax error and would crash the app on open.
                // The correlated NOT EXISTS below is equivalent and works on 3.18.
                // The trailing `d.id > keep.id` tiebreak makes the ordering total:
                // two rows sharing both timestamps can no longer delete each other.
                connection.execSQL(
                    """
                    DELETE FROM dictionary_words
                    WHERE EXISTS (
                        SELECT 1 FROM dictionary_words AS keep
                        WHERE keep.user_id = dictionary_words.user_id
                          AND keep.word_normalized = dictionary_words.word_normalized
                          AND (
                              keep.updated_at_epoch_millis > dictionary_words.updated_at_epoch_millis
                              OR (
                                  keep.updated_at_epoch_millis = dictionary_words.updated_at_epoch_millis
                                  AND keep.addedAtEpochMillis > dictionary_words.addedAtEpochMillis
                              )
                              OR (
                                  keep.updated_at_epoch_millis = dictionary_words.updated_at_epoch_millis
                                  AND keep.addedAtEpochMillis = dictionary_words.addedAtEpochMillis
                                  AND keep.id > dictionary_words.id
                              )
                          )
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_dictionary_words_user_id_word_normalized " +
                        "ON dictionary_words(user_id, word_normalized)",
                )
                // The unique composite index cannot replace the plain one: the
                // DAO's prefix `search()` keeps its range on `word_normalized`,
                // and a composite index leading with `user_id` was measured to
                // fall back to a full table scan there.
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_dictionary_words_word_normalized " +
                        "ON dictionary_words(word_normalized)",
                )

                connection.execSQL("PRAGMA defer_foreign_keys = OFF")
            }
        }

    /**
     * Reader selection translation (MyMemory). Isolated `translation_cache`
     * table — device-local machine translations keyed by `(lang_pair,
     * word_normalized)`, never synced and never account-scoped. Additive only.
     */
    val MIGRATION_34_35 =
        object : Migration(34, 35) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS translation_cache (
                        id TEXT NOT NULL PRIMARY KEY,
                        original_text TEXT NOT NULL,
                        word_normalized TEXT NOT NULL,
                        lang_pair TEXT NOT NULL,
                        translated_text TEXT NOT NULL,
                        created_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_translation_cache_lang_pair_word_normalized " +
                        "ON translation_cache(lang_pair, word_normalized)",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_translation_cache_created_at " +
                        "ON translation_cache(created_at)",
                )
            }
        }

    /**
     * Account-scopes the translation cache (T3 of `translation-preferences`).
     *
     * The table gains `user_id` and swaps its lookup index for one that leads
     * with the owner, so a query can never read another account's row.
     *
     * ## Existing rows are discarded
     *
     * The v35 table was global and carried no owner. A translation result is
     * owner-neutral, but the row records *which word an account looked up*, and
     * there is no way to attribute a pre-existing row to an account after the
     * fact — guessing would leak one account's history into another, the exact
     * defect this migration exists to close. The data is a regenerable cache, so
     * the honest move is to drop it and refill on the next lookup. This mirrors
     * the same call made for `reading_stats` in MIGRATION_33_34.
     *
     * The table is recreated rather than ALTERed because SQLite cannot add a
     * NOT NULL column with a non-constant-less index in one step here, and a
     * recreate keeps `PRAGMA table_info` and the exported schema identical.
     */
    val MIGRATION_35_36 =
        object : Migration(35, 36) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("DROP TABLE IF EXISTS translation_cache")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS translation_cache (
                        id TEXT NOT NULL,
                        user_id TEXT NOT NULL,
                        original_text TEXT NOT NULL,
                        word_normalized TEXT NOT NULL,
                        lang_pair TEXT NOT NULL,
                        translated_text TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        PRIMARY KEY(id)
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_translation_cache_user_id_lang_pair_word_normalized " +
                        "ON translation_cache(user_id, lang_pair, word_normalized)",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_translation_cache_user_id_created_at " +
                        "ON translation_cache(user_id, created_at)",
                )
            }
        }

    /**
     * Reader selection definitions (T5 of `android-define-selection`).
     * Isolated `definition_cache` table — device-local definition lookups keyed
     * by the SHA-256 of `(owner, readerLanguage, wordLanguage, word)` and
     * scoped by `user_id` so a lookup can never cross the owner boundary.
     *
     * Both languages are inside the identity because the cascade resolves
     * differently per reader language AND reads a different `{{lengua|XX}}`
     * section per word language; a definition in a different language is a
     * different answer. Never synced. Additive only.
     *
     * The unique `(user_id, key)` index makes a re-cache an in-place REPLACE
     * instead of a duplicate; `(user_id, created_at)` serves the retention
     * sweep, mirroring the translation cache.
     */
    val MIGRATION_36_37 =
        object : Migration(36, 37) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS definition_cache (
                        `key` TEXT NOT NULL,
                        user_id TEXT NOT NULL,
                        word TEXT NOT NULL,
                        word_normalized TEXT NOT NULL,
                        word_language TEXT NOT NULL,
                        reader_language TEXT NOT NULL,
                        payload TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        PRIMARY KEY(`key`)
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_definition_cache_user_id_key " +
                        "ON definition_cache(user_id, `key`)",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_definition_cache_user_id_created_at " +
                        "ON definition_cache(user_id, created_at)",
                )
            }
        }

    /**
     * PDF highlight geometry (P3-T1 of `android-pdfjs-phase3-highlights`).
     *
     * Two nullable columns, no table rebuild: `page` (1-based, PDF only) and `rect_json`
     * (the approved `{"v":1,"rects":[…]}`, page-relative CSS px at scale 1). Every existing
     * row migrates with both NULL, which is exactly the "EPUB highlight / legacy PDF row"
     * state the readers and the sync tolerate, so old highlights keep opening untouched.
     */
    val MIGRATION_37_38 =
        object : Migration(37, 38) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE highlights ADD COLUMN page INTEGER")
                connection.execSQL("ALTER TABLE highlights ADD COLUMN rect_json TEXT")
            }
        }

    /**
     * Least-recently-used retention for the two lookup caches (offline
     * dictionary and translation): a `last_used_at` column on each, backfilled
     * from `created_at` so existing rows keep their order, plus the
     * `(user_id, last_used_at)` index the sweep sorts on. Additive, no rebuild.
     */
    val MIGRATION_38_39 =
        object : Migration(38, 39) {
            override fun migrate(connection: SQLiteConnection) {
                for (table in listOf("definition_cache", "translation_cache")) {
                    connection.execSQL("ALTER TABLE $table ADD COLUMN last_used_at INTEGER NOT NULL DEFAULT 0")
                    connection.execSQL("UPDATE $table SET last_used_at = created_at")
                    connection.execSQL(
                        "CREATE INDEX IF NOT EXISTS index_${table}_user_id_last_used_at " +
                            "ON $table(user_id, last_used_at)",
                    )
                }
            }
        }

    /**
     * Per-field user state on `books` (rating, manual status, favorite), each with
     * its own last-write-wins stamp. A manual status exists only where the user
     * chose one: the old explicit `status` column maps across (and is cleared);
     * `reading_state` is progress-derived, so it never becomes a manual choice.
     * Ratings stay in half-units (1..10); 0 or negative means unrated and becomes NULL.
     * Existing ratings and manual statuses of books already in the cloud catalog
     * are queued once so the other devices see them; remote stamps still arbitrate.
     */
    val MIGRATION_39_40 =
        object : Migration(39, 40) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE books ADD COLUMN rating_updated_at INTEGER")
                connection.execSQL("ALTER TABLE books ADD COLUMN reading_status TEXT")
                connection.execSQL("ALTER TABLE books ADD COLUMN reading_status_updated_at INTEGER")
                connection.execSQL("ALTER TABLE books ADD COLUMN is_favorite INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE books ADD COLUMN favorite_updated_at INTEGER")
                connection.execSQL("UPDATE books SET user_rating = NULL WHERE user_rating <= 0")
                connection.execSQL("UPDATE books SET rating_updated_at = updated_at WHERE user_rating IS NOT NULL")
                connection.execSQL(
                    "UPDATE books SET reading_status = CASE status " +
                        "WHEN 'plan_to_read' THEN 'to_read' WHEN 'completed' THEN 'completed' WHEN 'reading' THEN 'reading' END, " +
                        "reading_status_updated_at = updated_at " +
                        "WHERE status IN ('plan_to_read', 'completed', 'reading')",
                )
                connection.execSQL("UPDATE books SET status = NULL")
                val stamp = "strftime('%Y-%m-%dT%H:%M:%fZ', updated_at / 1000.0, 'unixepoch')"
                val queueable = "deleted_at IS NULL AND user_id <> '' AND remote_path IS NOT NULL AND remote_path <> ''"
                connection.execSQL(
                    "INSERT OR IGNORE INTO sync_outbox (id, entity_type, entity_id, operation, payload, created_at, retry_count, user_id) " +
                        "SELECT 'outbox-mig40-' || id || '-rating', 'BOOK_STATE', id || ':rating', 'UPDATE', " +
                        "'{\"bookId\":\"' || id || '\",\"field\":\"rating\",\"value\":' || (user_rating / 2.0) || ',\"updatedAt\":\"' || $stamp || '\"}', " +
                        "updated_at, 0, user_id FROM books WHERE user_rating IS NOT NULL AND $queueable",
                )
                connection.execSQL(
                    "INSERT OR IGNORE INTO sync_outbox (id, entity_type, entity_id, operation, payload, created_at, retry_count, user_id) " +
                        "SELECT 'outbox-mig40-' || id || '-status', 'BOOK_STATE', id || ':readingStatus', 'UPDATE', " +
                        "'{\"bookId\":\"' || id || '\",\"field\":\"readingStatus\",\"value\":\"' || reading_status || '\",\"updatedAt\":\"' || $stamp || '\"}', " +
                        "updated_at, 0, user_id FROM books WHERE reading_status IS NOT NULL AND $queueable",
                )
            }
        }

    val MIGRATION_40_41 =
        object : Migration(40, 41) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `collections` (`id` TEXT NOT NULL, `user_id` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                        "`color` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`))",
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS `index_collections_user_id_deleted_at` ON `collections` (`user_id`, `deleted_at`)")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `collection_books` (`collection_id` TEXT NOT NULL, `book_id` TEXT NOT NULL, " +
                        "`user_id` TEXT NOT NULL, `added_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, " +
                        "PRIMARY KEY(`collection_id`, `book_id`))",
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS `index_collection_books_book_id` ON `collection_books` (`book_id`)")
                connection.execSQL("CREATE INDEX IF NOT EXISTS `index_collection_books_user_id` ON `collection_books` (`user_id`)")
            }
        }

    /**
     * Addon provenance on imported books (protocol v3). Three additive nullable
     * columns — an existing local import has no provenance and nothing is
     * backfilled, because guessing it would be wrong. `source_item_id` carries
     * the frozen protocol id (`gutenberg:1342`) so the library can answer
     * "do I already own this?". The index is non-unique on purpose: a partial
     * unique index (`WHERE source_item_id IS NOT NULL`) cannot be expressed as a
     * Room annotation, so uniqueness is enforced by the DAO query instead.
     */
    val MIGRATION_41_42 =
        object : Migration(41, 42) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE books ADD COLUMN source_addon_id TEXT")
                connection.execSQL("ALTER TABLE books ADD COLUMN source_item_id TEXT")
                connection.execSQL("ALTER TABLE books ADD COLUMN isbn13 TEXT")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_books_source_item_id ON books(source_item_id)")
            }
        }

    /**
     * Addon sync priority + LWW stamp on installed_addons. Existing rows keep
     * their install order: position becomes the 0-based rank by (added_at, id),
     * and updated_at starts at added_at so first-sync can push them.
     */
    val MIGRATION_42_43 =
        object : Migration(42, 43) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE installed_addons ADD COLUMN position INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE installed_addons ADD COLUMN updated_at_epoch_millis INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("UPDATE installed_addons SET updated_at_epoch_millis = added_at")
                connection.execSQL(
                    "UPDATE installed_addons SET position = (" +
                        "SELECT COUNT(*) FROM installed_addons a " +
                        "WHERE a.added_at < installed_addons.added_at " +
                        "OR (a.added_at = installed_addons.added_at AND a.id < installed_addons.id))",
                )
            }
        }

    /**
     * Local-only manifest refresh + health columns on installed_addons. Never
     * synced: outbox payloads stay the full synced row, so these columns default
     * to absent/zero and an existing row is untouched until it refreshes.
     */
    val MIGRATION_43_44 =
        object : Migration(43, 44) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE installed_addons ADD COLUMN manifest_etag TEXT")
                connection.execSQL("ALTER TABLE installed_addons ADD COLUMN manifest_checked_at INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE installed_addons ADD COLUMN last_error_code TEXT")
                connection.execSQL("ALTER TABLE installed_addons ADD COLUMN last_error_at INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE installed_addons ADD COLUMN last_ok_at INTEGER NOT NULL DEFAULT 0")
            }
        }

    /**
     * Dictionary translation + Leitner SRS (stages 0..5) columns on
     * `dictionary_words`, mirroring Supabase `user_dictionary_words` and
     * Desktop SQLite. Additive only; existing rows default to `srs_stage = 0`
     * (due immediately) and NULL translation / review timestamps.
     */
    val MIGRATION_44_45 =
        object : Migration(44, 45) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN translation TEXT")
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN srs_stage INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN next_review_at_epoch_millis INTEGER")
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN last_reviewed_at_epoch_millis INTEGER")
            }
        }

    /**
     * Visual mnemonic columns (`image_url`, `image_attribution`) on
     * `dictionary_words`, mirroring Supabase `user_dictionary_words` and
     * Desktop SQLite. Additive nullable columns; existing rows default to NULL.
     */
    val MIGRATION_45_46 =
        object : Migration(45, 46) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN image_url TEXT")
                connection.execSQL("ALTER TABLE dictionary_words ADD COLUMN image_attribution TEXT")
            }
        }

    /**
     * Audiobook track manifest: per-book ordered tracks with a cascade FK to
     * `books` and a unique `(book_id, track_index)` index. Additive only.
     */
    val MIGRATION_46_47 =
        object : Migration(46, 47) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `audiobook_tracks` (" +
                        "`id` TEXT NOT NULL, `book_id` TEXT NOT NULL, `track_index` INTEGER NOT NULL, " +
                        "`title` TEXT NOT NULL, `local_path` TEXT, `remote_url` TEXT, " +
                        "`duration_ms` INTEGER NOT NULL, `byte_size` INTEGER NOT NULL, PRIMARY KEY(`id`), " +
                        "FOREIGN KEY(`book_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                connection.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_audiobook_tracks_book_id_track_index` " +
                        "ON `audiobook_tracks` (`book_id`, `track_index`)",
                )
            }
        }

    /** Whispersync pairing: one EPUB per audiobook, both FKs cascade on delete. */
    val MIGRATION_47_48 =
        object : Migration(47, 48) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `audiobook_epub_links` (" +
                        "`audiobook_id` TEXT NOT NULL, `epub_book_id` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`audiobook_id`), " +
                        "FOREIGN KEY(`audiobook_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                        "FOREIGN KEY(`epub_book_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_audiobook_epub_links_epub_book_id` " +
                        "ON `audiobook_epub_links` (`epub_book_id`)",
                )
            }
        }

    /** Embedded chapter start offset (ms) for multi-chapter `.m4b`/`.m4a` tracks. */
    val MIGRATION_48_49 =
        object : Migration(48, 49) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "ALTER TABLE `audiobook_tracks` ADD COLUMN `start_ms` INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

    val ALL =
        arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
            MIGRATION_17_18,
            MIGRATION_18_19,
            MIGRATION_19_20,
            MIGRATION_20_21,
            MIGRATION_21_22,
            MIGRATION_22_23,
            MIGRATION_23_24,
            MIGRATION_24_25,
            MIGRATION_25_26,
            MIGRATION_26_27,
            MIGRATION_27_28,
            MIGRATION_28_29,
            MIGRATION_29_30,
            MIGRATION_30_31,
            MIGRATION_31_32,
            MIGRATION_32_33,
            MIGRATION_33_34,
            MIGRATION_34_35,
            MIGRATION_35_36,
            MIGRATION_36_37,
            MIGRATION_37_38,
            MIGRATION_38_39,
            MIGRATION_39_40,
            MIGRATION_40_41,
            MIGRATION_41_42,
            MIGRATION_42_43,
            MIGRATION_43_44,
            MIGRATION_44_45,
            MIGRATION_45_46,
            MIGRATION_46_47,
            MIGRATION_47_48,
            MIGRATION_48_49,
        )
}
