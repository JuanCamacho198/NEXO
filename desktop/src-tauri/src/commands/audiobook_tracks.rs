use super::{lock_repository, CommandError};
use crate::models::{AudiobookTrackDto, AudiobookTrackInput};
use crate::state::AppState;
use tauri::State;

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn saveAudiobookTracks(
    state: State<'_, AppState>,
    book_id: String,
    tracks: Vec<AudiobookTrackInput>,
) -> Result<(), CommandError> {
    let mut repository = lock_repository(&state)?;
    repository.save_audiobook_tracks(&book_id, tracks).map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn getAudiobookTracks(
    state: State<'_, AppState>,
    book_id: String,
) -> Result<Vec<AudiobookTrackDto>, CommandError> {
    let repository = lock_repository(&state)?;
    repository.get_audiobook_tracks(&book_id).map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn deleteAudiobookTracks(
    state: State<'_, AppState>,
    book_id: String,
) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    repository.delete_audiobook_tracks(&book_id).map_err(CommandError::from)
}
