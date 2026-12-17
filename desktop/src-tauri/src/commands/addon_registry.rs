//! Addon registry CRUD — thin Tauri commands over `installed_addons` (0017, 0036, 0037).
//! No user_books/outbox/sync access: isolation is structural. The 0037 columns
//! (manifest catalog metadata + health) are local-only and never enter a sync
//! payload.

use rusqlite::OptionalExtension;
use serde::{Deserialize, Serialize};
use tauri::State;

use super::{lock_repository, CommandError};
use crate::state::AppState;

fn now_millis() -> i64 {
    chrono::Utc::now().timestamp_millis()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InstalledAddonDto {
    pub id: String,
    pub url: String,
    pub manifest_json: String,
    pub enabled: bool,
    pub added_at: i64,
    #[serde(default)]
    pub position: i64,
    #[serde(default)]
    pub updated_at: i64,
    #[serde(default)]
    pub manifest_etag: Option<String>,
    #[serde(default)]
    pub manifest_checked_at: i64,
    #[serde(default)]
    pub last_error_code: Option<String>,
    #[serde(default)]
    pub last_error_at: i64,
    #[serde(default)]
    pub last_ok_at: i64,
    /// Derived from `last_ok_at` / `last_error_at`; ignored on write.
    #[serde(default)]
    pub health: String,
}
/// Local health status derived from the two local-only timestamps.
/// An error at the same millisecond as the last ok wins; neither set = unknown.
pub fn addon_health_of(last_ok_at: i64, last_error_at: i64) -> &'static str {
    if last_ok_at == 0 && last_error_at == 0 {
        return "unknown";
    }
    if last_error_at >= last_ok_at {
        "error"
    } else {
        "ok"
    }
}

/// Remote `user_addons` row after TS validation, applied with local LWW.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteAddonApplyDto {
    pub addon_id: String,
    pub url: String,
    pub manifest_json: String,
    pub enabled: bool,
    pub position: i64,
    #[serde(default)]
    pub added_at: Option<i64>,
    pub updated_at: i64,
    #[serde(default)]
    pub deleted: bool,
    #[serde(default)]
    pub stream_consent: bool,
    #[serde(default)]
    pub library_meta_consent: bool,
}

pub fn list_installed_addons(
    conn: &rusqlite::Connection,
) -> rusqlite::Result<Vec<InstalledAddonDto>> {
    let mut statement = conn.prepare(
        "SELECT id, url, manifest_json, enabled, added_at, position, updated_at,
                manifest_etag, manifest_checked_at, last_error_code, last_error_at, last_ok_at
         FROM installed_addons ORDER BY position ASC, id ASC",
    )?;
    let rows = statement.query_map([], |row| {
        let last_ok_at: i64 = row.get(11)?;
        let last_error_at: i64 = row.get(10)?;
        Ok(InstalledAddonDto {
            id: row.get(0)?,
            url: row.get(1)?,
            manifest_json: row.get(2)?,
            enabled: row.get::<_, i64>(3)? != 0,
            added_at: row.get(4)?,
            position: row.get(5)?,
            updated_at: row.get(6)?,
            manifest_etag: row.get(7)?,
            manifest_checked_at: row.get(8)?,
            last_error_code: row.get(9)?,
            last_error_at,
            last_ok_at,
            health: addon_health_of(last_ok_at, last_error_at).to_string(),
        })
    })?;
    rows.collect()
}

