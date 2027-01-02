import { listen, type UnlistenFn } from '@tauri-apps/api/event';
import { invoke } from '$lib/shared/api/invokeWrapper';
import { parseCommandError } from '$lib/shared/api/tauriClient';
import type {
  TranscribeAudiobookChapterInput,
  TranscriptionDownloadProgress,
  TranscriptionModelInfo,
  TranscriptionRuntimeProgress,
  TranscriptionRuntimeStatus,
} from '$lib/shared/types';

export const AUDIOBOOK_TRANSCRIPTION_PROGRESS_EVENT = 'audiobook-transcription-progress';
export const AUDIOBOOK_TRANSCRIPTION_RUNTIME_PROGRESS_EVENT =
  'audiobook-transcription-runtime-progress';

export async function listTranscriptionModels(): Promise<TranscriptionModelInfo[]> {
  return invoke<TranscriptionModelInfo[]>('list_transcription_models');
}

export async function downloadTranscriptionModel(modelId: string): Promise<TranscriptionModelInfo> {
  return invoke<TranscriptionModelInfo>('download_transcription_model', { modelId });
}

export async function cancelTranscriptionModelDownload(modelId: string): Promise<boolean> {
  return invoke<boolean>('cancel_transcription_model_download', { modelId });
}

export async function deleteTranscriptionModel(modelId: string): Promise<TranscriptionModelInfo> {
  return invoke<TranscriptionModelInfo>('delete_transcription_model', { modelId });
}

export async function transcribeAudiobookChapter(
  input: TranscribeAudiobookChapterInput,
): Promise<string> {
  return invoke<string>('transcribe_audiobook_chapter', {
    bookId: input.bookId,
    trackIndex: input.trackIndex,
    modelId: input.modelId,
    language: input.language ?? null,
  });
}

export async function cancelAudiobookTranscription(): Promise<boolean> {
  return invoke<boolean>('cancel_audiobook_transcription');
}

export async function saveAudiobookTranscript(input: {
  bookId: string;
  trackIndex: number;
  vttContent: string;
}): Promise<string> {
  return invoke<string>('save_audiobook_transcript', {
    bookId: input.bookId,
    trackIndex: input.trackIndex,
    vttContent: input.vttContent,
  });
}

export async function listenTranscriptionProgress(
  handler: (progress: TranscriptionDownloadProgress) => void,
): Promise<UnlistenFn> {
  return listen<TranscriptionDownloadProgress>(AUDIOBOOK_TRANSCRIPTION_PROGRESS_EVENT, (event) => {
    handler(event.payload);
  });
}

export async function getTranscriptionRuntimeStatus(): Promise<TranscriptionRuntimeStatus> {
  return invoke<TranscriptionRuntimeStatus>('get_transcription_runtime_status');
}

export async function downloadTranscriptionRuntime(): Promise<TranscriptionRuntimeStatus> {
  return invoke<TranscriptionRuntimeStatus>('download_transcription_runtime');
}

export async function cancelTranscriptionRuntimeDownload(): Promise<boolean> {
  return invoke<boolean>('cancel_transcription_runtime_download');
}

export async function listenTranscriptionRuntimeProgress(
  handler: (progress: TranscriptionRuntimeProgress) => void,
): Promise<UnlistenFn> {
  return listen<TranscriptionRuntimeProgress>(
    AUDIOBOOK_TRANSCRIPTION_RUNTIME_PROGRESS_EVENT,
    (event) => {
      handler(event.payload);
    },
  );
}

export { parseCommandError };
