//! Tauri command for saving a public HTTPS web article (as EPUB 3) or direct `.pdf` URL.

use std::path::PathBuf;

use serde::Deserialize;
use tauri::Manager;
use uuid::Uuid;

use super::{lock_repository, CommandError};
use crate::filename::sanitize_title_for_filename;
use crate::models::{BookDto, BookFormat};
use crate::services::book_metadata::extract_local_book_metadata;
use crate::services::epub_packager::package_web_article_to_epub;
use crate::services::web_article::{fetch_and_extract_web_resource, FetchedWebResource};
use crate::state::AppState;

fn default_include_images() -> bool {
    true
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImportWebArticleInput {
    pub url: String,
    #[serde(default = "default_include_images")]
    pub include_images: bool,
}

fn build_article_file_path(books_dir: &std::path::Path, title: &str, ext: &str) -> PathBuf {
    let sanitized = sanitize_title_for_filename(title);
    let stem = if sanitized.is_empty() { "web-article".to_string() } else { sanitized };
    let candidate = books_dir.join(format!("{stem}.{ext}"));
    if candidate.exists() {
        books_dir.join(format!("{stem}_{}.{ext}", Uuid::new_v4()))
    } else {
        candidate
    }
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn importWebArticle(
    app: tauri::AppHandle,
    state: tauri::State<'_, AppState>,
    input: ImportWebArticleInput,
) -> Result<BookDto, CommandError> {
    // 1. Network fetch + Readability/JSON-LD/AMP extraction (or direct PDF fetch)
    //    runs strictly outside the repository mutex.
    let fetched = fetch_and_extract_web_resource(&input.url, input.include_images)
        .await
        .map_err(|err| CommandError::coded(&err.code, err.message))?;

    let app_data_dir = app
        .path()
        .app_data_dir()
        .map_err(|err| CommandError::internal(format!("Failed to resolve app data dir: {err}")))?;
    let books_dir = crate::layout::resolved_books_dir(&app_data_dir);

    match fetched {
        FetchedWebResource::Article { input: article, estimated_read_minutes, .. } => {
            // 2. Package to EPUB 3 inside the resolved books directory via atomic write.
            let article_for_pack = (*article).clone();
            let (dest_path, packaged) = tauri::async_runtime::spawn_blocking(move || {
                std::fs::create_dir_all(&books_dir)?;
                let dest = build_article_file_path(&books_dir, &article_for_pack.title, "epub");
                let temp = dest.with_extension("epub.part");
                let pack_res = package_web_article_to_epub(&article_for_pack, &temp);
                match pack_res {
                    Ok(packaged) => {
                        if let Err(err) = std::fs::rename(&temp, &dest) {
                            let _ = std::fs::remove_file(&temp);
                            return Err(crate::error::AppError::Io(err));
                        }
                        Ok((dest, packaged))
                    }
                    Err(err) => {
                        let _ = std::fs::remove_file(&temp);
                        Err(err)
                    }
                }
            })
            .await
            .map_err(|err| CommandError::internal(format!("Article packaging task failed: {err}")))?
            .map_err(CommandError::from)?;

            // 3. Register the book row + descriptive metadata + cover in SQLite.
            //    If DB registration fails, remove the orphaned EPUB file.
            let repository = lock_repository(&state)?;
            match repository.register_web_article_book(
                &app,
                &dest_path,
                BookFormat::Epub,
                &packaged.metadata.title,
                packaged.metadata.author.as_deref(),
                Some(packaged.metadata.language.as_str()),
                packaged.metadata.description.as_deref(),
                article.site_name.as_deref(),
                article.published_time.as_deref(),
                &article.source_url,
                estimated_read_minutes,
                0,
            ) {
                Ok(book) => Ok(book),
                Err(err) => {
                    let _ = std::fs::remove_file(&dest_path);
                    Err(CommandError::from(err))
                }
            }
        }
        FetchedWebResource::Pdf(pdf) => {
            // 2. Write the validated PDF atomically into books/ and inspect local PDF metadata.
            let pdf_title = pdf.title.clone();
            let pdf_bytes = pdf.bytes;
            let (dest_path, local_meta, total_pages) =
                tauri::async_runtime::spawn_blocking(move || {
                    std::fs::create_dir_all(&books_dir)?;
                    let dest = build_article_file_path(&books_dir, &pdf_title, "pdf");
                    let temp = dest.with_extension("pdf.part");
                    if let Err(err) = std::fs::write(&temp, &pdf_bytes) {
                        let _ = std::fs::remove_file(&temp);
                        return Err(crate::error::AppError::Io(err));
                    }
                    if let Err(err) = std::fs::rename(&temp, &dest) {
                        let _ = std::fs::remove_file(&temp);
                        return Err(crate::error::AppError::Io(err));
                    }
                    let file_name = dest.file_name().and_then(|n| n.to_str());
                    let local_meta = extract_local_book_metadata(&dest, file_name);
                    let total_pages = lopdf::Document::load(&dest)
                        .map(|doc| doc.get_pages().len() as i32)
                        .unwrap_or(0);
                    Ok::<_, crate::error::AppError>((dest, local_meta, total_pages))
                })
                .await
                .map_err(|err| CommandError::internal(format!("PDF save task failed: {err}")))?
                .map_err(CommandError::from)?;

            let resolved_title = local_meta.title.unwrap_or(pdf.title);
            let estimated_read_minutes = if total_pages > 0 {
                Some(((total_pages as f64) * 1.5).ceil() as i32)
            } else {
                None
            };
            let publisher = local_meta.publisher.or(pdf.site_name);

            // 3. Register the PDF row in SQLite with web-article provenance.
            let repository = lock_repository(&state)?;
            match repository.register_web_article_book(
                &app,
                &dest_path,
                BookFormat::Pdf,
                &resolved_title,
                local_meta.author.as_deref(),
                local_meta.language.as_deref(),
                local_meta.description.as_deref(),
                publisher.as_deref(),
                local_meta.publication_date.as_deref(),
                &pdf.source_url,
                estimated_read_minutes,
                total_pages,
            ) {
                Ok(book) => Ok(book),
                Err(err) => {
                    let _ = std::fs::remove_file(&dest_path);
                    Err(CommandError::from(err))
                }
            }
        }
    }
}
