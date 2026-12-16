//! Collection commands.
//!
//! Errors are `CommandError`: the JSON `{code, message, recoverable}` text the
//! frontend's `parseCommandError` already parses. The repository layer already
//! classifies these (`InvalidInput`, `NotFound`), so no `format!("{}", e)` step
//! stands between the category and the DTO any more.

use super::{lock_repository, CommandError};
use crate::models::{BookCollectionInput, CollectionDto, CreateCollectionInput};
use crate::repository::collections::{
    self, CollectionMembershipDto, RemoteCollection, RemoteCollectionBook,
};
use crate::state::AppState;
use tauri::State;

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn createCollection(
    state: State<'_, AppState>,
    payload: CreateCollectionInput,
) -> Result<CollectionDto, CommandError> {
    let repository = lock_repository(&state)?;
    repository
        .create_collection(&payload.name, payload.color.as_deref())
        .map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn deleteCollection(
    state: State<'_, AppState>,
    id: i64,
    updated_at: Option<String>,
) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    repository.delete_collection(id, updated_at.as_deref()).map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn updateCollection(
    state: State<'_, AppState>,
    id: i64,
    name: String,
    color: Option<String>,
    updated_at: Option<String>,
) -> Result<CollectionDto, CommandError> {
    let repository = lock_repository(&state)?;
    collections::update_collection(&repository, id, &name, color.as_deref(), updated_at.as_deref())
        .map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn applyRemoteCollections(
    state: State<'_, AppState>,
    collections: Vec<RemoteCollection>,
    memberships: Vec<RemoteCollectionBook>,
) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    collections::apply_remote_collections(&repository, &collections, &memberships)
        .map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn listCollectionMemberships(
    state: State<'_, AppState>,
) -> Result<Vec<CollectionMembershipDto>, CommandError> {
    let repository = lock_repository(&state)?;
    collections::list_collection_memberships(&repository).map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn listCollections(state: State<'_, AppState>) -> Result<Vec<CollectionDto>, CommandError> {
    let repository = lock_repository(&state)?;
    repository.list_collections().map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn addBookToCollection(
    state: State<'_, AppState>,
    payload: BookCollectionInput,
) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    repository
        .add_book_to_collection(
            &payload.book_id,
            payload.collection_id,
            payload.updated_at.as_deref(),
        )
        .map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn removeBookFromCollection(
    state: State<'_, AppState>,
    payload: BookCollectionInput,
) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    repository
        .remove_book_from_collection(
            &payload.book_id,
            payload.collection_id,
            payload.updated_at.as_deref(),
        )
        .map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn getBookCollections(
    state: State<'_, AppState>,
    book_id: String,
) -> Result<Vec<CollectionDto>, CommandError> {
    let repository = lock_repository(&state)?;
    repository.get_book_collections(&book_id).map_err(CommandError::from)
}
