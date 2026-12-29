use std::fs::{self, OpenOptions};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};

use chrono::Utc;

use rusqlite::{params, OptionalExtension};
use tauri::Manager;
use uuid::Uuid;

use super::LibraryRepository;
use crate::error::{AppError, AppResult};
use crate::filename::book_path_segment;
use crate::models::BookCoverDto;

pub(super) fn upsert_book_cover_from_file_in_dir(
    repo: &LibraryRepository,
    app_data_dir: &Path,
    book_id: &str,
    source_cover_path: &Path,
) -> AppResult<BookCoverDto> {
    if book_id.trim().is_empty() {
        return Err(AppError::MissingBookId);
    }
    if !source_cover_path.exists() {
        return Err(AppError::InvalidInput(format!(
            "Cover source file does not exist: {}",
            source_cover_path.display()
        )));
    }

    let covers_dir = crate::layout::resolved_covers_dir(app_data_dir);
    fs::create_dir_all(&covers_dir)?;
    let extension = source_cover_path
        .extension()
        .and_then(|ext| ext.to_str())
        .map(|ext| ext.to_ascii_lowercase())
        .unwrap_or_else(|| "bin".to_string());
    // A catalog id contains `:`, which is an NTFS ADS separator, so the cover
    // filename uses the same safe segment as the book file.
    let stem = book_path_segment(book_id.trim());
    let storage_path = covers_dir.join(format!("{stem}.{extension}"));

    fs::copy(source_cover_path, &storage_path)?;
    let metadata = fs::metadata(&storage_path)?;
    let mime_type = mime_type_from_extension(&extension);
    let now = Utc::now().to_rfc3339();

    let existing_cover: Option<(String, String)> = repo
        .connection
        .query_row(
            "SELECT id, storage_path
             FROM book_covers
             WHERE book_id = ?1 AND deleted_at IS NULL
             LIMIT 1",
            params![book_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?;

    let cover_id = existing_cover
        .as_ref()
        .map(|(id, _)| id.clone())
        .unwrap_or_else(|| Uuid::new_v4().to_string());

    repo.connection.execute(
        "INSERT INTO book_covers (id, book_id, storage_path, mime_type, width, height, byte_size, checksum, created_at, updated_at, deleted_at, version)
         VALUES (?1, ?2, ?3, ?4, NULL, NULL, ?5, NULL, ?6, ?6, NULL, 1)
         ON CONFLICT(id) DO UPDATE SET
           storage_path = excluded.storage_path,
           mime_type = excluded.mime_type,
           width = excluded.width,
           height = excluded.height,
           byte_size = excluded.byte_size,
           checksum = excluded.checksum,
           updated_at = excluded.updated_at,
           deleted_at = NULL,
           version = book_covers.version + 1",
        params![
            cover_id,
            book_id,
            storage_path.to_string_lossy().to_string(),
            mime_type,
            metadata.len() as i64,
            now,
        ],
    )?;

    if let Some((_, old_storage_path)) = existing_cover {
        let new_storage_path = storage_path.to_string_lossy().to_string();
        if old_storage_path != new_storage_path {
            let _ = fs::remove_file(old_storage_path);
        }
    }

    Ok(BookCoverDto {
        book_id: book_id.to_string(),
        storage_path: storage_path.to_string_lossy().to_string(),
        mime_type: mime_type.to_string(),
        width: None,
        height: None,
        byte_size: metadata.len() as i64,
    })
}

pub(super) fn upsert_book_cover_from_file(
    repo: &LibraryRepository,
    app: &tauri::AppHandle,
    book_id: &str,
    source_cover_path: &Path,
) -> AppResult<BookCoverDto> {
    let app_data_dir =
        app.path().app_data_dir().map_err(|err| AppError::InvalidInput(err.to_string()))?;
    upsert_book_cover_from_file_in_dir(repo, &app_data_dir, book_id, source_cover_path)
}

pub(super) fn upsert_book_cover_from_bytes_in_dir(
    repo: &LibraryRepository,
    app_data_dir: &Path,
    book_id: &str,
    data: &[u8],
    mime_type: Option<&str>,
) -> AppResult<BookCoverDto> {
    if book_id.trim().is_empty() {
        return Err(AppError::MissingBookId);
    }
    if data.is_empty() {
        return Err(AppError::InvalidInput("Cover binary payload cannot be empty".to_string()));
    }

    let normalized_mime = mime_type
        .map(|value| value.trim().to_ascii_lowercase())
        .filter(|value| !value.is_empty())
        .unwrap_or_else(|| "image/png".to_string());

    let extension = extension_from_mime_type(&normalized_mime).ok_or_else(|| {
        AppError::InvalidInput(format!("Unsupported cover mime type: {}", normalized_mime))
    })?;

    let covers_dir = crate::layout::resolved_covers_dir(app_data_dir);
    fs::create_dir_all(&covers_dir)?;
    // Same safe segment as the book file: `:` cannot reach the filesystem.
    let stem = book_path_segment(book_id.trim());
    let storage_path = covers_dir.join(format!("{stem}.{extension}"));

    fs::write(&storage_path, data)?;
    let metadata = fs::metadata(&storage_path)?;
    let now = Utc::now().to_rfc3339();

    let existing_cover: Option<(String, String)> = repo
        .connection
        .query_row(
            "SELECT id, storage_path
             FROM book_covers
             WHERE book_id = ?1 AND deleted_at IS NULL
             LIMIT 1",
            params![book_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?;

    let cover_id = existing_cover
        .as_ref()
        .map(|(id, _)| id.clone())
        .unwrap_or_else(|| Uuid::new_v4().to_string());

    repo.connection.execute(
        "INSERT INTO book_covers (id, book_id, storage_path, mime_type, width, height, byte_size, checksum, created_at, updated_at, deleted_at, version)
         VALUES (?1, ?2, ?3, ?4, NULL, NULL, ?5, NULL, ?6, ?6, NULL, 1)
         ON CONFLICT(id) DO UPDATE SET
           storage_path = excluded.storage_path,
           mime_type = excluded.mime_type,
           width = excluded.width,
           height = excluded.height,
           byte_size = excluded.byte_size,
           checksum = excluded.checksum,
           updated_at = excluded.updated_at,
           deleted_at = NULL,
           version = book_covers.version + 1",
        params![
            cover_id,
            book_id,
            storage_path.to_string_lossy().to_string(),
            normalized_mime,
            metadata.len() as i64,
            now,
        ],
    )?;

    if let Some((_, old_storage_path)) = existing_cover {
        let new_storage_path = storage_path.to_string_lossy().to_string();
        if old_storage_path != new_storage_path {
            let _ = fs::remove_file(old_storage_path);
        }
    }

    Ok(BookCoverDto {
        book_id: book_id.to_string(),
        storage_path: storage_path.to_string_lossy().to_string(),
        mime_type: normalized_mime,
        width: None,
        height: None,
        byte_size: metadata.len() as i64,
    })
}

pub(super) fn upsert_book_cover_from_bytes(
    repo: &LibraryRepository,
    app: &tauri::AppHandle,
    book_id: &str,
    data: &[u8],
    mime_type: Option<&str>,
) -> AppResult<BookCoverDto> {
    let app_data_dir =
        app.path().app_data_dir().map_err(|err| AppError::InvalidInput(err.to_string()))?;
    upsert_book_cover_from_bytes_in_dir(repo, &app_data_dir, book_id, data, mime_type)
}

fn deferred_cleanup_queue_path(
    _repo: &LibraryRepository,
    app: &tauri::AppHandle,
) -> AppResult<PathBuf> {
    let app_data_dir =
        app.path().app_data_dir().map_err(|err| AppError::InvalidInput(err.to_string()))?;
    Ok(crate::layout::state_dir(&app_data_dir).join("cover_cleanup_queue.txt"))
}

fn deferred_cleanup_log_path(
    _repo: &LibraryRepository,
    app: &tauri::AppHandle,
) -> AppResult<PathBuf> {
    let app_data_dir =
        app.path().app_data_dir().map_err(|err| AppError::InvalidInput(err.to_string()))?;
    Ok(crate::layout::state_dir(&app_data_dir).join("cover_cleanup.log"))
}

pub(super) fn enqueue_cover_cleanup(
    repo: &LibraryRepository,
    app: &tauri::AppHandle,
    storage_path: &str,
) -> AppResult<()> {
    let queue_path = deferred_cleanup_queue_path(repo, app)?;
    if let Some(parent) = queue_path.parent() {
        fs::create_dir_all(parent)?;
    }

    let existing = fs::read_to_string(&queue_path).unwrap_or_default();
    if existing.lines().any(|line| line.trim() == storage_path) {
        return Ok(());
    }

    let mut file = OpenOptions::new().create(true).append(true).open(queue_path)?;
    writeln!(file, "{}", storage_path)?;
    Ok(())
}

pub(super) fn run_deferred_cover_cleanup(
    repo: &LibraryRepository,
    app: &tauri::AppHandle,
) -> AppResult<()> {
    let queue_path = deferred_cleanup_queue_path(repo, app)?;
    if !queue_path.exists() {
        return Ok(());
    }

    let queue = fs::read_to_string(&queue_path).unwrap_or_default();
    let mut remaining: Vec<String> = Vec::new();

    for raw_line in queue.lines() {
        let candidate = raw_line.trim();
        if candidate.is_empty() {
            continue;
        }

        let path = PathBuf::from(candidate);
        if !path.exists() {
            continue;
        }

        match fs::remove_file(&path) {
            Ok(_) => {}
            Err(err) => {
                if err.kind() == std::io::ErrorKind::NotFound {
                    continue;
                }
                remaining.push(candidate.to_string());
                log_recoverable_cover_error(
                    repo,
                    app,
                    &format!(
                        "deferred_cover_cleanup_retry_failed path={} error={}",
                        candidate, err
                    ),
                )?;
            }
        }
    }

    if remaining.is_empty() {
        let _ = fs::remove_file(queue_path);
    } else {
        fs::write(queue_path, format!("{}\n", remaining.join("\n")))?;
    }

    Ok(())
}

pub(super) fn log_recoverable_cover_error(
    repo: &LibraryRepository,
    app: &tauri::AppHandle,
    message: &str,
) -> AppResult<()> {
    let log_path = deferred_cleanup_log_path(repo, app)?;
    if let Some(parent) = log_path.parent() {
        fs::create_dir_all(parent)?;
    }
    let now = Utc::now().to_rfc3339();
    let mut file = OpenOptions::new().create(true).append(true).open(log_path)?;
    writeln!(file, "[{}] {}", now, message)?;
    Ok(())
}

pub(super) fn find_cover_source_path(book_source_path: &Path) -> Option<PathBuf> {
    let stem = book_source_path.file_stem()?.to_str()?;
    let parent = book_source_path.parent()?;
    let supported_extensions = ["jpg", "jpeg", "png", "webp"];

    for ext in supported_extensions {
        let candidate = parent.join(format!("{}.{}", stem, ext));
        if candidate.exists() {
            return Some(candidate);
        }
    }

    None
}

pub(super) fn find_audiobook_folder_cover(source_paths: &[PathBuf]) -> Option<PathBuf> {
    const FOLDER_COVER_NAMES: [&str; 7] = [
        "cover.jpg",
        "cover.jpeg",
        "cover.png",
        "cover.webp",
        "folder.jpg",
        "folder.png",
        "front.jpg",
    ];

    let first = source_paths.first()?;
    if let Some(parent) = first.parent() {
        if let Ok(entries) = fs::read_dir(parent) {
            let mut file_map: Vec<(String, PathBuf)> = Vec::new();
            for entry in entries.flatten() {
                let path = entry.path();
                if !path.is_file() {
                    continue;
                }
                if let Some(name) = path.file_name().and_then(|n| n.to_str()) {
                    file_map.push((name.to_ascii_lowercase(), path));
                }
            }
            for wanted in FOLDER_COVER_NAMES {
                if let Some((_, matched)) = file_map.iter().find(|(lower, _)| lower == wanted) {
                    return Some(matched.clone());
                }
            }
        }
    }

    find_cover_source_path(first)
}

fn mime_type_from_extension(ext: &str) -> &'static str {
    match ext {
        "jpg" | "jpeg" => "image/jpeg",
        "png" => "image/png",
        "webp" => "image/webp",
        "avif" => "image/avif",
        "gif" => "image/gif",
        "svg" => "image/svg+xml",
        _ => "application/octet-stream",
    }
}

fn extension_from_mime_type(mime_type: &str) -> Option<&'static str> {
    match mime_type {
        "image/jpeg" | "image/jpg" => Some("jpg"),
        "image/png" => Some("png"),
        "image/webp" => Some("webp"),
        "image/avif" => Some("avif"),
        "image/gif" => Some("gif"),
        "image/svg+xml" => Some("svg"),
        _ => None,
    }
}

/// Extract raw cover bytes and MIME type from an EPUB file.
/// Chain: cover-image (manifest properties) → meta name=cover → guide type=cover → heuristic (cover|portada|cubierta) → first image.
/// Supports raster (`jpg`, `jpeg`, `png`, `webp`, `gif`) and vector (`svg` / `image/svg+xml`) covers.
pub(crate) fn extract_epub_cover_bytes(epub_path: &Path) -> Option<(Vec<u8>, &'static str)> {
    if !epub_path.exists() {
        return None;
    }

    // Step 1-4 via OPF chain (epub_extractor::resolve_cover)
    if let Ok(doc) = epub::doc::EpubDoc::new(epub_path) {
        if let Some(href) = crate::services::epub_extractor::resolve_cover(&doc, epub_path) {
            if let Ok(file) = std::fs::File::open(epub_path) {
                if let Ok(mut archive) = zip::ZipArchive::new(file) {
                    // Try exact href and variants
                    let candidates = [href.clone(), href.replace('\\', "/")];
                    for name in &candidates {
                        if let Ok(mut entry) = archive.by_name(name) {
                            let mut data = Vec::new();
                            if entry.read_to_end(&mut data).is_ok() && !data.is_empty() {
                                let ext =
                                    name.rsplit('.').next().unwrap_or("jpg").to_ascii_lowercase();
                                let mime_type = mime_type_from_extension(&ext);
                                if extension_from_mime_type(mime_type).is_some() {
                                    return Some((data, mime_type));
                                }
                            }
                        }
                    }
                    // Fallback: match by file name suffix (handles guide href without OEBPS prefix)
                    let target_file = Path::new(&href)
                        .file_name()
                        .and_then(|n| n.to_str())
                        .unwrap_or(&href)
                        .to_ascii_lowercase();
                    for i in 0..archive.len() {
                        if let Ok(mut entry) = archive.by_index(i) {
                            if entry.name().to_ascii_lowercase().ends_with(&target_file) {
                                let mut data = Vec::new();
                                if entry.read_to_end(&mut data).is_ok() && !data.is_empty() {
                                    let ext = entry
                                        .name()
                                        .rsplit('.')
                                        .next()
                                        .unwrap_or("jpg")
                                        .to_ascii_lowercase();
                                    let mime_type = mime_type_from_extension(&ext);
                                    if extension_from_mime_type(mime_type).is_some() {
                                        return Some((data, mime_type));
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Fallback heuristic (original behavior) — cover|portada|cubierta → first image
    let file = std::fs::File::open(epub_path).ok()?;
    let mut archive = zip::ZipArchive::new(file).ok()?;

    // Supported image extensions (raster + SVG)
    let image_exts = ["jpg", "jpeg", "png", "webp", "gif", "svg"];

    // Pass 1: Look for files with "cover" in the name (case-insensitive)
    let mut cover_idx: Option<usize> = None;
    let mut cover_ext: Option<String> = None;

    for i in 0..archive.len() {
        let Ok(entry) = archive.by_index(i) else { continue };
        let name_lower = entry.name().to_ascii_lowercase();

        if name_lower.contains("cover")
            || name_lower.contains("portada")
            || name_lower.contains("cubierta")
        {
            if let Some(ext) = name_lower.rsplit('.').next() {
                if image_exts.contains(&ext) {
                    cover_idx = Some(i);
                    cover_ext = Some(ext.to_string());
                    break;
                }
            }
        }
    }

    // Pass 2: If no cover-named file found, take the first image in the archive
    if cover_idx.is_none() {
        for i in 0..archive.len() {
            let Ok(entry) = archive.by_index(i) else { continue };
            let name_lower = entry.name().to_ascii_lowercase();
            if let Some(ext) = name_lower.rsplit('.').next() {
                if image_exts.contains(&ext) {
                    cover_idx = Some(i);
                    cover_ext = Some(ext.to_string());
                    break;
                }
            }
        }
    }

    let idx = cover_idx?;
    let ext = cover_ext?;

    let mut entry = archive.by_index(idx).ok()?;
    let mut data = Vec::new();
    if entry.read_to_end(&mut data).is_err() || data.is_empty() {
        return None;
    }

    let mime_type = mime_type_from_extension(&ext);
    extension_from_mime_type(mime_type)?;
    Some((data, mime_type))
}

/// Extract cover image from an EPUB file and save it to the covers directory.
/// Chain: cover-image (manifest properties) → meta name=cover → guide type=cover → heuristic (cover|portada|cubierta) → first image
/// Returns Ok(Some(cover)) on success, Ok(None) if no cover found, Err on failure.
pub(super) fn extract_epub_cover(
    repo: &LibraryRepository,
    app: &tauri::AppHandle,
    epub_path: &Path,
    book_id: &str,
) -> AppResult<Option<BookCoverDto>> {
    let Some((data, mime_type)) = extract_epub_cover_bytes(epub_path) else {
        return Ok(None);
    };
    let cover = upsert_book_cover_from_bytes(repo, app, book_id, &data, Some(mime_type))?;
    Ok(Some(cover))
}

/// Extract page 0 from a CBZ archive and save it to the covers directory.
pub(super) fn extract_cbz_cover(
    repo: &LibraryRepository,
    app: &tauri::AppHandle,
    cbz_path: &Path,
    book_id: &str,
) -> AppResult<Option<BookCoverDto>> {
    let Some((data, mime_type)) = crate::services::cbz_reader::extract_cbz_cover_bytes(cbz_path)
    else {
        return Ok(None);
    };
    let cover = upsert_book_cover_from_bytes(repo, app, book_id, &data, Some(mime_type))?;
    Ok(Some(cover))
}

pub(super) fn delete_book_cover(
    repo: &LibraryRepository,
    app: &tauri::AppHandle,
    book_id: &str,
) -> AppResult<()> {
    let book_id = book_id.trim();
    if book_id.is_empty() {
        return Err(AppError::MissingBookId);
    }

    // Query the current cover storage_path
    let cover: Option<(String, String)> = repo
        .connection
        .query_row(
            "SELECT id, storage_path
             FROM book_covers
             WHERE book_id = ?1 AND deleted_at IS NULL
             LIMIT 1",
            params![book_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?;

    let now = Utc::now().to_rfc3339();

    if let Some((_, storage_path)) = &cover {
        // Delete the cover file from disk
        let path = PathBuf::from(storage_path);
        if path.exists() {
            if let Err(err) = std::fs::remove_file(&path) {
                if err.kind() != std::io::ErrorKind::NotFound {
                    enqueue_cover_cleanup(repo, app, storage_path)?;
                    log_recoverable_cover_error(
                        repo,
                        app,
                        &format!(
                            "deferred_cover_cleanup_queued book_id={} path={} error={}",
                            book_id, storage_path, err
                        ),
                    )?;
                }
            }
        }
    }

    // Soft-delete and set user_deleted flag
    repo.connection.execute(
        "UPDATE book_covers
         SET deleted_at = ?1, user_deleted = 1
         WHERE book_id = ?2 AND deleted_at IS NULL",
        params![now, book_id],
    )?;

    let _ = run_deferred_cover_cleanup(repo, app);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use uuid::Uuid;

    #[test]
    fn cover_source_path_prefers_supported_sidecar_assets() {
        let temp_dir = std::env::temp_dir().join(format!("nexo_cover_test_{}", Uuid::new_v4()));
        fs::create_dir_all(&temp_dir).unwrap();

        let book_path = temp_dir.join("sample.epub");
        fs::write(&book_path, b"dummy").unwrap();
        let png_path = temp_dir.join("sample.png");
        fs::write(&png_path, b"cover").unwrap();

        let found = LibraryRepository::find_cover_source_path(&book_path);
        assert_eq!(found, Some(png_path));

        let _ = fs::remove_dir_all(&temp_dir);
    }

    #[test]
    fn mime_and_extension_mappings_support_raster_and_svg_covers() {
        assert_eq!(mime_type_from_extension("svg"), "image/svg+xml");
        assert_eq!(mime_type_from_extension("gif"), "image/gif");
        assert_eq!(mime_type_from_extension("png"), "image/png");
        assert_eq!(extension_from_mime_type("image/svg+xml"), Some("svg"));
        assert_eq!(extension_from_mime_type("image/gif"), Some("gif"));
        assert_eq!(extension_from_mime_type("image/webp"), Some("webp"));
    }

    #[test]
    fn extract_epub_cover_bytes_supports_epub3_svg_and_epub2_meta_cover() {
        let dir = tempfile::tempdir().unwrap();

        // 1. Packaged TXT -> EPUB 3 cover-image SVG
        let txt_src = dir.path().join("story.txt");
        let txt_epub = dir.path().join("story.epub");
        fs::write(&txt_src, "Once upon a time.\n").unwrap();
        crate::services::epub_packager::package_file_to_epub(
            &txt_src,
            &txt_epub,
            crate::models::ImportableFormat::Txt,
            "Once Upon",
        )
        .unwrap();

        let (svg_bytes, svg_mime) =
            extract_epub_cover_bytes(&txt_epub).expect("SVG cover must be extracted");
        assert_eq!(svg_mime, "image/svg+xml");
        assert!(String::from_utf8_lossy(&svg_bytes).contains("<svg "));

        // 2. Minimal EPUB 2 with <meta name="cover" content="c-img"/> (no EPUB 3 properties)
        let epub2_path = dir.path().join("epub2.epub");
        let file = fs::File::create(&epub2_path).unwrap();
        let mut zip = zip::ZipWriter::new(file);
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
        zip.start_file("OEBPS/content.opf", deflated).unwrap();
        zip.write_all(
            br#"<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">urn:uuid:1</dc:identifier><dc:title>E2</dc:title><dc:language>en</dc:language><meta name="cover" content="c-img"/></metadata><manifest><item id="c-img" href="images/hero.svg" media-type="image/svg+xml"/><item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="ch1"/></spine></package>"#,
        )
        .unwrap();
        zip.start_file("OEBPS/ch1.xhtml", deflated).unwrap();
        zip.write_all(b"<html><body><p>Hi</p></body></html>").unwrap();
        zip.start_file("OEBPS/images/hero.svg", deflated).unwrap();
        let hero_svg = b"<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 10 10\"/>";
        zip.write_all(hero_svg).unwrap();
        zip.finish().unwrap();

        let (e2_bytes, e2_mime) =
            extract_epub_cover_bytes(&epub2_path).expect("EPUB 2 meta cover must be extracted");
        assert_eq!(e2_mime, "image/svg+xml");
        assert_eq!(e2_bytes, hero_svg);
    }
}
