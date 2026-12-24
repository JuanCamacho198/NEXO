import { listen, type UnlistenFn } from '@tauri-apps/api/event';
import { invoke } from '$lib/shared/api/invokeWrapper';
import type {
  TranscribeAudiobookChapterInput,
  TranscriptionDownloadProgress,
  TranscriptionModelInfo,
} from '$lib/shared/types';

export const AUDIOBOOK_TRANSCRIPTION_PROGRESS_EVENT = 'audiobook-transcription-progress';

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
