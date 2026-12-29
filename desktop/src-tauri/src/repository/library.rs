use std::cmp::Ordering;
use std::collections::{BTreeMap, HashSet};
use std::path::{Path, PathBuf};

use super::sql_text;
use super::LibraryRepository;
use crate::error::{AppError, AppResult};
use crate::filename::sanitize_title_for_filename;
use crate::models::{
    BookDeleteInput, BookDto, BookFormat, BookImportInput, ImportableFormat, LibraryBookDto,
    ScanFolderResultDto, ScannedBookFileDto,
};
use crate::services::audio_metadata::extract_audio_metadata;
use crate::services::book_metadata::{
    append_series_tag, extract_local_book_metadata, is_junk_title, normalize_author_name,
    DescriptiveMetadata,
};
use crate::services::m4b_chapters::extract_mp4_chapter_info;
use crate::services::web_article::{decode_web_article_meta, encode_web_article_source_addon_id};
use chrono::Utc;
use rusqlite::{params, OptionalExtension};
use std::fs;
use tauri::Manager;
use uuid::Uuid;

fn natural_sort_tokens(value: &str) -> Vec<(bool, u64, String)> {
    let lower = value.to_lowercase();
    let chars: Vec<char> = lower.chars().collect();
    let mut tokens = Vec::new();
    let mut index = 0usize;
    while index < chars.len() {
        if chars[index].is_ascii_digit() {
            let start = index;
            while index < chars.len() && chars[index].is_ascii_digit() {
                index += 1;
            }
            let text: String = chars[start..index].iter().collect();
            tokens.push((true, text.parse::<u64>().unwrap_or(u64::MAX), text));
        } else {
            let start = index;
            while index < chars.len() && !chars[index].is_ascii_digit() {
                index += 1;
            }
            let text: String = chars[start..index].iter().collect();
            tokens.push((false, 0, text));
        }
    }
    tokens
}

fn natural_cmp(first: &str, second: &str) -> Ordering {
    natural_sort_tokens(first).cmp(&natural_sort_tokens(second))
}

pub fn scan_folder(repo: &LibraryRepository, path: &str) -> AppResult<ScanFolderResultDto> {
    let root = PathBuf::from(path);
    if !root.exists() {
        return Err(AppError::InvalidInput(format!("Folder does not exist: {}", path)));
    }
    if !root.is_dir() {
        return Err(AppError::InvalidInput(format!("Path is not a folder: {}", path)));
    }

    let existing_filenames = repo.existing_book_filenames_lowercase()?;
    let mut files: Vec<ScannedBookFileDto> = Vec::new();
    let mut audio_groups: BTreeMap<PathBuf, Vec<(PathBuf, String)>> = BTreeMap::new();
    let mut m4b_files: Vec<(PathBuf, String)> = Vec::new();
    let mut skipped_unsupported_count: i64 = 0;
    let mut skipped_unreadable_count: i64 = 0;
    let mut pending_dirs = vec![root];

    while let Some(current_dir) = pending_dirs.pop() {
        let entries = match fs::read_dir(&current_dir) {
            Ok(entries) => entries,
            Err(_) => {
                skipped_unreadable_count += 1;
                continue;
            }
        };

        for entry_result in entries {
            let entry = match entry_result {
                Ok(entry) => entry,
                Err(_) => {
                    skipped_unreadable_count += 1;
                    continue;
                }
            };

            let file_type = match entry.file_type() {
                Ok(file_type) => file_type,
                Err(_) => {
                    skipped_unreadable_count += 1;
                    continue;
                }
            };

            let entry_path = entry.path();
            if file_type.is_dir() {
                pending_dirs.push(entry_path);
                continue;
            }
            if !file_type.is_file() {
                skipped_unsupported_count += 1;
                continue;
            }

            let Some(importable) = ImportableFormat::from_path(&entry_path) else {
                skipped_unsupported_count += 1;
                continue;
            };

            let file_name = entry_path
                .file_name()
                .and_then(|value| value.to_str())
                .map(|value| value.to_string())
                .unwrap_or_else(|| entry_path.to_string_lossy().to_string());

            match importable {
                ImportableFormat::M4b => {
                    m4b_files.push((entry_path, file_name));
                    continue;
                }
                fmt if fmt.is_audio() => {
                    let parent = entry_path.parent().unwrap_or(&current_dir).to_path_buf();
                    audio_groups.entry(parent).or_default().push((entry_path, file_name));
                    continue;
                }
                _ => {}
            }

            let file_name_lower = file_name.to_ascii_lowercase();
            let packaged_epub_name_lower = if importable.needs_epub_packaging() {
                let clean_stem = ImportableFormat::strip_extension(&file_name);
                (!clean_stem.is_empty())
                    .then(|| format!("{}.epub", clean_stem).to_ascii_lowercase())
            } else {
                None
            };
            let is_duplicate = existing_filenames.contains(&file_name_lower)
                || packaged_epub_name_lower
                    .as_ref()
                    .is_some_and(|name| existing_filenames.contains(name));

            files.push(ScannedBookFileDto {
                full_path: entry_path.to_string_lossy().to_string(),
                file_name,
                format: importable.stored_format().as_str().to_string(),
                is_duplicate,
                source_paths: Vec::new(),
            });
        }
    }

    for (dir, mut entries) in audio_groups {
        entries.sort_by(|first, second| natural_cmp(&first.1, &second.1));
        let folder_name = dir
            .file_name()
            .and_then(|value| value.to_str())
            .map(|value| value.to_string())
            .unwrap_or_else(|| dir.to_string_lossy().to_string());
        let is_duplicate = existing_filenames.contains(&folder_name.to_ascii_lowercase());
        files.push(ScannedBookFileDto {
            full_path: dir.to_string_lossy().to_string(),
            file_name: folder_name,
            format: BookFormat::Audiobook.as_str().to_string(),
            is_duplicate,
            source_paths: entries
                .into_iter()
                .map(|(entry_path, _)| entry_path.to_string_lossy().to_string())
                .collect(),
        });
    }

    for (entry_path, file_name) in m4b_files {
        let is_duplicate = existing_filenames.contains(&file_name.to_ascii_lowercase());
        files.push(ScannedBookFileDto {
            full_path: entry_path.to_string_lossy().to_string(),
            file_name,
            format: BookFormat::Audiobook.as_str().to_string(),
            is_duplicate,
            source_paths: vec![entry_path.to_string_lossy().to_string()],
        });
    }

    files.sort_by(|a, b| a.full_path.cmp(&b.full_path));

    Ok(ScanFolderResultDto { files, skipped_unsupported_count, skipped_unreadable_count })
}

fn audio_fallback_title(source_paths: &[PathBuf], all_mp3: bool) -> String {
    if all_mp3 && source_paths.len() > 1 {
        let same_parent = source_paths.windows(2).all(|pair| pair[0].parent() == pair[1].parent());
        if same_parent {
            if let Some(parent_name) = source_paths[0]
                .parent()
                .and_then(|parent| parent.file_name())
                .and_then(|name| name.to_str())
            {
                let trimmed = parent_name.trim();
                if !trimmed.is_empty() && trimmed != "." && trimmed != ".." {
                    return trimmed.to_string();
                }
            }
        }
    }
    source_paths
        .first()
        .and_then(|path| path.file_stem())
        .and_then(|stem| stem.to_str())
        .map(|stem| stem.trim().to_string())
        .filter(|title| !title.is_empty())
        .unwrap_or_else(|| "Audiobook".to_string())
}

fn copy_audio_source(
    source: &Path,
    destination_dir: &Path,
    index: usize,
    used_names: &mut HashSet<String>,
) -> AppResult<PathBuf> {
    let raw_stem = source.file_stem().and_then(|stem| stem.to_str()).unwrap_or("track");
    let stem = {
        let sanitized = sanitize_title_for_filename(raw_stem);
        if sanitized.is_empty() {
            format!("track_{:03}", index + 1)
        } else {
            sanitized
        }
    };
    let extension = source
        .extension()
        .and_then(|ext| ext.to_str())
        .map(|ext| ext.to_ascii_lowercase())
        .unwrap_or_default();
    let mut candidate_stem = stem.clone();
    let mut suffix = index + 1;
    let mut file_name = if extension.is_empty() {
        candidate_stem.clone()
    } else {
        format!("{candidate_stem}.{extension}")
    };
    while used_names.contains(&file_name.to_ascii_lowercase()) {
        candidate_stem = format!("{}_{}", stem, suffix);
        suffix += 1;
        file_name = if extension.is_empty() {
            candidate_stem.clone()
        } else {
            format!("{candidate_stem}.{extension}")
        };
    }
    used_names.insert(file_name.to_ascii_lowercase());
    let destination = destination_dir.join(file_name);
    fs::copy(source, &destination)
        .map_err(|err| AppError::InvalidInput(format!("Failed to copy audiobook file: {}", err)))?;
    Ok(destination)
}

