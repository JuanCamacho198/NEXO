use std::fs;
use std::path::{Path, PathBuf};

use chrono::Utc;
use rusqlite::OptionalExtension;
use rusqlite::{params, Connection};
use tauri::{AppHandle, Manager};

use crate::error::{AppError, AppResult};

const MIGRATIONS: [(&str, &str); 46] = [
    ("0001_init", include_str!("../migrations/0001_init.sql")),
    ("0002_books", include_str!("../migrations/0002_books.sql")),
    ("0003_highlights", include_str!("../migrations/0003_highlights.sql")),
    ("0004_desktop_feature_parity", include_str!("../migrations/0004_desktop_feature_parity.sql")),
    ("0005_hidden_books", include_str!("../migrations/0005_hidden_books.sql")),
    ("0006_collections", include_str!("../migrations/0006_collections.sql")),
    (
        "0007_highlight_note_and_page_contract",
        include_str!("../migrations/0007_highlight_note_and_page_contract.sql"),
    ),
    ("0008_queue_and_perf_indexes", include_str!("../migrations/0008_queue_and_perf_indexes.sql")),
    ("0009_dictionary_tags", include_str!("../migrations/0009_dictionary_tags.sql")),
    ("0010_book_genre", include_str!("../migrations/0010_book_genre.sql")),
    ("0011_book_metadata", include_str!("../migrations/0011_book_metadata.sql")),
    ("0012_reading_status", include_str!("../migrations/0012_reading_status.sql")),
    ("0013_sync_outbox", include_str!("../migrations/0013_sync_outbox.sql")),
    ("0014_reading_sessions_sync", include_str!("../migrations/0014_reading_sessions_sync.sql")),
    ("0015_dictionary_sync", include_str!("../migrations/0015_dictionary_sync.sql")),
    ("0016_discover_cache", include_str!("../migrations/0016_discover_cache.sql")),
    ("0017_addon_registry", include_str!("../migrations/0017_addon_registry.sql")),
    ("0018_addon_consent", include_str!("../migrations/0018_addon_consent.sql")),
    (
        "0019_dictionary_rich_entries",
        include_str!("../migrations/0019_dictionary_rich_entries.sql"),
    ),
    (
        "0020_drop_dictionary_favorite",
        include_str!("../migrations/0020_drop_dictionary_favorite.sql"),
    ),
    ("0021_notifications", include_str!("../migrations/0021_notifications.sql")),
    ("0022_bookmark_locator", include_str!("../migrations/0022_bookmark_locator.sql")),
    ("0023_outbox_owner", include_str!("../migrations/0023_outbox_owner.sql")),
    (
        "0024_translation_preferences_and_cache",
        include_str!("../migrations/0024_translation_preferences_and_cache.sql"),
    ),
    ("0025_definition_cache", include_str!("../migrations/0025_definition_cache.sql")),
    ("0026_definition_language", include_str!("../migrations/0026_definition_language.sql")),
    (
        "0027_book_translation_source",
        include_str!("../migrations/0027_book_translation_source.sql"),
    ),
    ("0028_backfill_book_language", include_str!("../migrations/0028_backfill_book_language.sql")),
    ("0029_highlight_rect_json", include_str!("../migrations/0029_highlight_rect_json.sql")),
    ("0030_lookup_cache_lru", include_str!("../migrations/0030_lookup_cache_lru.sql")),
    ("0031_book_user_state_sync", include_str!("../migrations/0031_book_user_state_sync.sql")),
    (
        "0032_book_descriptive_metadata",
        include_str!("../migrations/0032_book_descriptive_metadata.sql"),
    ),
    (
        "0033_progress_current_chapter",
        include_str!("../migrations/0033_progress_current_chapter.sql"),
    ),
    ("0034_half_star_ratings", include_str!("../migrations/0034_half_star_ratings.sql")),
    ("0035_book_provenance", include_str!("../migrations/0035_book_provenance.sql")),
    ("0036_addon_sync_fields", include_str!("../migrations/0036_addon_sync_fields.sql")),
    ("0037_addon_resilience", include_str!("../migrations/0037_addon_resilience.sql")),
    ("0037_torrent_transfers", include_str!("../migrations/0037_torrent_transfers.sql")),
    ("0038_torrent_import", include_str!("../migrations/0038_torrent_import.sql")),
    (
        "0039_torrent_failure_isolation",
        include_str!("../migrations/0039_torrent_failure_isolation.sql"),
    ),
    ("0040_torrent_improvements", include_str!("../migrations/0040_torrent_improvements.sql")),
    (
        "0041_dictionary_srs_and_translation",
        include_str!("../migrations/0041_dictionary_srs_and_translation.sql"),
    ),
    ("0042_dictionary_images", include_str!("../migrations/0042_dictionary_images.sql")),
    ("0043_audiobook_tracks", include_str!("../migrations/0043_audiobook_tracks.sql")),
    ("0044_audiobook_links", include_str!("../migrations/0044_audiobook_links.sql")),
    (
        "0045_audiobook_track_start_ms",
        include_str!("../migrations/0045_audiobook_track_start_ms.sql"),
    ),
];

pub fn resolve_db_path(app: &AppHandle) -> AppResult<PathBuf> {
    let app_data_dir = app.path().app_data_dir()?;
    fs::create_dir_all(&app_data_dir)?;
    Ok(app_data_dir.join("nexo.db"))
}

