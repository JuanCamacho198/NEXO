use std::path::Path;

use rusqlite::{params, OptionalExtension};
use serde::{Deserialize, Serialize};

use crate::error::AppResult;
use crate::services::book_metadata::{
    clean_text, normalize_tags, read_descriptive_from_path, DescriptiveMetadata,
};

use super::LibraryRepository;

#[derive(Debug, Clone, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct DescriptiveMetadataInput {
    pub description: Option<String>,
    pub publisher: Option<String>,
    #[serde(default)]
    pub tags: Vec<String>,
}

#[derive(Debug, Clone, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct RemoteBookMetadata {
    pub book_id: String,
    pub description: Option<String>,
    pub publisher: Option<String>,
    /// Comma-joined, as the server stores it.
    pub tags: Option<String>,
}

#[derive(Debug, Clone, Serialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct DescriptiveBackfillBatch {
    pub scanned: usize,
    pub filled: usize,
    pub last_id: Option<String>,
    pub changed: Vec<BackfilledBook>,
}

#[derive(Debug, Clone, Serialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BackfilledBook {
    pub book_id: String,
    pub description: Option<String>,
    pub publisher: Option<String>,
    pub tags: Vec<String>,
}

type DescriptiveRow = (Option<String>, Option<String>, String);

fn read_descriptive_row(repo: &LibraryRepository, book_id: &str) -> AppResult<DescriptiveRow> {
    Ok(repo.connection.query_row(
        "SELECT description, publisher, tags_json FROM books WHERE id = ?1",
        params![book_id],
        |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
    )?)
}

pub fn parse_tags(tags_json: &str) -> Vec<String> {
    serde_json::from_str(tags_json).unwrap_or_default()
}

fn tags_to_json(tags: &[String]) -> String {
    serde_json::to_string(tags).unwrap_or_else(|_| "[]".to_string())
}

pub fn update_descriptive_metadata(
    repo: &LibraryRepository,
    book_id: &str,
    input: &DescriptiveMetadataInput,
) -> AppResult<()> {
    let tags = normalize_tags(input.tags.iter().map(String::as_str));
    repo.connection.execute(
        "UPDATE books
         SET description = ?1, publisher = ?2, tags_json = ?3, version = version + 1
         WHERE id = ?4 AND deleted_at IS NULL",
        params![
            input.description.as_deref().and_then(clean_text),
            input.publisher.as_deref().and_then(clean_text),
            tags_to_json(&tags),
            book_id
        ],
    )?;
    Ok(())
}

