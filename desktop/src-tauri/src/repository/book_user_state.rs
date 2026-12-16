use chrono::{DateTime, SecondsFormat, Utc};
use rusqlite::{params, OptionalExtension};
use serde::{Deserialize, Serialize};

use crate::error::{AppError, AppResult};

use super::{collections, reading_status, LibraryRepository};

pub const FAVORITES_COLLECTION_ID: i64 = 1;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BookUserStateDto {
    pub book_id: String,
    pub rating: Option<f64>,
    pub rating_updated_at: Option<String>,
    pub reading_status: Option<String>,
    pub reading_status_updated_at: Option<String>,
    pub is_favorite: bool,
    pub favorite_updated_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct RemoteBookUserState {
    pub book_id: String,
    pub rating: Option<f64>,
    pub rating_updated_at: Option<String>,
    pub reading_status: Option<String>,
    pub reading_status_updated_at: Option<String>,
    pub is_favorite: Option<bool>,
    pub favorite_updated_at: Option<String>,
}

pub fn now_stamp() -> String {
    Utc::now().to_rfc3339_opts(SecondsFormat::Millis, true)
}

fn parse_stamp(value: &str) -> Option<DateTime<Utc>> {
    DateTime::parse_from_rfc3339(value).ok().map(|parsed| parsed.with_timezone(&Utc))
}

pub fn normalize_stamp(value: &str) -> Option<String> {
    parse_stamp(value).map(|parsed| parsed.to_rfc3339_opts(SecondsFormat::Micros, true))
}

pub fn resolve_stamp(value: Option<&str>) -> AppResult<String> {
    match value {
        None => Ok(now_stamp()),
        Some(raw) => normalize_stamp(raw).ok_or_else(|| {
            AppError::InvalidInput("updatedAt must be an RFC 3339 timestamp".into())
        }),
    }
}

/// A remote stamp wins only when strictly newer; an unparsable remote stamp never wins.
pub fn is_newer(remote: &str, local: Option<&str>) -> bool {
    let Some(remote) = parse_stamp(remote) else {
        return false;
    };
    match local.and_then(parse_stamp) {
        Some(local) => remote > local,
        None => true,
    }
}

fn require_book(repo: &LibraryRepository, book_id: &str) -> AppResult<()> {
    if book_id.trim().is_empty() {
        return Err(AppError::MissingBookId);
    }
    let exists: Option<i32> = repo
        .connection
        .query_row(
            "SELECT 1 FROM books WHERE id = ?1 AND deleted_at IS NULL",
            params![book_id],
            |r| r.get(0),
        )
        .optional()?;
    if exists.is_none() {
        return Err(AppError::InvalidInput("Book not found".to_string()));
    }
    Ok(())
}

fn round_half_star(value: f64) -> Option<f64> {
    if !value.is_finite() {
        return None;
    }
    let rounded = (value * 2.0).round() / 2.0;
    (0.5..=5.0).contains(&rounded).then_some(rounded)
}

pub fn set_rating(
    repo: &LibraryRepository,
    book_id: &str,
    rating: Option<f64>,
    updated_at: Option<&str>,
) -> AppResult<()> {
    let rating = match rating {
        Some(value) => Some(round_half_star(value).ok_or_else(|| {
            AppError::InvalidInput("Rating must be between 0.5 and 5".to_string())
        })?),
        None => None,
    };
    require_book(repo, book_id)?;
    let stamp = resolve_stamp(updated_at)?;
    repo.connection.execute(
        "UPDATE books SET rating = ?1, rating_updated_at = ?2 WHERE id = ?3",
        params![rating, stamp, book_id],
    )?;
    Ok(())
}

pub fn set_reading_status_stamped(
    repo: &LibraryRepository,
    book_id: &str,
    status: Option<&str>,
    updated_at: Option<&str>,
) -> AppResult<()> {
    require_book(repo, book_id)?;
    let stamp = resolve_stamp(updated_at)?;
    reading_status::set_reading_status(repo, book_id, status)?;
    repo.connection.execute(
        "UPDATE books SET reading_status_updated_at = ?1 WHERE id = ?2",
        params![stamp, book_id],
    )?;
    Ok(())
}

pub fn set_favorite(
    repo: &LibraryRepository,
    book_id: &str,
    favorite: bool,
    updated_at: Option<&str>,
) -> AppResult<()> {
    if favorite {
        collections::add_book_to_collection(repo, book_id, FAVORITES_COLLECTION_ID, updated_at)
    } else {
        collections::remove_book_from_collection(repo, book_id, FAVORITES_COLLECTION_ID, updated_at)
    }
}

const STATE_SELECT: &str = "SELECT b.id, b.rating, b.rating_updated_at, brs.status,
        b.reading_status_updated_at,
        EXISTS (SELECT 1 FROM book_collections bc
                WHERE bc.book_id = b.id AND bc.collection_id = 1 AND bc.deleted_at IS NULL),
        b.favorite_updated_at
     FROM books b
     LEFT JOIN book_reading_status brs ON brs.book_id = b.id";

fn map_state(row: &rusqlite::Row<'_>) -> rusqlite::Result<BookUserStateDto> {
    Ok(BookUserStateDto {
        book_id: row.get(0)?,
        rating: row.get(1)?,
        rating_updated_at: row.get(2)?,
        reading_status: row.get(3)?,
        reading_status_updated_at: row.get(4)?,
        is_favorite: row.get::<_, i64>(5)? != 0,
        favorite_updated_at: row.get(6)?,
    })
}

pub fn get_book_user_state(
    repo: &LibraryRepository,
    book_id: &str,
) -> AppResult<Option<BookUserStateDto>> {
    let sql = format!("{STATE_SELECT} WHERE b.id = ?1 AND b.deleted_at IS NULL");
    Ok(repo.connection.query_row(&sql, params![book_id], map_state).optional()?)
}

/// Books with at least one stamped field: the ones the first sync has to push.
pub fn list_stamped_book_user_states(repo: &LibraryRepository) -> AppResult<Vec<BookUserStateDto>> {
    let sql = format!(
        "{STATE_SELECT} WHERE b.deleted_at IS NULL AND (b.rating_updated_at IS NOT NULL
            OR b.reading_status_updated_at IS NOT NULL OR b.favorite_updated_at IS NOT NULL)"
    );
    let mut statement = repo.connection.prepare(&sql)?;
    let rows = statement.query_map([], map_state)?;
    Ok(rows.collect::<Result<Vec<_>, _>>()?)
}

