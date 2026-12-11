//! LRU housekeeping shared by the two lookup caches, `definition_cache` (0025)
//! and `translation_cache` (0024), made LRU by migration 0030.
//!
//! These caches are what lets "Definir" and "Traducir" answer offline for
//! anything already looked up, so each account keeps up to
//! [`LOOKUP_CACHE_MAX_ROWS`] rows per table and evicts the one READ least
//! recently, not the one written first.

use rusqlite::{params, Connection};

use crate::error::AppResult;

/// Rows one account may keep per lookup cache. Shared with Android.
pub const LOOKUP_CACHE_MAX_ROWS: i64 = 5_000;

#[derive(Debug, Clone, Copy)]
pub(crate) enum LookupTable {
    Definition,
    Translation,
}

impl LookupTable {
    fn name(self) -> &'static str {
        match self {
            Self::Definition => "definition_cache",
            Self::Translation => "translation_cache",
        }
    }
}

/// The cache identity of a selected word or phrase: trimmed, every whitespace
/// run (line breaks from a PDF selection included) collapsed to one space.
///
/// Case is deliberately kept. Wiktionary headwords are case-sensitive (`Apple`
/// the company vs `apple` the fruit), so folding case would answer one word
/// with another's definition.
pub(crate) fn normalize_lookup_text(text: &str) -> String {
    text.split_whitespace().collect::<Vec<_>>().join(" ")
}

pub(crate) fn now() -> String {
    chrono::Utc::now().to_rfc3339()
}

/// Marks a hit as just used. Best-effort: a failed touch only makes the row a
/// little more likely to be evicted, never a failed lookup.
pub(crate) fn touch(connection: &Connection, table: LookupTable, owner: &str, key: &str) {
    let sql = format!(
        "UPDATE {} SET last_used_at = ?1 WHERE user_id = ?2 AND cache_key = ?3",
        table.name()
    );
    let _ = connection.execute(&sql, params![now(), owner, key]);
}

/// Keeps at most `max_rows` rows for `owner`, dropping the least recently used.
///
/// Counts first so the ordinary write (under the cap) never sorts the table.
/// Ties on `last_used_at` (rows never read since 0030 backfilled them) fall
/// back to write order. The `user_id` predicate is the isolation contract:
/// sweeping one account never removes another's rows.
pub(crate) fn prune(
    connection: &Connection,
    table: LookupTable,
    owner: &str,
    max_rows: i64,
) -> AppResult<i64> {
    let name = table.name();
    let count: i64 = connection.query_row(
        &format!("SELECT COUNT(*) FROM {name} WHERE user_id = ?1"),
        params![owner],
        |row| row.get(0),
    )?;
    if count <= max_rows {
        return Ok(0);
    }
    let removed = connection.execute(
        &format!(
            "DELETE FROM {name}
             WHERE user_id = ?1
               AND cache_key IN (
                 SELECT cache_key FROM {name}
                 WHERE user_id = ?1
                 ORDER BY last_used_at DESC, created_at DESC, cache_key DESC
                 LIMIT -1 OFFSET ?2
               )"
        ),
        params![owner, max_rows],
    )?;
    Ok(removed as i64)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalization_trims_and_collapses_whitespace_but_keeps_case() {
        assert_eq!(normalize_lookup_text("  casa  "), "casa");
        assert_eq!(normalize_lookup_text("la\n  casa\tazul"), "la casa azul");
        assert_eq!(normalize_lookup_text("Apple"), "Apple");
        assert_ne!(normalize_lookup_text("Apple"), normalize_lookup_text("apple"));
        assert_eq!(normalize_lookup_text("   "), "");
    }
}
