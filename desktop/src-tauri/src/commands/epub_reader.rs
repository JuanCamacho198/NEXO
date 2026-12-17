use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, OnceLock};

use tauri::{AppHandle, State};

use crate::commands::confine::{resolve_within, resolve_within_app_data, AppDataRoot};
use crate::models::IndexBookTextInput;
use crate::services::epub_extractor::{
    extract_plain_texts, write_atomic, EpubChapterContent, EpubExtractor, EpubMetadataExtract,
};
use crate::state::AppState;

use super::{lock_repository, CommandError};

const CACHE_VERSION: u32 = 4;

/// One lock per book cache: extracting, purging and reading the same book's
/// cache never overlap (opening a book and indexing its text both touch it).
fn book_cache_lock(cache_dir: &std::path::Path) -> Arc<Mutex<()>> {
    static LOCKS: OnceLock<Mutex<HashMap<PathBuf, Arc<Mutex<()>>>>> = OnceLock::new();
    let mut locks = LOCKS.get_or_init(Default::default).lock().unwrap_or_else(|e| e.into_inner());
    locks.entry(cache_dir.to_path_buf()).or_default().clone()
}

fn get_cache_dir(app: &AppHandle, book_id: &str) -> Result<PathBuf, CommandError> {
    let app_data = app.app_data_root().map_err(CommandError::from)?;
    Ok(crate::layout::epub_cache_dir(&app_data, book_id))
}

/// Names what could not be read or written. The underlying `AppError::Io` keeps
/// the `IO` code on the wire; the context survives in the message, which is what
/// makes the failure traceable without changing the error category.
fn io_failure(context: &str, err: impl std::fmt::Display) -> CommandError {
    CommandError::from(crate::error::AppError::InvalidInput(format!("{context}: {err}")))
}

/// `services::epub_extractor` still reports failures as prose (it is a service,
/// not a command), so the category is assigned here: a message that names a
/// missing artefact is `NOT_FOUND`, anything else stays an internal failure.
fn extractor_failure(message: String) -> CommandError {
    let not_found = message.starts_with("Resource not found")
        || message.starts_with("EPUB not cached")
        || message.contains("no spine data")
        || message.starts_with("Chapter not found")
        || message.starts_with("Failed to open EPUB")
        || message.contains("No such file")
        || message.contains("os error 2");
    if not_found {
        CommandError::from(crate::error::AppError::NotFound(message))
    } else {
        CommandError::internal(message)
    }
}

fn cache_version_path(cache_dir: &std::path::Path) -> PathBuf {
    cache_dir.join(".cache_version")
}

fn is_cache_stale(cache_dir: &std::path::Path, meta: &EpubMetadataExtract) -> bool {
    // Version check
    let version_path = cache_version_path(cache_dir);
    let version_ok = std::fs::read_to_string(&version_path)
        .ok()
        .and_then(|v| v.trim().parse::<u32>().ok())
        .map(|v| v == CACHE_VERSION)
        .unwrap_or(false);
    if !version_ok {
        return true;
    }
    // spine.json len check
    let spine_path = cache_dir.join("spine.json");
    if !spine_path.exists() {
        return true;
    }
    let data = match std::fs::read_to_string(&spine_path) {
        Ok(d) => d,
        Err(_) => return true,
    };
    let spine: Vec<String> = match serde_json::from_str(&data) {
        Ok(s) => s,
        Err(_) => return true,
    };
    if spine.len() != meta.total_chapters {
        return true;
    }
    if spine.len() != meta.spine_hrefs.len() {
        return true;
    }
    false
}