/// Per-field last-write-wins: a field is replaced only by a strictly newer remote stamp, so a
/// rating change never touches status or favorite. Returns how many fields were applied.
pub fn apply_remote_book_user_states(
    repo: &LibraryRepository,
    rows: &[RemoteBookUserState],
) -> AppResult<usize> {
    let tx = repo.connection.unchecked_transaction()?;
    let mut applied = 0;
    for remote in rows {
        let local: Option<(Option<String>, Option<String>, Option<String>)> = tx
            .query_row(
                "SELECT rating_updated_at, reading_status_updated_at, favorite_updated_at
                 FROM books WHERE id = ?1 AND deleted_at IS NULL",
                params![remote.book_id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
            )
            .optional()?;
        let Some((rating_at, status_at, favorite_at)) = local else {
            continue;
        };

        if let Some(stamp) = remote.rating_updated_at.as_deref() {
            let rating = match remote.rating {
                Some(value) => round_half_star(value),
                None => None,
            };
            let valid = remote.rating.is_none() || rating.is_some();
            if valid && is_newer(stamp, rating_at.as_deref()) {
                tx.execute(
                    "UPDATE books SET rating = ?1, rating_updated_at = ?2 WHERE id = ?3",
                    params![rating, normalize_stamp(stamp), remote.book_id],
                )?;
                applied += 1;
            }
        }

        if let Some(stamp) = remote.reading_status_updated_at.as_deref() {
            let valid = remote
                .reading_status
                .as_deref()
                .is_none_or(|s| matches!(s, "to_read" | "reading" | "completed"));
            if valid && is_newer(stamp, status_at.as_deref()) {
                match remote.reading_status.as_deref() {
                    Some(status) => tx.execute(
                        "INSERT INTO book_reading_status (book_id, status, updated_at)
                         VALUES (?1, ?2, datetime('now'))
                         ON CONFLICT(book_id) DO UPDATE SET
                           status = excluded.status, updated_at = datetime('now')",
                        params![remote.book_id, status],
                    )?,
                    None => tx.execute(
                        "DELETE FROM book_reading_status WHERE book_id = ?1",
                        params![remote.book_id],
                    )?,
                };
                tx.execute(
                    "UPDATE books SET reading_status_updated_at = ?1 WHERE id = ?2",
                    params![normalize_stamp(stamp), remote.book_id],
                )?;
                applied += 1;
            }
        }

        if let (Some(stamp), Some(favorite)) =
            (remote.favorite_updated_at.as_deref(), remote.is_favorite)
        {
            if is_newer(stamp, favorite_at.as_deref()) {
                let normalized = normalize_stamp(stamp);
                if favorite {
                    tx.execute(
                        "INSERT INTO book_collections (book_id, collection_id, updated_at)
                         VALUES (?1, ?2, ?3)
                         ON CONFLICT(book_id, collection_id) DO UPDATE SET
                           deleted_at = NULL, updated_at = excluded.updated_at",
                        params![remote.book_id, FAVORITES_COLLECTION_ID, normalized],
                    )?;
                } else {
                    tx.execute(
                        "UPDATE book_collections SET deleted_at = ?3, updated_at = ?3
                         WHERE book_id = ?1 AND collection_id = ?2",
                        params![remote.book_id, FAVORITES_COLLECTION_ID, normalized],
                    )?;
                }
                tx.execute(
                    "UPDATE books SET favorite_updated_at = ?1 WHERE id = ?2",
                    params![normalized, remote.book_id],
                )?;
                applied += 1;
            }
        }
    }
    tx.commit()?;
    Ok(applied)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::repository::tests::{insert_book, new_repository};

    fn remote(book_id: &str) -> RemoteBookUserState {
        RemoteBookUserState {
            book_id: book_id.to_string(),
            rating: None,
            rating_updated_at: None,
            reading_status: None,
            reading_status_updated_at: None,
            is_favorite: None,
            favorite_updated_at: None,
        }
    }

    fn state(repo: &LibraryRepository, book_id: &str) -> BookUserStateDto {
        get_book_user_state(repo, book_id).unwrap().unwrap()
    }

    #[test]
    fn setters_stamp_only_their_own_field() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        set_rating(&repo, "b1", Some(4.5), Some("2026-12-01T10:00:00Z")).unwrap();
        let s = state(&repo, "b1");
        assert_eq!(s.rating, Some(4.5));
        assert!(s.rating_updated_at.is_some());
        assert_eq!(s.reading_status_updated_at, None);
        assert_eq!(s.favorite_updated_at, None);
    }

    #[test]
    fn rating_out_of_range_is_rejected_and_null_clears() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        assert!(set_rating(&repo, "b1", Some(6.0), None).is_err());
        assert!(set_rating(&repo, "b1", Some(0.0), None).is_err());
        set_rating(&repo, "b1", Some(3.0), None).unwrap();
        set_rating(&repo, "b1", None, None).unwrap();
        let s = state(&repo, "b1");
        assert_eq!(s.rating, None);
        assert!(s.rating_updated_at.is_some());
    }

    #[test]
    fn status_and_favorite_setters_stamp_and_read_back() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        set_reading_status_stamped(&repo, "b1", Some("completed"), None).unwrap();
        set_favorite(&repo, "b1", true, None).unwrap();
        let s = state(&repo, "b1");
        assert_eq!(s.reading_status.as_deref(), Some("completed"));
        assert!(s.is_favorite);
        assert!(s.reading_status_updated_at.is_some() && s.favorite_updated_at.is_some());
        set_favorite(&repo, "b1", false, None).unwrap();
        assert!(!state(&repo, "b1").is_favorite);
    }

    #[test]
    fn older_remote_does_not_overwrite_newer_local_but_newer_does() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        set_rating(&repo, "b1", Some(5.0), Some("2026-12-05T00:00:00Z")).unwrap();

        let mut older = remote("b1");
        older.rating = Some(1.0);
        older.rating_updated_at = Some("2026-12-04T00:00:00+00:00".to_string());
        assert_eq!(apply_remote_book_user_states(&repo, &[older]).unwrap(), 0);
        assert_eq!(state(&repo, "b1").rating, Some(5.0));

        let mut equal = remote("b1");
        equal.rating = Some(2.0);
        equal.rating_updated_at = Some("2026-12-05T00:00:00.000000+00:00".to_string());
        assert_eq!(apply_remote_book_user_states(&repo, &[equal]).unwrap(), 0);

        let mut newer = remote("b1");
        newer.rating = Some(2.0);
        newer.rating_updated_at = Some("2026-12-06T00:00:00.123456+00:00".to_string());
        assert_eq!(apply_remote_book_user_states(&repo, &[newer]).unwrap(), 1);
        assert_eq!(state(&repo, "b1").rating, Some(2.0));
    }

    #[test]
    fn remote_rating_does_not_touch_status_or_favorite() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        set_reading_status_stamped(&repo, "b1", Some("reading"), Some("2026-12-05T00:00:00Z"))
            .unwrap();
        set_favorite(&repo, "b1", true, Some("2026-12-05T00:00:00Z")).unwrap();

        let mut row = remote("b1");
        row.rating = Some(3.0);
        row.rating_updated_at = Some("2026-12-06T00:00:00Z".to_string());
        row.reading_status = Some("completed".to_string());
        row.reading_status_updated_at = Some("2026-12-01T00:00:00Z".to_string());
        row.is_favorite = Some(false);
        row.favorite_updated_at = Some("2026-12-01T00:00:00Z".to_string());
        assert_eq!(apply_remote_book_user_states(&repo, &[row]).unwrap(), 1);

        let s = state(&repo, "b1");
        assert_eq!(s.rating, Some(3.0));
        assert_eq!(s.reading_status.as_deref(), Some("reading"));
        assert!(s.is_favorite);
    }

    #[test]
    fn newer_remote_null_status_clears_to_automatic_and_favorite_off_removes() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        set_reading_status_stamped(&repo, "b1", Some("reading"), Some("2026-12-01T00:00:00Z"))
            .unwrap();
        set_favorite(&repo, "b1", true, Some("2026-12-01T00:00:00Z")).unwrap();

        let mut row = remote("b1");
        row.reading_status = None;
        row.reading_status_updated_at = Some("2026-12-02T00:00:00Z".to_string());
        row.is_favorite = Some(false);
        row.favorite_updated_at = Some("2026-12-02T00:00:00Z".to_string());
        assert_eq!(apply_remote_book_user_states(&repo, &[row]).unwrap(), 2);

        let s = state(&repo, "b1");
        assert_eq!(s.reading_status, None);
        assert!(!s.is_favorite);
    }

    #[test]
    fn remote_row_for_unknown_book_is_skipped() {
        let repo = new_repository();
        let mut row = remote("ghost");
        row.rating = Some(3.0);
        row.rating_updated_at = Some("2026-12-06T00:00:00Z".to_string());
        assert_eq!(apply_remote_book_user_states(&repo, &[row]).unwrap(), 0);
    }

    #[test]
    fn list_stamped_returns_only_books_with_a_stamp() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        assert!(list_stamped_book_user_states(&repo).unwrap().is_empty());
        set_rating(&repo, "b1", Some(2.0), None).unwrap();
        assert_eq!(list_stamped_book_user_states(&repo).unwrap().len(), 1);
    }
}
