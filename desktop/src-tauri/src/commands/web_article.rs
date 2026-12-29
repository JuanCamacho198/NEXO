//! Tauri command for saving a public HTTPS web article as an offline EPUB 3 book.

use std::path::PathBuf;

use serde::Deserialize;
use tauri::Manager;
use uuid::Uuid;

use super::{lock_repository, CommandError};
use crate::filename::sanitize_title_for_filename;
use crate::models::BookDto;
use crate::services::epub_packager::package_web_article_to_epub;
use crate::services::web_article::fetch_and_extract_web_article;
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

fn build_article_epub_path(books_dir: &std::path::Path, title: &str) -> PathBuf {
    let sanitized = sanitize_title_for_filename(title);
    let stem = if sanitized.is_empty() { "web-article".to_string() } else { sanitized };
    let candidate = books_dir.join(format!("{stem}.epub"));
    if candidate.exists() {
        books_dir.join(format!("{stem}_{}.epub", Uuid::new_v4()))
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
    // 1. Network fetch + Readability extraction + optional bounded image download
    //    runs strictly outside the repository mutex.
    let article = fetch_and_extract_web_article(&input.url, input.include_images)
        .await
        .map_err(|err| CommandError::coded(&err.code, err.message))?;

    // 2. Package to EPUB 3 inside the resolved books directory via atomic write.
    let app_data_dir = app
        .path()
        .app_data_dir()
        .map_err(|err| CommandError::internal(format!("Failed to resolve app data dir: {err}")))?;
    let books_dir = crate::layout::resolved_books_dir(&app_data_dir);

    let article_for_pack = article.clone();
    let (dest_path, packaged) = tauri::async_runtime::spawn_blocking(move || {
        std::fs::create_dir_all(&books_dir)?;
        let dest = build_article_epub_path(&books_dir, &article_for_pack.title);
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
        &packaged.metadata.title,
        packaged.metadata.author.as_deref(),
        Some(packaged.metadata.language.as_str()),
        packaged.metadata.description.as_deref(),
        article.site_name.as_deref(),
        article.published_time.as_deref(),
    ) {
        Ok(book) => Ok(book),
        Err(err) => {
            let _ = std::fs::remove_file(&dest_path);
            Err(CommandError::from(err))
        }
    }
}