/// UPSERT keyed by url-hash id. Reinstall semantics: update url/manifest and
/// the LWW stamp, preserve the existing `enabled` flag, `added_at` and priority
/// position (so a reinstall never reorders the user's list).
pub fn upsert_installed_addon(
    conn: &rusqlite::Connection,
    addon: &InstalledAddonDto,
) -> rusqlite::Result<()> {
    let existing: Option<i64> = conn
        .query_row("SELECT added_at FROM installed_addons WHERE id = ?1", [&addon.id], |row| {
            row.get(0)
        })
        .optional()?;
    let updated_at = if addon.updated_at > 0 { addon.updated_at } else { addon.added_at };
    match existing {
        Some(_) => {
            conn.execute(
                "UPDATE installed_addons
                 SET url = ?2, manifest_json = ?3, updated_at = ?4,
                     manifest_etag = ?5, manifest_checked_at = ?6,
                     last_ok_at = MAX(last_ok_at, ?7)
                 WHERE id = ?1",
                rusqlite::params![
                    addon.id,
                    addon.url,
                    addon.manifest_json,
                    updated_at,
                    addon.manifest_etag,
                    addon.manifest_checked_at,
                    addon.last_ok_at
                ],
            )?;
        }
        None => {
            conn.execute(
                "INSERT INTO installed_addons (
                    id, url, manifest_json, enabled, added_at, position, updated_at,
                    manifest_etag, manifest_checked_at, last_error_code, last_error_at, last_ok_at
                 )
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)",
                rusqlite::params![
                    addon.id,
                    addon.url,
                    addon.manifest_json,
                    addon.enabled as i64,
                    addon.added_at,
                    addon.position,
                    updated_at,
                    addon.manifest_etag,
                    addon.manifest_checked_at,
                    addon.last_error_code,
                    addon.last_error_at,
                    addon.last_ok_at
                ],
            )?;
        }
    }
    Ok(())
}
/// 2xx refresh with a changed manifest: replace the manifest, etag, check
/// timestamp and mark healthy; bump `updated_at` so LWW sync propagates.
/// Preserves enabled/position/added_at and the historical error fields.
pub fn apply_manifest_refresh(
    conn: &rusqlite::Connection,
    id: &str,
    manifest_json: &str,
    etag: Option<&str>,
    checked_at: i64,
    updated_at: i64,
) -> rusqlite::Result<bool> {
    let changed = conn.execute(
        "UPDATE installed_addons
         SET manifest_json = ?2, manifest_etag = ?3, manifest_checked_at = ?4,
             last_ok_at = ?4, updated_at = ?5
         WHERE id = ?1",
        rusqlite::params![id, manifest_json, etag, checked_at, updated_at],
    )?;
    Ok(changed > 0)
}
/// 304 or an unchanged 2xx: record the successful conditional check without
/// changing `manifest_json` or the sync `updated_at` stamp.
pub fn mark_addon_checked(
    conn: &rusqlite::Connection,
    id: &str,
    etag: Option<&str>,
    checked_at: i64,
) -> rusqlite::Result<bool> {
    let changed = conn.execute(
        "UPDATE installed_addons
         SET manifest_etag = COALESCE(?2, manifest_etag),
             manifest_checked_at = ?3,
             last_ok_at = ?3
         WHERE id = ?1",
        rusqlite::params![id, etag, checked_at],
    )?;
    Ok(changed > 0)
}
/// Local-only health update. `ok = true` updates `last_ok_at`; `ok = false`
/// updates `last_error_code` / `last_error_at`. The other side is preserved
/// as history, so the UI derives current health from the two timestamps.
pub fn record_addon_health(
    conn: &rusqlite::Connection,
    id: &str,
    ok: bool,
    error_code: Option<&str>,
    at: i64,
) -> rusqlite::Result<bool> {
    let changed = if ok {
        conn.execute(
            "UPDATE installed_addons SET last_ok_at = ?2 WHERE id = ?1",
            rusqlite::params![id, at],
        )?
    } else {
        conn.execute(
            "UPDATE installed_addons SET last_error_code = ?2, last_error_at = ?3 WHERE id = ?1",
            rusqlite::params![id, error_code, at],
        )?
    };
    Ok(changed > 0)
}

pub fn set_addon_enabled_at(
    conn: &rusqlite::Connection,
    id: &str,
    enabled: bool,
    updated_at: i64,
) -> rusqlite::Result<bool> {
    let changed = conn.execute(
        "UPDATE installed_addons SET enabled = ?2, updated_at = ?3 WHERE id = ?1",
        rusqlite::params![id, enabled as i64, updated_at],
    )?;
    Ok(changed > 0)
}

pub fn set_addon_enabled(
    conn: &rusqlite::Connection,
    id: &str,
    enabled: bool,
) -> rusqlite::Result<bool> {
    set_addon_enabled_at(conn, id, enabled, now_millis())
}

/// Assign positions from `ordered_ids`; only rows whose position changes get
/// their `updated_at` bumped. Returns the affected rows (for outbox enqueue).
pub fn set_addon_positions(
    conn: &rusqlite::Connection,
    ordered_ids: &[String],
    updated_at: i64,
) -> rusqlite::Result<Vec<InstalledAddonDto>> {
    let tx = conn.unchecked_transaction()?;
    let mut affected: Vec<String> = Vec::new();
    for (index, id) in ordered_ids.iter().enumerate() {
        let current: Option<i64> = tx
            .query_row("SELECT position FROM installed_addons WHERE id = ?1", [id], |row| {
                row.get(0)
            })
            .optional()?;
        let Some(current) = current else { continue };
        let next = index as i64;
        if current != next {
            tx.execute(
                "UPDATE installed_addons SET position = ?2, updated_at = ?3 WHERE id = ?1",
                rusqlite::params![id, next, updated_at],
            )?;
            if !affected.contains(id) {
                affected.push(id.clone());
            }
        }
    }
    tx.commit()?;
    if affected.is_empty() {
        return Ok(Vec::new());
    }
    let rows = list_installed_addons(conn)?;
    Ok(rows.into_iter().filter(|row| affected.contains(&row.id)).collect())
}