/// A remote value fills a local field only while that field is empty; a value already on this
/// device is never replaced by a pull. Returns how many fields were filled.
pub fn apply_remote_book_metadata(
    repo: &LibraryRepository,
    rows: &[RemoteBookMetadata],
) -> AppResult<usize> {
    let tx = repo.connection.unchecked_transaction()?;
    let mut filled = 0;
    for remote in rows {
        let local: Option<(Option<String>, Option<String>, String)> = tx
            .query_row(
                "SELECT description, publisher, tags_json FROM books
                 WHERE id = ?1 AND deleted_at IS NULL",
                params![remote.book_id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
            )
            .optional()?;
        let Some((description, publisher, tags_json)) = local else {
            continue;
        };

        if description.as_deref().and_then(clean_text).is_none() {
            if let Some(value) = remote.description.as_deref().and_then(clean_text) {
                tx.execute(
                    "UPDATE books SET description = ?1 WHERE id = ?2",
                    params![value, remote.book_id],
                )?;
                filled += 1;
            }
        }
        if publisher.as_deref().and_then(clean_text).is_none() {
            if let Some(value) = remote.publisher.as_deref().and_then(clean_text) {
                tx.execute(
                    "UPDATE books SET publisher = ?1 WHERE id = ?2",
                    params![value, remote.book_id],
                )?;
                filled += 1;
            }
        }
        if parse_tags(&tags_json).is_empty() {
            let tags = normalize_tags(remote.tags.as_deref());
            if !tags.is_empty() {
                tx.execute(
                    "UPDATE books SET tags_json = ?1 WHERE id = ?2",
                    params![tags_to_json(&tags), remote.book_id],
                )?;
                filled += 1;
            }
        }
    }
    tx.commit()?;
    Ok(filled)
}

/// Writes what an EPUB declares into the empty fields of one book and records its chapter count
/// (which also marks the book as scanned). Existing values are kept.
pub fn store_scanned_metadata(
    repo: &LibraryRepository,
    book_id: &str,
    scanned: &DescriptiveMetadata,
) -> AppResult<usize> {
    let tags_json = tags_to_json(&scanned.tags);
    let filled = repo.connection.execute(
        "UPDATE books
         SET description = CASE WHEN description IS NULL OR trim(description) = ''
                                THEN ?1 ELSE description END,
             publisher = CASE WHEN publisher IS NULL OR trim(publisher) = ''
                              THEN ?2 ELSE publisher END,
             tags_json = CASE WHEN tags_json = '[]' THEN ?3 ELSE tags_json END,
             chapter_count = ?4
         WHERE id = ?5 AND deleted_at IS NULL",
        params![scanned.description, scanned.publisher, tags_json, scanned.chapter_count, book_id],
    )?;
    Ok(filled)
}

pub fn list_backfill_candidates(
    repo: &LibraryRepository,
    after_id: Option<&str>,
    limit: usize,
) -> AppResult<Vec<(String, String)>> {
    let mut statement = repo.connection.prepare(
        "SELECT id, file_path FROM books
         WHERE format = 'epub' AND chapter_count IS NULL AND deleted_at IS NULL
           AND id > ?1
         ORDER BY id
         LIMIT ?2",
    )?;
    let rows = statement.query_map(params![after_id.unwrap_or(""), limit as i64], |row| {
        Ok((row.get(0)?, row.get(1)?))
    })?;
    Ok(rows.collect::<Result<Vec<_>, _>>()?)
}

/// One bounded step of the one-time backfill. A book whose file cannot be read stays unscanned
/// (it may simply not be downloaded yet) and is retried on a later launch.
pub fn backfill_descriptive_batch(
    repo: &LibraryRepository,
    after_id: Option<&str>,
    limit: usize,
) -> AppResult<DescriptiveBackfillBatch> {
    let candidates = list_backfill_candidates(repo, after_id, limit)?;
    let mut filled = 0;
    let mut last_id = None;
    let mut changed = Vec::new();
    let scanned = candidates.len();
    for (id, file_path) in candidates {
        if let Some(meta) = read_descriptive_from_path(Path::new(&file_path)) {
            let before = read_descriptive_row(repo, &id)?;
            filled += store_scanned_metadata(repo, &id, &meta)?;
            let after = read_descriptive_row(repo, &id)?;
            if before != after {
                changed.push(BackfilledBook {
                    book_id: id.clone(),
                    description: after.0,
                    publisher: after.1,
                    tags: parse_tags(&after.2),
                });
            }
        }
        last_id = Some(id);
    }
    Ok(DescriptiveBackfillBatch { scanned, filled, last_id, changed })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::repository::tests::{insert_book, new_repository};
    use crate::services::book_metadata::tests::epub_with_opf_metadata;

    fn column(repo: &LibraryRepository, id: &str, name: &str) -> Option<String> {
        repo.connection
            .query_row(&format!("SELECT {name} FROM books WHERE id = ?1"), [id], |r| r.get(0))
            .unwrap()
    }

    #[test]
    fn migration_adds_empty_defaults_to_existing_rows() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        assert_eq!(column(&repo, "b1", "description"), None);
        assert_eq!(column(&repo, "b1", "tags_json").as_deref(), Some("[]"));
        assert_eq!(column(&repo, "b1", "chapter_count"), None);
    }

    #[test]
    fn edit_stores_normalized_values_and_clears_blanks() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        let input = DescriptiveMetadataInput {
            description: Some("  Sinopsis ".into()),
            publisher: Some("   ".into()),
            tags: vec!["a".into(), "A".into(), "b".into()],
        };
        update_descriptive_metadata(&repo, "b1", &input).unwrap();
        assert_eq!(column(&repo, "b1", "description").as_deref(), Some("Sinopsis"));
        assert_eq!(column(&repo, "b1", "publisher"), None);
        assert_eq!(column(&repo, "b1", "tags_json").as_deref(), Some(r#"["a","b"]"#));
    }

    #[test]
    fn remote_fills_only_empty_fields() {
        let repo = new_repository();
        insert_book(&repo, "b1", "/b1.epub");
        update_descriptive_metadata(
            &repo,
            "b1",
            &DescriptiveMetadataInput {
                description: Some("local".into()),
                publisher: None,
                tags: vec![],
            },
        )
        .unwrap();
        let remote = RemoteBookMetadata {
            book_id: "b1".into(),
            description: Some("remote".into()),
            publisher: Some("Pub".into()),
            tags: Some("x, X; y".into()),
        };
        assert_eq!(apply_remote_book_metadata(&repo, &[remote.clone()]).unwrap(), 2);
        assert_eq!(column(&repo, "b1", "description").as_deref(), Some("local"));
        assert_eq!(column(&repo, "b1", "publisher").as_deref(), Some("Pub"));
        assert_eq!(column(&repo, "b1", "tags_json").as_deref(), Some(r#"["x","y"]"#));
        assert_eq!(apply_remote_book_metadata(&repo, &[remote]).unwrap(), 0);
    }

    #[test]
    fn remote_row_for_unknown_book_is_skipped() {
        let repo = new_repository();
        let remote = RemoteBookMetadata {
            book_id: "nope".into(),
            description: Some("d".into()),
            publisher: None,
            tags: None,
        };
        assert_eq!(apply_remote_book_metadata(&repo, &[remote]).unwrap(), 0);
    }

    #[test]
    fn backfill_fills_scans_once_and_keeps_user_text() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("a.epub");
        std::fs::write(
            &path,
            epub_with_opf_metadata(
                "<dc:description>&lt;p&gt;Hola&lt;/p&gt;</dc:description><dc:subject>Novela</dc:subject>",
            ),
        )
        .unwrap();
        let repo = new_repository();
        insert_book(&repo, "a", &path.to_string_lossy());
        insert_book(&repo, "missing", &dir.path().join("none.epub").to_string_lossy());
        repo.connection.execute("UPDATE books SET publisher = 'Mine' WHERE id = 'a'", []).unwrap();

        let first = backfill_descriptive_batch(&repo, None, 10).unwrap();
        assert_eq!(first.scanned, 2);
        assert_eq!(first.filled, 1);
        assert_eq!(
            first.changed,
            vec![BackfilledBook {
                book_id: "a".into(),
                description: Some("<p>Hola</p>".into()),
                publisher: Some("Mine".into()),
                tags: vec!["Novela".into()],
            }]
        );
        assert_eq!(column(&repo, "a", "description").as_deref(), Some("<p>Hola</p>"));
        assert_eq!(column(&repo, "a", "publisher").as_deref(), Some("Mine"));
        assert_eq!(column(&repo, "a", "tags_json").as_deref(), Some(r#"["Novela"]"#));
        let chapters: Option<i64> = repo
            .connection
            .query_row("SELECT chapter_count FROM books WHERE id = 'a'", [], |r| r.get(0))
            .unwrap();
        assert_eq!(chapters, Some(2));

        let second = backfill_descriptive_batch(&repo, None, 10).unwrap();
        assert_eq!(second.scanned, 1, "only the unreadable book is retried");
        assert_eq!(second.filled, 0);
        assert!(second.changed.is_empty());
    }

    #[test]
    fn backfill_reports_nothing_when_the_epub_adds_no_text() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("plain.epub");
        std::fs::write(&path, epub_with_opf_metadata("")).unwrap();
        let repo = new_repository();
        insert_book(&repo, "plain", &path.to_string_lossy());

        let batch = backfill_descriptive_batch(&repo, None, 10).unwrap();
        assert_eq!(batch.scanned, 1);
        assert!(batch.changed.is_empty());
    }
}
