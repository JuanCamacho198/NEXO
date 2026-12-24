use rusqlite::{params, OptionalExtension};

use super::LibraryRepository;
use crate::error::{AppError, AppResult};

fn require_book_id(book_id: &str, field: &str) -> AppResult<String> {
    let trimmed = book_id.trim();
    if trimmed.is_empty() {
        return Err(AppError::InvalidInput(format!("{field} must not be empty")));
    }
    Ok(trimmed.to_string())
}

/// Links one audiobook row to one EPUB row. Relinking the same audiobook
/// replaces its previous EPUB link atomically via the primary-key upsert.
pub fn link_audiobook_to_epub(
    repo: &LibraryRepository,
    audiobook_id: &str,
    epub_book_id: &str,
) -> AppResult<()> {
    let audiobook_id = require_book_id(audiobook_id, "audiobookId")?;
    let epub_book_id = require_book_id(epub_book_id, "epubBookId")?;
    if audiobook_id == epub_book_id {
        return Err(AppError::InvalidInput(
            "audiobookId and epubBookId must refer to different books".to_string(),
        ));
    }
    repo.connection.execute(
        "INSERT INTO audiobook_epub_links (audiobook_id, epub_book_id, updated_at)
         VALUES (?1, ?2, datetime('now'))
         ON CONFLICT(audiobook_id) DO UPDATE SET
           epub_book_id = excluded.epub_book_id,
           updated_at = datetime('now')",
        params![audiobook_id, epub_book_id],
    )?;
    Ok(())
}

pub fn unlink_audiobook_epub(repo: &LibraryRepository, audiobook_id: &str) -> AppResult<()> {
    let audiobook_id = require_book_id(audiobook_id, "audiobookId")?;
    repo.connection.execute(
        "DELETE FROM audiobook_epub_links WHERE audiobook_id = ?1",
        params![audiobook_id],
    )?;
    Ok(())
}

pub fn get_linked_epub_for_audiobook(
    repo: &LibraryRepository,
    audiobook_id: &str,
) -> AppResult<Option<String>> {
    let audiobook_id = require_book_id(audiobook_id, "audiobookId")?;
    let linked = repo
        .connection
        .query_row(
            "SELECT epub_book_id FROM audiobook_epub_links WHERE audiobook_id = ?1 LIMIT 1",
            params![audiobook_id],
            |row| row.get::<_, String>(0),
        )
        .optional()?;
    Ok(linked)
}

pub fn get_linked_audiobook_for_epub(
    repo: &LibraryRepository,
    epub_book_id: &str,
) -> AppResult<Option<String>> {
    let epub_book_id = require_book_id(epub_book_id, "epubBookId")?;
    let linked = repo
        .connection
        .query_row(
            "SELECT audiobook_id FROM audiobook_epub_links WHERE epub_book_id = ?1 ORDER BY updated_at DESC LIMIT 1",
            params![epub_book_id],
            |row| row.get::<_, String>(0),
        )
        .optional()?;
    Ok(linked)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::repository::tests::{insert_book, new_repository_for_tests};

    #[test]
    fn links_reads_relinks_and_unlinks_audiobook_epub_pairs() {
        let repo = new_repository_for_tests();
        insert_book(&repo, "audio-1", "/tmp/audio-1");
        insert_book(&repo, "epub-1", "/tmp/epub-1");
        insert_book(&repo, "epub-2", "/tmp/epub-2");

        assert_eq!(get_linked_epub_for_audiobook(&repo, "audio-1").unwrap(), None);
        link_audiobook_to_epub(&repo, "audio-1", "epub-1").unwrap();
        assert_eq!(
            get_linked_epub_for_audiobook(&repo, "audio-1").unwrap().as_deref(),
            Some("epub-1")
        );
        assert_eq!(
            get_linked_audiobook_for_epub(&repo, "epub-1").unwrap().as_deref(),
            Some("audio-1")
        );

        link_audiobook_to_epub(&repo, "audio-1", "epub-2").unwrap();
        assert_eq!(
            get_linked_epub_for_audiobook(&repo, "audio-1").unwrap().as_deref(),
            Some("epub-2")
        );
        assert_eq!(get_linked_audiobook_for_epub(&repo, "epub-1").unwrap(), None);

        unlink_audiobook_epub(&repo, "audio-1").unwrap();
        assert_eq!(get_linked_epub_for_audiobook(&repo, "audio-1").unwrap(), None);
    }

    #[test]
    fn rejects_empty_ids_and_self_links() {
        let repo = new_repository_for_tests();
        insert_book(&repo, "audio-1", "/tmp/audio-1");

        assert!(matches!(
            link_audiobook_to_epub(&repo, "", "epub-1"),
            Err(AppError::InvalidInput(_))
        ));
        assert!(matches!(
            link_audiobook_to_epub(&repo, "audio-1", "  "),
            Err(AppError::InvalidInput(_))
        ));
        assert!(matches!(
            link_audiobook_to_epub(&repo, "audio-1", "audio-1"),
            Err(AppError::InvalidInput(_))
        ));
        assert!(matches!(unlink_audiobook_epub(&repo, ""), Err(AppError::InvalidInput(_))));
    }

    #[test]
    fn linking_requires_existing_books() {
        let repo = new_repository_for_tests();
        insert_book(&repo, "audio-1", "/tmp/audio-1");
        assert!(link_audiobook_to_epub(&repo, "audio-1", "missing-epub").is_err());
        assert_eq!(get_linked_epub_for_audiobook(&repo, "audio-1").unwrap(), None);
    }
}