/// Parse an EPUB file: extract metadata, chapters, and resources into a cache directory.
/// Returns metadata + TOC. Subsequent calls use the cache.
/// Cache version 3: purges when spine.json len != totalChapters.
#[tauri::command(rename_all = "camelCase")]
pub async fn parse_epub(
    app: AppHandle,
    _state: State<'_, AppState>,
    file_path: String,
    book_id: String,
) -> Result<EpubMetadataExtract, CommandError> {
    let cache_dir = get_cache_dir(&app, &book_id)?;
    // The reader only ever parses books that were imported, which copies them
    // under app data (`repository::library::import_book`). A user-selected file
    // is read by `importBook` from the dialog, not from here.
    let source_path = resolve_within_app_data(&app, &file_path).map_err(CommandError::from)?;
    let lock = book_cache_lock(&cache_dir);
    let _guard = lock.lock().unwrap_or_else(|e| e.into_inner());

    // Check if already cached
    let metadata_path = cache_dir.join("metadata.json");
    if metadata_path.exists() {
        let data = std::fs::read_to_string(&metadata_path)
            .map_err(|e| io_failure("Failed to read cached metadata", e))?;
        match serde_json::from_str::<EpubMetadataExtract>(&data) {
            Ok(meta) => {
                if is_cache_stale(&cache_dir, &meta) {
                    let _ = std::fs::remove_dir_all(&cache_dir);
                } else {
                    return Ok(meta);
                }
            }
            Err(_) => {
                // Old shape or corrupted -> purge
                let _ = std::fs::remove_dir_all(&cache_dir);
            }
        }
    } else {
        // Even if metadata missing, check stale version file alone
        let version_path = cache_version_path(&cache_dir);
        if version_path.exists() {
            let version_ok = std::fs::read_to_string(&version_path)
                .ok()
                .and_then(|v| v.trim().parse::<u32>().ok())
                .map(|v| v == CACHE_VERSION)
                .unwrap_or(false);
            if !version_ok && cache_dir.exists() {
                let _ = std::fs::remove_dir_all(&cache_dir);
            }
        }
    }

    // Extract and cache
    let meta = EpubExtractor::extract(&source_path, &cache_dir).map_err(extractor_failure)?;

    // Cache metadata for future calls
    std::fs::create_dir_all(&cache_dir).map_err(|e| io_failure("Failed to create cache dir", e))?;
    let data =
        serde_json::to_string(&meta).map_err(|e| io_failure("Failed to serialize metadata", e))?;
    write_atomic(&metadata_path, data.as_bytes())
        .map_err(|e| io_failure("Failed to write metadata cache", e))?;

    // Write cache version (bumped 2→3)
    let version_path = cache_version_path(&cache_dir);
    let _ = write_atomic(&version_path, CACHE_VERSION.to_string().as_bytes());

    // Ensure spine.json is written (extractor already does, but verify)
    let spine_path = cache_dir.join("spine.json");
    if !spine_path.exists() {
        let spine_data = serde_json::to_string(&meta.spine_hrefs)
            .map_err(|e| io_failure("Failed to serialize spine", e))?;
        let _ = write_atomic(&spine_path, spine_data.as_bytes());
    }

    Ok(meta)
}

/// Get a specific chapter's content from the EPUB cache.
#[tauri::command(rename_all = "camelCase")]
pub async fn get_epub_chapter(
    app: AppHandle,
    book_id: String,
    chapter_index: usize,
) -> Result<EpubChapterContent, CommandError> {
    let cache_dir = get_cache_dir(&app, &book_id)?;
    let lock = book_cache_lock(&cache_dir);
    let _guard = lock.lock().unwrap_or_else(|e| e.into_inner());
    EpubExtractor::get_chapter(&cache_dir, chapter_index).map_err(extractor_failure)
}

/// Get a resource file from the EPUB cache.
#[tauri::command(rename_all = "camelCase")]
pub async fn get_epub_resource(
    app: AppHandle,
    book_id: String,
    resource_path: String,
) -> Result<Vec<u8>, CommandError> {
    let cache_dir = get_cache_dir(&app, &book_id)?;
    // `resource_path` is a relative href taken from the book's own spine
    // (`EpubExtractor::get_resource` joins it under `resources/`), so it is
    // confined by resolving it inside that directory before the join.
    let resources_dir = cache_dir.join("resources");
    std::fs::create_dir_all(&resources_dir)
        .map_err(|e| io_failure("Failed to create resources dir", e))?;
    resolve_within(&resources_dir, &resource_path).map_err(CommandError::from)?;
    EpubExtractor::get_resource(&cache_dir, &resource_path).map_err(extractor_failure)
}

/// Check if an EPUB has been parsed and cached.
#[tauri::command(rename_all = "camelCase")]
pub async fn is_epub_cached(app: AppHandle, book_id: String) -> Result<bool, CommandError> {
    let cache_dir = get_cache_dir(&app, &book_id)?;
    let metadata_path = cache_dir.join("metadata.json");
    Ok(metadata_path.exists())
}

/// Delete the EPUB cache for a book.
#[tauri::command(rename_all = "camelCase")]
pub async fn clear_epub_cache(app: AppHandle, book_id: String) -> Result<(), CommandError> {
    let cache_dir = get_cache_dir(&app, &book_id)?;
    let lock = book_cache_lock(&cache_dir);
    let _guard = lock.lock().unwrap_or_else(|e| e.into_inner());
    if cache_dir.exists() {
        std::fs::remove_dir_all(&cache_dir)
            .map_err(|e| io_failure("Failed to clear EPUB cache", e))?;
    }
    Ok(())
}

