use super::{lock_repository, CommandError};
use crate::repository::book_descriptive::{
    self, DescriptiveBackfillBatch, DescriptiveMetadataInput, RemoteBookMetadata,
};
use crate::state::AppState;
use tauri::State;

const MAX_BACKFILL_BATCH: usize = 25;

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn updateBookDescriptiveMetadata(
    state: State<'_, AppState>,
    book_id: String,
    input: DescriptiveMetadataInput,
) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    book_descriptive::update_descriptive_metadata(&repository, &book_id, &input)
        .map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn applyRemoteBookMetadata(
    state: State<'_, AppState>,
    rows: Vec<RemoteBookMetadata>,
) -> Result<usize, CommandError> {
    let repository = lock_repository(&state)?;
    book_descriptive::apply_remote_book_metadata(&repository, &rows).map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn backfillBookDescriptiveMetadata(
    state: State<'_, AppState>,
    after_id: Option<String>,
    limit: Option<usize>,
) -> Result<DescriptiveBackfillBatch, CommandError> {
    let repository = lock_repository(&state)?;
    let limit = limit.unwrap_or(10).clamp(1, MAX_BACKFILL_BATCH);
    book_descriptive::backfill_descriptive_batch(&repository, after_id.as_deref(), limit)
        .map_err(CommandError::from)
}