/// Move one addon up or down by one slot. `direction` is "up" or "down".
pub fn reorder_addon(
    conn: &rusqlite::Connection,
    id: &str,
    direction: &str,
    updated_at: i64,
) -> rusqlite::Result<Vec<InstalledAddonDto>> {
    let rows = list_installed_addons(conn)?;
    let ids: Vec<String> = rows.iter().map(|row| row.id.clone()).collect();
    let Some(index) = ids.iter().position(|candidate| candidate == id) else {
        return Ok(Vec::new());
    };
    let target = match direction {
        "up" if index > 0 => index - 1,
        "down" if index + 1 < ids.len() => index + 1,
        _ => return Ok(Vec::new()),
    };
    let mut ordered = ids;
    ordered.swap(index, target);
    set_addon_positions(conn, &ordered, updated_at)
}

pub fn delete_installed_addon(conn: &rusqlite::Connection, id: &str) -> rusqlite::Result<bool> {
    // Uninstall revokes both consent scopes in the SAME transaction: either the
    // addon row and its grants go or nothing does, so a reinstall always starts
    // denied (fail-closed). Any error rolls back and propagates.
    let tx = conn.unchecked_transaction()?;
    let changed = tx.execute("DELETE FROM installed_addons WHERE id = ?1", [&id])?;
    super::addon_consent::delete_addon_consents_for(&tx, id)?;
    tx.commit()?;
    Ok(changed > 0)
}

