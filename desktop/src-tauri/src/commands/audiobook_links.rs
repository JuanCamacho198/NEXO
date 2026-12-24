use super::{lock_repository, CommandError};
use crate::state::AppState;
use tauri::State;

#[tauri::command(rename_all = "camelCase")]
pub fn link_audiobook_to_epub(
    state: State<'_, AppState>,
    audiobook_id: String,
    epub_book_id: String,
) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    repository.link_audiobook_to_epub(&audiobook_id, &epub_book_id).map_err(CommandError::from)
}

#[tauri::command(rename_all = "camelCase")]
pub fn unlink_audiobook_epub(
    state: State<'_, AppState>,
    audiobook_id: String,
) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    repository.unlink_audiobook_epub(&audiobook_id).map_err(CommandError::from)
}

#[tauri::command(rename_all = "camelCase")]
pub fn get_linked_epub_for_audiobook(
    state: State<'_, AppState>,
    audiobook_id: String,
) -> Result<Option<String>, CommandError> {
    let repository = lock_repository(&state)?;
    repository.get_linked_epub_for_audiobook(&audiobook_id).map_err(CommandError::from)
}

#[tauri::command(rename_all = "camelCase")]
pub fn get_linked_audiobook_for_epub(
    state: State<'_, AppState>,
    epub_book_id: String,
) -> Result<Option<String>, CommandError> {
    let repository = lock_repository(&state)?;
    repository.get_linked_audiobook_for_epub(&epub_book_id).map_err(CommandError::from)
}
