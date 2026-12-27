use std::path::{Path, PathBuf};

use rusqlite::params;

use super::LibraryRepository;
use crate::error::{AppError, AppResult};
use crate::models::{AudiobookTrackDto, AudiobookTrackInput};

/// Where a book's downloaded audio lives: `<books_dir>/audiobooks/<book_id>/`.
/// The id segment goes through the shared path sanitizer so a book id that is
/// legal in SQLite cannot escape the books directory on disk.
pub(crate) fn audiobook_dir_for(root: &Path, book_id: &str) -> PathBuf {
    crate::layout::resolved_books_dir(root)
        .join("audiobooks")
        .join(crate::filename::book_path_segment(book_id))
}

/// Remove `<books_dir>/audiobooks/<book_id>/` for a deleted book. Absent is
/// the normal case (the book never downloaded audio) and must not fail the
/// delete; any other removal problem is logged and swallowed so the shelf
/// operation already committed to the database never rolls back on disk I/O.
pub(crate) fn remove_audiobook_dir(root: &Path, book_id: &str) {
    let dir = audiobook_dir_for(root, book_id);
    if let Err(err) = std::fs::remove_dir_all(&dir) {
        if err.kind() != std::io::ErrorKind::NotFound {
            eprintln!(
                "audiobook_dir_cleanup_failed book_id={} path={} error={}",
                book_id,
                dir.display(),
                err
            );
        }
    }
}

fn require_book_id(book_id: &str) -> AppResult<&str> {
    let book_id = book_id.trim();
    if book_id.is_empty() {
        return Err(AppError::MissingBookId);
    }
    Ok(book_id)
}

/// Replace the book's whole track list atomically: delete-then-insert inside
/// one transaction, so a failed save (unknown book, bad row) rolls back and
/// leaves the previous list intact instead of half-applied. Duplicate
/// `trackIndex` values in one payload collapse to the last one via the
/// `(book_id, track_index)` upsert.
pub fn save_audiobook_tracks(
    repo: &mut LibraryRepository,
    book_id: &str,
    tracks: &[AudiobookTrackInput],
) -> AppResult<()> {
    let book_id = require_book_id(book_id)?;
    for track in tracks {
        if track.track_index < 0 {
            return Err(AppError::InvalidInput(format!(
                "trackIndex must be >= 0, got {}",
                track.track_index
            )));
        }
    }

    let tx = repo.connection.transaction()?;
    tx.execute("DELETE FROM audiobook_tracks WHERE book_id = ?1", params![book_id])?;
    for track in tracks {
        let id = format!("{}#{}", book_id, track.track_index);
        tx.execute(
            "INSERT INTO audiobook_tracks
               (id, book_id, track_index, title, local_path, remote_url, start_ms, duration_ms, byte_size)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
             ON CONFLICT(book_id, track_index) DO UPDATE SET
               title = excluded.title,
               local_path = excluded.local_path,
               remote_url = excluded.remote_url,
               start_ms = excluded.start_ms,
               duration_ms = excluded.duration_ms,
               byte_size = excluded.byte_size",
            params![
                id,
                book_id,
                track.track_index,
                track.title,
                track.local_path,
                track.remote_url,
                track.start_ms,
                track.duration_ms,
                track.byte_size,
            ],
        )?;
    }
    tx.commit()?;
    Ok(())
}

/// The book's tracks in playback order (`track_index ASC`), the order the
/// player walks them and the progress codec keys them by.
pub fn get_audiobook_tracks(
    repo: &LibraryRepository,
    book_id: &str,
) -> AppResult<Vec<AudiobookTrackDto>> {
    let book_id = require_book_id(book_id)?;
    let mut statement = repo.connection.prepare(
        "SELECT id, book_id, track_index, title, local_path, remote_url, start_ms, duration_ms, byte_size
         FROM audiobook_tracks
         WHERE book_id = ?1
         ORDER BY track_index ASC",
    )?;
    let rows = statement.query_map(params![book_id], |row| {
        Ok(AudiobookTrackDto {
            id: row.get(0)?,
            book_id: row.get(1)?,
            track_index: row.get(2)?,
            title: row.get(3)?,
            local_path: row.get(4)?,
            remote_url: row.get(5)?,
            start_ms: row.get(6)?,
            duration_ms: row.get(7)?,
            byte_size: row.get(8)?,
        })
    })?;
    Ok(rows.collect::<Result<Vec<_>, _>>()?)
}