/// Index EPUB text for FTS5 search.
/// Reads cached chapter files, strips HTML, and indexes into FTS5.
#[tauri::command(rename_all = "camelCase")]
pub async fn index_epub_text(
    app: AppHandle,
    state: State<'_, AppState>,
    book_id: String,
) -> Result<(), CommandError> {
    let cache_dir = get_cache_dir(&app, &book_id)?;
    if !cache_dir.exists() {
        return Err(CommandError::from(crate::error::AppError::NotFound(
            "EPUB not cached — run parse_epub first".to_string(),
        )));
    }

    // Indexing rewrites every chunk of the book; the text of an EPUB never
    // changes once it is cached, so a book that already has an index keeps it.
    if lock_repository(&state)?.has_book_text_index(&book_id).map_err(CommandError::from)? {
        return Ok(());
    }

    let chunks = {
        let lock = book_cache_lock(&cache_dir);
        let _guard = lock.lock().unwrap_or_else(|e| e.into_inner());
        extract_plain_texts(&cache_dir).map_err(extractor_failure)?
    };
    if chunks.is_empty() {
        return Ok(()); // Nothing to index
    }

    let input =
        IndexBookTextInput {
            book_id: book_id.clone(),
            chunks: chunks
                .into_iter()
                .map(|(locator, text_content, chunk_index)| {
                    crate::models::IndexBookTextChunkInput { locator, chunk_index, text_content }
                })
                .collect(),
        };

    let mut repository = lock_repository(&state)?;
    repository.index_book_text(input).map_err(CommandError::from)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::error::AppError;
    use crate::services::epub_extractor::{EpubChapterMeta, EpubMetadataExtract};
    use std::fs;
    use std::path::PathBuf;

    struct Unavailable;

    impl AppDataRoot for Unavailable {
        fn app_data_root(&self) -> crate::error::AppResult<PathBuf> {
            Err(AppError::InvalidInput("app data directory is unavailable".to_string()))
        }
    }

    #[test]
    fn a_missing_app_data_dir_is_an_error_instead_of_a_panic() {
        let err = get_cache_dir_for(&Unavailable, "book-1").expect_err("must not panic");
        let wire: serde_json::Value =
            serde_json::from_str(err.payload()).expect("the wire format is JSON");
        assert_eq!(wire["code"], "VALIDATION_ERROR", "{wire}");
        assert!(
            wire["message"]
                .as_str()
                .is_some_and(|m| m.contains("app data directory is unavailable")),
            "{wire}"
        );
    }

    fn get_cache_dir_for<A: AppDataRoot>(app: &A, book_id: &str) -> Result<PathBuf, CommandError> {
        let app_data = app.app_data_root().map_err(CommandError::from)?;
        Ok(crate::layout::epub_cache_dir(&app_data, book_id))
    }

    fn make_meta(total: usize, spine_len: usize) -> EpubMetadataExtract {
        EpubMetadataExtract {
            title: "t".to_string(),
            author: "a".to_string(),
            language: None,
            publisher: None,
            toc: vec![EpubChapterMeta {
                index: 0,
                id: "chapter-0".to_string(),
                label: "C".to_string(),
                href: "x.xhtml".to_string(),
                depth: 0,
            }],
            spine_hrefs: vec!["a.xhtml".to_string(); spine_len],
            total_chapters: total,
            resources_path: "/tmp".to_string(),
        }
    }

    #[test]
    fn one_book_cache_shares_one_lock() {
        let a = book_cache_lock(std::path::Path::new("cache/epub/book-a"));
        let again = book_cache_lock(std::path::Path::new("cache/epub/book-a"));
        let other = book_cache_lock(std::path::Path::new("cache/epub/book-b"));
        assert!(Arc::ptr_eq(&a, &again));
        assert!(!Arc::ptr_eq(&a, &other));
    }

    #[test]
    fn cache_stale_when_version_mismatch() {
        let dir = std::env::temp_dir().join(format!("epub_cache_ver_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        // Write old version
        fs::write(dir.join(".cache_version"), "2").unwrap();
        fs::write(
            dir.join("spine.json"),
            serde_json::to_string(&vec!["a.xhtml".to_string()]).unwrap(),
        )
        .unwrap();
        let meta = make_meta(1, 1);
        assert!(is_cache_stale(&dir, &meta), "version 2 should be stale for CACHE_VERSION 3");
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn cache_stale_when_spine_len_mismatch() {
        let dir = std::env::temp_dir().join(format!("epub_cache_spine_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join(".cache_version"), CACHE_VERSION.to_string()).unwrap();
        // spine.json has 24 but meta says 20 -> stale (Historia 24/20)
        fs::write(
            dir.join("spine.json"),
            serde_json::to_string(&vec!["a.xhtml".to_string(); 24]).unwrap(),
        )
        .unwrap();
        let meta = make_meta(20, 20);
        assert!(is_cache_stale(&dir, &meta));
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn cache_fresh_when_version_and_len_match() {
        let dir = std::env::temp_dir().join(format!("epub_cache_fresh_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join(".cache_version"), CACHE_VERSION.to_string()).unwrap();
        fs::write(
            dir.join("spine.json"),
            serde_json::to_string(&vec!["a.xhtml".to_string(); 5]).unwrap(),
        )
        .unwrap();
        let meta = make_meta(5, 5);
        assert!(!is_cache_stale(&dir, &meta));
        let _ = fs::remove_dir_all(&dir);
    }
}
