import { invoke } from '$lib/shared/api/invokeWrapper';

export interface AudiobookTrackDownloadInput {
  index: number;
  remoteUrl: string;
  byteSize?: number;
}

export interface DownloadAudiobookInput {
  transferId: string;
  bookId: string;
  tracks: AudiobookTrackDownloadInput[];
  coverUrl?: string | null;
  preserveExisting?: boolean;
}

export interface DownloadAudiobookChapterInput {
  transferId: string;
  bookId: string;
  track: AudiobookTrackDownloadInput;
}

export interface RemoveOfflineAudioResult {
  bookId: string;
  removedFiles: number;
  bytesFreed: number;
}

export interface DownloadedAudiobookTrack {
  index: number;
  localPath: string;
  bytes: number;
}

export interface DownloadAudiobookResult {
  bookId: string;
  directory: string;
  chaptersCompleted: number;
  totalChapters: number;
  bytesDownloaded: number;
  totalBytes: number;
  tracks: DownloadedAudiobookTrack[];
  coverPath: string | null;
}

export interface AudiobookDownloadProgressPayload {
  transferId: string;
  bookId: string;
  chaptersCompleted: number;
  totalChapters: number;
  bytesDownloaded: number;
  totalBytes: number;
  fraction: number;
  phase: 'progress' | 'completed' | 'failed' | 'cancelled';
}

export interface AudiobookTrackDto {
  id: string;
  bookId: string;
  trackIndex: number;
  title: string;
  localPath: string;
  remoteUrl?: string | null;
  durationMs: number;
  byteSize: number;
}

export interface SaveAudiobookTrackInput {
  trackIndex: number;
  title: string;
  localPath: string;
  remoteUrl?: string | null;
  durationMs: number;
  byteSize: number;
}

export async function downloadAudiobook(
  input: DownloadAudiobookInput,
): Promise<DownloadAudiobookResult> {
  return invoke<DownloadAudiobookResult>('downloadAudiobook', { payload: input });
}

export async function downloadAudiobookChapter(
  input: DownloadAudiobookChapterInput,
): Promise<DownloadedAudiobookTrack> {
  return invoke<DownloadedAudiobookTrack>('downloadAudiobookChapter', { payload: input });
}

export async function removeOfflineAudio(bookId: string): Promise<RemoveOfflineAudioResult> {
  return invoke<RemoveOfflineAudioResult>('removeOfflineAudio', { bookId });
}

export async function deleteChapterDownload(
  bookId: string,
  trackIndex: number,
): Promise<RemoveOfflineAudioResult> {
  return invoke<RemoveOfflineAudioResult>('deleteChapterDownload', { bookId, trackIndex });
}

export async function cancelAudiobookDownload(transferId: string): Promise<boolean> {
  return invoke<boolean>('cancelAudiobookDownload', { transferId });
}

export async function saveAudiobookTracks(
  bookId: string,
  tracks: SaveAudiobookTrackInput[],
): Promise<void> {
  await invoke('saveAudiobookTracks', { bookId, tracks });
}

export async function getAudiobookTracks(bookId: string): Promise<AudiobookTrackDto[]> {
  return invoke<AudiobookTrackDto[]>('getAudiobookTracks', { bookId });
}

export async function deleteAudiobookTracks(bookId: string): Promise<void> {
  await invoke('deleteAudiobookTracks', { bookId });
}
