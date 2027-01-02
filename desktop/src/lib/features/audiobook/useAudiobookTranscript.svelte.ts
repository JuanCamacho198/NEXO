import { stat } from '@tauri-apps/plugin-fs';
import {
  cancelAudiobookTranscription,
  saveAudiobookTranscript,
  transcribeAudiobookChapter,
} from '$lib/shared/api/audiobookTranscriptionApi';
import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import {
  parseAudiobookCues,
  parseAudiobookCuesAsWebVtt,
  type AudiobookCue,
} from './audiobookCueParser';
import { transcriptionModelDef } from './audiobookTranscription';
import type { AudiobookTranscriptionManagerPort } from './audiobookTranscriptionStore.svelte';
import {
  defaultAudiobookTranscriptSyncPort,
  resolveAudiobookTranscriptLww,
  type AudiobookTranscriptSyncPort,
} from './audiobookTranscriptSync';
import type { AudiobookPlayerStore } from './audiobookPlayerStore.svelte';

export type AudiobookTranscriptPort = {
  fileExists(path: string): Promise<boolean>;
  readText(path: string): Promise<string>;
  writeText?(bookId: string, trackIndex: number, vttContent: string): Promise<string>;
  fileUpdatedAt?(path: string): Promise<string | null>;
};

export type AudiobookTranscriptBook = {
  id: string;
  filePath: string;
};

const defaultLibraryAdapter = new TauriLibraryAdapter();
const defaultPort: AudiobookTranscriptPort = {
  fileExists: (path) => defaultLibraryAdapter.fileExists(path),
  readText: async (path) => {
    const bytes = await defaultLibraryAdapter.getFileBytes(path);
    return new TextDecoder().decode(bytes);
  },
  writeText: (bookId, trackIndex, vttContent) =>
    saveAudiobookTranscript({ bookId, trackIndex, vttContent }),
  fileUpdatedAt: async (path) => {
    try {
      const info = await stat(path);
      return info.mtime ? new Date(info.mtime).toISOString() : null;
    } catch {
      return null;
    }
  },
};

const defaultTranscriptionPort: Pick<
  AudiobookTranscriptionManagerPort,
  'transcribeChapter' | 'cancelTranscription'
> = {
  transcribeChapter: (input) => transcribeAudiobookChapter(input),
  cancelTranscription: () => cancelAudiobookTranscription(),
};

function transcriptDirectory(filePath: string): string {
  const normalized = filePath.replace(/\\/g, '/').replace(/\/+$/, '');
  if (/\.(mp3|m4b|m4a|wav|ogg|flac)$/i.test(normalized)) {
    const slash = normalized.lastIndexOf('/');
    return slash > 0 ? normalized.slice(0, slash) : normalized;
  }
  return normalized;
}