/// Apply one validated remote `user_addons` row with local last-write-wins.
/// Equal/older remote stamps are a no-op; tombstones delete the row and both
/// consent scopes; live rows replace registry fields and both consent booleans
/// without bumping past the remote LWW stamp.
pub fn apply_remote_addon(
    conn: &rusqlite::Connection,
    remote: &RemoteAddonApplyDto,
) -> rusqlite::Result<bool> {
    let local: Option<(i64, i64)> = conn
        .query_row(
            "SELECT added_at, updated_at FROM installed_addons WHERE id = ?1",
            [&remote.addon_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?;
    if let Some((_, local_updated_at)) = local {
        if remote.updated_at <= local_updated_at {
            return Ok(false);
        }
    }
    let tx = conn.unchecked_transaction()?;
    if remote.deleted {
        let rows_deleted =
            tx.execute("DELETE FROM installed_addons WHERE id = ?1", [&remote.addon_id])?;
        let consents_deleted =
            super::addon_consent::delete_addon_consents_for(&tx, &remote.addon_id)?;
        tx.commit()?;
        return Ok(rows_deleted > 0 || consents_deleted > 0);
    }
    let added_at = match local {
        Some((added_at, _)) => added_at,
        None => remote.added_at.unwrap_or_else(now_millis),
    };
    tx.execute(
        "INSERT INTO installed_addons (id, url, manifest_json, enabled, added_at, position, updated_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
         ON CONFLICT(id) DO UPDATE SET
           url = excluded.url,
           manifest_json = excluded.manifest_json,
           enabled = excluded.enabled,
           position = excluded.position,
           updated_at = excluded.updated_at",
        rusqlite::params![
            remote.addon_id,
            remote.url,
            remote.manifest_json,
            remote.enabled as i64,
            added_at,
            remote.position,
            remote.updated_at
        ],
    )?;
    super::addon_consent::set_addon_consent(
        &tx,
        &remote.addon_id,
        remote.stream_consent,
        remote.updated_at,
    )?;
    super::addon_consent::set_addon_consent(
        &tx,
        &format!("{}#library_meta", remote.addon_id),
        remote.library_meta_consent,
        remote.updated_at,
    )?;
    tx.commit()?;
    Ok(true)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn listInstalledAddons(
    state: State<'_, AppState>,
) -> Result<Vec<InstalledAddonDto>, CommandError> {
    let repository = lock_repository(&state)?;
    list_installed_addons(repository.connection())
        .map_err(|e| CommandError::from(crate::error::AppError::Database(e)))
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn upsertInstalledAddon(
    state: State<'_, AppState>,
    addon: InstalledAddonDto,
) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    upsert_installed_addon(repository.connection(), &addon)
        .map_err(|e| CommandError::from(crate::error::AppError::Database(e)))
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn setAddonEnabled(
    state: State<'_, AppState>,
    id: String,
    enabled: bool,
    updated_at: Option<i64>,
) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    let stamp = updated_at.unwrap_or_else(now_millis);
    set_addon_enabled_at(repository.connection(), &id, enabled, stamp)
        .map_err(|e| CommandError::from(crate::error::AppError::Database(e)))?;
    Ok(())
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn reorderAddon(
    state: State<'_, AppState>,
    id: String,
    direction: String,
    updated_at: Option<i64>,
) -> Result<Vec<InstalledAddonDto>, CommandError> {
    let repository = lock_repository(&state)?;
    let stamp = updated_at.unwrap_or_else(now_millis);
    reorder_addon(repository.connection(), &id, &direction, stamp)
        .map_err(|e| CommandError::from(crate::error::AppError::Database(e)))
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn setAddonPositions(
    state: State<'_, AppState>,
    ordered_ids: Vec<String>,
    updated_at: Option<i64>,
) -> Result<Vec<InstalledAddonDto>, CommandError> {
    let repository = lock_repository(&state)?;
    let stamp = updated_at.unwrap_or_else(now_millis);
    set_addon_positions(repository.connection(), &ordered_ids, stamp)
        .map_err(|e| CommandError::from(crate::error::AppError::Database(e)))
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn applyAddonManifestRefresh(
    state: State<'_, AppState>,
    id: String,
    manifest_json: String,
    etag: Option<String>,
    checked_at: i64,
    updated_at: i64,
) -> Result<bool, CommandError> {
    let repository = lock_repository(&state)?;
    apply_manifest_refresh(
        repository.connection(),
        &id,
        &manifest_json,
        etag.as_deref(),
        checked_at,
        updated_at,
    )
    .map_err(|e| CommandError::from(crate::error::AppError::Database(e)))
}
#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn markAddonChecked(
    state: State<'_, AppState>,
    id: String,
    etag: Option<String>,
    checked_at: i64,
) -> Result<bool, CommandError> {
    let repository = lock_repository(&state)?;
    mark_addon_checked(repository.connection(), &id, etag.as_deref(), checked_at)
        .map_err(|e| CommandError::from(crate::error::AppError::Database(e)))
}
#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn recordAddonHealth(
    state: State<'_, AppState>,
    id: String,
    ok: bool,
    error_code: Option<String>,
    at: i64,
) -> Result<bool, CommandError> {
    let repository = lock_repository(&state)?;
    record_addon_health(repository.connection(), &id, ok, error_code.as_deref(), at)
        .map_err(|e| CommandError::from(crate::error::AppError::Database(e)))
}
#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn deleteInstalledAddon(state: State<'_, AppState>, id: String) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    delete_installed_addon(repository.connection(), &id)
        .map_err(|e| CommandError::from(crate::error::AppError::Database(e)))?;
    Ok(())
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn applyRemoteAddon(
    state: State<'_, AppState>,
    addon: RemoteAddonApplyDto,
) -> Result<bool, CommandError> {
    if addon.addon_id.trim().is_empty() {
        return Err(CommandError::from(crate::error::AppError::InvalidInput(
            "addon_id must be non-empty".to_string(),
        )));
    }
    let repository = lock_repository(&state)?;
    apply_remote_addon(repository.connection(), &addon)
        .map_err(|e| CommandError::from(crate::error::AppError::Database(e)))
}

#[cfg(test)]
mod addon_registry_tests {
    use super::*;

    fn registry_connection() -> rusqlite::Connection {
        let conn = rusqlite::Connection::open_in_memory().unwrap();
        conn.execute_batch(include_str!("../../migrations/0001_init.sql")).unwrap();
        conn.execute_batch(include_str!("../../migrations/0002_books.sql")).unwrap();
        conn.execute_batch(include_str!("../../migrations/0017_addon_registry.sql")).unwrap();
        conn.execute_batch(include_str!("../../migrations/0018_addon_consent.sql")).unwrap();
        conn.execute_batch(include_str!("../../migrations/0036_addon_sync_fields.sql")).unwrap();
        conn.execute_batch(include_str!("../../migrations/0037_addon_resilience.sql")).unwrap();
        conn
    }

    fn row(id: &str, url: &str, manifest: &str, enabled: bool, added_at: i64) -> InstalledAddonDto {
        InstalledAddonDto {
            id: id.to_string(),
            url: url.to_string(),
            manifest_json: manifest.to_string(),
            enabled,
            added_at,
            position: 0,
            updated_at: added_at,
            manifest_etag: None,
            manifest_checked_at: 0,
            last_error_code: None,
            last_error_at: 0,
            last_ok_at: 0,
            health: String::new(),
        }
    }

    fn row_at(
        id: &str,
        url: &str,
        enabled: bool,
        added_at: i64,
        position: i64,
        updated_at: i64,
    ) -> InstalledAddonDto {
        InstalledAddonDto {
            id: id.to_string(),
            url: url.to_string(),
            manifest_json: "{\"v\":1}".to_string(),
            enabled,
            added_at,
            position,
            updated_at,
            manifest_etag: None,
            manifest_checked_at: 0,
            last_error_code: None,
            last_error_at: 0,
            last_ok_at: 0,
            health: String::new(),
        }
    }

    #[test]
    fn migration_backfills_stamp_and_priority_by_install_order() {
        let conn = rusqlite::Connection::open_in_memory().unwrap();
        conn.execute_batch(include_str!("../../migrations/0001_init.sql")).unwrap();
        conn.execute_batch(include_str!("../../migrations/0002_books.sql")).unwrap();
        conn.execute_batch(include_str!("../../migrations/0017_addon_registry.sql")).unwrap();
        conn.execute_batch(
            "INSERT INTO installed_addons (id, url, manifest_json, enabled, added_at) VALUES
             ('b', 'https://b.example/m.json', '{}', 1, 200),
             ('a', 'https://a.example/m.json', '{}', 1, 100),
             ('c', 'https://c.example/m.json', '{}', 1, 200)",
        )
        .unwrap();
        conn.execute_batch(include_str!("../../migrations/0018_addon_consent.sql")).unwrap();
        conn.execute_batch(include_str!("../../migrations/0036_addon_sync_fields.sql")).unwrap();
        conn.execute_batch(include_str!("../../migrations/0037_addon_resilience.sql")).unwrap();

        let rows = list_installed_addons(&conn).unwrap();
        assert_eq!(
            rows.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(),
            vec!["a", "b", "c"],
            "positions follow (added_at, id) ascending"
        );
        assert_eq!(rows[0].position, 0);
        assert_eq!(rows[1].position, 1);
        assert_eq!(rows[2].position, 2);
        assert_eq!(rows[0].updated_at, 100);
        assert_eq!(rows[1].updated_at, 200);
    }

    #[test]
    fn insert_then_list_orders_by_position_not_install_time() {
        let conn = registry_connection();
        upsert_installed_addon(&conn, &row_at("b", "https://b.example/m.json", true, 200, 0, 200))
            .unwrap();
        upsert_installed_addon(&conn, &row_at("a", "https://a.example/m.json", true, 100, 1, 100))
            .unwrap();
        let rows = list_installed_addons(&conn).unwrap();
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].id, "b", "lower position comes first");
        assert!(rows[0].enabled);
    }

    #[test]
    fn reinstall_updates_manifest_and_preserves_enabled_position_stamp() {
        let conn = registry_connection();
        upsert_installed_addon(&conn, &row_at("x", "https://x.example/m.json", false, 100, 3, 100))
            .unwrap();
        let mut updated = row_at("x", "https://x.example/m.json", true, 999, 0, 555);
        updated.manifest_json = "{\"v\":2}".to_string();
        upsert_installed_addon(&conn, &updated).unwrap();
        let rows = list_installed_addons(&conn).unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].manifest_json, "{\"v\":2}", "manifest updated");
        assert!(!rows[0].enabled, "enabled must be preserved on reinstall");
        assert_eq!(rows[0].added_at, 100, "original added_at preserved");
        assert_eq!(rows[0].position, 3, "reinstall must not reorder the list");
        assert_eq!(rows[0].updated_at, 555, "reinstall bumps the LWW stamp");
    }

    #[test]
    fn set_enabled_toggles_bumps_stamp_and_reports_missing() {
        let conn = registry_connection();
        upsert_installed_addon(&conn, &row_at("x", "https://x.example/m.json", true, 1, 0, 1))
            .unwrap();
        assert!(set_addon_enabled_at(&conn, "x", false, 777).unwrap());
        let rows = list_installed_addons(&conn).unwrap();
        assert!(!rows[0].enabled);
        assert_eq!(rows[0].updated_at, 777);
        assert!(!set_addon_enabled_at(&conn, "missing", true, 777).unwrap());
    }

    #[test]
    fn reorder_moves_rows_and_bumps_only_affected_stamps() {
        let conn = registry_connection();
        upsert_installed_addon(&conn, &row_at("a", "https://a.example/m.json", true, 1, 0, 10))
            .unwrap();
        upsert_installed_addon(&conn, &row_at("b", "https://b.example/m.json", true, 2, 1, 20))
            .unwrap();
        upsert_installed_addon(&conn, &row_at("c", "https://c.example/m.json", true, 3, 2, 30))
            .unwrap();

        let affected = reorder_addon(&conn, "b", "up", 900).unwrap();
        assert_eq!(affected.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(), vec!["b", "a"]);
        let rows = list_installed_addons(&conn).unwrap();
        assert_eq!(rows.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(), vec!["b", "a", "c"]);
        assert_eq!(rows[0].updated_at, 900);
        assert_eq!(rows[1].updated_at, 900);
        assert_eq!(rows[2].updated_at, 30, "untouched row keeps its stamp");

        assert!(reorder_addon(&conn, "b", "up", 901).unwrap().is_empty());
        assert!(reorder_addon(&conn, "c", "down", 901).unwrap().is_empty());
        let moved = reorder_addon(&conn, "b", "down", 902).unwrap();
        assert_eq!(moved.len(), 2);
        let rows = list_installed_addons(&conn).unwrap();
        assert_eq!(rows.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(), vec!["a", "b", "c"]);
    }

    #[test]
    fn set_positions_assigns_ordered_ids() {
        let conn = registry_connection();
        upsert_installed_addon(&conn, &row_at("a", "https://a.example/m.json", true, 1, 0, 10))
            .unwrap();
        upsert_installed_addon(&conn, &row_at("b", "https://b.example/m.json", true, 2, 1, 20))
            .unwrap();
        let affected =
            set_addon_positions(&conn, &["b".to_string(), "a".to_string()], 500).unwrap();
        assert_eq!(affected.len(), 2);
        let rows = list_installed_addons(&conn).unwrap();
        assert_eq!(rows[0].id, "b");
        assert_eq!(rows[0].position, 0);
        assert_eq!(rows[1].id, "a");
        assert_eq!(rows[1].position, 1);
    }

    #[test]
    fn uninstall_removes_only_target_row_and_both_consent_scopes() {
        let conn = registry_connection();
        upsert_installed_addon(&conn, &row_at("x", "https://x.example/m.json", true, 1, 0, 1))
            .unwrap();
        upsert_installed_addon(&conn, &row_at("y", "https://y.example/m.json", true, 2, 1, 2))
            .unwrap();
        crate::commands::addon_consent::set_addon_consent(&conn, "x", true, 1_000).unwrap();
        crate::commands::addon_consent::set_addon_consent(&conn, "x#library_meta", true, 1_000)
            .unwrap();
        crate::commands::addon_consent::set_addon_consent(&conn, "y", true, 1_000).unwrap();
        assert!(delete_installed_addon(&conn, "x").unwrap());
        let rows = list_installed_addons(&conn).unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].id, "y");
        let consents = crate::commands::addon_consent::list_addon_consents(&conn).unwrap();
        assert_eq!(consents.len(), 1);
        assert_eq!(consents[0].addon_id, "y");
        assert!(!delete_installed_addon(&conn, "x").unwrap(), "double delete reports false");
    }

    #[test]
    fn uninstall_rolls_back_when_consent_revoke_fails() {
        let conn = registry_connection();
        upsert_installed_addon(&conn, &row_at("x", "https://x.example/m.json", true, 1, 0, 1))
            .unwrap();
        crate::commands::addon_consent::set_addon_consent(&conn, "x", true, 1_000).unwrap();
        conn.execute_batch("DROP TABLE addon_consent;").unwrap();

        let result = delete_installed_addon(&conn, "x");
        assert!(result.is_err(), "uninstall must surface the consent-revoke failure");

        let rows = list_installed_addons(&conn).unwrap();
        assert_eq!(rows.len(), 1, "failed uninstall must roll back the addon-row delete");
        assert_eq!(rows[0].id, "x");
    }

    #[test]
    fn apply_remote_row_lww_tombstone_and_consents() {
        let conn = registry_connection();
        upsert_installed_addon(&conn, &row_at("x", "https://x.example/m.json", true, 50, 0, 100))
            .unwrap();
        crate::commands::addon_consent::set_addon_consent(&conn, "x", true, 100).unwrap();

        let mut remote = RemoteAddonApplyDto {
            addon_id: "x".to_string(),
            url: "https://x.example/m.json".to_string(),
            manifest_json: "{\"v\":3}".to_string(),
            enabled: false,
            position: 4,
            added_at: Some(999),
            updated_at: 100,
            deleted: false,
            stream_consent: false,
            library_meta_consent: true,
        };
        assert!(!apply_remote_addon(&conn, &remote).unwrap(), "equal stamp is a no-op");
        remote.updated_at = 90;
        assert!(!apply_remote_addon(&conn, &remote).unwrap(), "older stamp is ignored");

        remote.updated_at = 200;
        assert!(apply_remote_addon(&conn, &remote).unwrap());
        let rows = list_installed_addons(&conn).unwrap();
        assert_eq!(rows[0].added_at, 50, "existing added_at preserved");
        assert!(!rows[0].enabled);
        assert_eq!(rows[0].position, 4);
        assert_eq!(rows[0].updated_at, 200);
        let consents = crate::commands::addon_consent::list_addon_consents(&conn).unwrap();
        assert!(!consents.iter().find(|c| c.addon_id == "x").unwrap().granted);
        assert!(consents.iter().find(|c| c.addon_id == "x#library_meta").unwrap().granted);

        remote.updated_at = 300;
        remote.deleted = true;
        assert!(apply_remote_addon(&conn, &remote).unwrap());
        assert!(list_installed_addons(&conn).unwrap().is_empty());
        assert!(
            crate::commands::addon_consent::list_addon_consents(&conn).unwrap().is_empty(),
            "tombstone clears both consent scopes"
        );
    }

    #[test]
    fn apply_remote_new_row_inserts_and_sets_consents() {
        let conn = registry_connection();
        let remote = RemoteAddonApplyDto {
            addon_id: "new".to_string(),
            url: "https://new.example/m.json".to_string(),
            manifest_json: "{}".to_string(),
            enabled: true,
            position: 2,
            added_at: None,
            updated_at: 500,
            deleted: false,
            stream_consent: true,
            library_meta_consent: false,
        };
        assert!(apply_remote_addon(&conn, &remote).unwrap());
        let rows = list_installed_addons(&conn).unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].position, 2);
        assert_eq!(rows[0].updated_at, 500);
        let consents = crate::commands::addon_consent::list_addon_consents(&conn).unwrap();
        assert_eq!(consents.len(), 2);
        assert!(consents.iter().find(|c| c.addon_id == "new").unwrap().granted);
        assert!(!consents.iter().find(|c| c.addon_id == "new#library_meta").unwrap().granted);
    }

    #[test]
    fn registry_writes_leave_user_books_and_outbox_untouched() {
        let conn = registry_connection();
        conn.execute_batch(include_str!("../../migrations/0013_sync_outbox.sql")).unwrap();
        let books_before: i64 =
            conn.query_row("SELECT COUNT(*) FROM books", [], |r| r.get(0)).unwrap();
        let outbox_before: i64 =
            conn.query_row("SELECT COUNT(*) FROM sync_outbox", [], |r| r.get(0)).unwrap();
        upsert_installed_addon(&conn, &row("x", "https://x.example/m.json", "{}", true, 1))
            .unwrap();
        upsert_installed_addon(&conn, &row("x", "https://x.example/m.json", "{\"v\":2}", false, 1))
            .unwrap();
        set_addon_enabled(&conn, "x", true).unwrap();
        set_addon_positions(&conn, &["x".to_string()], 400).unwrap();
        delete_installed_addon(&conn, "x").unwrap();
        let books_after: i64 =
            conn.query_row("SELECT COUNT(*) FROM books", [], |r| r.get(0)).unwrap();
        let outbox_after: i64 =
            conn.query_row("SELECT COUNT(*) FROM sync_outbox", [], |r| r.get(0)).unwrap();
        assert_eq!(books_before, books_after);
        assert_eq!(outbox_before, outbox_after);
    }
    #[test]
    fn migration_0037_adds_local_columns_with_zero_defaults() {
        let conn = registry_connection();
        upsert_installed_addon(&conn, &row_at("x", "https://x.example/m.json", true, 10, 0, 10))
            .unwrap();
        let rows = list_installed_addons(&conn).unwrap();
        let row = &rows[0];
        assert_eq!(row.manifest_etag, None);
        assert_eq!(row.manifest_checked_at, 0);
        assert_eq!(row.last_error_code, None);
        assert_eq!(row.last_error_at, 0);
        assert_eq!(row.last_ok_at, 0);
        assert_eq!(row.health, "unknown");
    }
    #[test]
    fn manifest_refresh_updates_manifest_and_preserves_user_fields() {
        let conn = registry_connection();
        upsert_installed_addon(&conn, &row_at("x", "https://x.example/m.json", false, 50, 2, 50))
            .unwrap();
        record_addon_health(&conn, "x", false, Some("HTTP_500"), 100).unwrap();
        assert!(
            apply_manifest_refresh(&conn, "x", "{\"v\":3}", Some("\"etag-1\""), 200, 300).unwrap()
        );
        let rows = list_installed_addons(&conn).unwrap();
        let row = &rows[0];
        assert_eq!(row.manifest_json, "{\"v\":3}");
        assert_eq!(row.manifest_etag.as_deref(), Some("\"etag-1\""));
        assert_eq!(row.manifest_checked_at, 200);
        assert_eq!(row.last_ok_at, 200);
        assert_eq!(row.updated_at, 300, "changed manifest bumps the sync stamp");
        assert!(!row.enabled, "enabled preserved");
        assert_eq!(row.added_at, 50, "added_at preserved");
        assert_eq!(row.position, 2, "position preserved");
        assert_eq!(row.last_error_code.as_deref(), Some("HTTP_500"), "history preserved");
        assert_eq!(row.last_error_at, 100);
        assert_eq!(row.health, "ok", "last_ok_at newer than last_error_at");
        assert!(!apply_manifest_refresh(&conn, "missing", "{}", None, 1, 1).unwrap());
    }
    #[test]
    fn mark_checked_updates_check_and_ok_without_touching_sync_stamp() {
        let conn = registry_connection();
        upsert_installed_addon(&conn, &row_at("x", "https://x.example/m.json", true, 50, 0, 50))
            .unwrap();
        assert!(mark_addon_checked(&conn, "x", Some("\"etag-2\""), 400).unwrap());
        let rows = list_installed_addons(&conn).unwrap();
        let row = &rows[0];
        assert_eq!(row.manifest_json, "{\"v\":1}", "manifest untouched by 304");
        assert_eq!(row.manifest_etag.as_deref(), Some("\"etag-2\""));
        assert_eq!(row.manifest_checked_at, 400);
        assert_eq!(row.last_ok_at, 400);
        assert_eq!(row.updated_at, 50, "304 does not bump the sync stamp");
        assert!(mark_addon_checked(&conn, "x", None, 500).unwrap());
        let rows = list_installed_addons(&conn).unwrap();
        assert_eq!(
            rows[0].manifest_etag.as_deref(),
            Some("\"etag-2\""),
            "absent etag keeps stored"
        );
        assert_eq!(rows[0].manifest_checked_at, 500);
        assert!(!mark_addon_checked(&conn, "missing", None, 1).unwrap());
    }
    #[test]
    fn record_health_error_and_recovery_derive_status() {
        let conn = registry_connection();
        upsert_installed_addon(&conn, &row_at("x", "https://x.example/m.json", true, 50, 0, 50))
            .unwrap();
        assert!(record_addon_health(&conn, "x", false, Some("TIMEOUT"), 100).unwrap());
        let rows = list_installed_addons(&conn).unwrap();
        assert_eq!(rows[0].health, "error");
        assert_eq!(rows[0].last_error_code.as_deref(), Some("TIMEOUT"));
        assert_eq!(rows[0].last_error_at, 100);
        assert_eq!(rows[0].last_ok_at, 0);
        assert_eq!(rows[0].updated_at, 50, "health never touches sync stamp");
        assert!(record_addon_health(&conn, "x", true, None, 200).unwrap());
        let rows = list_installed_addons(&conn).unwrap();
        assert_eq!(rows[0].health, "ok");
        assert_eq!(rows[0].last_ok_at, 200);
        assert_eq!(rows[0].last_error_code.as_deref(), Some("TIMEOUT"), "error history kept");
        assert_eq!(rows[0].last_error_at, 100);
        assert_eq!(rows[0].updated_at, 50);
        assert!(!record_addon_health(&conn, "missing", true, None, 300).unwrap());
    }
    #[test]
    fn apply_remote_addon_preserves_local_only_columns() {
        let conn = registry_connection();
        upsert_installed_addon(&conn, &row_at("x", "https://x.example/m.json", true, 10, 0, 10))
            .unwrap();
        apply_manifest_refresh(&conn, "x", "{\"v\":2}", Some("\"etag\""), 100, 100).unwrap();
        record_addon_health(&conn, "x", false, Some("HTTP_503"), 150).unwrap();
        let remote = RemoteAddonApplyDto {
            addon_id: "x".to_string(),
            url: "https://x.example/m.json".to_string(),
            manifest_json: "{\"v\":3}".to_string(),
            enabled: true,
            position: 0,
            added_at: Some(999),
            updated_at: 200,
            deleted: false,
            stream_consent: false,
            library_meta_consent: false,
        };
        assert!(apply_remote_addon(&conn, &remote).unwrap());
        let rows = list_installed_addons(&conn).unwrap();
        let row = &rows[0];
        assert_eq!(row.manifest_json, "{\"v\":3}");
        assert_eq!(row.updated_at, 200);
        assert_eq!(row.manifest_etag.as_deref(), Some("\"etag\""), "local etag preserved");
        assert_eq!(row.manifest_checked_at, 100, "local checked_at preserved");
        assert_eq!(row.last_error_code.as_deref(), Some("HTTP_503"));
        assert_eq!(row.last_error_at, 150);
        assert_eq!(row.last_ok_at, 100);
        assert_eq!(row.health, "error");
    }
}
