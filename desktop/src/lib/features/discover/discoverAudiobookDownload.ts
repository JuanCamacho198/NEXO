import { listen, type UnlistenFn } from '@tauri-apps/api/event';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import { addonSourceIdOf, type CatalogBook } from '$lib/shared/services/catalog';
import type { LibraryPort, UpsertBookInput } from '$lib/shared/ports/LibraryPort';
import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
import {
  cancelAudiobookDownload,
  downloadAudiobook,
  saveAudiobookTracks,
  type AudiobookDownloadProgressPayload,
  type DownloadAudiobookResult,
  type SaveAudiobookTrackInput,
} from '$lib/shared/api/audiobookApi';
import {
  SupabaseBookCatalogSync,
  type SupabaseUserBookRow,
} from '$lib/shared/sync/SupabaseBookCatalogSync';
import { logger } from '$lib/shared/logger/Logger';
import { describeError, errorFields } from '$lib/shared/utils/describeError';

export const AUDIOBOOK_DOWNLOAD_PROGRESS_EVENT = 'audiobook-download-progress';

export interface DiscoverAudiobookProgress {
  chaptersCompleted: number;
  totalChapters: number;
  bytesDownloaded: number;
  totalBytes: number;
  fraction: number;
}

export interface AudiobookDownloadRequest {
  transferId: string;
  bookId: string;
  tracks: Array<{ index: number; remoteUrl: string; byteSize: number }>;
  coverUrl?: string | null;
}

export interface AudiobookDownloadOutcome {
  directory: string;
  chaptersCompleted: number;
  totalChapters: number;
  bytesDownloaded: number;
  totalBytes: number;
  tracks: Array<{ index: number; localPath: string; bytes: number }>;
  coverPath: string | null;
}

export interface AudiobookDownloadPort {
  download(
    req: AudiobookDownloadRequest,
    onProgress: (progress: DiscoverAudiobookProgress) => void,
  ): Promise<AudiobookDownloadOutcome>;
  cancel(transferId: string): Promise<void>;
}

export class AudiobookDownloadCancelledError extends Error {
  readonly transferId: string;

  constructor(transferId: string) {
    super('AUDIOBOOK_DOWNLOAD_CANCELLED');
    this.name = 'AudiobookDownloadCancelledError';
    this.transferId = transferId;
  }
}

const CANCELLED_RE = /AUDIOBOOK_DOWNLOAD_CANCELLED/;
const CODE_ONLY_RE = /^AUDIOBOOK_DOWNLOAD_[A-Z0-9_]+/;

export function isAudiobookDownloadCancelled(err: unknown): boolean {
  return err instanceof AudiobookDownloadCancelledError || CANCELLED_RE.test(describeError(err));
}

export function audiobookDownloadErrorCode(err: unknown): string {
  const code = errorFields(err)?.code;
  if (typeof code === 'string' && CODE_ONLY_RE.test(code)) return code;
  const raw = describeError(err).trim();
  return CODE_ONLY_RE.exec(raw)?.[0] ?? raw;
}

function toOutcome(result: DownloadAudiobookResult): AudiobookDownloadOutcome {
  return {
    directory: result.directory,
    chaptersCompleted: result.chaptersCompleted,
    totalChapters: result.totalChapters,
    bytesDownloaded: result.bytesDownloaded,
    totalBytes: result.totalBytes,
    coverPath: result.coverPath,
    tracks: result.tracks.map((track) => ({
      index: track.index,
      localPath: track.localPath,
      bytes: track.bytes,
    })),
  };
}

export function createTauriAudiobookDownload(): AudiobookDownloadPort {
  return {
    async download(req, onProgress) {
      let unlisten: UnlistenFn | null = null;
      let settled = false;
      try {
        unlisten = await listen<AudiobookDownloadProgressPayload>(
          AUDIOBOOK_DOWNLOAD_PROGRESS_EVENT,
          (event) => {
            if (settled) return;
            const payload = event.payload;
            if (payload.transferId !== req.transferId) return;
            if (payload.phase !== 'progress') return;
            onProgress({
              chaptersCompleted: payload.chaptersCompleted,
              totalChapters: payload.totalChapters,
              bytesDownloaded: payload.bytesDownloaded,
              totalBytes: payload.totalBytes,
              fraction: payload.fraction,
            });
          },
        );
        const result = await downloadAudiobook({
          transferId: req.transferId,
          bookId: req.bookId,
          tracks: req.tracks,
          coverUrl: req.coverUrl ?? null,
        });
        return toOutcome(result);
      } catch (err) {
        if (isAudiobookDownloadCancelled(err))
          throw new AudiobookDownloadCancelledError(req.transferId);
        throw new Error(audiobookDownloadErrorCode(err));
      } finally {
        settled = true;
        unlisten?.();
      }
    },
    async cancel(transferId) {
      await cancelAudiobookDownload(transferId);
    },
  };
}

