use super::LibraryRepository;
use crate::error::{AppError, AppResult};
use crate::models::{BookmarkDto, SaveBookmarkInput};
use rusqlite::params;
use uuid::Uuid;

pub fn list_bookmarks(
    repo: &LibraryRepository,
    book_id: Option<&str>,
) -> AppResult<Vec<BookmarkDto>> {
    let mut statement = repo.connection.prepare(
        "SELECT id, book_id, page, position, title, created_at, cfi_location, locator_json, updated_at
             FROM bookmarks
             WHERE (?1 IS NULL OR book_id = ?1) AND deleted_at IS NULL
             ORDER BY page ASC, position ASC",
    )?;

    let rows = statement.query_map(params![book_id], |row| {
        Ok(BookmarkDto {
            id: row.get(0)?,
            book_id: row.get(1)?,
            page: row.get(2)?,
            position: row.get(3)?,
            title: row.get(4)?,
            created_at: row.get(5)?,
            cfi_location: row.get(6)?,
            locator_json: row.get(7)?,
            updated_at: row.get(8)?,
        })
    })?;

    let bookmarks = rows.collect::<Result<Vec<_>, _>>()?;
    Ok(bookmarks)
}

pub fn save_bookmark(
    repo: &LibraryRepository,
    payload: SaveBookmarkInput,
) -> AppResult<BookmarkDto> {
    save_bookmark_at(repo, payload, None)
}

pub fn save_bookmark_at(
    repo: &LibraryRepository,
    payload: SaveBookmarkInput,
    updated_at_ms: Option<i64>,
) -> AppResult<BookmarkDto> {
    if payload.book_id.trim().is_empty() {
        return Err(AppError::MissingBookId);
    }

    // Canonical cfi_location: when present, page is derived via LocatorCodec (EPUB fallback 1).
    // For EPUB, prefer cfi_location; page is display-only. We keep storing `page`
    // but ensure it is at least 1 when a CFI is supplied.
    let mut page = payload.page;
    if let Some(cfi) = payload.cfi_location.as_ref() {
        if !cfi.trim().is_empty() && cfi.starts_with("epubcfi(") && page < 1 {
            page = 1;
        }
    }

    let now = super::stamp_utc(updated_at_ms).to_rfc3339();
    let id = payload
        .id
        .as_deref()
        .map(str::trim)
        .filter(|id| !id.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| Uuid::new_v4().to_string());

    // Upsert by id: the same bookmark pulled twice from sync, or saved again by
    // the device that created it, updates one row instead of adding a copy.
    repo.connection.execute(
        "INSERT INTO bookmarks (id, book_id, page, position, title, created_at, updated_at, cfi_location, locator_json, version)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?6, ?7, ?8, 1)
         ON CONFLICT(id) DO UPDATE SET
             page = excluded.page,
             position = excluded.position,
             title = excluded.title,
             updated_at = excluded.updated_at,
             cfi_location = excluded.cfi_location,
             locator_json = excluded.locator_json,
             deleted_at = NULL,
             version = bookmarks.version + 1",
        params![
            id,
            payload.book_id,
            page,
            payload.position,
            payload.title,
            now,
            payload.cfi_location,
            payload.locator_json
        ],
    )?;

    let created_at: String = repo.connection.query_row(
        "SELECT created_at FROM bookmarks WHERE id = ?1",
        params![id],
        |row| row.get(0),
    )?;

    Ok(BookmarkDto {
        id,
        book_id: payload.book_id,
        page,
        position: payload.position,
        title: payload.title,
        created_at,
        cfi_location: payload.cfi_location,
        locator_json: payload.locator_json,
        updated_at: now,
    })
}

pub fn delete_bookmark(repo: &LibraryRepository, id: &str) -> AppResult<()> {
    delete_bookmark_at(repo, id, None)
}