pub fn open_and_migrate(db_path: &Path) -> AppResult<Connection> {
    let mut connection = Connection::open(db_path)?;
    // Cap SQLite page cache (~2 MB) and enable WAL so FTS search indexes never
    // grow unbounded in RSS and concurrent reads/writes don't stall.
    connection.execute_batch(
        "PRAGMA foreign_keys = ON;
         PRAGMA journal_mode = WAL;
         PRAGMA synchronous = NORMAL;
         PRAGMA temp_store = MEMORY;
         PRAGMA cache_size = -2000;",
    )?;

    connection.execute(
        "CREATE TABLE IF NOT EXISTS schema_migrations (
           name TEXT PRIMARY KEY,
           applied_at TEXT NOT NULL
         )",
        [],
    )?;

    for (name, sql) in MIGRATIONS {
        let applied: Option<i32> = connection
            .query_row("SELECT 1 FROM schema_migrations WHERE name = ?1 LIMIT 1", [name], |row| {
                row.get(0)
            })
            .optional()?;
        if applied.is_some() {
            continue;
        }

        let tx = connection.transaction()?;
        let migration_result = tx.execute_batch(sql);
        match migration_result {
            Ok(_) => {}
            Err(error)
                if (name == "0002_books" && is_duplicate_column_replay_safe(&tx)?)
                    || (name == "0005_hidden_books" && has_column(&tx, "books", "hidden_at")?)
                    || (name == "0007_highlight_note_and_page_contract"
                        && has_column(&tx, "highlights", "note")?)
                    || (name == "0010_book_genre" && has_column(&tx, "books", "genre")?)
                    || (name == "0011_book_metadata" && has_column(&tx, "books", "language")?)
                    || (name == "0015_dictionary_sync"
                        && has_column(&tx, "dictionary_words", "user_id")?)
                    || (name == "0022_bookmark_locator"
                        && has_column(&tx, "bookmarks", "cfi_location")?)
                    || (name == "0023_outbox_owner"
                        && has_column(&tx, "sync_outbox", "user_id")?)
                    || (name == "0029_highlight_rect_json"
                        && has_column(&tx, "highlights", "rect_json")?)
                    || (name == "0030_lookup_cache_lru"
                        && has_column(&tx, "translation_cache", "last_used_at")?)
                    || (name == "0031_book_user_state_sync"
                        && has_column(&tx, "book_collections", "deleted_at")?)
                    || (name == "0032_book_descriptive_metadata"
                        && has_column(&tx, "books", "chapter_count")?)
                    || (name == "0033_progress_current_chapter"
                        && has_column(&tx, "reading_progress", "current_chapter")?)
                    || (name == "0036_addon_sync_fields"
                        && has_column(&tx, "installed_addons", "updated_at")?)
                    || (name == "0037_addon_resilience"
                        && has_column(&tx, "installed_addons", "last_ok_at")?)
                    || (name == "0040_torrent_improvements"
                        && has_column(&tx, "torrent_transfers", "error_message")?)
                    // 0014/0019 are all-or-nothing batches of ADD COLUMN statements, so the
                    // last column is the completion marker: SQLite applies a batch with
                    // execute_batch atomically, so either every column landed or none did.
                    // The incomplete non-replayable branches (batch aborted part-way) cannot
                    // be repaired here without table surgery; they fall through and surface
                    // the original error instead of being silently accepted.
                    || (name == "0014_reading_sessions_sync"
                        && has_column(&tx, "reading_sessions", "updated_at_epoch_millis")?)
                    || (name == "0019_dictionary_rich_entries"
                        && has_column(&tx, "dictionary_words", "source_locator")?)
                    || (name == "0041_dictionary_srs_and_translation"
                        && has_column(&tx, "dictionary_words", "last_reviewed_at")?)
                    || (name == "0042_dictionary_images"
                        && has_column(&tx, "dictionary_words", "image_attribution")?)
                    || (name == "0045_audiobook_track_start_ms"
                        && has_column(&tx, "audiobook_tracks", "start_ms")?)
                    // 0020 DROPS a column, so its guard is inverted: already-applied means
                    // is_favorite is ABSENT. A positive has_column probe here would be exactly
                    // backwards and would mask the real "no such column" failure.
                    || (name == "0020_drop_dictionary_favorite"
                        && !has_column(&tx, "dictionary_words", "is_favorite")?) =>
            {
                // These migrations are re-runnable because a crash between the batch and the
                // ledger insert leaves the schema changed with schema_migrations still empty,
                // replaying them on the next launch. ADDs then fail on "duplicate column name"
                // and 0020's DROP fails on "no such column"; both are benign replays once the
                // column probe confirms the migration's end state. Without the arms the error
                // propagates out of open_and_migrate and the app cannot open its database.
                let _ = error;
            }
            Err(error) => return Err(error.into()),
        }

        tx.execute(
            "INSERT INTO schema_migrations (name, applied_at) VALUES (?1, ?2)",
            (name, Utc::now().to_rfc3339()),
        )?;
        tx.commit()?;
    }

    ensure_queue_schema(&connection)?;
    recover_expired_job_leases(&connection)?;

    // The 0028 backfill's data repair: repairing `books.language` for rows the
    // download path left NULL. It runs AFTER the ledger records the migration,
    // so it is invoked on every launch; it is idempotent because it only ever
    // addresses rows whose `language IS NULL`, so a second launch is a no-op.
    // A failure here must never prevent the app from opening its database — a
    // library that cannot be listed at all is far worse than a few books whose
    // language stays unknown — so the outcome is logged and swallowed.
    if let Err(err) = backfill_book_language(&connection) {
        eprintln!("backfill_book_language failed: {}", err);
    }

    // Same contract as the backfill above: idempotent, logged, never fatal.
    match crate::commands::outbox::adopt_ownerless_outbox_rows(&connection) {
        Ok(result) if result.adopted > 0 || result.left > 0 => eprintln!(
            "sync_outbox: adopted {} ownerless row(s) from their payload userId; {} left with no derivable owner",
            result.adopted, result.left
        ),
        Ok(_) => {}
        Err(err) => eprintln!("adopt_ownerless_outbox_rows failed: {}", err),
    }

    Ok(connection)
}

/// Read each book's declared language from the OPF of its EPUB and write it into
/// `books.language`, but ONLY for rows whose `language IS NULL`.
///
/// This is the data half of migration `0028_backfill_book_language`; see that
/// file for WHY the backfill exists and what NULL means. Its rules, restated in
/// the shape the code enforces:
///
///   * A row that already has a language is never selected, so a manual import's
///     value (or a previous run's) cannot be overwritten.
///   * A file that cannot be read, is missing, or is not an EPUB is SKIPPED and
///     the loop continues: the row keeps NULL rather than aborting the run. This
///     is the sqlite "one bad row must not stop the sweep" contract.
///   * A readable OPF that declares NO language leaves the row NULL. That NULL
///     is CORRECT and is not distinguished from the previous case in the stored
///     data — both stay NULL, and neither is written with a guess.
///
/// Ownership: `books` has no `user_id` / owner column in this schema (a single
/// local library per install — see the migration header), so there is nothing to
/// scope by here. If an owner column is ever added, the per-row `UPDATE … WHERE
/// id = ?` below is the one place a predicate must be added.
pub fn backfill_book_language(connection: &Connection) -> AppResult<u64> {
    let candidates: Vec<(String, String)> = {
        let mut statement = connection.prepare(
            "SELECT id, file_path
             FROM books
             WHERE language IS NULL AND deleted_at IS NULL",
        )?;
        let rows = statement.query_map([], |row| Ok((row.get(0)?, row.get(1)?)))?;
        rows.collect::<Result<Vec<_>, _>>()?
    };

    let mut repaired: u64 = 0;
    for (book_id, file_path) in candidates {
        // A file that cannot be read is skipped, not fatal: the row keeps NULL
        // and the sweep moves on.
        let Ok(data) = fs::read(&file_path) else {
            continue;
        };
        // Same extraction the import path uses, through the same in-memory
        // seekable reader the sync path now uses — no second parser.
        let Ok(doc) = epub::doc::EpubDoc::from_reader(std::io::Cursor::new(&data)) else {
            continue;
        };
        let declared = doc
            .mdata("language")
            .map(|meta| meta.value.trim().to_string())
            .filter(|value| !value.is_empty());
        let Some(language) = declared else {
            // Read, and genuinely declares no language: NULL is the answer.
            continue;
        };

        // The `language IS NULL` guard is repeated here so the write is correct
        // even if a concurrent writer filled the column between the SELECT and
        // this UPDATE: the value that arrived first wins, and a re-run is a
        // no-op.
        repaired += connection.execute(
            "UPDATE books
             SET language = ?1
             WHERE id = ?2 AND language IS NULL",
            params![language, book_id],
        )? as u64;
    }

    Ok(repaired)
}

fn ensure_queue_schema(connection: &Connection) -> AppResult<()> {
    let jobs_table_exists: Option<i32> = connection
        .query_row(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='jobs' LIMIT 1",
            [],
            |row| row.get(0),
        )
        .optional()?;

    if jobs_table_exists.is_none() {
        return Err(AppError::InvalidInput(
            "Queue schema missing after migration: jobs table not found".to_string(),
        ));
    }

    let due_index_exists: Option<i32> = connection
        .query_row(
            "SELECT 1 FROM sqlite_master WHERE type='index' AND name='idx_jobs_state_next_run_at' LIMIT 1",
            [],
            |row| row.get(0),
        )
        .optional()?;

    if due_index_exists.is_none() {
        return Err(AppError::InvalidInput(
            "Queue schema missing after migration: idx_jobs_state_next_run_at not found"
                .to_string(),
        ));
    }

    Ok(())
}