let discoverLibraryPort: LibraryPort = new TauriLibraryAdapter();

export function setDiscoverAudiobookLibraryPort(port: LibraryPort): void {
  discoverLibraryPort = port;
}

/**
 * The local row id the audiobook lands under: a hidden existing row holding
 * this catalog item is brought back, else a fresh UUID. Resolved BEFORE the
 * native download so the directory name and the inserted row share one id.
 */
export async function resolveAudiobookLocalId(book: CatalogBook): Promise<string> {
  try {
    const existing = await discoverLibraryPort.findLibraryBookForDownload(book.id, '');
    if (existing) return existing;
  } catch (err) {
    logger.warn(
      '[Discover] library lookup before audiobook download failed; importing as a new book',
      { error: describeError(err) },
      'import',
    );
  }
  return crypto.randomUUID();
}

function buildLocalAudiobookBookInput(
  book: CatalogBook,
  localId: string,
  filePath: string,
  now: string,
): UpsertBookInput {
  const totalChapters = book.chapterCount ?? book.tracks?.length ?? 0;
  return {
    id: localId,
    title: book.title,
    author: book.authors[0] ?? '',
    filePath,
    format: 'audiobook',
    syncStatus: 'local',
    currentPage: 0,
    totalPages: totalChapters,
    createdAt: now,
    updatedAt: now,
    genre: book.subjects[0] ?? null,
    language: book.languages[0] ?? null,
    publicationDate: null,
    sourceAddonId: addonSourceIdOf(book.provider),
    sourceItemId: book.id,
  };
}

function buildAudiobookRow(
  book: CatalogBook,
  localId: string,
  directory: string,
  userId: string,
): SupabaseUserBookRow {
  const now = new Date().toISOString();
  return {
    id: localId,
    userId,
    title: book.title,
    author: book.authors[0] ?? '',
    format: 'audiobook',
    filePath: directory,
    coverUrl: null,
    description: book.description ?? null,
    totalPages: null,
    sourceDevice: null,
    importedAt: now,
    updatedAt: now,
    lifecycle: 'imported',
    catalogVersion: 1,
    sourceAddonId: addonSourceIdOf(book.provider),
    sourceItemId: book.id,
  };
}

function buildStreamingTrackInputs(book: CatalogBook): SaveAudiobookTrackInput[] {
  return (book.tracks ?? []).map((track) => ({
    trackIndex: track.index,
    title: track.title,
    localPath: '',
    remoteUrl: track.remoteUrl,
    durationMs: track.durationMs,
    byteSize: track.byteSize,
  }));
}

function buildTrackInputs(
  book: CatalogBook,
  outcome: AudiobookDownloadOutcome,
): SaveAudiobookTrackInput[] {
  const byIndex = new Map(outcome.tracks.map((track) => [track.index, track]));
  const catalogTracks = book.tracks ?? [];
  if (catalogTracks.length > 0) {
    return catalogTracks.map((track) => {
      const downloaded = byIndex.get(track.index);
      return {
        trackIndex: track.index,
        title: track.title,
        localPath: downloaded?.localPath ?? '',
        remoteUrl: track.remoteUrl,
        durationMs: track.durationMs,
        byteSize: downloaded?.bytes ?? track.byteSize,
      };
    });
  }
  return outcome.tracks.map((track) => ({
    trackIndex: track.index,
    title: `Chapter ${track.index + 1}`,
    localPath: track.localPath,
    remoteUrl: null,
    durationMs: 0,
    byteSize: track.bytes,
  }));
}

function coverMimeType(path: string): string {
  const lower = path.toLowerCase();
  if (lower.endsWith('.png')) return 'image/png';
  if (lower.endsWith('.webp')) return 'image/webp';
  return 'image/jpeg';
}

export interface DiscoverAudiobookImportPorts {
  saveTracks?: (bookId: string, tracks: SaveAudiobookTrackInput[]) => Promise<void>;
  readFile?: (filePath: string) => Promise<Uint8Array>;
  syncBook?: (row: SupabaseUserBookRow) => Promise<void>;
}

async function persistAudiobookDescription(book: CatalogBook, localId: string): Promise<void> {
  const description = book.description?.trim() ?? '';
  if (description === '') return;
  const port = discoverLibraryPort as Partial<LibraryPort>;
  if (typeof port.updateBookDescriptiveMetadata !== 'function') return;
  try {
    await port.updateBookDescriptiveMetadata(localId, {
      description,
      publisher: null,
      tags: [],
    });
  } catch (err) {
    logger.warn(
      '[Discover] audiobook description persistence failed (non-fatal)',
      { bookId: localId, error: describeError(err) },
      'import',
    );
  }
}

