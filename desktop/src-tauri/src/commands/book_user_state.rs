use super::{lock_repository, CommandError};
use crate::repository::book_user_state::{self, BookUserStateDto, RemoteBookUserState};
use crate::state::AppState;
use tauri::State;

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn setBookRating(
    state: State<'_, AppState>,
    book_id: String,
    rating: Option<i64>,
    updated_at: Option<String>,
) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    book_user_state::set_rating(&repository, &book_id, rating, updated_at.as_deref())
        .map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn setBookStatus(
    state: State<'_, AppState>,
    book_id: String,
    status: Option<String>,
    updated_at: Option<String>,
) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    book_user_state::set_reading_status_stamped(
        &repository,
        &book_id,
        status.as_deref(),
        updated_at.as_deref(),
    )
    .map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn setBookFavorite(
    state: State<'_, AppState>,
    book_id: String,
    favorite: bool,
    updated_at: Option<String>,
) -> Result<(), CommandError> {
    let repository = lock_repository(&state)?;
    book_user_state::set_favorite(&repository, &book_id, favorite, updated_at.as_deref())
        .map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn getBookUserState(
    state: State<'_, AppState>,
    book_id: String,
) -> Result<Option<BookUserStateDto>, CommandError> {
    let repository = lock_repository(&state)?;
    book_user_state::get_book_user_state(&repository, &book_id).map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn listStampedBookUserStates(
    state: State<'_, AppState>,
) -> Result<Vec<BookUserStateDto>, CommandError> {
    let repository = lock_repository(&state)?;
    book_user_state::list_stamped_book_user_states(&repository).map_err(CommandError::from)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn applyRemoteBookUserStates(
    state: State<'_, AppState>,
    rows: Vec<RemoteBookUserState>,
) -> Result<usize, CommandError> {
    let repository = lock_repository(&state)?;
    book_user_state::apply_remote_book_user_states(&repository, &rows).map_err(CommandError::from)
}
