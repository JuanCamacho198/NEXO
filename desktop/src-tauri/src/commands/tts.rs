//! Tauri IPC commands for Read Aloud voice pack management & neural synthesis.

use tauri::{AppHandle, Emitter, State};

use crate::services::tts_models::{TtsStorageUsageDto, VoicePackDto, TTS_DOWNLOAD_PROGRESS_EVENT};
use crate::services::tts_runtime::{SynthesizedAudioDto, TtsRuntimeStatusDto};
use crate::state::AppState;

use super::CommandError;

#[tauri::command]
pub fn tts_list_voice_packs(state: State<'_, AppState>) -> Result<Vec<VoicePackDto>, CommandError> {
    Ok(state.tts_models.list_voice_packs(&state.app_data_dir))
}

#[tauri::command]
pub async fn tts_download_voice_pack(
    app: AppHandle,
    state: State<'_, AppState>,
    pack_id: String,
) -> Result<VoicePackDto, CommandError> {
    let app_data_dir = state.app_data_dir.clone();
    state
        .tts_models
        .download_voice_pack_with_runtime(
            &app_data_dir,
            &pack_id,
            Some(&state.tts_runtime),
            |event| {
                let _ = app.emit(TTS_DOWNLOAD_PROGRESS_EVENT, event);
            },
        )
        .await
        .map_err(|err| CommandError::coded(err.code(), err.to_string()))
}

#[tauri::command]
pub fn tts_cancel_voice_download(
    state: State<'_, AppState>,
    pack_id: String,
) -> Result<bool, CommandError> {
    Ok(state.tts_models.cancel_download(&pack_id))
}

#[tauri::command]
pub fn tts_delete_voice_pack(
    state: State<'_, AppState>,
    pack_id: String,
) -> Result<u64, CommandError> {
    // Release any cached ONNX engine handle before removing files on disk.
    state.tts_runtime.invalidate_pack(&pack_id);
    state
        .tts_models
        .delete_voice_pack(&state.app_data_dir, &pack_id)
        .map_err(|err| CommandError::coded(err.code(), err.to_string()))
}

#[tauri::command]
pub fn tts_get_storage_usage(
    state: State<'_, AppState>,
) -> Result<TtsStorageUsageDto, CommandError> {
    Ok(state.tts_models.get_storage_usage(&state.app_data_dir))
}

#[tauri::command]
pub fn tts_runtime_status(state: State<'_, AppState>) -> Result<TtsRuntimeStatusDto, CommandError> {
    Ok(state.tts_runtime.runtime_status(&state.app_data_dir))
}

#[tauri::command]
pub async fn tts_ensure_runtime(
    state: State<'_, AppState>,
) -> Result<TtsRuntimeStatusDto, CommandError> {
    let app_data_dir = state.app_data_dir.clone();
    state
        .tts_runtime
        .ensure_runtime(&app_data_dir)
        .await
        .map_err(|err| CommandError::coded(err.code(), err.to_string()))
}

#[tauri::command]
pub async fn tts_synthesize_sentence(
    state: State<'_, AppState>,
    pack_id: String,
    speaker_index: i32,
    text: String,
    speed: f32,
) -> Result<SynthesizedAudioDto, CommandError> {
    let app_data_dir = state.app_data_dir.clone();
    state
        .tts_runtime
        .synthesize_sentence(app_data_dir, pack_id, speaker_index, text, speed)
        .await
        .map_err(|err| CommandError::coded(err.code(), err.to_string()))
}