export interface DiscoverAudiobookImportResult {
  ok: boolean;
  error: string | null;
  bookId: string | null;
}

/**
 * Save a streamed audiobook into the library without downloading audio: the
 * row lands immediately and every track keeps `localPath = ''` with its
 * `remoteUrl`, so the player streams from `remote_url` until an offline
 * download fills the local files later.
 */
export async function importDiscoverAudiobookStreaming(
  book: CatalogBook,
  ports: DiscoverAudiobookImportPorts = {},
  presetLocalId?: string,
): Promise<DiscoverAudiobookImportResult> {
  if (book.mediaType !== 'audiobook') {
    return { ok: false, error: 'NOT_AN_AUDIOBOOK', bookId: null };
  }
  const tracks = book.tracks ?? [];
  if (tracks.length === 0) {
    return { ok: false, error: 'UNAVAILABLE_DOWNLOAD', bookId: null };
  }
  const userId = authState.userId ?? '';
  const localId = presetLocalId ?? (await resolveAudiobookLocalId(book));
  const now = new Date().toISOString();
  const directory = `audiobooks/${localId}`;
  try {
    await discoverLibraryPort.upsertBook(
      buildLocalAudiobookBookInput(book, localId, directory, now),
    );
    const saveTracks = ports.saveTracks ?? saveAudiobookTracks;
    await saveTracks(localId, buildStreamingTrackInputs(book));
    await persistAudiobookDescription(book, localId);
    if (userId) {
      const row = buildAudiobookRow(book, localId, directory, userId);
      try {
        if (ports.syncBook) {
          await ports.syncBook(row);
        } else {
          await new SupabaseBookCatalogSync(userId).upsertBook(row);
        }
      } catch (err) {
        logger.error(
          '[Discover] cloud catalog update after audiobook streaming import failed (non-fatal)',
          { bookId: localId, error: describeError(err) },
          'import',
        );
      }
    }
    return { ok: true, error: null, bookId: localId };
  } catch (err) {
    return { ok: false, error: describeError(err), bookId: null };
  }
}

/**
 * Persist a completed audiobook download: upsert the `books` row with
 * `format = 'audiobook'` and the book directory as `file_path`, save each
 * track in `audiobook_tracks`, save the cover when one was downloaded, and
 * mirror the row to Supabase when a user session is active.
 */
export async function importDiscoverAudiobook(
  book: CatalogBook,
  outcome: AudiobookDownloadOutcome,
  ports: DiscoverAudiobookImportPorts = {},
  presetLocalId?: string,
): Promise<DiscoverAudiobookImportResult> {
  if (book.mediaType !== 'audiobook') {
    return { ok: false, error: 'NOT_AN_AUDIOBOOK', bookId: null };
  }
  const userId = authState.userId ?? '';
  const localId = presetLocalId ?? (await resolveAudiobookLocalId(book));
  const now = new Date().toISOString();
  try {
    await discoverLibraryPort.upsertBook(
      buildLocalAudiobookBookInput(book, localId, outcome.directory, now),
    );
    const saveTracks = ports.saveTracks ?? saveAudiobookTracks;
    await saveTracks(localId, buildTrackInputs(book, outcome));
    await persistAudiobookDescription(book, localId);

    const readFile = ports.readFile ?? ((path: string) => discoverLibraryPort.getFileBytes(path));
    if (outcome.coverPath) {
      try {
        const bytes = await readFile(outcome.coverPath);
        if (bytes.length > 0) {
          await discoverLibraryPort.upsertBookCover({
            bookId: localId,
            data: Array.from(bytes),
            mimeType: coverMimeType(outcome.coverPath),
          });
        }
      } catch (err) {
        logger.warn(
          '[Discover] audiobook cover import failed (non-fatal)',
          { bookId: localId, error: describeError(err) },
          'import',
        );
      }
    }

    if (userId) {
      const row = buildAudiobookRow(book, localId, outcome.directory, userId);
      try {
        if (ports.syncBook) {
          await ports.syncBook(row);
        } else {
          await new SupabaseBookCatalogSync(userId).upsertBook(row);
        }
      } catch (err) {
        logger.error(
          '[Discover] cloud catalog update after audiobook import failed (non-fatal)',
          { bookId: localId, error: describeError(err) },
          'import',
        );
      }
    }
    return { ok: true, error: null, bookId: localId };
  } catch (err) {
    return { ok: false, error: describeError(err), bookId: null };
  }
}