pub fn delete_bookmark_at(
    repo: &LibraryRepository,
    id: &str,
    updated_at_ms: Option<i64>,
) -> AppResult<()> {
    let now = super::stamp_utc(updated_at_ms).to_rfc3339();
    repo.connection.execute(
        "UPDATE bookmarks SET deleted_at = ?1, version = version + 1 WHERE id = ?2",
        params![now, id],
    )?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::models::SaveBookmarkInput;
    use crate::repository::tests::new_repository;
    use chrono::{DateTime, Utc};

    fn insert_book(repo: &LibraryRepository) {
        let now = Utc::now().to_rfc3339();
        repo.connection
            .execute(
                "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version)
                 VALUES (?1, 'Book', 'Author', 'C:/book.epub', 'epub', 'local', 0, 100, ?2, ?2, 1)",
                params!["book-1", now],
            )
            .unwrap();
    }

    fn input(cfi: Option<&str>) -> SaveBookmarkInput {
        SaveBookmarkInput {
            id: None,
            book_id: "book-1".to_string(),
            page: 7,
            position: 0.42,
            title: Some("Page 7".to_string()),
            cfi_location: cfi.map(str::to_string),
            locator_json: cfi.map(|_| r#"{"href":"ch1.xhtml"}"#.to_string()),
        }
    }

    /// A bookmark saved with a CFI must read back with it. Without this the local
    /// row cannot resolve to a place in the book, so a bookmark pulled from
    /// Supabase renders nowhere.
    #[test]
    fn saved_cfi_survives_the_round_trip() {
        let repo = new_repository();
        insert_book(&repo);
        let cfi = "epubcfi(/6/4!/4/2/2)";

        save_bookmark(&repo, input(Some(cfi))).unwrap();
        let listed = list_bookmarks(&repo, Some("book-1")).unwrap();

        assert_eq!(1, listed.len());
        assert_eq!(Some(cfi.to_string()), listed[0].cfi_location);
        assert_eq!(Some(r#"{"href":"ch1.xhtml"}"#.to_string()), listed[0].locator_json);
    }

    /// LWW needs a clock on the row. docs/sync.md compares `remote.updatedAt >
    /// local`; a bookmark with no `updated_at` cannot be ordered at all.
    #[test]
    fn saved_bookmark_carries_an_updated_at_clock() {
        let repo = new_repository();
        insert_book(&repo);

        let saved = save_bookmark(&repo, input(Some("epubcfi(/6/4!/4/2/2)"))).unwrap();
        let listed = list_bookmarks(&repo, Some("book-1")).unwrap();

        assert!(!saved.updated_at.is_empty());
        assert_eq!(saved.updated_at, listed[0].updated_at);
    }

    /// The id the frontend queued for sync must be the id stored locally, or the
    /// row pulled back from the server would land as a second bookmark.
    #[test]
    fn a_caller_supplied_id_is_kept() {
        let repo = new_repository();
        insert_book(&repo);

        let saved = save_bookmark(
            &repo,
            SaveBookmarkInput { id: Some("bm-from-client".to_string()), ..input(None) },
        )
        .unwrap();
        let listed = list_bookmarks(&repo, Some("book-1")).unwrap();

        assert_eq!("bm-from-client", saved.id);
        assert_eq!("bm-from-client", listed[0].id);
    }

    /// Applying the same remote bookmark twice updates it; it never duplicates.
    /// A bookmark deleted and then saved again under its id comes back.
    #[test]
    fn saving_an_existing_id_updates_the_row_and_revives_it() {
        let repo = new_repository();
        insert_book(&repo);
        let with_id =
            |page: i32| SaveBookmarkInput { id: Some("bm-1".to_string()), page, ..input(None) };

        save_bookmark(&repo, with_id(7)).unwrap();
        delete_bookmark(&repo, "bm-1").unwrap();
        save_bookmark(&repo, with_id(9)).unwrap();
        let listed = list_bookmarks(&repo, Some("book-1")).unwrap();

        assert_eq!(1, listed.len());
        assert_eq!(9, listed[0].page);
    }

    #[test]
    fn provided_stamp_is_stored_and_none_falls_back_to_the_device_clock() {
        let repo = new_repository();
        insert_book(&repo);
        let stamped = SaveBookmarkInput { id: Some("bm-1".to_string()), ..input(None) };

        let saved = save_bookmark_at(&repo, stamped, Some(1_000_000_000_000)).unwrap();
        assert_eq!("2001-09-09T01:46:40+00:00", saved.updated_at);

        delete_bookmark_at(&repo, "bm-1", Some(2_000_000_000_000)).unwrap();
        let deleted_at: String = repo
            .connection
            .query_row("SELECT deleted_at FROM bookmarks WHERE id = 'bm-1'", [], |r| r.get(0))
            .unwrap();
        assert_eq!("2033-05-18T03:33:20+00:00", deleted_at);

        let before = Utc::now();
        let fallback = save_bookmark_at(&repo, input(None), None).unwrap();
        let stamp = DateTime::parse_from_rfc3339(&fallback.updated_at).unwrap();
        assert!(stamp >= before && stamp <= Utc::now());
    }

    /// A page-only bookmark (no CFI) must still work and must not invent a locator.
    #[test]
    fn page_only_bookmark_still_saves_without_a_locator() {
        let repo = new_repository();
        insert_book(&repo);

        save_bookmark(&repo, input(None)).unwrap();
        let listed = list_bookmarks(&repo, Some("book-1")).unwrap();

        assert_eq!(1, listed.len());
        assert_eq!(7, listed[0].page);
        assert_eq!(None, listed[0].cfi_location);
    }
}