#[allow(clippy::too_many_arguments)]
fn import_audiobook_book(
    repo: &LibraryRepository,
    app_data_dir: &Path,
    input: &BookImportInput,
    source_paths: &[PathBuf],
    now: &str,
) -> AppResult<BookDto> {
    if source_paths.is_empty() {
        return Err(AppError::InvalidInput("No audiobook files provided".to_string()));
    }
    for path in source_paths {
        if !path.is_file() {
            return Err(AppError::InvalidInput(format!(
                "Source file does not exist: {}",
                path.display()
            )));
        }
    }
    let mut sorted: Vec<PathBuf> = source_paths.to_vec();
    sorted.sort_by(|first, second| {
        let first_name = first.file_name().and_then(|name| name.to_str()).unwrap_or_default();
        let second_name = second.file_name().and_then(|name| name.to_str()).unwrap_or_default();
        natural_cmp(first_name, second_name).then_with(|| first.cmp(second))
    });
    let all_grouped_audio = sorted.iter().all(|path| {
        ImportableFormat::from_path(path)
            .is_some_and(|fmt| fmt.is_audio() && fmt != ImportableFormat::M4b)
    });
    let book_id = Uuid::new_v4().to_string();
    let audio_dir = super::audiobook_tracks::audiobook_dir_for(app_data_dir, &book_id);
    fs::create_dir_all(&audio_dir).map_err(|err| {
        AppError::InvalidInput(format!("Failed to create audiobook directory: {}", err))
    })?;

    let result = (|| -> AppResult<BookDto> {
        let first_meta = extract_audio_metadata(&sorted[0]);
        let fallback_title = audio_fallback_title(&sorted, all_grouped_audio);
        let input_title = input
            .title
            .as_deref()
            .map(str::trim)
            .filter(|title| !title.is_empty() && !is_junk_title(title) && *title != fallback_title)
            .map(str::to_string);
        let is_multi_file = sorted.len() > 1;
        let meta_book_title = if is_multi_file {
            first_meta.album.clone().filter(|value| !is_junk_title(value))
        } else {
            first_meta
                .title
                .clone()
                .filter(|value| !is_junk_title(value))
                .or_else(|| first_meta.album.clone().filter(|value| !is_junk_title(value)))
        };
        let title = input_title.or(meta_book_title).unwrap_or(fallback_title);
        let input_author = input.author.as_deref().and_then(normalize_author_name);
        let author = input_author
            .or_else(|| first_meta.author.as_deref().and_then(normalize_author_name))
            .or_else(|| first_meta.author.clone())
            .unwrap_or_default();
        let genre = input
            .genre
            .as_deref()
            .map(str::trim)
            .filter(|value| !value.is_empty())
            .map(str::to_string);
        let language = first_meta.language.clone();
        let publication_date = first_meta.year.map(|year| year.to_string());
        let book = BookDto {
            id: book_id.clone(),
            title,
            author,
            file_path: audio_dir.to_string_lossy().to_string(),
            format: BookFormat::Audiobook.as_str().to_string(),
            sync_status: "local".to_string(),
            current_page: 0,
            total_pages: 0,
            created_at: now.to_string(),
            updated_at: now.to_string(),
            genre: genre.clone(),
            language: language.clone(),
            publication_date: publication_date.clone(),
            source_addon_id: None,
            source_item_id: None,
            isbn13: None,
            source_url: None,
            estimated_read_minutes: None,
        };
        repo.connection.execute(
            "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version, genre, language, publication_date, source_addon_id, source_item_id, isbn13)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, 1, ?11, ?12, ?13, NULL, NULL, NULL)",
            params![
                book.id,
                book.title,
                book.author,
                book.file_path,
                book.format,
                book.sync_status,
                book.current_page,
                book.total_pages,
                book.created_at,
                book.updated_at,
                genre,
                language,
                publication_date,
            ],
        )?;

        struct ImportedAudioTrack {
            track_index: i64,
            title: String,
            local_path: String,
            remote_url: Option<String>,
            start_ms: i64,
            duration_ms: i64,
            byte_size: i64,
        }
        let mut used_names = HashSet::new();
        let mut tracks: Vec<ImportedAudioTrack> = Vec::with_capacity(sorted.len());
        let mut next_track_index: i64 = 0;
        for (index, source) in sorted.iter().enumerate() {
            let destination = copy_audio_source(source, &audio_dir, index, &mut used_names)?;
            let byte_size = fs::metadata(&destination).map(|meta| meta.len() as i64).unwrap_or(0);
            let local_path = destination.to_string_lossy().to_string();
            let supports_mp4_chapters = ImportableFormat::from_path(source)
                .is_some_and(ImportableFormat::supports_mp4_chapters);
            let mp4_info = if supports_mp4_chapters {
                extract_mp4_chapter_info(&destination)
            } else {
                Default::default()
            };

            if !mp4_info.chapters.is_empty() {
                for (chapter_idx, chapter) in mp4_info.chapters.into_iter().enumerate() {
                    let duration_ms = chapter.duration_ms() as i64;
                    tracks.push(ImportedAudioTrack {
                        track_index: next_track_index,
                        title: chapter.title,
                        local_path: local_path.clone(),
                        remote_url: None,
                        start_ms: chapter.start_ms as i64,
                        duration_ms,
                        byte_size: if chapter_idx == 0 { byte_size } else { 0 },
                    });
                    next_track_index += 1;
                }
            } else {
                let metadata =
                    if index == 0 { first_meta.clone() } else { extract_audio_metadata(source) };
                let fallback_track = source
                    .file_stem()
                    .and_then(|stem| stem.to_str())
                    .map(|stem| stem.trim().to_string())
                    .filter(|stem| !stem.is_empty())
                    .unwrap_or_else(|| format!("Chapter {}", index + 1));
                let track_title =
                    metadata.title.filter(|value| !is_junk_title(value)).unwrap_or(fallback_track);
                let duration_ms = metadata
                    .duration_ms
                    .filter(|&d| d > 0)
                    .or(mp4_info.total_duration_ms)
                    .unwrap_or(0) as i64;
                tracks.push(ImportedAudioTrack {
                    track_index: next_track_index,
                    title: track_title,
                    local_path,
                    remote_url: None,
                    start_ms: 0,
                    duration_ms,
                    byte_size,
                });
                next_track_index += 1;
            }
        }
        for track in &tracks {
            let track_id = format!("{}#{}", book_id, track.track_index);
            repo.connection.execute(
                "INSERT INTO audiobook_tracks
                   (id, book_id, track_index, title, local_path, remote_url, start_ms, duration_ms, byte_size)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
                params![
                    track_id,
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

        let descriptive = DescriptiveMetadata {
            description: first_meta.description.clone(),
            publisher: None,
            tags: Vec::new(),
            chapter_count: tracks.len() as i64,
            series: None,
            series_index: None,
        };
        if descriptive.description.is_some() || descriptive.chapter_count > 0 {
            let _ = super::book_descriptive::store_scanned_metadata(repo, &book_id, &descriptive);
        }

        // Cover extraction: embedded cover first, then parent folder cover (cover.jpg, folder.jpg, etc.).
        let embedded_saved = match first_meta.cover_bytes.as_deref() {
            Some(bytes) if !bytes.is_empty() => super::covers::upsert_book_cover_from_bytes_in_dir(
                repo,
                app_data_dir,
                &book_id,
                bytes,
                first_meta.cover_mime.as_deref(),
            )
            .is_ok(),
            _ => false,
        };
        if !embedded_saved {
            if let Some(folder_cover) = super::covers::find_audiobook_folder_cover(&sorted) {
                let _ = super::covers::upsert_book_cover_from_file_in_dir(
                    repo,
                    app_data_dir,
                    &book_id,
                    &folder_cover,
                );
            }
        }

        Ok(book)
    })();

    if result.is_err() {
        let _ = fs::remove_dir_all(&audio_dir);
        let _ = repo.connection.execute("DELETE FROM books WHERE id = ?1", params![book_id]);
    }
    result
}

pub fn import_book(
    repo: &LibraryRepository,
    app: tauri::AppHandle,
    input: BookImportInput,
) -> AppResult<BookDto> {
    let source_path = PathBuf::from(&input.source_path);
    if !source_path.exists() {
        return Err(AppError::InvalidInput(format!(
            "Source file does not exist: {}",
            input.source_path
        )));
    }

    let app_data_dir =
        app.path().app_data_dir().map_err(|err| AppError::InvalidInput(err.to_string()))?;
    if input.format.trim().eq_ignore_ascii_case("audiobook") {
        let audio_paths: Vec<PathBuf> = if input.source_paths.is_empty() {
            vec![PathBuf::from(&input.source_path)]
        } else {
            input
                .source_paths
                .iter()
                .map(|path| PathBuf::from(path.trim()))
                .filter(|path| !path.as_os_str().is_empty())
                .collect()
        };
        let now = Utc::now().to_rfc3339();
        let book = import_audiobook_book(repo, &app_data_dir, &input, &audio_paths, &now)?;
        let _ = repo.run_deferred_cover_cleanup(&app);
        return Ok(book);
    }
    let books_dir = app_data_dir.join("books");
    std::fs::create_dir_all(&books_dir).map_err(|err| {
        AppError::InvalidInput(format!("Failed to create books directory: {}", err))
    })?;

    let raw_file_name = source_path
        .file_name()
        .ok_or_else(|| AppError::InvalidInput("Invalid file name".to_string()))?
        .to_string_lossy()
        .to_string();
    let stripped_stem = ImportableFormat::strip_extension(&raw_file_name);
    let stem = if stripped_stem.is_empty() {
        source_path
            .file_stem()
            .ok_or_else(|| AppError::InvalidInput("Invalid file name".to_string()))?
            .to_string_lossy()
            .to_string()
    } else {
        stripped_stem.to_string()
    };

    let importable = ImportableFormat::from_path(&source_path);
    let (dest_path, format, packaged_meta) = if let Some(import_fmt) =
        importable.filter(|f| f.needs_epub_packaging())
    {
        let candidate = books_dir.join(format!("{}.epub", stem));
        let dest_path = if candidate.exists() {
            books_dir.join(format!("{}_{}.epub", stem, Uuid::new_v4()))
        } else {
            candidate
        };
        let packaged = crate::services::epub_packager::package_file_to_epub(
            &source_path,
            &dest_path,
            import_fmt,
            &stem,
        )?;
        (dest_path, BookFormat::Epub.as_str().to_string(), Some(packaged.metadata))
    } else {
        let file_name = source_path
            .file_name()
            .ok_or_else(|| AppError::InvalidInput("Invalid file name".to_string()))?
            .to_string_lossy()
            .to_string();
        let candidate = books_dir.join(&file_name);
        let dest_path = if candidate.exists() {
            let ext = source_path.extension().unwrap_or_default().to_string_lossy().to_string();
            let unique_name = if ext.is_empty() {
                format!("{}_{}", stem, Uuid::new_v4())
            } else {
                format!("{}_{}.{}", stem, Uuid::new_v4(), ext)
            };
            books_dir.join(unique_name)
        } else {
            candidate
        };
        std::fs::copy(&source_path, &dest_path)
            .map_err(|err| AppError::InvalidInput(format!("Failed to copy file: {}", err)))?;
        let resolved_format = if BookFormat::parse(&input.format) == Some(BookFormat::Cbz) {
            match crate::services::cbz_reader::detect_comic_archive_kind(&dest_path) {
                crate::services::cbz_reader::ComicArchiveKind::Epub => {
                    BookFormat::Epub.as_str().to_string()
                }
                crate::services::cbz_reader::ComicArchiveKind::Cbz
                | crate::services::cbz_reader::ComicArchiveKind::Cb7 => {
                    if let Err(err) = crate::services::cbz_reader::inspect_cbz_path(&dest_path) {
                        let _ = std::fs::remove_file(&dest_path);
                        return Err(err);
                    }
                    BookFormat::Cbz.as_str().to_string()
                }
                crate::services::cbz_reader::ComicArchiveKind::RarUnsupported => {
                    let _ = std::fs::remove_file(&dest_path);
                    return Err(AppError::ImportError(format!(
                        "{}: RAR-compressed .cbr archives are not supported. Convert to .cbz or .cb7.",
                        crate::services::cbz_reader::ERR_CBR_RAR_UNSUPPORTED
                    )));
                }
                crate::services::cbz_reader::ComicArchiveKind::Unknown => {
                    let _ = std::fs::remove_file(&dest_path);
                    return Err(AppError::ImportError(
                        "Invalid CBZ archive: no supported comic images found".to_string(),
                    ));
                }
            }
        } else {
            input.format
        };
        (dest_path, resolved_format, None)
    };

    let now = Utc::now().to_rfc3339();
    let original_filename = source_path.file_name().and_then(|n| n.to_str());
    let local_meta = extract_local_book_metadata(&dest_path, original_filename);

    let input_title =
        input.title.map(|t| t.trim().to_string()).filter(|t| !t.is_empty() && !is_junk_title(t));
    // Prefer an explicit caller title ONLY when it is not just the raw filename stem;
    // otherwise Rust's authoritative local extractor (embedded metadata + smart filename
    // parser) wins.
    let title = match (&input_title, &local_meta.title, &packaged_meta) {
        (Some(t), _, _) if t != &stem => t.clone(),
        (_, Some(extracted), _) => extracted.clone(),
        (_, None, Some(meta)) => meta.title.clone(),
        (Some(t), None, None) => t.clone(),
        (None, None, None) => stem.clone(),
    };

    let input_author = input.author.as_deref().and_then(normalize_author_name);
    let author = input_author
        .or_else(|| local_meta.author.clone())
        .or_else(|| packaged_meta.as_ref().and_then(|m| m.author.clone()))
        .unwrap_or_default();

    let input_genre = input.genre.and_then(|value| {
        let trimmed = value.trim();
        if trimmed.is_empty() {
            None
        } else {
            Some(trimmed.to_string())
        }
    });
    let genre = local_meta.genre.clone().or(input_genre);

    let language = local_meta.language.clone();
    let publication_date = local_meta.publication_date.clone();
    let isbn13 =
        local_meta.isbn13.clone().or_else(|| packaged_meta.as_ref().and_then(|m| m.isbn13.clone()));

    let descriptive = {
        let mut desc = local_meta.to_descriptive();
        if desc.series.is_none() {
            if let Some(series) = packaged_meta.as_ref().and_then(|m| m.series.clone()) {
                let series_index = packaged_meta.as_ref().and_then(|m| m.series_index.clone());
                desc.series = Some(series);
                desc.series_index = series_index;
            }
        }
        append_series_tag(&mut desc.tags, desc.series.as_deref(), desc.series_index.as_deref());
        if desc.description.is_some()
            || desc.publisher.is_some()
            || !desc.tags.is_empty()
            || desc.chapter_count > 0
            || desc.series.is_some()
        {
            Some(desc)
        } else {
            None
        }
    };

    let initial_total_pages = if BookFormat::parse(&format) == Some(BookFormat::Cbz) {
        crate::services::cbz_reader::inspect_cbz_path(&dest_path)
            .map(|idx| idx.pages.len() as i32)
            .unwrap_or(0)
    } else {
        0
    };

    let book = BookDto {
        id: Uuid::new_v4().to_string(),
        title,
        author,
        file_path: dest_path.to_string_lossy().to_string(),
        format,
        sync_status: "local".to_string(),
        current_page: 0,
        total_pages: initial_total_pages,
        created_at: now.clone(),
        updated_at: now,
        genre: genre.clone(),
        language: language.clone(),
        publication_date: publication_date.clone(),
        source_addon_id: None,
        source_item_id: None,
        isbn13,
        source_url: None,
        estimated_read_minutes: None,
    };

    repo.connection.execute(
            "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version, genre, language, publication_date, source_addon_id, source_item_id, isbn13)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, 1, ?11, ?12, ?13, ?14, ?15, ?16)",
            params![
                book.id,
                book.title,
                book.author,
                book.file_path,
                book.format,
                book.sync_status,
                book.current_page,
                book.total_pages,
                book.created_at,
                book.updated_at,
                genre,
                language,
                publication_date,
                book.source_addon_id,
                book.source_item_id,
                book.isbn13,
            ],
        )?;

    if let Some(scanned) = &descriptive {
        super::book_descriptive::store_scanned_metadata(repo, &book.id, scanned)?;
    }

    // Try sidecar cover first (user-provided image next to the source file)
    let has_sidecar =
        if let Some(cover_source_path) = LibraryRepository::find_cover_source_path(&source_path) {
            if let Err(err) = repo.upsert_book_cover_from_file(&app, &book.id, &cover_source_path) {
                let _ = repo.log_recoverable_cover_error(
                    &app,
                    &format!(
                        "cover_ingest_failed book_id={} source={} error={}",
                        book.id,
                        cover_source_path.display(),
                        err
                    ),
                );
                false
            } else {
                true
            }
        } else {
            false
        };

    // If no sidecar cover and the book is EPUB or CBZ, extract cover from inside the archive
    if !has_sidecar {
        match BookFormat::parse(&book.format) {
            Some(BookFormat::Epub) => {
                if let Err(err) = repo.extract_epub_cover(&app, &dest_path, &book.id) {
                    let _ = repo.log_recoverable_cover_error(
                        &app,
                        &format!(
                            "epub_cover_extract_failed book_id={} path={} error={}",
                            book.id,
                            dest_path.display(),
                            err
                        ),
                    );
                }
            }
            Some(BookFormat::Cbz) => {
                if let Err(err) = repo.extract_cbz_cover(&app, &dest_path, &book.id) {
                    let _ = repo.log_recoverable_cover_error(
                        &app,
                        &format!(
                            "cbz_cover_extract_failed book_id={} path={} error={}",
                            book.id,
                            dest_path.display(),
                            err
                        ),
                    );
                }
            }
            Some(BookFormat::Pdf) | Some(BookFormat::Audiobook) | None => {}
        }
    }

    let _ = repo.run_deferred_cover_cleanup(&app);

    Ok(book)
}

#[allow(clippy::too_many_arguments)]
pub fn register_web_article_book(
    repo: &LibraryRepository,
    app: &tauri::AppHandle,
    dest_path: &Path,
    format: BookFormat,
    title: &str,
    author: Option<&str>,
    language: Option<&str>,
    description: Option<&str>,
    publisher: Option<&str>,
    publication_date: Option<&str>,
    source_url: &str,
    estimated_read_minutes: Option<i32>,
    total_pages: i32,
) -> AppResult<BookDto> {
    let now = Utc::now().to_rfc3339();
    let book_id = Uuid::new_v4().to_string();
    let clean_title = {
        let trimmed = title.trim();
        if trimmed.is_empty() {
            "Untitled Article".to_string()
        } else {
            trimmed.to_string()
        }
    };
    let clean_author = author.and_then(normalize_author_name).unwrap_or_default();
    let clean_lang = language.map(str::trim).filter(|s| !s.is_empty()).map(str::to_string);
    let clean_pub_date = publication_date
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| s.split('T').next().unwrap_or(s).to_string());
    let clean_source_url = source_url.trim();
    let source_addon_id = Some(encode_web_article_source_addon_id(estimated_read_minutes));
    let source_item_id =
        if clean_source_url.is_empty() { None } else { Some(clean_source_url.to_string()) };
    let (decoded_url, decoded_minutes) =
        decode_web_article_meta(source_addon_id.as_deref(), source_item_id.as_deref());

    let book = BookDto {
        id: book_id.clone(),
        title: clean_title,
        author: clean_author,
        file_path: dest_path.to_string_lossy().to_string(),
        format: format.as_str().to_string(),
        sync_status: "local".to_string(),
        current_page: 0,
        total_pages: total_pages.max(0),
        created_at: now.clone(),
        updated_at: now,
        genre: None,
        language: clean_lang.clone(),
        publication_date: clean_pub_date.clone(),
        source_addon_id: source_addon_id.clone(),
        source_item_id: source_item_id.clone(),
        isbn13: None,
        source_url: decoded_url,
        estimated_read_minutes: decoded_minutes,
    };

    repo.connection.execute(
        "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version, genre, language, publication_date, source_addon_id, source_item_id, isbn13)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, 1, NULL, ?11, ?12, ?13, ?14, NULL)",
        params![
            book.id,
            book.title,
            book.author,
            book.file_path,
            book.format,
            book.sync_status,
            book.current_page,
            book.total_pages,
            book.created_at,
            book.updated_at,
            clean_lang,
            clean_pub_date,
            source_addon_id,
            source_item_id,
        ],
    )?;

    let descriptive = DescriptiveMetadata {
        description: description.map(str::trim).filter(|s| !s.is_empty()).map(str::to_string),
        publisher: publisher.map(str::trim).filter(|s| !s.is_empty()).map(str::to_string),
        tags: Vec::new(),
        chapter_count: if format == BookFormat::Epub { 1 } else { 0 },
        series: None,
        series_index: None,
    };
    let _ = super::book_descriptive::store_scanned_metadata(repo, &book.id, &descriptive);

    if format == BookFormat::Epub {
        if let Err(err) = repo.extract_epub_cover(app, dest_path, &book.id) {
            let _ = repo.log_recoverable_cover_error(
                app,
                &format!(
                    "epub_cover_extract_failed book_id={} path={} error={}",
                    book.id,
                    dest_path.display(),
                    err
                ),
            );
        }
    }

    let _ = repo.run_deferred_cover_cleanup(app);
    Ok(book)
}

pub fn delete_book(
    repo: &mut LibraryRepository,
    app: tauri::AppHandle,
    input: BookDeleteInput,
) -> AppResult<()> {
    let book_id = input.book_id.trim();
    let maybe_cover_path = repo.delete_book_metadata(book_id)?;

    if let Some(storage_path) = maybe_cover_path {
        let remove_result = fs::remove_file(PathBuf::from(&storage_path));
        if let Err(err) = remove_result {
            if err.kind() != std::io::ErrorKind::NotFound {
                repo.enqueue_cover_cleanup(&app, &storage_path)?;
                repo.log_recoverable_cover_error(
                    &app,
                    &format!(
                        "deferred_cover_cleanup_queued book_id={} path={} error={}",
                        book_id, storage_path, err
                    ),
                )?;
            }
        }
    }

    let _ = repo.run_deferred_cover_cleanup(&app);

    // The audio files of an audiobook are not tracked by book_covers-style
    // metadata, so the shelf delete must drop their directory too. Absent is
    // the normal case (no audio was ever downloaded) and never fails the
    // delete; `remove_audiobook_dir` swallows anything else after logging it.
    if let Ok(root) = app.path().app_data_dir() {
        super::audiobook_tracks::remove_audiobook_dir(&root, book_id);
    }

    Ok(())
}

pub fn list_books(repo: &LibraryRepository) -> AppResult<Vec<BookDto>> {
    let mut statement = repo.connection.prepare(
        "SELECT id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, genre, language, publication_date, source_addon_id, source_item_id, isbn13\n         FROM books\n         WHERE deleted_at IS NULL\n           AND hidden_at IS NULL\n         ORDER BY updated_at DESC",
    )?;

    let rows = statement.query_map([], |row| {
        let source_addon_id = sql_text::text_opt(row, 13)?;
        let source_item_id = sql_text::text_opt(row, 14)?;
        let (source_url, estimated_read_minutes) =
            decode_web_article_meta(source_addon_id.as_deref(), source_item_id.as_deref());
        Ok(BookDto {
            id: row.get(0)?,
            // A legacy row can hold bytes that are not valid UTF-8; SQLite then
            // reports the column as BLOB and a plain `String` read fails the
            // whole list. Read tolerantly and let the stored bytes surface as
            // the replacement character instead of an empty library.
            title: sql_text::text(row, 1)?,
            author: sql_text::text(row, 2)?,
            file_path: sql_text::text(row, 3)?,
            format: row.get(4)?,
            sync_status: row.get(5)?,
            current_page: row.get(6)?,
            total_pages: row.get(7)?,
            created_at: row.get(8)?,
            updated_at: row.get(9)?,
            genre: sql_text::text_opt(row, 10)?,
            language: sql_text::text_opt(row, 11)?,
            publication_date: sql_text::text_opt(row, 12)?,
            source_addon_id,
            source_item_id,
            isbn13: sql_text::text_opt(row, 15)?,
            source_url,
            estimated_read_minutes,
        })
    })?;

    let books = rows.collect::<Result<Vec<_>, _>>()?;
    Ok(books)
}

pub fn upsert_book(repo: &LibraryRepository, book: BookDto) -> AppResult<()> {
    let book_id = book.id.clone();
    // Provenance is fill-only. The shelf edit path (`handleSaveEditedBook`)
    // upserts a title and carries no provenance, and a book's recorded origin
    // must never be erased by an edit — only a non-null value replaces it.
    repo.connection.execute(
        "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version, genre, language, publication_date, source_addon_id, source_item_id, isbn13)\n         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, 1, ?11, ?12, ?13, ?14, ?15, ?16)\n         ON CONFLICT(id) DO UPDATE SET\n           title = excluded.title,\n           author = excluded.author,\n           file_path = excluded.file_path,\n           format = excluded.format,\n           sync_status = excluded.sync_status,\n           current_page = excluded.current_page,\n           total_pages = excluded.total_pages,\n           updated_at = excluded.updated_at,\n           genre = excluded.genre,\n           language = excluded.language,\n           publication_date = excluded.publication_date,\n           source_addon_id = COALESCE(excluded.source_addon_id, books.source_addon_id),\n           source_item_id = COALESCE(excluded.source_item_id, books.source_item_id),\n           isbn13 = COALESCE(excluded.isbn13, books.isbn13),\n           version = version + 1",
        params![
            book.id,
            book.title,
            book.author,
            book.file_path,
            book.format,
            book.sync_status,
            book.current_page,
            book.total_pages,
            book.created_at,
            book.updated_at,
            book.genre,
            book.language,
            book.publication_date,
            book.source_addon_id,
            book.source_item_id,
            book.isbn13,
        ],
    )?;
    // Catalog landed (or refreshed) this book: replay highlights that were
    // deferred because it was not present locally yet.
    repo.replay_pending_highlights_for_book(&book_id);
    Ok(())
}

pub fn delete_book_metadata(
    repo: &mut LibraryRepository,
    book_id: &str,
) -> AppResult<Option<String>> {
    let book_id = book_id.trim();
    if book_id.is_empty() {
        return Err(AppError::MissingBookId);
    }

    let now = Utc::now().to_rfc3339();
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

    let tx = repo.connection.transaction()?;
    tx.execute(
        "UPDATE books
         SET deleted_at = ?1, updated_at = ?1, version = version + 1
         WHERE id = ?2 AND deleted_at IS NULL",
        params![now, book_id],
    )?;

    if let Some((cover_id, _)) = &cover {
        tx.execute(
            "UPDATE book_covers
             SET deleted_at = ?1, updated_at = ?1, version = version + 1
             WHERE id = ?2",
            params![now, cover_id],
        )?;
    }
    tx.commit()?;

    Ok(cover.map(|(_, storage_path)| storage_path))
}
pub fn list_library_books(repo: &LibraryRepository) -> AppResult<Vec<LibraryBookDto>> {
    let mut statement = repo.connection.prepare(
        "SELECT b.id,
                b.title,
                b.author,
                b.format,
                b.current_page,
                b.total_pages,
                COALESCE(rp.percentage, 0.0) AS progress_percentage,
                bc.storage_path,
                COALESCE(CAST(ROUND(rs.total_duration_seconds / 60.0) AS INTEGER), 0) AS minutes_read,
                 b.updated_at,
                 b.created_at,
                (SELECT GROUP_CONCAT(collection_id, ',') FROM book_collections bc2 WHERE bc2.book_id = b.id AND bc2.deleted_at IS NULL AND bc2.collection_id NOT IN (2, 3)) AS collection_ids,
                b.genre,
                b.language,
                b.publication_date,
                (SELECT MAX(user_deleted) FROM book_covers bc2 WHERE bc2.book_id = b.id) AS cover_user_deleted,
                brs.status AS reading_status,
                b.file_path,
                rp.updated_at AS progress_updated_at,
                b.description,
                b.publisher,
                b.tags_json,
                CASE
                  WHEN b.chapter_count IS NOT NULL THEN b.chapter_count
                  WHEN EXISTS (SELECT 1 FROM audiobook_tracks at WHERE at.book_id = b.id)
                    THEN (SELECT COUNT(*) FROM audiobook_tracks at WHERE at.book_id = b.id)
                  ELSE NULL
                END AS chapter_count,
                rp.current_chapter,
                b.source_addon_id,
                b.source_item_id,
                b.isbn13
         FROM books b
         LEFT JOIN reading_progress rp
           ON rp.book_id = b.id
          AND rp.deleted_at IS NULL
         LEFT JOIN book_covers bc
           ON bc.book_id = b.id
          AND bc.deleted_at IS NULL
         LEFT JOIN (
            SELECT book_id, SUM(duration_seconds) AS total_duration_seconds
            FROM reading_sessions
            GROUP BY book_id
         ) rs
           ON rs.book_id = b.id
         LEFT JOIN book_reading_status brs
           ON brs.book_id = b.id
         WHERE b.deleted_at IS NULL
           AND b.hidden_at IS NULL
         ORDER BY b.updated_at DESC, b.id ASC",
    )?;

    let rows = statement.query_map([], |row| {
        let collection_ids_str: Option<String> = row.get(11)?;
        let collection_ids: Vec<i64> = collection_ids_str
            .map(|s| s.split(',').filter_map(|x| x.parse().ok()).collect())
            .unwrap_or_default();
        let source_addon_id = sql_text::text_opt(row, 24)?;
        let source_item_id = sql_text::text_opt(row, 25)?;
        let (source_url, estimated_read_minutes) =
            decode_web_article_meta(source_addon_id.as_deref(), source_item_id.as_deref());
        Ok(LibraryBookDto {
            id: row.get(0)?,
            // Same tolerance as `list_books`: the shelf must render even when a
            // legacy row stores bytes that are not valid UTF-8.
            title: sql_text::text(row, 1)?,
            author: sql_text::text(row, 2)?,
            format: row.get(3)?,
            current_page: row.get(4)?,
            total_pages: row.get(5)?,
            progress_percentage: row.get(6)?,
            cover_path: sql_text::text_opt(row, 7)?,
            minutes_read: row.get(8)?,
            updated_at: row.get(9)?,
            created_at: row.get(10)?,
            collection_ids,
            genre: sql_text::text_opt(row, 12)?,
            language: sql_text::text_opt(row, 13)?,
            publication_date: sql_text::text_opt(row, 14)?,
            cover_user_deleted: row.get(15)?,
            reading_status: sql_text::text_opt(row, 16)?,
            file_path: sql_text::text(row, 17)?,
            progress_updated_at: sql_text::text_opt(row, 18)?,
            description: sql_text::text_opt(row, 19)?,
            publisher: sql_text::text_opt(row, 20)?,
            tags: super::book_descriptive::parse_tags(&sql_text::text(row, 21)?),
            chapter_count: row.get(22)?,
            current_chapter: row.get(23)?,
            source_addon_id,
            source_item_id,
            isbn13: sql_text::text_opt(row, 26)?,
            source_url,
            estimated_read_minutes,
        })
    })?;

    let books = rows.collect::<Result<Vec<_>, _>>()?;
    Ok(books)
}
pub(super) fn existing_book_filenames_lowercase(
    repo: &LibraryRepository,
) -> AppResult<HashSet<String>> {
    let mut statement = repo.connection.prepare(
        "SELECT file_path
         FROM books
         WHERE deleted_at IS NULL",
    )?;

    let rows = statement.query_map([], |row| row.get::<_, String>(0))?;
    let mut names = HashSet::new();

    for file_path in rows {
        let file_path = file_path?;
        let file_name = Path::new(&file_path)
            .file_name()
            .and_then(|value| value.to_str())
            .map(|value| value.to_ascii_lowercase());
        if let Some(value) = file_name {
            names.insert(value);
        }
    }

    Ok(names)
}
pub(super) fn has_desktop_parity_schema(repo: &LibraryRepository) -> AppResult<bool> {
    const REQUIRED: [&str; 5] =
        ["app_settings", "book_covers", "reading_sessions", "book_text_chunks", "book_text_fts"];

    for table in REQUIRED {
        let exists: Option<i32> = repo
            .connection
            .query_row(
                "SELECT 1 FROM sqlite_master WHERE name = ?1 LIMIT 1",
                params![table],
                |row| row.get(0),
            )
            .optional()?;
        if exists.is_none() {
            return Ok(false);
        }
    }

    Ok(true)
}
#[cfg(test)]
mod tests {
    use super::*;
    use crate::repository::tests::{insert_book, new_repository};
    use chrono::Utc;

    #[test]
    fn delete_book_metadata_marks_cover_deleted_and_returns_path() {
        let mut repository = new_repository();
        insert_book(&repository, "book-cover-delete", "C:/library/book-cover-delete.epub");
        let now = Utc::now().to_rfc3339();

        repository
            .connection
            .execute(
                "INSERT INTO book_covers (id, book_id, storage_path, mime_type, width, height, byte_size, checksum, created_at, updated_at, deleted_at, version)
                 VALUES (?1, ?2, ?3, 'image/png', NULL, NULL, 10, NULL, ?4, ?4, NULL, 1)",
                params![
                    Uuid::new_v4().to_string(),
                    "book-cover-delete",
                    "C:/tmp/book-cover-delete.png",
                    now
                ],
            )
            .unwrap();

        let storage_path = repository.delete_book_metadata("book-cover-delete").unwrap();
        assert_eq!(storage_path.as_deref(), Some("C:/tmp/book-cover-delete.png"));

        let deleted_cover_rows: i64 = repository
            .connection
            .query_row(
                "SELECT COUNT(*) FROM book_covers WHERE book_id = ?1 AND deleted_at IS NOT NULL",
                params!["book-cover-delete"],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(deleted_cover_rows, 1);
    }

    /// The live defect. `books.title` held `Prisioneros de la geograf\xEDa` —
    /// a bare `0xED` where `0xC3 0xAD` belongs. SQLite applies no UTF-8
    /// validation, reports the value as BLOB, and `row.get::<_, String>` refused
    /// it, so EVERY book list query failed and the library would not open.
    ///
    /// The row must now come back readable, with the damaged byte surfaced as
    /// `U+FFFD`, and the healthy rows around it untouched.
    #[test]
    fn a_title_holding_invalid_utf8_does_not_break_the_book_lists() {
        let repository = new_repository();
        insert_book(&repository, "book-healthy", "C:/library/book-healthy.epub");

        let now = Utc::now().to_rfc3339();
        repository
            .connection
            .execute(
                "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version)
                 VALUES (?1, ?2, 'Tim Marshall', ?3, 'epub', 'local', 0, 0, ?4, ?4, 1)",
                params![
                    "book-damaged",
                    b"Prisioneros de la geograf\xeda" as &[u8],
                    "C:/library/book-damaged.epub",
                    now
                ],
            )
            .unwrap();

        let books = repository.list_books().expect("a damaged row must not fail the list");
        assert_eq!(books.len(), 2, "the healthy row must still be listed");

        let damaged = books.iter().find(|book| book.id == "book-damaged").expect("damaged row");
        assert_eq!(damaged.title, "Prisioneros de la geograf\u{FFFD}a");
        assert_eq!(damaged.author, "Tim Marshall");

        let shelf = repository.list_library_books().expect("the shelf must still load");
        assert_eq!(shelf.len(), 2, "the shelf must list both books");
    }

    #[test]
    fn list_library_books_scales_to_large_dataset() {
        let repository = new_repository();
        let now = Utc::now().to_rfc3339();

        for index in 0..1_000 {
            repository
                .connection
                .execute(
                    "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version)
                     VALUES (?1, ?2, 'Author', ?3, 'epub', 'local', 0, 100, ?4, ?4, 1)",
                    params![
                        format!("book-{index}"),
                        format!("Book {index}"),
                        format!("C:/library/book-{index}.epub"),
                        now
                    ],
                )
                .unwrap();
        }

        let rows = repository.list_library_books().unwrap();
        assert_eq!(rows.len(), 1_000);
    }

    /// The sync layer stores provenance and the frontend asks metadata addons
    /// about it, but the local path dropped all three columns in both the read
    /// and the write direction: `book.sourceItemId` was always `undefined` on
    /// the shelf and no addon could ever be asked about an owned book.
    #[test]
    fn provenance_round_trips_through_upsert_and_both_book_lists() {
        let repository = new_repository();
        let now = Utc::now().to_rfc3339();

        upsert_book(
            &repository,
            BookDto {
                id: "book-provenance".to_string(),
                title: "Pride and Prejudice".to_string(),
                author: "Jane Austen".to_string(),
                file_path: "C:/library/pride.epub".to_string(),
                format: "epub".to_string(),
                sync_status: "local".to_string(),
                current_page: 0,
                total_pages: 100,
                created_at: now.clone(),
                updated_at: now,
                genre: None,
                language: None,
                publication_date: None,
                source_addon_id: Some("org.example.gutendex".to_string()),
                source_item_id: Some("gutenberg:1342".to_string()),
                isbn13: Some("9780141439518".to_string()),
                source_url: None,
                estimated_read_minutes: None,
            },
        )
        .unwrap();

        let listed = list_books(&repository)
            .unwrap()
            .into_iter()
            .find(|book| book.id == "book-provenance")
            .expect("the upserted book must be listed");
        assert_eq!(listed.source_addon_id.as_deref(), Some("org.example.gutendex"));
        assert_eq!(listed.source_item_id.as_deref(), Some("gutenberg:1342"));
        assert_eq!(listed.isbn13.as_deref(), Some("9780141439518"));

        let shelf = list_library_books(&repository).unwrap();
        let shelf_book = shelf
            .iter()
            .find(|book| book.id == "book-provenance")
            .expect("the book must be on the shelf");
        assert_eq!(shelf_book.source_addon_id.as_deref(), Some("org.example.gutendex"));
        assert_eq!(shelf_book.source_item_id.as_deref(), Some("gutenberg:1342"));
        assert_eq!(shelf_book.isbn13.as_deref(), Some("9780141439518"));
    }

    /// A book imported from disk carries no provenance, and the shelf edit path
    /// (`handleSaveEditedBook`) upserts a title without any. Neither may invent
    /// a source, and the edit must not erase one the sync layer recorded.
    #[test]
    fn provenance_stays_null_for_disk_imports_and_survives_a_shelf_edit() {
        let repository = new_repository();
        insert_book(&repository, "book-local", "C:/library/book-local.epub");

        let listed = list_books(&repository).unwrap();
        assert_eq!(listed[0].source_addon_id, None);
        assert_eq!(listed[0].source_item_id, None);
        assert_eq!(listed[0].isbn13, None);

        let now = Utc::now().to_rfc3339();
        upsert_book(
            &repository,
            BookDto {
                id: "book-provenance".to_string(),
                title: "Pride and Prejudice".to_string(),
                author: "Jane Austen".to_string(),
                file_path: "C:/library/pride.epub".to_string(),
                format: "epub".to_string(),
                sync_status: "local".to_string(),
                current_page: 0,
                total_pages: 100,
                created_at: now.clone(),
                updated_at: now.clone(),
                genre: None,
                language: None,
                publication_date: None,
                source_addon_id: Some("org.example.gutendex".to_string()),
                source_item_id: Some("gutenberg:1342".to_string()),
                isbn13: Some("9780141439518".to_string()),
                source_url: None,
                estimated_read_minutes: None,
            },
        )
        .unwrap();

        upsert_book(
            &repository,
            BookDto {
                id: "book-provenance".to_string(),
                title: "Pride and Prejudice (edited)".to_string(),
                author: "Jane Austen".to_string(),
                file_path: "C:/library/pride.epub".to_string(),
                format: "epub".to_string(),
                sync_status: "local".to_string(),
                current_page: 10,
                total_pages: 100,
                created_at: now.clone(),
                updated_at: now,
                genre: None,
                language: None,
                publication_date: None,
                source_addon_id: None,
                source_item_id: None,
                isbn13: None,
                source_url: None,
                estimated_read_minutes: None,
            },
        )
        .unwrap();

        let edited = list_books(&repository)
            .unwrap()
            .into_iter()
            .find(|book| book.id == "book-provenance")
            .expect("the edited book must still be listed");
        assert_eq!(edited.title, "Pride and Prejudice (edited)");
        assert_eq!(
            edited.source_item_id.as_deref(),
            Some("gutenberg:1342"),
            "an edit that carries no provenance must not erase the recorded source"
        );
    }

    #[test]
    fn hide_book_from_library_is_idempotent_and_removes_from_library_views() {
        let repository = new_repository();
        insert_book(&repository, "book-visible", "C:/library/book-visible.epub");

        let initial_library_rows = repository.list_library_books().unwrap();
        assert_eq!(initial_library_rows.len(), 1);
        assert_eq!(initial_library_rows[0].id, "book-visible");

        repository.hide_book_from_library("book-visible").unwrap();
        repository.hide_book_from_library("book-visible").unwrap();

        let remaining_library_rows = repository.list_library_books().unwrap();
        assert!(remaining_library_rows.is_empty());

        let remaining_books = repository.list_books().unwrap();
        assert!(remaining_books.is_empty());

        let hidden_at: Option<String> = repository
            .connection
            .query_row(
                "SELECT hidden_at FROM books WHERE id = ?1",
                params!["book-visible"],
                |row| row.get(0),
            )
            .unwrap();
        assert!(hidden_at.is_some());
    }

    #[test]
    fn hide_book_from_library_returns_error_for_unknown_book() {
        let repository = new_repository();
        let result = repository.hide_book_from_library("missing-book-id");
        assert!(matches!(result, Err(AppError::InvalidInput(_))));
    }

    #[test]
    fn scan_folder_accepts_simple_formats_as_epub_and_detects_packaged_duplicates() {
        let repository = new_repository();
        insert_book(&repository, "book-existing", "C:/library/notes.epub");

        let dir = tempfile::tempdir().unwrap();
        for name in [
            "a.epub",
            "b.pdf",
            "notes.txt",
            "guide.md",
            "readme.markdown",
            "page.html",
            "old.htm",
            "skip.docx",
        ] {
            std::fs::write(dir.path().join(name), b"sample").unwrap();
        }

        let scan = scan_folder(&repository, dir.path().to_str().unwrap()).unwrap();
        assert_eq!(scan.skipped_unsupported_count, 1);
        assert_eq!(scan.files.len(), 7);

        let by_name: std::collections::HashMap<_, _> =
            scan.files.iter().map(|f| (f.file_name.as_str(), f)).collect();
        assert_eq!(by_name["a.epub"].format, "epub");
        assert_eq!(by_name["b.pdf"].format, "pdf");
        assert_eq!(by_name["notes.txt"].format, "epub");
        assert!(by_name["notes.txt"].is_duplicate);
        assert_eq!(by_name["guide.md"].format, "epub");
        assert!(!by_name["guide.md"].is_duplicate);
        assert_eq!(by_name["readme.markdown"].format, "epub");
        assert_eq!(by_name["page.html"].format, "epub");
        assert_eq!(by_name["old.htm"].format, "epub");
    }

    #[test]
    fn scan_folder_groups_mp3_tracks_into_one_audiobook_and_lists_m4b() {
        let repository = new_repository();
        let dir = tempfile::tempdir().unwrap();
        let book_dir = dir.path().join("My Audiobook");
        std::fs::create_dir_all(&book_dir).unwrap();
        for name in ["10.mp3", "02.mp3", "01.mp3"] {
            std::fs::write(book_dir.join(name), b"audio").unwrap();
        }
        std::fs::write(dir.path().join("Solo.m4b"), b"audio").unwrap();

        let scan = scan_folder(&repository, dir.path().to_str().unwrap()).unwrap();
        assert_eq!(scan.files.len(), 2);
        let folder = scan.files.iter().find(|file| file.file_name == "My Audiobook").unwrap();
        assert_eq!(folder.format, "audiobook");
        assert_eq!(folder.source_paths.len(), 3);
        let names: Vec<String> = folder
            .source_paths
            .iter()
            .map(|path| Path::new(path).file_name().unwrap().to_string_lossy().to_string())
            .collect();
        assert_eq!(names, vec!["01.mp3", "02.mp3", "10.mp3"]);
        let single = scan.files.iter().find(|file| file.file_name == "Solo.m4b").unwrap();
        assert_eq!(single.format, "audiobook");
        assert_eq!(single.source_paths, vec![dir.path().join("Solo.m4b").to_string_lossy()]);
    }

    #[test]
    fn imports_local_mp3_selection_with_ordered_tracks_and_copied_files() {
        let repository = new_repository();
        let source = tempfile::tempdir().unwrap();
        let book_dir = source.path().join("My Audiobook");
        std::fs::create_dir_all(&book_dir).unwrap();
        std::fs::write(book_dir.join("10.mp3"), b"ten").unwrap();
        std::fs::write(book_dir.join("02.mp3"), b"two").unwrap();
        std::fs::write(book_dir.join("01.mp3"), b"one").unwrap();
        let app_data = tempfile::tempdir().unwrap();
        let paths = vec![book_dir.join("10.mp3"), book_dir.join("02.mp3"), book_dir.join("01.mp3")];
        let input = BookImportInput {
            source_path: paths[0].to_string_lossy().to_string(),
            source_paths: paths.iter().map(|path| path.to_string_lossy().to_string()).collect(),
            title: None,
            author: Some("Tester".to_string()),
            format: "audiobook".to_string(),
            genre: None,
        };
        let now = Utc::now().to_rfc3339();
        let book =
            import_audiobook_book(&repository, app_data.path(), &input, &paths, &now).unwrap();
        assert_eq!(book.format, "audiobook");
        assert_eq!(book.title, "My Audiobook");
        assert_eq!(book.author, "Tester");
        assert!(Path::new(&book.file_path).parent().unwrap().ends_with("audiobooks"));
        assert!(Path::new(&book.file_path).exists());
        let tracks = repository.get_audiobook_tracks(&book.id).unwrap();
        assert_eq!(tracks.len(), 3);
        assert_eq!(tracks.iter().map(|track| track.track_index).collect::<Vec<_>>(), vec![0, 1, 2]);
        assert_eq!(
            tracks.iter().map(|track| track.title.as_str()).collect::<Vec<_>>(),
            vec!["01", "02", "10"]
        );
        for track in &tracks {
            assert!(track.local_path.ends_with(".mp3"));
            assert!(Path::new(&track.local_path).exists());
            assert!(track.byte_size > 0);
            assert!(track.remote_url.is_none());
        }
    }

    #[test]
    fn imports_single_m4b_as_one_audiobook_track() {
        let repository = new_repository();
        let source = tempfile::tempdir().unwrap();
        let m4b_path = source.path().join("Dune.m4b");
        std::fs::write(&m4b_path, b"m4b-bytes").unwrap();
        let app_data = tempfile::tempdir().unwrap();
        let input = BookImportInput {
            source_path: m4b_path.to_string_lossy().to_string(),
            source_paths: vec![m4b_path.to_string_lossy().to_string()],
            title: None,
            author: None,
            format: "audiobook".to_string(),
            genre: None,
        };
        let now = Utc::now().to_rfc3339();
        let book =
            import_audiobook_book(&repository, app_data.path(), &input, &[m4b_path.clone()], &now)
                .unwrap();
        assert_eq!(book.format, "audiobook");
        assert_eq!(book.title, "Dune");
        let tracks = repository.get_audiobook_tracks(&book.id).unwrap();
        assert_eq!(tracks.len(), 1);
        assert!(tracks[0].local_path.ends_with(".m4b"));
        assert!(Path::new(&tracks[0].local_path).exists());
        assert_eq!(tracks[0].title, "Dune");
        assert_eq!(tracks[0].start_ms, 0);
    }

    #[test]
    fn imports_m4b_with_embedded_nero_chapters_as_ordered_tracks() {
        fn mp4_box(fourcc: &[u8; 4], payload: &[u8]) -> Vec<u8> {
            let mut out = ((8 + payload.len()) as u32).to_be_bytes().to_vec();
            out.extend_from_slice(fourcc);
            out.extend_from_slice(payload);
            out
        }

        let mut mvhd = vec![0u8; 20];
        mvhd[12..16].copy_from_slice(&1_000u32.to_be_bytes());
        mvhd[16..20].copy_from_slice(&240_000u32.to_be_bytes());

        let mut chpl = vec![1u8, 0, 0, 0, 0, 0, 0, 0, 2];
        for (start_ms, title) in [(0u64, "Prologue"), (90_000u64, "Chapter 1")] {
            chpl.extend_from_slice(&(start_ms * 10_000).to_be_bytes());
            chpl.push(title.len() as u8);
            chpl.extend_from_slice(title.as_bytes());
        }
        let mut moov_payload = mp4_box(b"mvhd", &mvhd);
        moov_payload.extend_from_slice(&mp4_box(b"udta", &mp4_box(b"chpl", &chpl)));
        let mut m4b_bytes = mp4_box(b"ftyp", b"M4B \x00\x00\x00\x00M4B isom");
        m4b_bytes.extend_from_slice(&mp4_box(b"moov", &moov_payload));

        let repository = new_repository();
        let source = tempfile::tempdir().unwrap();
        let m4b_path = source.path().join("Foundation.m4b");
        std::fs::write(&m4b_path, &m4b_bytes).unwrap();
        let app_data = tempfile::tempdir().unwrap();
        let input = BookImportInput {
            source_path: m4b_path.to_string_lossy().to_string(),
            source_paths: vec![m4b_path.to_string_lossy().to_string()],
            title: None,
            author: None,
            format: "audiobook".to_string(),
            genre: None,
        };
        let now = Utc::now().to_rfc3339();
        let book =
            import_audiobook_book(&repository, app_data.path(), &input, &[m4b_path], &now).unwrap();
        let tracks = repository.get_audiobook_tracks(&book.id).unwrap();
        assert_eq!(tracks.len(), 2);
        assert_eq!(tracks[0].title, "Prologue");
        assert_eq!(tracks[0].start_ms, 0);
        assert_eq!(tracks[0].duration_ms, 90_000);
        assert!(tracks[0].byte_size > 0);
        assert_eq!(tracks[1].title, "Chapter 1");
        assert_eq!(tracks[1].start_ms, 90_000);
        assert_eq!(tracks[1].duration_ms, 150_000);
        assert_eq!(tracks[1].byte_size, 0);
        assert_eq!(tracks[0].local_path, tracks[1].local_path);
    }

    #[test]
    fn scan_folder_and_import_accept_extended_audio_formats() {
        let repository = new_repository();
        let source = tempfile::tempdir().unwrap();
        let audio_dir = source.path().join("MultiFormat Book");
        std::fs::create_dir_all(&audio_dir).unwrap();
        for name in ["01.m4a", "02.opus", "03.ogg", "04.flac", "05.aac"] {
            std::fs::write(audio_dir.join(name), b"audio-bytes").unwrap();
        }

        let scan = scan_folder(&repository, source.path().to_str().unwrap()).unwrap();
        assert_eq!(scan.files.len(), 1);
        assert_eq!(scan.files[0].format, "audiobook");
        assert_eq!(scan.files[0].source_paths.len(), 5);

        let paths: Vec<PathBuf> = scan.files[0].source_paths.iter().map(PathBuf::from).collect();
        let app_data = tempfile::tempdir().unwrap();
        let input = BookImportInput {
            source_path: audio_dir.to_string_lossy().to_string(),
            source_paths: scan.files[0].source_paths.clone(),
            title: None,
            author: None,
            format: "audiobook".to_string(),
            genre: None,
        };
        let now = Utc::now().to_rfc3339();
        let book =
            import_audiobook_book(&repository, app_data.path(), &input, &paths, &now).unwrap();
        assert_eq!(book.title, "MultiFormat Book");
        let tracks = repository.get_audiobook_tracks(&book.id).unwrap();
        assert_eq!(tracks.len(), 5);
        assert!(tracks[0].local_path.ends_with(".m4a"));
        assert!(tracks[1].local_path.ends_with(".opus"));
        assert!(tracks[2].local_path.ends_with(".ogg"));
        assert!(tracks[3].local_path.ends_with(".flac"));
        assert!(tracks[4].local_path.ends_with(".aac"));
    }

    #[test]
    fn imports_multi_mp3_using_album_track_titles_duration_metadata_and_embedded_or_folder_cover() {
        use lofty::config::WriteOptions;
        use lofty::picture::{MimeType, Picture, PictureType};
        use lofty::prelude::{Accessor, ItemKey};
        use lofty::tag::{Tag, TagExt, TagType};

        let mp3_frame = {
            let mut frame = vec![0u8; 417];
            frame[0] = 0xFF;
            frame[1] = 0xFB;
            frame[2] = 0x90;
            frame[3] = 0x00;
            frame
        };
        let mut raw_audio = Vec::new();
        for _ in 0..4 {
            raw_audio.extend_from_slice(&mp3_frame);
        }

        // Case 1: Embedded cover + full ID3v2 metadata across 2 MP3 files
        let source = tempfile::tempdir().unwrap();
        let book_dir = source.path().join("Folder Name Fallback");
        std::fs::create_dir_all(&book_dir).unwrap();
        let p1 = book_dir.join("01.mp3");
        let p2 = book_dir.join("02.mp3");
        std::fs::write(&p1, &raw_audio).unwrap();
        std::fs::write(&p2, &raw_audio).unwrap();

        let png_cover = vec![0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 9, 8, 7, 6];
        let mut tag1 = Tag::new(TagType::Id3v2);
        tag1.set_album("El Hobbit".to_string());
        tag1.set_title("Una Tertulia Inesperada".to_string());
        tag1.set_artist("J. R. R. Tolkien".to_string());
        tag1.set_comment("Viaje a la Montaña Solitaria".to_string());
        tag1.set_year(1937);
        tag1.insert_text(ItemKey::Language, "es".to_string());
        tag1.push_picture(Picture::new_unchecked(
            PictureType::CoverFront,
            Some(MimeType::Png),
            None,
            png_cover.clone(),
        ));
        tag1.save_to_path(&p1, WriteOptions::default()).unwrap();

        let mut tag2 = Tag::new(TagType::Id3v2);
        tag2.set_album("El Hobbit".to_string());
        tag2.set_title("Carnero Asado".to_string());
        tag2.save_to_path(&p2, WriteOptions::default()).unwrap();

        let repository = new_repository();
        let app_data = tempfile::tempdir().unwrap();
        let paths = vec![p1.clone(), p2.clone()];
        let input = BookImportInput {
            source_path: book_dir.to_string_lossy().to_string(),
            source_paths: paths.iter().map(|p| p.to_string_lossy().to_string()).collect(),
            title: None,
            author: None,
            format: "audiobook".to_string(),
            genre: None,
        };
        let now = Utc::now().to_rfc3339();
        let book =
            import_audiobook_book(&repository, app_data.path(), &input, &paths, &now).unwrap();

        assert_eq!(book.title, "El Hobbit");
        assert_eq!(book.author, "J. R. R. Tolkien");
        assert_eq!(book.language.as_deref(), Some("es"));
        assert_eq!(book.publication_date.as_deref(), Some("1937"));

        let shelf = list_library_books(&repository).unwrap();
        let shelf_book = shelf.iter().find(|b| b.id == book.id).unwrap();
        assert_eq!(shelf_book.description.as_deref(), Some("Viaje a la Montaña Solitaria"));
        let cover_path = shelf_book.cover_path.as_deref().expect("embedded cover must be saved");
        assert!(Path::new(cover_path).exists());
        assert_eq!(std::fs::read(cover_path).unwrap(), png_cover);

        let tracks = repository.get_audiobook_tracks(&book.id).unwrap();
        assert_eq!(tracks.len(), 2);
        assert_eq!(tracks[0].title, "Una Tertulia Inesperada");
        assert_eq!(tracks[1].title, "Carnero Asado");
        assert!(tracks[0].duration_ms > 0);
        assert!(tracks[1].duration_ms > 0);

        // Case 2: No embedded cover -> picks up parent folder cover (case-insensitive Cover.JPG)
        let folder2 = source.path().join("Sin Portada Embebida");
        std::fs::create_dir_all(&folder2).unwrap();
        let f2_p1 = folder2.join("01.mp3");
        std::fs::write(&f2_p1, &raw_audio).unwrap();
        let folder_cover_bytes = vec![0xFF, 0xD8, 0xFF, 0xE0, 1, 2, 3, 4];
        std::fs::write(folder2.join("Cover.JPG"), &folder_cover_bytes).unwrap();

        let input2 = BookImportInput {
            source_path: f2_p1.to_string_lossy().to_string(),
            source_paths: vec![f2_p1.to_string_lossy().to_string()],
            title: None,
            author: None,
            format: "audiobook".to_string(),
            genre: None,
        };
        let book2 =
            import_audiobook_book(&repository, app_data.path(), &input2, &[f2_p1], &now).unwrap();
        let shelf2 = list_library_books(&repository).unwrap();
        let shelf_book2 = shelf2.iter().find(|b| b.id == book2.id).unwrap();
        let folder_cover_saved =
            shelf_book2.cover_path.as_deref().expect("folder cover must be saved");
        assert!(Path::new(folder_cover_saved).exists());
        assert_eq!(std::fs::read(folder_cover_saved).unwrap(), folder_cover_bytes);
    }
}
