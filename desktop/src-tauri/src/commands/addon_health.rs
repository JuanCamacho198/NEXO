//! Per-addon health derived from torrent failures (T13).
//!
//! A single degraded row per addon is persisted in `addon_health` and cleared
//! when a later snapshot for that addon is healthy or when the TTL expires.
//! Identical repeated failure codes are rate-limited: they refresh the
//! timestamps and expiry but never inflate `failure_count`.
use crate::commands::torrent_transfers::TorrentTransferError;
use crate::state::AppState;
use chrono::Utc;
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter, Manager, State};

pub const ADDON_HEALTH_EVENT: &str = "addon-health://update";
pub const ADDON_HEALTH_STATUS_DEGRADED: &str = "degraded";
/// Degraded health clears automatically if no update arrives within this TTL.
pub const ADDON_HEALTH_TTL_SECONDS: i64 = 600;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AddonHealthDto {
    pub addon_id: String,
    pub status: String,
    pub reason_code: String,
    pub failure_count: u32,
    pub last_failed_at: i64,
    pub expires_at: i64,
}

fn row_to_dto(row: &rusqlite::Row<'_>) -> rusqlite::Result<AddonHealthDto> {
    let count: i64 = row.get(3)?;
    Ok(AddonHealthDto {
        addon_id: row.get(0)?,
        status: row.get(1)?,
        reason_code: row.get(2)?,
        failure_count: u32::try_from(count.max(0)).unwrap_or(u32::MAX),
        last_failed_at: row.get(4)?,
        expires_at: row.get(5)?,
    })
}

/// Record a torrent failure for `addon_id`. Returns `true` only when the
/// visible health state changed (new addon, different reason code, or an
/// expired row); identical repeats return `false` and keep the same count.
pub fn record_addon_health_failure(
    conn: &Connection,
    addon_id: &str,
    reason_code: &str,
    now: i64,
) -> rusqlite::Result<bool> {
    if addon_id.trim().is_empty() || reason_code.trim().is_empty() {
        return Ok(false);
    }
    let expires_at = now.saturating_add(ADDON_HEALTH_TTL_SECONDS);
    let existing: Option<(String, i64, i64)> = conn
        .query_row(
            "SELECT reason_code, failure_count, expires_at FROM addon_health WHERE addon_id = ?1",
            params![addon_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )
        .optional()?;
    match existing {
        Some((code, _count, current_expiry)) if current_expiry > now && code == reason_code => {
            conn.execute(
                "UPDATE addon_health
                 SET last_failed_at = ?1, expires_at = ?2
                 WHERE addon_id = ?3",
                params![now, expires_at, addon_id],
            )?;
            Ok(false)
        }
        Some((_code, count, current_expiry)) if current_expiry > now => {
            let next_count = count.saturating_add(1);
            conn.execute(
                "UPDATE addon_health
                 SET status = ?1, reason_code = ?2, failure_count = ?3,
                     last_failed_at = ?4, expires_at = ?5
                 WHERE addon_id = ?6",
                params![
                    ADDON_HEALTH_STATUS_DEGRADED,
                    reason_code,
                    next_count,
                    now,
                    expires_at,
                    addon_id
                ],
            )?;
            Ok(true)
        }
        Some(_) | None => {
            conn.execute(
                "INSERT INTO addon_health (
                     addon_id, status, reason_code, failure_count,
                     first_failed_at, last_failed_at, expires_at
                 ) VALUES (?1, ?2, ?3, 1, ?4, ?4, ?5)
                 ON CONFLICT(addon_id) DO UPDATE SET
                     status = excluded.status,
                     reason_code = excluded.reason_code,
                     failure_count = 1,
                     first_failed_at = excluded.first_failed_at,
                     last_failed_at = excluded.last_failed_at,
                     expires_at = excluded.expires_at",
                params![addon_id, ADDON_HEALTH_STATUS_DEGRADED, reason_code, now, expires_at],
            )?;
            Ok(true)
        }
    }
}

/// Clear degraded health for one addon. Returns `true` when a row existed.
pub fn clear_addon_health(conn: &Connection, addon_id: &str) -> rusqlite::Result<bool> {
    let changed =
        conn.execute("DELETE FROM addon_health WHERE addon_id = ?1", params![addon_id])?;
    Ok(changed > 0)
}

/// Current degraded addons after pruning entries past their expiry.
pub fn load_addon_health(conn: &Connection, now: i64) -> rusqlite::Result<Vec<AddonHealthDto>> {
    conn.execute("DELETE FROM addon_health WHERE expires_at <= ?1", params![now])?;
    let mut statement = conn.prepare(
        "SELECT addon_id, status, reason_code, failure_count, last_failed_at, expires_at
         FROM addon_health
         ORDER BY addon_id ASC",
    )?;
    let rows = statement.query_map([], row_to_dto)?;
    rows.collect()
}