function safeStem(raw: string): string {
  return raw
    .trim()
    .replace(/[<>:"/\\|?*\u0000-\u001f]/g, '_')
    .replace(/\s+/g, '_')
    .replace(/_+/g, '_')
    .replace(/^_+|_+$/g, '');
}

function candidateTranscriptPaths(
  book: AudiobookTranscriptBook,
  track: { fileName: string; title: string } | null,
): string[] {
  const directory = transcriptDirectory(book.filePath);
  if (directory === '') return [];
  const stems = new Set<string>();
  if (track) {
    const fileStem = track.fileName.replace(/\.[a-z0-9]+$/i, '');
    const titleStem = safeStem(track.title);
    if (fileStem.trim() !== '') stems.add(safeStem(fileStem));
    if (titleStem !== '') stems.add(titleStem);
  }
  const candidates: string[] = [];
  for (const stem of stems) {
    candidates.push(
      `${directory}/${stem}.vtt`,
      `${directory}/${stem}.txt`,
      `${directory}/transcripts/${stem}.vtt`,
      `${directory}/transcripts/${stem}.txt`,
      `${directory}/subtitles/${stem}.vtt`,
      `${directory}/captions/${stem}.vtt`,
    );
  }
  candidates.push(`${directory}/transcript.vtt`, `${directory}/transcript.txt`);
  return [...new Set(candidates)];
}

type LocalTranscript = {
  path: string;
  content: string;
  updatedAt: string | null;
};

type ManualTranscript = {
  vttContent: string;
  cues: AudiobookCue[];
  source: string;
  updatedAt: string;
};

function errorMessage(error: unknown): string {
  if (error instanceof Error && error.message.trim() !== '') return error.message;
  if (typeof error === 'string' && error.trim() !== '') return error;
  if (typeof error === 'object' && error !== null && 'message' in error) {
    const message = (error as { message?: unknown }).message;
    if (typeof message === 'string' && message.trim() !== '') return message;
  }
  return 'Transcription failed';
}

function isTranscriptionCancelledError(error: unknown): boolean {
  const message = errorMessage(error);
  return message.includes('AUDIOBOOK_TRANSCRIPTION_CANCELLED');
}

export function useAudiobookTranscript(params: {
  getBook: () => AudiobookTranscriptBook | null;
  getPlayer: () => AudiobookPlayerStore;
  getPort?: () => AudiobookTranscriptPort | undefined;
  getSync?: () => AudiobookTranscriptSyncPort | null | undefined;
  getTranscription?: () =>
    | Pick<AudiobookTranscriptionManagerPort, 'transcribeChapter' | 'cancelTranscription'>
    | undefined;
  getUserId?: () => string | null;
}): {
  readonly cues: AudiobookCue[];
  readonly transcriptSource: string | null;
  readonly transcriptError: string | null;
  readonly isGenerating: boolean;
  readonly isCancelling: boolean;
  readonly generationError: string | null;
  loadTranscriptFile(file: File): Promise<void>;
  generateTranscript(modelId: string, language?: string | null): Promise<void>;
  cancelGeneration(): Promise<void>;
  hasTranscriptForTrack(trackIndex: number): Promise<boolean>;
  saveGeneratedTranscript(
    trackIndex: number,
    vtt: string,
    modelId: string,
    language?: string | null,
  ): Promise<void>;
} {
  function resolvePort(): AudiobookTranscriptPort {
    return params.getPort?.() ?? defaultPort;
  }

  function resolvedUserId(): string {
    return params.getUserId?.() ?? authState.userId ?? '';
  }

  function resolveSync(): AudiobookTranscriptSyncPort | null {
    if (params.getSync) {
      const injected = params.getSync();
      if (injected !== undefined) return injected;
    }
    const userId = params.getUserId?.() ?? authState.userId ?? null;
    return defaultAudiobookTranscriptSyncPort(userId);
  }

  function resolveTranscription(): Pick<
    AudiobookTranscriptionManagerPort,
    'transcribeChapter' | 'cancelTranscription'
  > {
    return params.getTranscription?.() ?? defaultTranscriptionPort;
  }

  let cues = $state<AudiobookCue[]>([]);
  let transcriptSource = $state<string | null>(null);
  let transcriptError = $state<string | null>(null);
  let isGenerating = $state(false);
  let isCancelling = $state(false);
  let generationError = $state<string | null>(null);
  let cancelRequested = false;
  let requestToken = 0;
  let lastBookId: string | null = null;
  const manualCues = new Map<string, ManualTranscript>();

  function durationOf(player: AudiobookPlayerStore): number {
    return Math.max(0, player.durationMs || player.currentTrack?.durationMs || 0);
  }

  async function findLocalTranscript(
    book: AudiobookTranscriptBook,
    track: { fileName: string; title: string } | null,
    port: AudiobookTranscriptPort,
  ): Promise<LocalTranscript | null> {
    const candidates = candidateTranscriptPaths(book, track);
    for (const candidate of candidates) {
      let exists = false;
      try {
        exists = await port.fileExists(candidate);
      } catch {
        exists = false;
      }
      if (!exists) continue;
      try {
        const content = await port.readText(candidate);
        if (content.trim() === '') continue;
        let updatedAt: string | null = null;
        if (port.fileUpdatedAt) {
          try {
            updatedAt = await port.fileUpdatedAt(candidate);
          } catch {
            updatedAt = null;
          }
        }
        return { path: candidate, content, updatedAt };
      } catch {
        // Try the next candidate; a broken sidecar never blocks the panel.
      }
    }
    return null;
  }

  async function persistLocalTranscript(
    bookId: string,
    trackIndex: number,
    vttContent: string,
    port: AudiobookTranscriptPort,
  ): Promise<string | null> {
    if (!port.writeText) return null;
    try {
      return await port.writeText(bookId, trackIndex, vttContent);
    } catch {
      return null;
    }
  }

  async function pushTranscript(
    bookId: string,
    trackIndex: number,
    vttContent: string,
    engine: string,
    modelId: string,
    language: string | null,
    updatedAt: string,
  ): Promise<void> {
    const sync = resolveSync();
    if (!sync) return;
    try {
      await sync.upsertTranscript({
        userId: resolvedUserId(),
        bookId,
        trackIndex,
        vttContent,
        engine,
        modelId,
        language,
        updatedAt,
      });
    } catch {
      // Sync is best-effort: local persistence and playback must never fail.
    }
  }

  async function loadSidecar(
    book: AudiobookTranscriptBook,
    track: { fileName: string; title: string } | null,
    trackIndex: number,
    durationMs: number,
    token: number,
  ): Promise<void> {
    const port = resolvePort();
    const local = await findLocalTranscript(book, track, port);
    if (token !== requestToken) return;

    let remote = null;
    const sync = resolveSync();
    if (sync) {
      try {
        remote = await sync.fetchTranscript(book.id, trackIndex);
      } catch {
        remote = null;
      }
    }
    if (token !== requestToken) return;

    if (local || remote) {
      const localRow = local
        ? {
            userId: resolvedUserId(),
            bookId: book.id,
            trackIndex,
            vttContent: local.content,
            engine: 'sidecar',
            modelId: 'sidecar',
            language: null,
            updatedAt: local.updatedAt ?? '1970-01-01T00:00:00.000Z',
          }
        : null;
      const source = resolveAudiobookTranscriptLww(localRow, remote);
      if (source === 'remote' && remote && remote.vttContent.trim() !== '') {
        const parsed = parseAudiobookCues(remote.vttContent, { durationMs });
        if (parsed.length > 0) {
          const savedPath = await persistLocalTranscript(
            book.id,
            trackIndex,
            remote.vttContent,
            port,
          );
          if (token !== requestToken) return;
          cues = parsed;
          transcriptSource = savedPath ?? `${remote.engine}/${remote.modelId}`;
          transcriptError = null;
          return;
        }
      }
      if (local) {
        const parsed = parseAudiobookCues(local.content, { durationMs });
        if (parsed.length > 0) {
          cues = parsed;
          transcriptSource = local.path;
          transcriptError = null;
          if (local.updatedAt && sync) {
            void pushTranscript(
              book.id,
              trackIndex,
              local.content,
              remote?.engine ?? 'sidecar',
              remote?.modelId ?? 'sidecar',
              remote?.language ?? null,
              local.updatedAt,
            );
          }
          return;
        }
      }
    }

    if (token !== requestToken) return;
    cues = [];
    transcriptSource = null;
    transcriptError = null;
  }

  $effect(() => {
    const book = params.getBook();
    const player = params.getPlayer();
    const bookId = book?.id ?? null;
    const filePath = book?.filePath?.trim() ?? '';
    const track = player.currentTrack;
    const trackIndex = player.currentTrackIndex;
    const trackKey = track ? `${track.id}|${track.fileName}|${track.title}` : '';
    const durationMs = durationOf(player);
    void trackKey;
    if (bookId !== lastBookId) {
      lastBookId = bookId;
      manualCues.clear();
      requestToken += 1;
      cues = [];
      transcriptSource = null;
      transcriptError = null;
      generationError = null;
      isGenerating = false;
      isCancelling = false;
      cancelRequested = false;
    }
    if (!bookId) return;
    const manualKey = `${bookId}:${trackIndex}`;
    const manual = manualCues.get(manualKey);
    if (manual) {
      cues = manual.cues;
      transcriptSource = manual.source;
      transcriptError = null;
      return;
    }
    if (filePath === '' || !track) {
      cues = [];
      transcriptSource = null;
      return;
    }
    const token = ++requestToken;
    void loadSidecar({ id: bookId, filePath }, track, trackIndex, durationMs, token);
  });

  async function loadTranscriptFile(file: File): Promise<void> {
    const player = params.getPlayer();
    const bookId = params.getBook()?.id ?? null;
    if (!bookId) return;
    requestToken += 1;
    generationError = null;
    try {
      const text = await file.text();
      const durationMs = durationOf(player);
      const parsed = parseAudiobookCues(text, { durationMs });
      if (parsed.length === 0) {
        transcriptError = 'EMPTY_TRANSCRIPT';
        return;
      }
      const vttContent = parseAudiobookCuesAsWebVtt(text, { durationMs });
      const trackIndex = player.currentTrackIndex;
      const port = resolvePort();
      const savedPath = await persistLocalTranscript(bookId, trackIndex, vttContent, port);
      const updatedAt = new Date().toISOString();
      const source = savedPath ?? file.name;
      manualCues.set(`${bookId}:${trackIndex}`, { vttContent, cues: parsed, source, updatedAt });
      cues = parsed;
      transcriptSource = source;
      transcriptError = null;
      await pushTranscript(bookId, trackIndex, vttContent, 'manual', 'manual', null, updatedAt);
    } catch {
      transcriptError = 'TRANSCRIPT_READ_FAILED';
    }
  }

  async function generateTranscript(modelId: string, language?: string | null): Promise<void> {
    const player = params.getPlayer();
    const book = params.getBook();
    const model = transcriptionModelDef(modelId);
    if (!book) return;
    if (!model) {
      generationError = `Unknown transcription model: ${modelId}`;
      return;
    }
    const trackIndex = player.currentTrackIndex;
    const durationMs = durationOf(player);
    requestToken += 1;
    const token = requestToken;
    isGenerating = true;
    isCancelling = false;
    cancelRequested = false;
    generationError = null;
    try {
      const vtt = await resolveTranscription().transcribeChapter({
        bookId: book.id,
        trackIndex,
        modelId,
        language: language ?? null,
      });
      if (token !== requestToken || cancelRequested) return;
      const vttContent = /^\s*WEBVTT/i.test(vtt)
        ? vtt
        : parseAudiobookCuesAsWebVtt(vtt, { durationMs });
      const parsed = parseAudiobookCues(vttContent, { durationMs });
      if (parsed.length === 0) throw new Error('EMPTY_TRANSCRIPT');
      const port = resolvePort();
      const savedPath = await persistLocalTranscript(book.id, trackIndex, vttContent, port);
      if (token !== requestToken || cancelRequested) return;
      const updatedAt = new Date().toISOString();
      const source = savedPath ?? model.label;
      manualCues.set(`${book.id}:${trackIndex}`, {
        vttContent,
        cues: parsed,
        source,
        updatedAt,
      });
      cues = parsed;
      transcriptSource = source;
      transcriptError = null;
      await pushTranscript(
        book.id,
        trackIndex,
        vttContent,
        model.engine,
        model.id,
        language ?? null,
        updatedAt,
      );
    } catch (error) {
      if (token === requestToken) {
        if (cancelRequested || isTranscriptionCancelledError(error)) {
          generationError = null;
        } else {
          generationError = errorMessage(error);
        }
      }
    } finally {
      if (token === requestToken) {
        isGenerating = false;
        isCancelling = false;
        cancelRequested = false;
      }
    }
  }

  async function cancelGeneration(): Promise<void> {
    if (!isGenerating || isCancelling) return;
    cancelRequested = true;
    isCancelling = true;
    try {
      await resolveTranscription().cancelTranscription?.();
    } catch {
      // Best-effort cancellation; the in-flight call will still respect cancelRequested.
    }
  }

  async function hasTranscriptForTrack(trackIndex: number): Promise<boolean> {
    const book = params.getBook();
    const player = params.getPlayer();
    if (!book) return false;
    if (manualCues.has(`${book.id}:${trackIndex}`)) return true;
    const track =
      player.tracks.find((item) => item.trackIndex === trackIndex) ??
      player.tracks[trackIndex] ??
      null;
    if (!track || book.filePath.trim() === '') return false;
    const local = await findLocalTranscript(book, track, resolvePort());
    return local !== null;
  }

  async function saveGeneratedTranscript(
    trackIndex: number,
    vtt: string,
    modelId: string,
    language?: string | null,
  ): Promise<void> {
    const book = params.getBook();
    const player = params.getPlayer();
    const model = transcriptionModelDef(modelId);
    if (!book || !model) return;
    const track =
      player.tracks.find((item) => item.trackIndex === trackIndex) ??
      player.tracks[trackIndex] ??
      null;
    const durationMs = Math.max(0, track?.durationMs ?? 0);
    const vttContent = /^\s*WEBVTT/i.test(vtt)
      ? vtt
      : parseAudiobookCuesAsWebVtt(vtt, { durationMs });
    const parsed = parseAudiobookCues(vttContent, { durationMs });
    if (parsed.length === 0) return;
    const port = resolvePort();
    const savedPath = await persistLocalTranscript(book.id, trackIndex, vttContent, port);
    const updatedAt = new Date().toISOString();
    const source = savedPath ?? model.label;
    manualCues.set(`${book.id}:${trackIndex}`, {
      vttContent,
      cues: parsed,
      source,
      updatedAt,
    });
    if (player.currentTrackIndex === trackIndex) {
      cues = parsed;
      transcriptSource = source;
      transcriptError = null;
    }
    await pushTranscript(
      book.id,
      trackIndex,
      vttContent,
      model.engine,
      model.id,
      language ?? null,
      updatedAt,
    );
  }

  return {
    get cues() {
      return cues;
    },
    get transcriptSource() {
      return transcriptSource;
    },
    get transcriptError() {
      return transcriptError;
    },
    get isGenerating() {
      return isGenerating;
    },
    get isCancelling() {
      return isCancelling;
    },
    get generationError() {
      return generationError;
    },
    loadTranscriptFile,
    generateTranscript,
    cancelGeneration,
    hasTranscriptForTrack,
    saveGeneratedTranscript,
  };
}