fn recover_expired_job_leases(connection: &Connection) -> AppResult<()> {
    let now = Utc::now().to_rfc3339();
    connection.execute(
        "UPDATE jobs
         SET state = 'queued',
             lease_expires_at = NULL,
             next_run_at = ?1,
             updated_at = ?1,
             last_error = COALESCE(last_error, 'lease expired before startup recovery')
         WHERE state = 'running'
           AND lease_expires_at IS NOT NULL
           AND lease_expires_at <= ?1",
        params![now],
    )?;

    Ok(())
}

fn is_duplicate_column_replay_safe(connection: &Connection) -> AppResult<bool> {
    let mut statement = connection.prepare("PRAGMA table_info(books)")?;
    let rows = statement.query_map([], |row| row.get::<_, String>(1))?;
    let mut names: Vec<String> = Vec::new();
    for name in rows {
        names.push(name?);
    }

    Ok(["sync_status", "current_page", "total_pages"]
        .iter()
        .all(|required| names.iter().any(|name| name == required)))
}

pub fn verify_queue_health(connection: &Connection) -> AppResult<QueueHealth> {
    let jobs_table_exists: Option<i32> = connection
        .query_row(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='jobs' LIMIT 1",
            [],
            |row| row.get(0),
        )
        .optional()?;

    if jobs_table_exists.is_none() {
        return Ok(QueueHealth {
            status: HealthStatus::Missing,
            warnings: vec!["jobs table does not exist".to_string()],
        });
    }

    let due_index_exists: Option<i32> = connection
        .query_row(
            "SELECT 1 FROM sqlite_master WHERE type='index' AND name='idx_jobs_state_next_run_at' LIMIT 1",
            [],
            |row| row.get(0),
        )
        .optional()?;

    let dedupe_index_exists: Option<i32> = connection
        .query_row(
            "SELECT 1 FROM sqlite_master WHERE type='index' AND name='idx_jobs_dedupe_key' LIMIT 1",
            [],
            |row| row.get(0),
        )
        .optional()?;

    let mut warnings = Vec::new();
    if due_index_exists.is_none() {
        warnings.push("idx_jobs_state_next_run_at index missing".to_string());
    }
    if dedupe_index_exists.is_none() {
        warnings.push("idx_jobs_dedupe_key index missing".to_string());
    }

    let now = Utc::now().to_rfc3339();
    let orphaned: i32 = connection.query_row(
        "SELECT COUNT(*) FROM jobs
         WHERE state = 'running'
           AND lease_expires_at IS NOT NULL
           AND lease_expires_at <= ?1",
        [&now],
        |row| row.get(0),
    )?;

    if orphaned > 0 {
        warnings.push(format!("{} orphaned running jobs found", orphaned));
    }

    let status = if warnings.is_empty() { HealthStatus::Healthy } else { HealthStatus::Degraded };

    Ok(QueueHealth { status, warnings })
}

#[derive(Debug, Clone)]
pub struct QueueHealth {
    pub status: HealthStatus,
    pub warnings: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum HealthStatus {
    Healthy,
    Degraded,
    Missing,
}

pub fn get_db_size(db_path: &Path) -> AppResult<u64> {
    match fs::metadata(db_path) {
        Ok(m) => Ok(m.len()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(0),
        Err(e) => {
            if e.kind() == std::io::ErrorKind::PermissionDenied {
                return Err(AppError::InvalidInput(format!("storage.permission_denied: {}", e)));
            }
            Err(AppError::Io(e))
        }
    }
}

pub fn vacuum(connection: &Connection) -> AppResult<()> {
    connection.execute("VACUUM", []).map_err(AppError::Database)?;
    Ok(())
}

/// Upsert a catalog cache entry. `fetched_at_epoch_secs` is epoch seconds;
/// expiry is evaluated lazily in [`discover_cache_get`].
pub fn discover_cache_put(
    connection: &Connection,
    key: &str,
    payload: &str,
    fetched_at_epoch_secs: i64,
    ttl_s: i64,
) -> AppResult<()> {
    connection
        .execute(
            "INSERT INTO discover_cache (key, payload, fetched_at, ttl_s)
             VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(key) DO UPDATE SET payload = excluded.payload,
                                            fetched_at = excluded.fetched_at,
                                            ttl_s = excluded.ttl_s",
            params![key, payload, fetched_at_epoch_secs, ttl_s],
        )
        .map_err(AppError::Database)?;
    Ok(())
}

/// Read a catalog cache entry. Returns `None` on miss or TTL expiry;
/// expired rows are deleted eagerly so the table cannot grow unbounded.
pub fn discover_cache_get(
    connection: &Connection,
    key: &str,
    now_epoch_secs: i64,
) -> AppResult<Option<String>> {
    let row: Option<(String, i64, i64)> = connection
        .query_row(
            "SELECT payload, fetched_at, ttl_s FROM discover_cache WHERE key = ?1 LIMIT 1",
            [key],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )
        .optional()?;
    let Some((payload, fetched_at, ttl_s)) = row else {
        return Ok(None);
    };
    if now_epoch_secs - fetched_at > ttl_s {
        connection
            .execute("DELETE FROM discover_cache WHERE key = ?1", [key])
            .map_err(AppError::Database)?;
        return Ok(None);
    }
    Ok(Some(payload))
}

/// Resident Discover cache row, exactly as stored.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DiscoverCacheRow {
    pub payload: String,
    pub fetched_at: i64,
    pub ttl_s: i64,
}

/// Resident read for stale-while-revalidate: returns the stored row WITHOUT
/// judging TTL and WITHOUT deleting anything, so a stale entry survives to be
/// served while a background refresh replaces it. TTL judgement belongs to the
/// frontend (`PersistentDiscoverCache`), which owns the stale/fresh decision.
///
/// [`discover_cache_get`] deliberately keeps its eager-eviction semantics and
/// is unchanged; this helper is the only new db seam.
pub fn discover_cache_read(
    connection: &Connection,
    key: &str,
) -> AppResult<Option<DiscoverCacheRow>> {
    let row: Option<(String, i64, i64)> = connection
        .query_row(
            "SELECT payload, fetched_at, ttl_s FROM discover_cache WHERE key = ?1 LIMIT 1",
            [key],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )
        .optional()?;
    Ok(row.map(|(payload, fetched_at, ttl_s)| DiscoverCacheRow { payload, fetched_at, ttl_s }))
}

/// Prune catalog cache rows whose TTL has elapsed. Expiry is judged per row
/// (`fetched_at + ttl_s < now_epoch_secs`), so a live row is never removed —
/// the boundary is inclusive: `fetched_at + ttl_s == now_epoch_secs` survives,
/// matching [`discover_cache_get`]. Returns the number of rows deleted.
pub fn discover_cache_prune(connection: &Connection, now_epoch_secs: i64) -> AppResult<u64> {
    let deleted = connection
        .execute("DELETE FROM discover_cache WHERE fetched_at + ttl_s < ?1", [now_epoch_secs])
        .map_err(AppError::Database)?;
    Ok(deleted as u64)
}

fn has_column(connection: &Connection, table_name: &str, column_name: &str) -> AppResult<bool> {
    let mut statement = connection.prepare(&format!("PRAGMA table_info({})", table_name))?;
    let rows = statement.query_map([], |row| row.get::<_, String>(1))?;
    for name in rows {
        if name? == column_name {
            return Ok(true);
        }
    }
    Ok(false)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn migrate_in_memory() -> Connection {
        let connection = Connection::open_in_memory().expect("in-memory db");
        connection
            .execute(
                "CREATE TABLE IF NOT EXISTS schema_migrations (
                   name TEXT PRIMARY KEY,
                   applied_at TEXT NOT NULL
                 )",
                [],
            )
            .unwrap();
        for (name, sql) in MIGRATIONS {
            connection.execute_batch(sql).expect("migration applies cleanly");
            connection
                .execute(
                    "INSERT INTO schema_migrations (name, applied_at) VALUES (?1, 'test')",
                    [name],
                )
                .unwrap();
        }
        connection
    }

