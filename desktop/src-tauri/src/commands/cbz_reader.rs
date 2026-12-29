//! IPC commands for on-demand CBZ comic / manga reading.

use std::sync::Arc;

use tauri::{AppHandle, State};

use crate::commands::confine::resolve_within_app_data;
use crate::error::AppError;
use crate::services::cbz_reader::{inspect_cbz_path, read_cbz_page_from_index, CbzOpenResult};
use crate::state::AppState;

use super::CommandError;

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn openCbz(
    app: AppHandle,
    state: State<'_, AppState>,
    book_id: String,
    file_path: String,
) -> Result<CbzOpenResult, CommandError> {
    let trimmed_id = book_id.trim().to_string();
    if trimmed_id.is_empty() {
        return Err(CommandError::from(AppError::MissingBookId));
    }
    let resolved_path = resolve_within_app_data(&app, &file_path).map_err(CommandError::from)?;
    let cache = state.cbz_cache.clone();

    tauri::async_runtime::spawn_blocking(move || -> Result<CbzOpenResult, CommandError> {
        let index = Arc::new(inspect_cbz_path(&resolved_path).map_err(CommandError::from)?);
        let result = index.to_open_result(&trimmed_id);
        cache.insert(trimmed_id, index);
        Ok(result)
    })
    .await
    .map_err(|err| CommandError::internal(format!("Failed to join openCbz task: {err}")))?
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn getCbzPage(
    app: AppHandle,
    state: State<'_, AppState>,
    book_id: String,
    page_index: usize,
    file_path: Option<String>,
) -> Result<tauri::ipc::Response, CommandError> {
    let trimmed_id = book_id.trim().to_string();
    if trimmed_id.is_empty() {
        return Err(CommandError::from(AppError::MissingBookId));
    }

    let cached = state.cbz_cache.get(&trimmed_id);
    let resolved_fallback = match (&cached, file_path) {
        (None, Some(path)) => {
            Some(resolve_within_app_data(&app, &path).map_err(CommandError::from)?)
        }
        _ => None,
    };
    let cache = state.cbz_cache.clone();

    let bytes = tauri::async_runtime::spawn_blocking(move || -> Result<Vec<u8>, CommandError> {
        let index = match cached {
            Some(idx) => idx,
            None => {
                let path = resolved_fallback.ok_or_else(|| {
                    CommandError::from(AppError::NotFound(format!(
                        "CBZ archive not open for book {trimmed_id}"
                    )))
                })?;
                let idx = Arc::new(inspect_cbz_path(&path).map_err(CommandError::from)?);
                cache.insert(trimmed_id, idx.clone());
                idx
            }
        };
        let (bytes, _mime) =
            read_cbz_page_from_index(&index, page_index).map_err(CommandError::from)?;
        Ok(bytes)
    })
    .await
    .map_err(|err| CommandError::internal(format!("Failed to join getCbzPage task: {err}")))??;

    Ok(tauri::ipc::Response::new(bytes))
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn closeCbz(state: State<'_, AppState>, book_id: String) -> Result<(), CommandError> {
    state.cbz_cache.remove(book_id.trim());
    Ok(())
}