pub fn publish_addon_health(app: &AppHandle) {
    let state = app.state::<AppState>();
    let Ok(repo) = state.repository.lock() else {
        return;
    };
    let Ok(entries) = load_addon_health(repo.connection(), Utc::now().timestamp()) else {
        return;
    };
    let _ = app.emit(ADDON_HEALTH_EVENT, entries);
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn getAddonHealth(
    state: State<'_, AppState>,
) -> Result<Vec<AddonHealthDto>, TorrentTransferError> {
    let repo = state
        .repository
        .lock()
        .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
    load_addon_health(repo.connection(), Utc::now().timestamp())
        .map_err(|error| TorrentTransferError::store_error(error.to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn test_connection() -> Connection {
        let conn = Connection::open_in_memory().unwrap();
        conn.execute_batch(include_str!("../../migrations/0037_torrent_transfers.sql")).unwrap();
        conn.execute_batch(include_str!("../../migrations/0039_torrent_failure_isolation.sql"))
            .unwrap();
        conn.execute_batch(include_str!("../../migrations/0040_torrent_improvements.sql")).unwrap();
        conn
    }

    #[test]
    fn records_degraded_health_rate_limits_identical_code_and_clears() {
        let conn = test_connection();
        assert!(
            record_addon_health_failure(&conn, "addon-a", "TORRENT_CLIENT_TIMEOUT", 100).unwrap()
        );
        // Identical repeated code: no visible change, no count inflation.
        assert!(
            !record_addon_health_failure(&conn, "addon-a", "TORRENT_CLIENT_TIMEOUT", 110).unwrap()
        );
        let entries = load_addon_health(&conn, 120).unwrap();
        assert_eq!(entries.len(), 1);
        assert_eq!(entries[0].status, ADDON_HEALTH_STATUS_DEGRADED);
        assert_eq!(entries[0].reason_code, "TORRENT_CLIENT_TIMEOUT");
        assert_eq!(entries[0].failure_count, 1);
        assert_eq!(entries[0].last_failed_at, 110);

        // A different code replaces the reason and counts as a new distinct failure.
        assert!(
            record_addon_health_failure(&conn, "addon-a", "TORRENT_CLIENT_DISK_FULL", 120).unwrap()
        );
        let entries = load_addon_health(&conn, 130).unwrap();
        assert_eq!(entries[0].reason_code, "TORRENT_CLIENT_DISK_FULL");
        assert_eq!(entries[0].failure_count, 2);

        assert!(clear_addon_health(&conn, "addon-a").unwrap());
        assert!(!clear_addon_health(&conn, "addon-a").unwrap());
        assert!(load_addon_health(&conn, 140).unwrap().is_empty());
    }

    #[test]
    fn addon_health_is_isolated_per_addon_and_expires() {
        let conn = test_connection();
        record_addon_health_failure(&conn, "addon-a", "TORRENT_CLIENT_UNREACHABLE", 100).unwrap();
        record_addon_health_failure(&conn, "addon-b", "TORRENT_IMPORT_FILE_NOT_FOUND", 100)
            .unwrap();
        let entries = load_addon_health(&conn, 150).unwrap();
        assert_eq!(entries.len(), 2);
        clear_addon_health(&conn, "addon-a").unwrap();
        let entries = load_addon_health(&conn, 150).unwrap();
        assert_eq!(entries.len(), 1);
        assert_eq!(entries[0].addon_id, "addon-b");

        // Past the TTL the stale row is pruned and expires.
        let expired = 100 + ADDON_HEALTH_TTL_SECONDS;
        assert!(load_addon_health(&conn, expired).unwrap().is_empty());
        assert!(record_addon_health_failure(&conn, "addon-b", "TORRENT_CLIENT_TIMEOUT", expired)
            .unwrap());
        let entries = load_addon_health(&conn, expired + 1).unwrap();
        assert_eq!(entries[0].failure_count, 1);
        assert_eq!(entries[0].reason_code, "TORRENT_CLIENT_TIMEOUT");
    }

    #[test]
    fn expired_health_row_restarts_failure_count() {
        let conn = test_connection();
        record_addon_health_failure(&conn, "addon-a", "TORRENT_CLIENT_TIMEOUT", 100).unwrap();
        record_addon_health_failure(&conn, "addon-a", "TORRENT_CLIENT_DISK_FULL", 110).unwrap();
        let after_expiry = 110 + ADDON_HEALTH_TTL_SECONDS;
        assert!(record_addon_health_failure(
            &conn,
            "addon-a",
            "TORRENT_CLIENT_DISK_FULL",
            after_expiry
        )
        .unwrap());
        let entries = load_addon_health(&conn, after_expiry + 1).unwrap();
        assert_eq!(entries[0].failure_count, 1);
    }
}