    fn table_columns(connection: &Connection, table: &str) -> Vec<(String, String)> {
        let mut statement = connection.prepare(&format!("PRAGMA table_info({})", table)).unwrap();
        let rows =
            statement.query_map([], |row| Ok((row.get::<_, String>(1)?, row.get::<_, String>(2)?)));
        rows.expect("table_info works").map(|r| r.unwrap()).collect()
    }

    fn migrate_prefix_in_memory(count: usize) -> Connection {
        let connection = Connection::open_in_memory().expect("in-memory db");
        connection
            .execute(
                "CREATE TABLE IF NOT EXISTS schema_migrations (
                   name TEXT PRIMARY KEY,
                   applied_at TEXT NOT NULL
                 )",
                [],
            )
            .unwrap();
        for (name, sql) in MIGRATIONS.iter().take(count) {
            connection.execute_batch(sql).expect("migration applies cleanly");
            connection
                .execute(
                    "INSERT INTO schema_migrations (name, applied_at) VALUES (?1, 'test')",
                    [name],
                )
                .unwrap();
        }
        connection
    }

    #[test]
    fn test_installed_addons_schema_after_migration() {
        let connection = migrate_in_memory();
        let columns = table_columns(&connection, "installed_addons");
        let names: Vec<&str> = columns.iter().map(|(n, _)| n.as_str()).collect();
        assert_eq!(
            names,
            vec![
                "id",
                "url",
                "manifest_json",
                "enabled",
                "added_at",
                "position",
                "updated_at",
                "manifest_etag",
                "manifest_checked_at",
                "last_error_code",
                "last_error_at",
                "last_ok_at",
            ]
        );
        let types: Vec<&str> = columns.iter().map(|(_, t)| t.as_str()).collect();
        assert_eq!(
            types,
            vec![
                "TEXT", "TEXT", "TEXT", "INTEGER", "INTEGER", "INTEGER", "INTEGER", "TEXT",
                "INTEGER", "TEXT", "INTEGER", "INTEGER",
            ]
        );

        let sql: String = connection
            .query_row(
                "SELECT sql FROM sqlite_master WHERE type='table' AND name='installed_addons'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert!(sql.contains("PRIMARY KEY"), "id must be PK: {}", sql);
        assert!(sql.contains("UNIQUE"), "url must be UNIQUE: {}", sql);
        assert!(sql.contains("CHECK"), "enabled must be CHECK-constrained: {}", sql);
    }

    #[test]
    fn test_audiobook_tracks_schema_after_migration() {
        let connection = migrate_in_memory();
        let columns = table_columns(&connection, "audiobook_tracks");
        let names: Vec<&str> = columns.iter().map(|(n, _)| n.as_str()).collect();
        assert_eq!(
            names,
            vec![
                "id",
                "book_id",
                "track_index",
                "title",
                "local_path",
                "remote_url",
                "duration_ms",
                "byte_size",
                "start_ms",
            ]
        );
        let types: Vec<&str> = columns.iter().map(|(_, t)| t.as_str()).collect();
        assert_eq!(
            types,
            vec![
                "TEXT", "TEXT", "INTEGER", "TEXT", "TEXT", "TEXT", "INTEGER", "INTEGER", "INTEGER"
            ]
        );

        let sql: String = connection
            .query_row(
                "SELECT sql FROM sqlite_master WHERE type='table' AND name='audiobook_tracks'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert!(sql.contains("PRIMARY KEY"), "id must be PK: {}", sql);
        assert!(
            sql.contains("UNIQUE(book_id, track_index)"),
            "track identity must be UNIQUE(book_id, track_index): {}",
            sql
        );
        assert!(sql.contains("ON DELETE CASCADE"), "book delete must cascade: {}", sql);

        let index: String = connection
            .query_row(
                "SELECT name FROM sqlite_master
                 WHERE type='index' AND name='idx_audiobook_tracks_book_id'",
                [],
                |row| row.get(0),
            )
            .unwrap_or_else(|error| panic!("idx_audiobook_tracks_book_id missing: {}", error));
        assert_eq!(index, "idx_audiobook_tracks_book_id");
    }

    #[test]
    fn test_installed_addons_reinstall_preserves_enabled_and_updates_manifest() {
        let connection = migrate_in_memory();
        connection
            .execute(
                "INSERT INTO installed_addons (id, url, manifest_json, enabled, added_at)
                 VALUES ('aaaaaaaaaaaaaaaa', 'https://example.com/m.json', '{\"v\":1}', 0, 100)",
                [],
            )
            .unwrap();
        connection
            .execute(
                "INSERT INTO installed_addons (id, url, manifest_json, enabled, added_at)
                 VALUES ('aaaaaaaaaaaaaaaa', 'https://example.com/m.json', '{\"v\":2}', 1, 200)
                 ON CONFLICT(url) DO UPDATE SET manifest_json = excluded.manifest_json,
                                              added_at = excluded.added_at",
                [],
            )
            .unwrap();
        let (manifest, enabled): (String, i32) = connection
            .query_row(
                "SELECT manifest_json, enabled FROM installed_addons WHERE url = 'https://example.com/m.json'",
                [],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap();
        assert_eq!(manifest, "{\"v\":2}");
        assert_eq!(enabled, 0, "reinstall must preserve enabled");
        let count: i32 = connection
            .query_row("SELECT COUNT(*) FROM installed_addons", [], |row| row.get(0))
            .unwrap();
        assert_eq!(count, 1);
    }

    #[test]
    fn test_installed_addons_enabled_check_constraint() {
        let connection = migrate_in_memory();
        let result = connection.execute(
            "INSERT INTO installed_addons (id, url, manifest_json, enabled, added_at)
             VALUES ('bbbbbbbbbbbbbbbb', 'https://example.com/b.json', '{}', 2, 100)",
            [],
        );
        assert!(result.is_err(), "enabled must be CHECK-constrained to 0/1");
    }

    #[test]
    fn test_installed_addons_migration_scope_isolation() {
        let connection = migrate_in_memory();
        let foreign: i32 = connection
            .query_row(
                "SELECT COUNT(*) FROM sqlite_master
                 WHERE type IN ('trigger', 'index')
                   AND tbl_name IN ('user_books', 'sync_outbox')
                   AND name LIKE '%addon%'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(foreign, 0, "0017 must not add triggers/indexes touching user_books/outbox");
        let outbox: i32 =
            connection.query_row("SELECT COUNT(*) FROM sync_outbox", [], |row| row.get(0)).unwrap();
        assert_eq!(outbox, 0, "migration must not write sync_outbox rows");
    }

    #[test]
    fn test_health_status_equality() {
        assert_eq!(HealthStatus::Healthy, HealthStatus::Healthy);
        assert_eq!(HealthStatus::Degraded, HealthStatus::Degraded);
        assert_eq!(HealthStatus::Missing, HealthStatus::Missing);
        assert_ne!(HealthStatus::Healthy, HealthStatus::Degraded);
        assert_ne!(HealthStatus::Healthy, HealthStatus::Missing);
    }

    #[test]
    fn test_queue_health_healthy_no_warnings() {
        let health = QueueHealth { status: HealthStatus::Healthy, warnings: vec![] };
        assert_eq!(health.status, HealthStatus::Healthy);
        assert!(health.warnings.is_empty());
    }

    #[test]
    fn test_queue_health_degraded_with_warnings() {
        let health = QueueHealth {
            status: HealthStatus::Degraded,
            warnings: vec!["missing index".to_string()],
        };
        assert_eq!(health.status, HealthStatus::Degraded);
        assert_eq!(health.warnings.len(), 1);
        assert_eq!(health.warnings[0], "missing index");
    }

    #[test]
    fn test_queue_health_missing() {
        let health = QueueHealth {
            status: HealthStatus::Missing,
            warnings: vec!["jobs table does not exist".to_string()],
        };
        assert_eq!(health.status, HealthStatus::Missing);
    }

    fn memory_db_with_cache_table() -> Connection {
        let connection = Connection::open_in_memory().expect("in-memory db");
        connection
            .execute_batch(include_str!("../migrations/0016_discover_cache.sql"))
            .expect("discover_cache migration applies cleanly");
        connection
    }

    #[test]
    fn test_discover_cache_hit_within_ttl() {
        let connection = memory_db_with_cache_table();
        discover_cache_put(&connection, "p:composite:pride:1", "{\"n\":1}", 1_000, 86_400)
            .expect("put succeeds");
        let hit = discover_cache_get(&connection, "p:composite:pride:1", 1_000 + 3_600)
            .expect("get succeeds");
        assert_eq!(hit.as_deref(), Some("{\"n\":1}"));
    }

    #[test]
    fn test_discover_cache_miss_and_expiry_evicts_row() {
        let connection = memory_db_with_cache_table();
        let miss =
            discover_cache_get(&connection, "p:composite:missing:1", 1_000).expect("get succeeds");
        assert_eq!(miss, None);
        discover_cache_put(&connection, "d:composite:gutendex:1", "{\"id\":1}", 1_000, 10)
            .expect("put succeeds");
        let expired = discover_cache_get(&connection, "d:composite:gutendex:1", 1_000 + 11)
            .expect("get succeeds");
        assert_eq!(expired, None);
        let remaining: i32 = connection
            .query_row("SELECT COUNT(*) FROM discover_cache", [], |row| row.get(0))
            .expect("count succeeds");
        assert_eq!(remaining, 0);
    }

    #[test]
    fn test_discover_cache_put_overwrites_existing_key() {
        let connection = memory_db_with_cache_table();
        discover_cache_put(&connection, "p:composite:pride:1", "{\"n\":1}", 1_000, 86_400)
            .expect("put succeeds");
        discover_cache_put(&connection, "p:composite:pride:1", "{\"n\":2}", 2_000, 86_400)
            .expect("put succeeds");
        let hit =
            discover_cache_get(&connection, "p:composite:pride:1", 2_001).expect("get succeeds");
        assert_eq!(hit.as_deref(), Some("{\"n\":2}"));
    }

    /// Stale-while-revalidate needs the expired row to SURVIVE the read:
    /// `discover_cache_read` returns it verbatim while `discover_cache_get`
    /// still evicts it eagerly.
    #[test]
    fn test_discover_cache_read_returns_expired_row_without_deleting() {
        let connection = memory_db_with_cache_table();
        discover_cache_put(&connection, "f:v2:builtin:gutendex:NEWEST", "{\"n\":1}", 1_000, 10)
            .expect("put succeeds");

        let resident = discover_cache_read(&connection, "f:v2:builtin:gutendex:NEWEST")
            .expect("read succeeds")
            .expect("expired row is still resident");
        assert_eq!(resident.payload, "{\"n\":1}");
        assert_eq!(resident.fetched_at, 1_000);
        assert_eq!(resident.ttl_s, 10);

        // No delete happened: the same row is still there on a later read.
        let again = discover_cache_read(&connection, "f:v2:builtin:gutendex:NEWEST")
            .expect("read succeeds");
        assert_eq!(again.as_ref().map(|row| row.payload.as_str()), Some("{\"n\":1}"));

        // `discover_cache_get` keeps its eager eviction, so the row then goes away.
        let evicted = discover_cache_get(&connection, "f:v2:builtin:gutendex:NEWEST", 1_000 + 11)
            .expect("get succeeds");
        assert_eq!(evicted, None);
        assert_eq!(
            discover_cache_read(&connection, "f:v2:builtin:gutendex:NEWEST")
                .expect("read succeeds"),
            None
        );
    }

    #[test]
    fn test_discover_cache_read_misses_unknown_key() {
        let connection = memory_db_with_cache_table();
        let miss = discover_cache_read(&connection, "p:v2:missing:1").expect("read succeeds");
        assert_eq!(miss, None);
    }

    #[test]
    fn test_discover_cache_prune_deletes_expired_rows() {
        let connection = memory_db_with_cache_table();
        discover_cache_put(&connection, "d:dead", "{}", 1_000, 10).expect("put succeeds");
        discover_cache_put(&connection, "d:live", "{}", 1_000, 86_400).expect("put succeeds");

        let pruned = discover_cache_prune(&connection, 1_011).expect("prune succeeds");

        assert_eq!(pruned, 1);
        let remaining: i64 = connection
            .query_row("SELECT COUNT(*) FROM discover_cache", [], |row| row.get(0))
            .expect("count succeeds");
        assert_eq!(remaining, 1);
        assert!(discover_cache_read(&connection, "d:live").expect("read succeeds").is_some());
    }

    #[test]
    fn test_discover_cache_prune_keeps_live_row_at_boundary() {
        let connection = memory_db_with_cache_table();
        // fetched_at + ttl_s == now is LIVE: the boundary is inclusive.
        discover_cache_put(&connection, "d:boundary", "{}", 1_000, 10).expect("put succeeds");

        let pruned = discover_cache_prune(&connection, 1_010).expect("prune succeeds");

        assert_eq!(pruned, 0);
        assert!(discover_cache_read(&connection, "d:boundary").expect("read succeeds").is_some());
    }

    #[test]
    fn test_discover_cache_prune_removes_row_past_boundary() {
        let connection = memory_db_with_cache_table();
        // One second past the boundary the row is expired.
        discover_cache_put(&connection, "d:boundary", "{}", 1_000, 10).expect("put succeeds");

        let pruned = discover_cache_prune(&connection, 1_011).expect("prune succeeds");

        assert_eq!(pruned, 1);
        assert!(discover_cache_read(&connection, "d:boundary").expect("read succeeds").is_none());
    }

    #[test]
    fn test_discover_cache_prune_judges_each_row_by_its_own_ttl() {
        let connection = memory_db_with_cache_table();
        // Same fetched_at, different ttl_s: the predicate is per row, not per table.
        discover_cache_put(&connection, "d:short", "{}", 1_000, 10).expect("put succeeds");
        discover_cache_put(&connection, "d:long", "{}", 1_000, 10_000).expect("put succeeds");

        let pruned = discover_cache_prune(&connection, 1_500).expect("prune succeeds");

        assert_eq!(pruned, 1);
        assert!(discover_cache_read(&connection, "d:short").expect("read succeeds").is_none());
        assert!(discover_cache_read(&connection, "d:long").expect("read succeeds").is_some());
    }

    #[test]
    fn test_discover_cache_prune_is_idempotent() {
        let connection = memory_db_with_cache_table();
        discover_cache_put(&connection, "d:dead", "{}", 1_000, 10).expect("put succeeds");

        let first = discover_cache_prune(&connection, 2_000).expect("prune succeeds");
        let second = discover_cache_prune(&connection, 2_000).expect("prune succeeds");

        assert_eq!(first, 1);
        assert_eq!(second, 0);
    }

    #[test]
    fn test_dictionary_rich_entries_migration_adds_nullable_columns() {
        const NEW_COLUMNS: [&str; 10] = [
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
        ];

        // Pre-0019 schema: the full chain up to (but excluding) 0019.
        let pre_0019_count = MIGRATIONS
            .iter()
            .position(|(name, _)| *name == "0019_dictionary_rich_entries")
            .expect("0019 must be registered");
        let (name, sql) = MIGRATIONS[pre_0019_count];
        assert_eq!(name, "0019_dictionary_rich_entries");

        let connection = migrate_prefix_in_memory(pre_0019_count);
        for new_column in NEW_COLUMNS {
            let exists = table_columns(&connection, "dictionary_words")
                .iter()
                .any(|(column, _)| column == new_column);
            assert!(!exists, "{new_column} must not exist before 0019");
        }

        connection
            .execute(
                "INSERT INTO dictionary_words (id, word, normalized_word, created_at)
                 VALUES ('pre-0019', 'pride', 'pride', '2026-01-01T00:00:00.000Z')",
                [],
            )
            .unwrap();

        connection.execute_batch(sql).expect("0019 applies cleanly");
        connection
            .execute("INSERT INTO schema_migrations (name, applied_at) VALUES (?1, 'test')", [name])
            .unwrap();

        let columns = table_columns(&connection, "dictionary_words");
        for new_column in NEW_COLUMNS {
            let exists =
                columns.iter().any(|(column, kind)| column == new_column && kind == "TEXT");
            assert!(exists, "{new_column} must exist as TEXT after 0019");
        }

        let select = NEW_COLUMNS.join(", ");
        let (word, created_at, nulls): (String, String, Vec<Option<String>>) = connection
            .query_row(
                &format!(
                    "SELECT word, created_at, {select} FROM dictionary_words WHERE id = 'pre-0019'"
                ),
                [],
                |row| {
                    let nulls: rusqlite::Result<Vec<Option<String>>> = (0..NEW_COLUMNS.len())
                        .map(|i| row.get::<_, Option<String>>(2 + i))
                        .collect();
                    Ok((row.get(0)?, row.get(1)?, nulls?))
                },
            )
            .unwrap();

        assert_eq!(word, "pride", "migration must preserve the existing word");
        assert_eq!(created_at, "2026-01-01T00:00:00.000Z", "migration must preserve created_at");
        assert!(
            nulls.iter().all(Option::is_none),
            "every new column must read NULL on a migrated row"
        );
    }

    #[test]
    fn test_dictionary_favorite_column_dropped_by_0020() {
        let pre_0020_count = MIGRATIONS
            .iter()
            .position(|(name, _)| *name == "0020_drop_dictionary_favorite")
            .expect("0020 must be registered");
        let (name, sql) = MIGRATIONS[pre_0020_count];
        assert_eq!(name, "0020_drop_dictionary_favorite");

        let connection = migrate_prefix_in_memory(pre_0020_count);
        let before: Vec<String> =
            table_columns(&connection, "dictionary_words").into_iter().map(|(n, _)| n).collect();
        assert!(before.iter().any(|c| c == "is_favorite"), "is_favorite must exist before 0020");

        connection
            .execute(
                "INSERT INTO dictionary_words (id, word, normalized_word, created_at)
                 VALUES ('pre-0020', 'pride', 'pride', '2026-01-01T00:00:00.000Z')",
                [],
            )
            .unwrap();
        connection
            .execute("UPDATE dictionary_words SET is_favorite = 1 WHERE id = 'pre-0020'", [])
            .unwrap();

        connection.execute_batch(sql).expect("0020 applies cleanly");

        let after: Vec<String> =
            table_columns(&connection, "dictionary_words").into_iter().map(|(n, _)| n).collect();
        assert!(!after.iter().any(|c| c == "is_favorite"), "is_favorite must be gone after 0020");
        let word: String = connection
            .query_row("SELECT word FROM dictionary_words WHERE id = 'pre-0020'", [], |row| {
                row.get(0)
            })
            .unwrap();
        assert_eq!(word, "pride", "the drop must preserve the existing row");
    }

    /// Replay path for the inverted 0020 guard: the batch landed but the ledger row
    /// never did, which is precisely the crash-between-batch-and-ledger window.
    #[test]
    fn test_open_and_migrate_replays_all_migrations_over_partially_applied_schema() {
        let dir =
            std::env::temp_dir().join(format!("nexo-migration-replay-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).expect("temp dir");
        let db_path = dir.join("nexo.db");

        // First launch: real tracker writes the ledger, so the schema is fully migrated.
        {
            let connection = open_and_migrate(&db_path).expect("first launch migrates cleanly");
            assert!(
                !has_column(&connection, "dictionary_words", "is_favorite").unwrap(),
                "0020 must have dropped is_favorite"
            );
        }

        // Simulate the ledger losing rows for the three unguarded migrations while the
        // schema keeps their effect: exactly what a crash between batch and ledger leaves.
        {
            let connection = Connection::open(&db_path).expect("reopen");
            for name in [
                "0014_reading_sessions_sync",
                "0019_dictionary_rich_entries",
                "0020_drop_dictionary_favorite",
            ] {
                connection
                    .execute("DELETE FROM schema_migrations WHERE name = ?1", [name])
                    .expect("ledger row dropped");
            }
        }

        // Second launch must replay them without erroring out of open_and_migrate.
        let connection =
            open_and_migrate(&db_path).expect("replay over an applied schema must succeed");
        assert!(
            !has_column(&connection, "dictionary_words", "is_favorite").unwrap(),
            "0020 replay must be a no-op, not a failure"
        );
        assert!(
            has_column(&connection, "reading_sessions", "updated_at_epoch_millis").unwrap(),
            "0014 replay must be a no-op, not a failure"
        );
        let replayed: Vec<String> = connection
            .prepare("SELECT name FROM schema_migrations WHERE name IN (?1, ?2, ?3)")
            .expect("prepare")
            .query_map(
                [
                    "0014_reading_sessions_sync",
                    "0019_dictionary_rich_entries",
                    "0020_drop_dictionary_favorite",
                ],
                |row| row.get(0),
            )
            .expect("query")
            .map(|row| row.expect("row"))
            .collect();
        assert_eq!(replayed.len(), 3, "the ledger must be repaired after a tolerated replay");

        let _ = fs::remove_dir_all(&dir);
    }

    /// The 0029 replay window: the batch landed but the ledger row never did. The
    /// next launch replays `ADD COLUMN`, hits "duplicate column name", and must
    /// tolerate it instead of refusing to open the database.
    #[test]
    fn test_open_and_migrate_tolerates_a_replayed_0029() {
        let dir = std::env::temp_dir().join(format!("nexo-replay-0029-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).expect("temp dir");
        let db_path = dir.join("nexo.db");

        open_and_migrate(&db_path).expect("first launch migrates cleanly");
        {
            let connection = Connection::open(&db_path).expect("reopen");
            connection
                .execute(
                    "DELETE FROM schema_migrations WHERE name = '0029_highlight_rect_json'",
                    [],
                )
                .expect("ledger row dropped");
        }

        let connection =
            open_and_migrate(&db_path).expect("replaying an applied 0029 must succeed");
        assert!(
            has_column(&connection, "highlights", "rect_json").unwrap(),
            "the replay must leave the column in place"
        );
        let repaired: Option<i32> = connection
            .query_row(
                "SELECT 1 FROM schema_migrations WHERE name = '0029_highlight_rect_json' LIMIT 1",
                [],
                |row| row.get(0),
            )
            .optional()
            .expect("query");
        assert!(repaired.is_some(), "the ledger must be repaired after a tolerated replay");

        let _ = fs::remove_dir_all(&dir);
    }

    /// The 0037 replay window: the local addon metadata columns landed but the
    /// ledger row never did. Replaying `ADD COLUMN` must be tolerated.
    #[test]
    fn test_open_and_migrate_tolerates_a_replayed_0037() {
        let dir = tempfile::tempdir().expect("tempdir");
        let db_path = dir.path().join("nexo.db");
        open_and_migrate(&db_path).expect("first launch migrates cleanly");
        {
            let connection = Connection::open(&db_path).expect("reopen");
            connection
                .execute("DELETE FROM schema_migrations WHERE name = '0037_addon_resilience'", [])
                .expect("ledger row dropped");
        }
        let connection =
            open_and_migrate(&db_path).expect("replaying an applied 0037 must succeed");
        assert!(
            has_column(&connection, "installed_addons", "last_ok_at").unwrap(),
            "the replay must leave the health column in place"
        );
        let repaired: Option<i32> = connection
            .query_row(
                "SELECT 1 FROM schema_migrations WHERE name = '0037_addon_resilience' LIMIT 1",
                [],
                |row| row.get(0),
            )
            .optional()
            .expect("query");
        assert!(repaired.is_some(), "the ledger must be repaired after a tolerated replay");
    }

    /// The 0028 backfill: a `synced` row whose OPF declares a language must be
    /// repaired from the file, and a re-run must change nothing (the predicate is
    /// `language IS NULL`).
    #[test]
    fn backfill_book_language_fills_a_null_row_from_its_epub() {
        let dir = tempfile::tempdir().expect("tempdir");
        let epub_path = dir.path().join("con-lenguaje.epub");
        fs::write(&epub_path, build_epub_bytes(Some("es"))).expect("fixture epub");

        let connection = migrate_in_memory();
        connection
            .execute(
                "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version, language)
                 VALUES ('synced-book', 'Prisioneros de la geografía', 'Author', ?1, 'epub', 'synced', 0, 0, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 1, NULL)",
                [&epub_path.to_string_lossy().to_string()],
            )
            .expect("seed synced row with NULL language");

        let repaired = backfill_book_language(&connection).expect("backfill runs");
        assert_eq!(repaired, 1, "exactly one NULL row must be repaired");

        let language: Option<String> = connection
            .query_row("SELECT language FROM books WHERE id = 'synced-book'", [], |row| row.get(0))
            .expect("row");
        assert_eq!(language.as_deref(), Some("es"), "the OPF's language must be written");

        // Idempotent: nothing is NULL any more, so a second run is a no-op.
        let again = backfill_book_language(&connection).expect("second run");
        assert_eq!(again, 0, "a re-run must not rewrite an already-set language");
    }

    /// The book whose EPUB declares no language must STAY NULL. Writing a guess
    /// here would be worse than the unknown it replaces, so the backfill
    /// deliberately does nothing for it — and it is not counted as repaired.
    #[test]
    fn backfill_book_language_leaves_a_no_language_book_null() {
        let dir = tempfile::tempdir().expect("tempdir");
        let epub_path = dir.path().join("sin-lenguaje.epub");
        fs::write(&epub_path, build_epub_bytes(None)).expect("fixture epub");

        let connection = migrate_in_memory();
        connection
            .execute(
                "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version, language)
                 VALUES ('supercomunicadores', 'Supercomunicadores', 'Author', ?1, 'epub', 'synced', 0, 0, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 1, NULL)",
                [&epub_path.to_string_lossy().to_string()],
            )
            .expect("seed no-language row");

        let repaired = backfill_book_language(&connection).expect("backfill runs");
        assert_eq!(repaired, 0, "a book with no declared language must not be written");

        let language: Option<String> = connection
            .query_row("SELECT language FROM books WHERE id = 'supercomunicadores'", [], |row| {
                row.get(0)
            })
            .expect("row");
        assert_eq!(language, None, "NULL is the CORRECT value here and must survive");
    }

    /// A missing or unreadable file must never abort the sweep: the bad row is
    /// skipped, keeps NULL, and every other row is still repaired.
    #[test]
    fn backfill_book_language_skips_unreadable_files_and_continues() {
        let dir = tempfile::tempdir().expect("tempdir");
        let good_epub = dir.path().join("good.epub");
        fs::write(&good_epub, build_epub_bytes(Some("fr"))).expect("fixture epub");

        let connection = migrate_in_memory();
        for (id, path) in [
            ("missing-file", dir.path().join("does-not-exist.epub")),
            ("not-an-epub", dir.path().join("garbage.epub")),
            ("healthy", good_epub.clone()),
        ] {
            connection
                .execute(
                    "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version, language)
                     VALUES (?1, 'Book', 'Author', ?2, 'epub', 'synced', 0, 0, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 1, NULL)",
                    rusqlite::params![id, path.to_string_lossy().to_string()],
                )
                .expect("seed row");
        }
        fs::write(dir.path().join("garbage.epub"), b"this is not a zip").expect("garbage file");

        let repaired = backfill_book_language(&connection).expect("the sweep must not abort");
        assert_eq!(repaired, 1, "only the healthy EPUB is repaired");

        let unreadable: Vec<Option<String>> = {
            let mut statement = connection
                .prepare(
                    "SELECT language FROM books WHERE id IN ('missing-file', 'not-an-epub') ORDER BY id",
                )
                .expect("prepare");
            let rows = statement.query_map([], |row| row.get(0)).expect("query");
            rows.map(|row| row.expect("row")).collect()
        };
        assert_eq!(unreadable, vec![None, None], "unreadable files must stay NULL");

        let healthy: Option<String> = connection
            .query_row("SELECT language FROM books WHERE id = 'healthy'", [], |row| row.get(0))
            .expect("row");
        assert_eq!(healthy.as_deref(), Some("fr"), "the sweep must continue past a bad row");
    }

    /// A book that ALREADY carries a language is never selected, so the backfill
    /// cannot overwrite a value the manual import (or an earlier run) stored.
    #[test]
    fn backfill_book_language_never_overwrites_a_stored_language() {
        let dir = tempfile::tempdir().expect("tempdir");
        let epub_path = dir.path().join("fr-book.epub");
        fs::write(&epub_path, build_epub_bytes(Some("fr"))).expect("fixture epub");

        let connection = migrate_in_memory();
        connection
            .execute(
                "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version, language)
                 VALUES ('already-set', 'Book', 'Author', ?1, 'epub', 'local', 0, 0, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 1, 'de')",
                [&epub_path.to_string_lossy().to_string()],
            )
            .expect("seed row with a stored language");

        let repaired = backfill_book_language(&connection).expect("backfill runs");
        assert_eq!(repaired, 0, "an already-set language must not be rewritten");

        let language: Option<String> = connection
            .query_row("SELECT language FROM books WHERE id = 'already-set'", [], |row| row.get(0))
            .expect("row");
        assert_eq!(language.as_deref(), Some("de"), "the stored value must survive");
    }

    /// D3B-T1: 0029 is additive, not a table rebuild. A database that already
    /// holds PDF highlights written by the previous version must open, keep every
    /// row and every value, and gain a column that older writes simply omit.
    #[test]
    fn test_highlight_rect_json_migration_is_additive_over_existing_rows() {
        assert!(
            MIGRATIONS.iter().any(|(name, _)| *name == "0029_highlight_rect_json"),
            "0029 must be registered in MIGRATIONS"
        );

        let index = MIGRATIONS
            .iter()
            .position(|(name, _)| *name == "0029_highlight_rect_json")
            .expect("0029 registered");
        let (_, sql) = MIGRATIONS[index];

        let connection = migrate_prefix_in_memory(index);
        assert!(
            !has_column(&connection, "highlights", "rect_json").unwrap(),
            "the prefix must predate 0029"
        );
        connection
            .execute(
                "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version)
                 VALUES ('book-1', 'Book', 'Author', 'C:/book.pdf', 'pdf', 'local', 0, 100, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 1)",
                [],
            )
            .expect("seed the owning book");
        connection
            .execute(
                "INSERT INTO highlights (id, book_id, color, text, page, rect_left, rect_right, rect_top, rect_bottom, cfi, note, created_at, updated_at, version)
                 VALUES ('legacy', 'book-1', '#FACC15', 'sample', 4, 10, 20, 30, 40, NULL, NULL, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 1)",
                [],
            )
            .expect("seed a highlight with the pre-0029 column set");

        connection.execute_batch(sql).expect("the additive migration applies");

        let column_type: String = table_columns(&connection, "highlights")
            .into_iter()
            .find(|(column, _)| column == "rect_json")
            .map(|(_, column_type)| column_type)
            .expect("rect_json column added");
        assert_eq!(column_type, "TEXT");

        let (page, rect_json): (i32, Option<String>) = connection
            .query_row("SELECT page, rect_json FROM highlights WHERE id = 'legacy'", [], |row| {
                Ok((row.get(0)?, row.get(1)?))
            })
            .expect("the legacy row survives the migration");
        assert_eq!(page, 4, "existing data is untouched");
        assert_eq!(rect_json, None, "existing rows have no geometry to invent");

        // Nullable in practice: the legacy columns are still NOT NULL, so a write
        // that knows nothing about geometry must still be accepted.
        connection
            .execute(
                "INSERT INTO highlights (id, book_id, color, text, page, rect_left, rect_right, rect_top, rect_bottom, cfi, note, created_at, updated_at, version)
                 VALUES ('after', 'book-1', '#FACC15', 'sample', 5, 0, 1, 0, 1, NULL, NULL, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 1)",
                [],
            )
            .expect("rect_json must be nullable");
    }

    /// 0030 is additive over cached lookups: every existing row survives and
    /// starts its LRU clock at the time it was cached.
    #[test]
    fn test_lookup_cache_lru_migration_backfills_last_used_at() {
        let index = MIGRATIONS
            .iter()
            .position(|(name, _)| *name == "0030_lookup_cache_lru")
            .expect("0030 must be registered");
        let (_, sql) = MIGRATIONS[index];

        let connection = migrate_prefix_in_memory(index);
        connection
            .execute(
                "INSERT INTO definition_cache (user_id, cache_key, word, created_at)
                 VALUES ('u', 'k', 'casa', '2026-01-01T00:00:00Z')",
                [],
            )
            .expect("seed a definition");
        connection
            .execute(
                "INSERT INTO translation_cache
                   (user_id, cache_key, source_language, target_language, original_text,
                    translated_text, created_at)
                 VALUES ('u', 'k', 'es', 'en', 'hola', 'hello', '2026-02-01T00:00:00Z')",
                [],
            )
            .expect("seed a translation");

        connection.execute_batch(sql).expect("the additive migration applies");

        let used: String = connection
            .query_row("SELECT last_used_at FROM definition_cache WHERE cache_key = 'k'", [], |r| {
                r.get(0)
            })
            .unwrap();
        assert_eq!(used, "2026-01-01T00:00:00Z");
        let used: String = connection
            .query_row(
                "SELECT last_used_at FROM translation_cache WHERE cache_key = 'k'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(used, "2026-02-01T00:00:00Z");
    }

    /// The migration must be registered and its body must apply cleanly, so the
    /// ledger reaches 0028 like every other migration.
    #[test]
    fn test_backfill_book_language_migration_is_registered_and_applies() {
        assert!(
            MIGRATIONS.iter().any(|(name, _)| *name == "0028_backfill_book_language"),
            "0028 must be registered in MIGRATIONS"
        );
        let connection = migrate_in_memory();
        let applied: Option<i32> = connection
            .query_row(
                "SELECT 1 FROM schema_migrations WHERE name = '0028_backfill_book_language' LIMIT 1",
                [],
                |row| row.get(0),
            )
            .optional()
            .expect("query");
        assert!(applied.is_some(), "the ledger must record 0028");
    }

    /// Minimal single-chapter EPUB bytes, with `<dc:language>` included only when
    /// `language` is `Some`. `None` therefore produces a readable OPF that
    /// declares NO language — the "Supercomunicadores" shape.
    fn build_epub_bytes(language: Option<&str>) -> Vec<u8> {
        use std::io::{Cursor, Write};
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut zip = zip::ZipWriter::new(&mut cursor);
            let stored = zip::write::SimpleFileOptions::default()
                .compression_method(zip::CompressionMethod::Stored);
            let deflated = zip::write::SimpleFileOptions::default()
                .compression_method(zip::CompressionMethod::Deflated);

            zip.start_file("mimetype", stored).unwrap();
            zip.write_all(b"application/epub+zip").unwrap();

            zip.start_file("META-INF/container.xml", deflated).unwrap();
            zip.write_all(
                br#"<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"#,
            )
            .unwrap();

            let language_element = language
                .map(|tag| format!("<dc:language>{}</dc:language>", tag))
                .unwrap_or_default();
            let opf = format!(
                r#"<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">urn:uuid:backfill-test</dc:identifier><dc:title>Backfill Test</dc:title>{}</metadata><manifest><item id="c0" href="Text/chapter0.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c0"/></spine></package>"#,
                language_element
            );
            zip.start_file("OEBPS/content.opf", deflated).unwrap();
            zip.write_all(opf.as_bytes()).unwrap();

            zip.start_file("OEBPS/Text/chapter0.xhtml", deflated).unwrap();
            zip.write_all(br#"<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><body><p>hi</p></body></html>"#).unwrap();

            zip.finish().unwrap();
        }
        cursor.into_inner()
    }
}