pub fn delete_audiobook_tracks(repo: &LibraryRepository, book_id: &str) -> AppResult<()> {
    let book_id = require_book_id(book_id)?;
    repo.connection.execute("DELETE FROM audiobook_tracks WHERE book_id = ?1", params![book_id])?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::repository::tests::{insert_book, new_repository};

    /// A repository whose connection behaves like production (`open_and_migrate`
    /// runs `PRAGMA foreign_keys = ON`): `new_repository` leaves SQLite's default
    /// (off), so the FK and cascade assertions below opt in here.
    fn repository_with_book(book_id: &str) -> LibraryRepository {
        let repo = new_repository();
        repo.connection.execute_batch("PRAGMA foreign_keys = ON;").expect("fk pragma");
        insert_book(&repo, book_id, "/tmp/audio.m4b");
        repo
    }

    fn track(index: i64, title: &str) -> AudiobookTrackInput {
        AudiobookTrackInput {
            track_index: index,
            title: title.to_string(),
            local_path: format!("/audio/{}.mp3", title),
            remote_url: Some(format!("https://example.org/{}.mp3", title)),
            start_ms: 0,
            duration_ms: 1_000 + index,
            byte_size: 2_000 + index,
        }
    }

    #[test]
    fn save_replaces_previous_list_and_get_returns_track_index_order() {
        let mut repo = repository_with_book("book-a");
        // Saved out of order on purpose: the read order must be the index, not
        // the insertion order the payload happened to carry.
        save_audiobook_tracks(&mut repo, "book-a", &[track(2, "c"), track(0, "a"), track(1, "b")])
            .unwrap();

        let rows = get_audiobook_tracks(&repo, "book-a").unwrap();
        let indexes: Vec<i64> = rows.iter().map(|row| row.track_index).collect();
        assert_eq!(indexes, vec![0, 1, 2]);

        // A shorter payload replaces the whole list: tracks 1 and 2 are gone.
        save_audiobook_tracks(&mut repo, "book-a", &[track(0, "a2")]).unwrap();
        let rows = get_audiobook_tracks(&repo, "book-a").unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].title, "a2");
        assert_eq!(rows[0].id, "book-a#0");
        assert_eq!(rows[0].book_id, "book-a");
        assert_eq!(rows[0].remote_url.as_deref(), Some("https://example.org/a2.mp3"));
        assert_eq!(rows[0].duration_ms, 1_000);
        assert_eq!(rows[0].byte_size, 2_000);
    }

    #[test]
    fn save_round_trips_optional_and_default_fields() {
        let mut repo = repository_with_book("book-a");
        let bare = AudiobookTrackInput {
            track_index: 0,
            title: "Intro".to_string(),
            local_path: String::new(),
            remote_url: None,
            start_ms: 0,
            duration_ms: 0,
            byte_size: 0,
        };
        save_audiobook_tracks(&mut repo, "book-a", &[bare]).unwrap();
        let rows = get_audiobook_tracks(&repo, "book-a").unwrap();
        assert_eq!(rows[0].local_path, "");
        assert_eq!(rows[0].remote_url, None);
        assert_eq!(rows[0].duration_ms, 0);
        assert_eq!(rows[0].byte_size, 0);
    }

    #[test]
    fn save_rejects_empty_book_id_and_negative_track_index() {
        let mut repo = repository_with_book("book-a");
        let err = save_audiobook_tracks(&mut repo, "  ", &[track(0, "a")]).unwrap_err();
        assert!(matches!(err, AppError::MissingBookId));
        let err = save_audiobook_tracks(&mut repo, "book-a", &[track(-1, "a")]).unwrap_err();
        assert!(matches!(err, AppError::InvalidInput(_)));
        assert!(get_audiobook_tracks(&repo, " ").is_err());
        assert!(delete_audiobook_tracks(&repo, "").is_err());
        // The rejected save must not have touched the stored list.
        assert!(get_audiobook_tracks(&repo, "book-a").unwrap().is_empty());
    }

    #[test]
    fn save_is_atomic_when_the_book_is_unknown() {
        let mut repo = repository_with_book("book-a");
        save_audiobook_tracks(&mut repo, "book-a", &[track(0, "a")]).unwrap();

        // The foreign key rejects the insert; the transaction must roll the
        // delete back so the existing list survives the failed save.
        let err = save_audiobook_tracks(&mut repo, "ghost-book", &[track(0, "x")]).unwrap_err();
        assert!(matches!(err, AppError::Database(_)));
        assert_eq!(get_audiobook_tracks(&repo, "book-a").unwrap().len(), 1);
        assert!(get_audiobook_tracks(&repo, "ghost-book").unwrap().is_empty());
    }

    #[test]
    fn delete_audiobook_tracks_only_touches_the_requested_book() {
        // Both books share one connection so a delete on book-a can be
        // observed against book-b's rows.
        let mut repo = new_repository();
        repo.connection.execute_batch("PRAGMA foreign_keys = ON;").expect("fk pragma");
        insert_book(&repo, "book-a", "/tmp/a.m4b");
        insert_book(&repo, "book-b", "/tmp/b.m4b");
        save_audiobook_tracks(&mut repo, "book-a", &[track(0, "a1"), track(1, "a2")]).unwrap();
        save_audiobook_tracks(&mut repo, "book-b", &[track(0, "b1")]).unwrap();

        delete_audiobook_tracks(&repo, "book-a").unwrap();
        assert!(get_audiobook_tracks(&repo, "book-a").unwrap().is_empty());
        assert_eq!(get_audiobook_tracks(&repo, "book-b").unwrap().len(), 1);
    }

    #[test]
    fn deleting_the_book_row_cascades_to_its_tracks() {
        let mut repo = repository_with_book("book-a");
        save_audiobook_tracks(&mut repo, "book-a", &[track(0, "a1"), track(1, "a2")]).unwrap();
        assert_eq!(get_audiobook_tracks(&repo, "book-a").unwrap().len(), 2);

        // A hard DELETE (the purge path, not the shelf's soft delete) must take
        // the tracks with it via the 0043 ON DELETE CASCADE.
        repo.connection
            .execute("DELETE FROM books WHERE id = 'book-a'", [])
            .expect("hard book delete");
        assert!(get_audiobook_tracks(&repo, "book-a").unwrap().is_empty());
    }

    #[test]
    fn audiobook_dir_lives_under_books_dir_and_cleanup_is_safe_when_absent() {
        let temp = tempfile::tempdir().expect("tempdir");
        let root = temp.path();

        // Absent directory (never downloaded): no panic, no error.
        remove_audiobook_dir(root, "book-x");
        let dir = audiobook_dir_for(root, "book-x");
        assert!(dir.ends_with("audiobooks/book-x"));

        std::fs::create_dir_all(dir.join("ch1")).expect("create dir");
        std::fs::write(dir.join("ch1").join("01.mp3"), b"audio").expect("write track");
        remove_audiobook_dir(root, "book-x");
        assert!(!dir.exists(), "audio directory must be gone after delete");
    }
}
