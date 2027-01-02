import { vi } from 'vitest';
import {
  AudiobookPlayerStore,
  type AudioEngine,
  type AudiobookBookMeta,
  type AudiobookPlayerDeps,
  type AudiobookTrackDtoLike,
  type MediaSessionLike,
  type TimedProgress,
} from '$lib/features/audiobook/audiobookPlayerStore.svelte';

export class FakeAudio implements AudioEngine {
  src = '';
  currentTime = 0;
  duration = 0;
  playbackRate = 1;
  paused = true;
  volume = 1;

  private readonly listeners = new Map<string, Set<() => void>>();

  readonly play = vi.fn((): Promise<void> => {
    this.paused = false;
    this.emit('play');
    return Promise.resolve();
  });

  readonly pause = vi.fn((): void => {
    if (this.paused) return;
    this.paused = true;
    this.emit('pause');
  });

  readonly load = vi.fn((): void => {});

  addEventListener(type: string, listener: () => void): void {
    let set = this.listeners.get(type);
    if (!set) {
      set = new Set();
      this.listeners.set(type, set);
    }
    set.add(listener);
  }

  removeEventListener(type: string, listener: () => void): void {
    this.listeners.get(type)?.delete(listener);
  }

  emit(type: string): void {
    for (const listener of [...(this.listeners.get(type) ?? [])]) {
      listener();
    }
  }

  listenerCount(type: string): number {
    return this.listeners.get(type)?.size ?? 0;
  }
}

export type FakeMediaSession = MediaSessionLike & {
  metadata: unknown;
  handlers: Map<string, ((details?: unknown) => void) | null>;
  setActionHandler: ReturnType<typeof vi.fn>;
  setPositionState: ReturnType<typeof vi.fn>;
};

export function createFakeMediaSession(): FakeMediaSession {
  const handlers = new Map<string, ((details?: unknown) => void) | null>();
  const setActionHandler = vi.fn(
    (action: string, handler: ((details?: unknown) => void) | null): void => {
      handlers.set(action, handler);
    },
  );
  const setPositionState = vi.fn();
  return {
    metadata: null,
    handlers,
    setActionHandler,
    setPositionState,
  };
}

export function smallTracks(): AudiobookTrackDtoLike[] {
  return [
    {
      id: 'book-1#0',
      bookId: 'book-1',
      trackIndex: 0,
      title: 'Chapter One',
      localPath: '/data/books/audiobooks/book-1/001.mp3',
      remoteUrl: 'https://example.org/001.mp3',
      durationMs: 60_000,
      byteSize: 1024,
    },
    {
      id: 'book-1#1',
      bookId: 'book-1',
      trackIndex: 1,
      title: 'Chapter Two',
      localPath: '/data/books/audiobooks/book-1/002.mp3',
      remoteUrl: 'https://example.org/002.mp3',
      durationMs: 30_000,
      byteSize: 2048,
    },
  ];
}

export function fakeBookMeta(overrides: Partial<AudiobookBookMeta> = {}): AudiobookBookMeta {
  return {
    id: 'book-1',
    title: 'Pride and Prejudice',
    author: 'Jane Austen',
    coverPath: '/covers/book-1.jpg',
    ...overrides,
  };
}

export type HarnessOverrides = {
  tracks?: AudiobookTrackDtoLike[];
  book?: AudiobookBookMeta | null;
  local?: TimedProgress;
  remote?: TimedProgress;
  now?: () => number;
  mediaSession?: MediaSessionLike | null;
  convertFileSrc?: (path: string) => string | Promise<string>;
  readFileBytes?: (path: string) => Promise<Uint8Array>;
  fileExists?: (path: string) => Promise<boolean> | boolean;
  downloadTracks?: NonNullable<AudiobookPlayerDeps['downloadTracks']>;
  downloadChapter?: NonNullable<AudiobookPlayerDeps['downloadChapter']>;
  removeOfflineAudio?: NonNullable<AudiobookPlayerDeps['removeOfflineAudio']>;
  deleteChapterDownload?: NonNullable<AudiobookPlayerDeps['deleteChapterDownload']>;
  saveTracks?: NonNullable<AudiobookPlayerDeps['saveTracks']>;
  createAudioGraph?: NonNullable<AudiobookPlayerDeps['createAudioGraph']>;
  saveReadingSession?: AudiobookPlayerDeps['saveReadingSession'];
};

const activeStores: AudiobookPlayerStore[] = [];

export function cleanupPlayerHarnesses(): void {
  for (const store of activeStores.splice(0)) {
    try {
      store.closePlayer();
    } catch {}
  }
}

export function createPlayerHarness(overrides: HarnessOverrides = {}) {
  const audio = new FakeAudio();
  const mediaSession = (
    overrides.mediaSession === undefined ? createFakeMediaSession() : overrides.mediaSession
  ) as FakeMediaSession;
  const loadBook = vi.fn(async () =>
    overrides.book !== undefined ? overrides.book : fakeBookMeta(),
  );
  const loadTracks = vi.fn(async () => overrides.tracks ?? smallTracks());
  const loadLocalProgress = vi.fn(async () => overrides.local ?? null);
  const loadRemoteProgress = vi.fn(async () => overrides.remote ?? null);
  const saveProgress = vi.fn(async () => {});
  const saveReadingSession = vi.fn(overrides.saveReadingSession ?? (async () => {}));
  const convertFileSrc = vi.fn(
    overrides.convertFileSrc ??
      ((path: string): string => `asset://localhost/${encodeURIComponent(path)}`),
  );
  const fileExists = vi.fn(overrides.fileExists ?? (async () => true));
  const downloadTracks = vi.fn(
    overrides.downloadTracks ??
      (async () => {
        throw new Error('downloadTracks not configured');
      }),
  );
  const downloadChapter = vi.fn(
    overrides.downloadChapter ??
      (async () => {
        throw new Error('downloadChapter not configured');
      }),
  );
  const removeOfflineAudio = vi.fn(
    overrides.removeOfflineAudio ??
      (async (bookId: string) => ({
        bookId,
        removedFiles: 0,
        bytesFreed: 0,
      })),
  );
  const deleteChapterDownload = vi.fn(
    overrides.deleteChapterDownload ??
      (async (bookId: string) => ({
        bookId,
        removedFiles: 0,
        bytesFreed: 0,
      })),
  );
  const saveTracks = vi.fn(overrides.saveTracks ?? (async () => {}));
  const createAudioGraph = vi.fn(overrides.createAudioGraph ?? (() => null));

  const deps: AudiobookPlayerDeps = {
    loadBook,
    loadTracks,
    loadLocalProgress,
    loadRemoteProgress,
    saveProgress,
    saveReadingSession,
    createAudio: () => audio,
    convertFileSrc,
    ...(overrides.readFileBytes ? { readFileBytes: overrides.readFileBytes } : {}),
    fileExists,
    downloadTracks,
    downloadChapter,
    removeOfflineAudio,
    deleteChapterDownload,
    saveTracks,
    createAudioGraph,
    getMediaSession: () => mediaSession,
    ...(overrides.now ? { now: overrides.now } : {}),
  };

  const store = new AudiobookPlayerStore(deps);
  activeStores.push(store);

  return {
    store,
    deps,
    audio,
    mediaSession,
    loadBook,
    loadTracks,
    loadLocalProgress,
    loadRemoteProgress,
    saveProgress,
    saveReadingSession,
    convertFileSrc,
    fileExists,
    downloadTracks,
    downloadChapter,
    removeOfflineAudio,
    deleteChapterDownload,
    saveTracks,
    createAudioGraph,
  };
}
