import { get } from 'svelte/store';
import { convertFileSrc } from '@tauri-apps/api/core';
import { i18n } from '$lib/shared/i18n';
import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
import {
  deleteChapterDownload,
  downloadAudiobook,
  downloadAudiobookChapter,
  getAudiobookTracks,
  removeOfflineAudio,
  saveAudiobookTracks,
  type DownloadAudiobookChapterInput,
  type DownloadAudiobookInput,
  type DownloadAudiobookResult,
  type DownloadedAudiobookTrack,
  type RemoveOfflineAudioResult,
  type SaveAudiobookTrackInput,
} from '$lib/shared/api/audiobookApi';
import { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';
import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
import { TauriViewerAdapter } from '$lib/shared/ports/adapters/tauri/TauriViewerAdapter';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import { correctedNowIso } from '$lib/shared/stores/clockOffset.svelte';
import { libraryState } from '$lib/shared/stores/LibraryDomainState.svelte';
import { readerState } from '$lib/shared/stores/ReaderDomainState.svelte';
import {
  audiobookOpenPosition,
  audiobookProgressOf,
  type AudiobookTrack,
} from '$lib/shared/sync/audiobookProgress';
import { SupabaseProgressSync } from '$lib/shared/sync/SupabaseProgressSync';
import {
  createReadingSessionTracker,
  type ReadingSessionTracker,
  type TrackedReadingSession,
} from '$lib/shared/stores/readingSessionTracker';
import {
  AUDIOBOOK_VOLUME_BOOST_LEVELS,
  SILENCE_BOOST_PLAYBACK_RATE,
  createWebAudioEffectGraph,
  isWebAudioSafeSource,
  readSkipSilencePreference,
  readVolumeBoostPreference,
  writeSkipSilencePreference,
  writeVolumeBoostPreference,
  type AudioEffectGraph,
  type AudioEffectGraphFactory,
  type AudiobookVolumeBoost,
} from './audiobookAudioEffects';
import { registerAudiobookPlayingCheck } from '$lib/shared/audio/uiSounds';

export const AUDIOBOOK_PLAYBACK_RATES = [0.75, 1, 1.25, 1.5, 1.75, 2, 2.5] as const;
export const AUDIOBOOK_PLAYBACK_RATE_PRESETS = [1, 1.25, 1.5, 2] as const;
export const AUDIOBOOK_MIN_PLAYBACK_RATE = 0.5;
export const AUDIOBOOK_MAX_PLAYBACK_RATE = 2.5;
export const AUDIOBOOK_PLAYBACK_RATE_STEP = 0.05;
export type AudiobookPlaybackRate = number;
export const AUDIOBOOK_PLAYBACK_RATE_STORAGE_KEY = 'nexo.audiobook.playbackRateByBook';
export const DEFAULT_AUDIOBOOK_PLAYBACK_RATE: AudiobookPlaybackRate = 1;
export const AUDIOBOOK_SKIP_INTERVALS = [10, 15, 30, 45, 60] as const;
export const AUDIOBOOK_SKIP_INTERVAL_OPTIONS = [10, 15, 30, 45] as const;
export type AudiobookSkipIntervalSeconds = (typeof AUDIOBOOK_SKIP_INTERVALS)[number];
export const DEFAULT_SKIP_BACK_SECONDS: AudiobookSkipIntervalSeconds = 15;
export const DEFAULT_SKIP_FORWARD_SECONDS: AudiobookSkipIntervalSeconds = 30;
export const AUDIOBOOK_SKIP_BACK_STORAGE_KEY = 'nexo.audiobook.skipBackSeconds';
export const AUDIOBOOK_SKIP_FORWARD_STORAGE_KEY = 'nexo.audiobook.skipForwardSeconds';
export const SMART_REWIND_THRESHOLD_MS = 60_000;
export const SMART_REWIND_AMOUNT_MS = 4_000;
export const SLEEP_TIMER_FADE_OUT_MS = 5_000;
export type SleepTimerMode = 'off' | 'minutes' | 'end_of_chapter';
export const AUDIOBOOK_SLEEP_TIMER_MINUTES = [15, 30, 45, 60] as const;
export const PROGRESS_SYNC_INTERVAL_MS = 10_000;
export const SLEEP_TIMER_TICK_MS = 1_000;

export type AudiobookBookMeta = {
  id: string;
  title: string;
  author?: string | null;
  coverPath?: string | null;
};

export type AudiobookTrackDtoLike = {
  id?: string;
  bookId?: string;
  trackIndex: number;
  title: string;
  localPath?: string | null;
  remoteUrl?: string | null;
  durationMs: number;
  byteSize?: number;
};

export type AudiobookTrackItem = {
  id: string;
  trackIndex: number;
  title: string;
  localPath: string;
  remoteUrl: string | null;
  fileName: string;
  url: string;
  durationMs: number;
  byteSize: number;
};

export type TimedProgress = { cfiLocation: string; updatedAt: string } | null;

export interface AudioEngine {
  src: string;
  currentTime: number;
  duration: number;
  playbackRate: number;
  paused: boolean;
  volume?: number;
  play(): Promise<void>;
  pause(): void;
  load(): void;
  addEventListener(type: string, listener: () => void): void;
  removeEventListener(type: string, listener: () => void): void;
}

export type MediaSessionActionName =
  'play' | 'pause' | 'seekbackward' | 'seekforward' | 'seekto' | 'previoustrack' | 'nexttrack';

export type MediaSessionLike = {
  metadata: unknown;
  playbackState?: 'none' | 'paused' | 'playing';
  setActionHandler: (action: string, handler: ((details?: unknown) => void) | null) => void;
  setPositionState?: (state?: {
    duration?: number;
    position?: number;
    playbackRate?: number;
  }) => void;
};

export type AudiobookProgressSaveInput = {
  bookId: string;
  cfiLocation: string;
  percentage: number;
  locatorJson: string;
  chapterIndex: number;
};

export type AudiobookSessionEvent = {
  startedAt: string;
  endedAt?: string;
  durationSeconds: number;
  startPercentage?: number;
  endPercentage?: number;
};

export type AudiobookPlayerDeps = {
  loadBook: (bookId: string) => Promise<AudiobookBookMeta | null> | AudiobookBookMeta | null;
  loadTracks: (bookId: string) => Promise<AudiobookTrackDtoLike[]>;
  loadLocalProgress: (bookId: string) => Promise<TimedProgress>;
  loadRemoteProgress: (bookId: string) => Promise<TimedProgress>;
  saveProgress: (input: AudiobookProgressSaveInput) => Promise<void> | void;
  saveReadingSession: (bookId: string, event: AudiobookSessionEvent) => Promise<void> | void;
  createAudio: () => AudioEngine;
  convertFileSrc: (path: string) => string | Promise<string>;
  readFileBytes?: (path: string) => Promise<Uint8Array>;
  fileExists?: (path: string) => Promise<boolean> | boolean;
  downloadTracks?: (input: DownloadAudiobookInput) => Promise<DownloadAudiobookResult>;
  downloadChapter?: (input: DownloadAudiobookChapterInput) => Promise<DownloadedAudiobookTrack>;
  removeOfflineAudio?: (bookId: string) => Promise<RemoveOfflineAudioResult>;
  deleteChapterDownload?: (bookId: string, trackIndex: number) => Promise<RemoveOfflineAudioResult>;
  saveTracks?: (bookId: string, tracks: SaveAudiobookTrackInput[]) => Promise<void>;
  createAudioGraph?: AudioEffectGraphFactory;
  now?: () => number;
  getMediaSession?: () => MediaSessionLike | null;
};

const MEDIA_SESSION_ACTIONS: readonly MediaSessionActionName[] = [
  'play',
  'pause',
  'seekbackward',
  'seekforward',
  'seekto',
  'previoustrack',
  'nexttrack',
];

function fileNameFromPath(path: string): string {
  const normalized = path.replace(/\\/g, '/');
  const parts = normalized.split('/');
  return parts[parts.length - 1] ?? '';
}

function isDirectUrl(value: string): boolean {
  return /^(https?:\/\/|asset:\/\/|blob:|data:)/i.test(value);
}

function clamp(value: number, min: number, max: number): number {
  if (!Number.isFinite(value)) return min;
  return Math.min(Math.max(value, min), max);
}

function toTrackDuration(value: number): number {
  return Number.isFinite(value) && value > 0 ? value : 0;
}

function audioMimeTypeForPath(path: string): string {
  const lower = path.trim().toLowerCase();
  if (lower.endsWith('.mp3')) return 'audio/mpeg';
  if (lower.endsWith('.m4b') || lower.endsWith('.m4a') || lower.endsWith('.aac')) {
    return 'audio/mp4';
  }
  if (lower.endsWith('.ogg') || lower.endsWith('.opus')) return 'audio/ogg';
  if (lower.endsWith('.flac')) return 'audio/flac';
  if (lower.endsWith('.wav')) return 'audio/wav';
  return 'audio/mpeg';
}

function normalizePlaybackRate(value: number): number {
  return Math.round(value * 100) / 100;
}

function isValidPlaybackRate(value: unknown): value is AudiobookPlaybackRate {
  return (
    typeof value === 'number' &&
    Number.isFinite(value) &&
    value >= AUDIOBOOK_MIN_PLAYBACK_RATE &&
    value <= AUDIOBOOK_MAX_PLAYBACK_RATE
  );
}

function readPlaybackRateMap(): Record<string, number> {
  try {
    const raw = globalThis.localStorage?.getItem(AUDIOBOOK_PLAYBACK_RATE_STORAGE_KEY);
    if (!raw) return {};
    const parsed: unknown = JSON.parse(raw);
    if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) return {};
    return parsed as Record<string, number>;
  } catch {
    return {};
  }
}

function writePlaybackRateMap(map: Record<string, number>): void {
  try {
    globalThis.localStorage?.setItem(AUDIOBOOK_PLAYBACK_RATE_STORAGE_KEY, JSON.stringify(map));
  } catch {
    // Best-effort persistence: playback still works when storage is blocked.
  }
}

export function readPlaybackRateForBook(bookId: string): AudiobookPlaybackRate {
  if (!bookId) return DEFAULT_AUDIOBOOK_PLAYBACK_RATE;
  const rate = readPlaybackRateMap()[bookId];
  return isValidPlaybackRate(rate) ? rate : DEFAULT_AUDIOBOOK_PLAYBACK_RATE;
}

export function writePlaybackRateForBook(bookId: string, rate: AudiobookPlaybackRate): void {
  if (!bookId) return;
  const map = readPlaybackRateMap();
  map[bookId] = rate;
  writePlaybackRateMap(map);
}

function isValidSkipInterval(value: unknown): value is AudiobookSkipIntervalSeconds {
  return (
    typeof value === 'number' && (AUDIOBOOK_SKIP_INTERVALS as readonly number[]).includes(value)
  );
}

export function readSkipBackSeconds(): AudiobookSkipIntervalSeconds {
  try {
    const raw = globalThis.localStorage?.getItem(AUDIOBOOK_SKIP_BACK_STORAGE_KEY);
    if (!raw) return DEFAULT_SKIP_BACK_SECONDS;
    const parsed = Number(raw);
    return isValidSkipInterval(parsed) ? parsed : DEFAULT_SKIP_BACK_SECONDS;
  } catch {
    return DEFAULT_SKIP_BACK_SECONDS;
  }
}

export function writeSkipBackSeconds(seconds: AudiobookSkipIntervalSeconds): void {
  try {
    globalThis.localStorage?.setItem(AUDIOBOOK_SKIP_BACK_STORAGE_KEY, String(seconds));
  } catch {
    // Best-effort preference; the in-memory setting still works.
  }
}

export function readSkipForwardSeconds(): AudiobookSkipIntervalSeconds {
  try {
    const raw = globalThis.localStorage?.getItem(AUDIOBOOK_SKIP_FORWARD_STORAGE_KEY);
    if (!raw) return DEFAULT_SKIP_FORWARD_SECONDS;
    const parsed = Number(raw);
    return isValidSkipInterval(parsed) ? parsed : DEFAULT_SKIP_FORWARD_SECONDS;
  } catch {
    return DEFAULT_SKIP_FORWARD_SECONDS;
  }
}

export function writeSkipForwardSeconds(seconds: AudiobookSkipIntervalSeconds): void {
  try {
    globalThis.localStorage?.setItem(AUDIOBOOK_SKIP_FORWARD_STORAGE_KEY, String(seconds));
  } catch {
    // Best-effort preference; the in-memory setting still works.
  }
}

export class AudiobookPlayerStore {
  bookId = $state<string | null>(null);
  title = $state('');
  author = $state('');
  coverUrl = $state<string | null>(null);
  tracks = $state<AudiobookTrackItem[]>([]);
  currentTrackIndex = $state(0);
  positionMs = $state(0);
  durationMs = $state(0);
  isPlaying = $state(false);
  playbackRate = $state<AudiobookPlaybackRate>(1);
  sleepTimerRemainingMs = $state<number | null>(null);
  sleepTimerMode = $state<SleepTimerMode>('off');
  sleepTimerMinutes = $state<number | null>(null);
  error = $state<string | null>(null);
  isLoading = $state(false);
  isDownloadingOffline = $state(false);
  downloadingChapterIndices = $state<number[]>([]);
  isRemovingOfflineAudio = $state(false);
  offlineDownloadError = $state<string | null>(null);
  volumeBoost = $state<AudiobookVolumeBoost>(readVolumeBoostPreference());
  skipSilence = $state<boolean>(readSkipSilencePreference());
  skipBackSeconds = $state<AudiobookSkipIntervalSeconds>(readSkipBackSeconds());
  skipForwardSeconds = $state<AudiobookSkipIntervalSeconds>(readSkipForwardSeconds());

  get isFullyOffline(): boolean {
    return (
      this.tracks.length > 0 && this.tracks.every((track) => track.localPath.trim().length > 0)
    );
  }

  get effectsRequireOffline(): boolean {
    return this.tracks.length > 0 && !this.isFullyOffline;
  }

  get missingOfflineCount(): number {
    return this.tracks.filter(
      (track) => track.localPath.trim() === '' && (track.remoteUrl ?? '').trim() !== '',
    ).length;
  }

  get hasRemovableOfflineAudio(): boolean {
    return this.tracks.some(
      (track) => track.localPath.trim() !== '' && (track.remoteUrl ?? '').trim() !== '',
    );
  }

  get isSilenceBoosted(): boolean {
    return this.silenceBoostActive;
  }

  get hasAudioEffectGraph(): boolean {
    return this.audioGraph !== null;
  }

  sampleAudioLevels(barCount: number): number[] | null {
    if (!this.isPlaying) return null;
    return this.audioGraph?.sampleFrequencyLevels?.(barCount) ?? null;
  }

  totalDurationMs = $derived.by(() =>
    this.tracks.reduce((sum, track) => sum + Math.max(0, toTrackDuration(track.durationMs)), 0),
  );

  totalElapsedMs = $derived.by(() => {
    if (this.tracks.length === 0) return 0;
    const index = clamp(this.currentTrackIndex, 0, this.tracks.length - 1);
    const before = this.tracks
      .slice(0, index)
      .reduce((sum, track) => sum + toTrackDuration(track.durationMs), 0);
    const current = this.tracks[index];
    const limit = Math.max(0, current ? toTrackDuration(current.durationMs) : this.durationMs);
    const position = limit > 0 ? clamp(this.positionMs, 0, limit) : Math.max(0, this.positionMs);
    return before + position;
  });

  get currentTrack(): AudiobookTrackItem | null {
    return this.tracks[this.currentTrackIndex] ?? null;
  }

  private readonly deps: AudiobookPlayerDeps;
  private readonly now: () => number;
  private readonly tracker: ReadingSessionTracker;
  private audio: AudioEngine | null = null;
  private audioHandlers: Array<{ type: string; listener: () => void }> = [];
  private pendingSeekMs: number | null = null;
  private progressTimer: ReturnType<typeof setInterval> | null = null;
  private sleepTickTimer: ReturnType<typeof setInterval> | null = null;
  private lastSleepTickMs = 0;
  private unloadHandler: (() => void) | null = null;
  private mediaSessionHandlersAttached = false;
  private audioGraph: AudioEffectGraph | null = null;
  private silenceBoostActive = false;
  private pausedAtMs: number | null = null;
  private manualSeekWhilePaused = false;
  private sleepFadeOriginalVolume: number | null = null;
  private activeBlobUrl: string | null = null;
  private trackLoadToken = 0;
  private openToken = 0;

  constructor(deps: AudiobookPlayerDeps) {
    this.deps = deps;
    this.now = deps.now ?? (() => Date.now());
    this.tracker = createReadingSessionTracker(this.now);
  }

  async openAndPlay(bookId: string, bookMeta?: AudiobookBookMeta | null): Promise<void> {
    this.openToken += 1;
    const token = this.openToken;
    this.teardown(true);
    this.isLoading = true;
    this.error = null;

    try {
      const [loadedBook, loadedTracks, local, remote] = await Promise.all([
        bookMeta !== undefined && bookMeta !== null
          ? Promise.resolve(bookMeta)
          : Promise.resolve(this.deps.loadBook(bookId)).catch(() => null),
        this.deps.loadTracks(bookId),
        Promise.resolve(this.deps.loadLocalProgress(bookId)).catch(() => null),
        Promise.resolve(this.deps.loadRemoteProgress(bookId)).catch(() => null),
      ]);

      if (token !== this.openToken) return;

      const sorted = [...loadedTracks].sort((a, b) => a.trackIndex - b.trackIndex);
      if (sorted.length === 0) {
        this.error = 'empty';
        this.isLoading = false;
        return;
      }

      const convert = this.deps.convertFileSrc;
      const tracks = await Promise.all(
        sorted.map(async (dto, index): Promise<AudiobookTrackItem> => {
          const localPath = (dto.localPath ?? '').trim();
          const remoteUrl = (dto.remoteUrl ?? '').trim() || null;
          const url = await this.resolveTrackUrl(localPath, remoteUrl, convert);
          return {
            id: dto.id ?? `${bookId}#${dto.trackIndex ?? index}`,
            trackIndex: index,
            title: dto.title,
            localPath,
            remoteUrl,
            fileName: fileNameFromPath(localPath) || `${String(index + 1).padStart(3, '0')}.mp3`,
            url,
            durationMs: toTrackDuration(dto.durationMs),
            byteSize: Number.isFinite(dto.byteSize) ? Math.max(0, dto.byteSize ?? 0) : 0,
          };
        }),
      );

      if (token !== this.openToken) return;

      let coverUrl: string | null = null;
      const coverPath = loadedBook?.coverPath ?? null;
      if (coverPath) {
        if (isDirectUrl(coverPath)) {
          coverUrl = coverPath;
        } else {
          try {
            coverUrl = await convert(coverPath);
          } catch {
            coverUrl = coverPath;
          }
        }
      }

      if (token !== this.openToken) return;

      this.bookId = bookId;
      this.title = loadedBook?.title ?? '';
      this.author = loadedBook?.author ?? '';
      this.coverUrl = coverUrl;
      this.tracks = tracks;
      this.playbackRate = readPlaybackRateForBook(bookId);
      this.sleepTimerMode = 'off';
      this.sleepTimerRemainingMs = null;
      this.sleepTimerMinutes = null;
      this.error = null;

      const open = audiobookOpenPosition(local, remote);
      const startIndex = clamp(open?.trackIndex ?? 0, 0, tracks.length - 1);
      const targetTrack = tracks[startIndex]!;
      const startPosition =
        targetTrack.durationMs > 0
          ? clamp(open?.positionMs ?? 0, 0, targetTrack.durationMs)
          : clamp(open?.positionMs ?? 0, 0, Number.MAX_SAFE_INTEGER);

      this.attachUnloadListener();
      this.attachMediaSessionHandlers();
      await this.startTrack(startIndex, startPosition, true, false);
    } catch {
      if (token !== this.openToken) return;
      this.error = 'load-failed';
      this.bookId = null;
      this.tracks = [];
      this.isPlaying = false;
    } finally {
      if (token === this.openToken) this.isLoading = false;
    }
  }

  private async resolveTrackUrl(
    localPath: string,
    remoteUrl: string | null,
    convert: (path: string) => string | Promise<string>,
  ): Promise<string> {
    if (localPath !== '') {
      let localExists = true;
      if (this.deps.fileExists) {
        try {
          localExists = await this.deps.fileExists(localPath);
        } catch {
          localExists = false;
        }
      }
      if (localExists) {
        try {
          return await convert(localPath);
        } catch {
          // fall through to the remote URL when conversion fails
        }
      }
    }
    if (remoteUrl) return remoteUrl;
    return localPath;
  }

  async applyLocalTrackPaths(
    updates: ReadonlyArray<{ index: number; localPath: string }>,
  ): Promise<void> {
    const convert = this.deps.convertFileSrc;
    for (const update of updates) {
      const track = this.tracks.find((candidate) => candidate.trackIndex === update.index);
      if (!track || update.localPath.trim() === '') continue;
      track.localPath = update.localPath;
      try {
        track.url = await convert(update.localPath);
      } catch {
        track.url = update.localPath;
      }
    }
  }

  async downloadMissingTracks(): Promise<void> {
    if (!this.bookId || this.isDownloadingOffline) return;
    const bookId = this.bookId;
    const missing = this.tracks.filter(
      (track) => track.localPath.trim() === '' && (track.remoteUrl ?? '').trim() !== '',
    );
    if (missing.length === 0) return;
    const downloadTracks = this.deps.downloadTracks;
    const saveTracks = this.deps.saveTracks;
    if (!downloadTracks || !saveTracks) return;
    this.isDownloadingOffline = true;
    this.offlineDownloadError = null;
    try {
      const result = await downloadTracks({
        transferId: crypto.randomUUID(),
        bookId,
        tracks: missing.map((track) => ({
          index: track.trackIndex,
          remoteUrl: track.remoteUrl ?? '',
          byteSize: track.byteSize,
        })),
        coverUrl: null,
        preserveExisting: true,
      });
      const downloadedByIndex = new Map(result.tracks.map((track) => [track.index, track]));
      const merged: SaveAudiobookTrackInput[] = this.tracks.map((track) => {
        const downloaded = downloadedByIndex.get(track.trackIndex);
        return {
          trackIndex: track.trackIndex,
          title: track.title,
          localPath: downloaded?.localPath ?? track.localPath,
          remoteUrl: track.remoteUrl,
          durationMs: track.durationMs,
          byteSize: downloaded?.bytes ?? track.byteSize,
        };
      });
      await saveTracks(bookId, merged);
      await this.applyLocalTrackPaths(
        result.tracks.map((track) => ({ index: track.index, localPath: track.localPath })),
      );
      if (this.title) {
        try {
          pushToast(
            'success',
            i18n.t(get(i18n.locale), 'downloads.completedToast', { title: this.title }),
          );
        } catch {
          // Best-effort toast; never fail offline download completion.
        }
      }
    } catch (err) {
      this.offlineDownloadError = err instanceof Error ? err.message : String(err);
    } finally {
      this.isDownloadingOffline = false;
    }
  }

  async downloadChapter(trackIndex: number): Promise<void> {
    if (!this.bookId) return;
    if (this.downloadingChapterIndices.includes(trackIndex)) return;
    const bookId = this.bookId;
    const target = this.tracks.find((track) => track.trackIndex === trackIndex);
    if (!target) return;
    const remoteUrl = (target.remoteUrl ?? '').trim();
    if (target.localPath.trim() !== '' || remoteUrl === '') return;
    const downloadChapterFn = this.deps.downloadChapter;
    const saveTracks = this.deps.saveTracks;
    if (!downloadChapterFn || !saveTracks) return;

    this.downloadingChapterIndices = [...this.downloadingChapterIndices, trackIndex];
    this.offlineDownloadError = null;
    try {
      const downloaded = await downloadChapterFn({
        transferId: crypto.randomUUID(),
        bookId,
        track: {
          index: target.trackIndex,
          remoteUrl,
          byteSize: target.byteSize,
        },
      });
      if (this.bookId !== bookId) return;
      const merged: SaveAudiobookTrackInput[] = this.tracks.map((track) => {
        if (track.trackIndex !== downloaded.index) {
          return {
            trackIndex: track.trackIndex,
            title: track.title,
            localPath: track.localPath,
            remoteUrl: track.remoteUrl,
            durationMs: track.durationMs,
            byteSize: track.byteSize,
          };
        }
        return {
          trackIndex: track.trackIndex,
          title: track.title,
          localPath: downloaded.localPath,
          remoteUrl: track.remoteUrl,
          durationMs: track.durationMs,
          byteSize: downloaded.bytes > 0 ? downloaded.bytes : track.byteSize,
        };
      });
      await saveTracks(bookId, merged);
      if (this.bookId !== bookId) return;
      await this.applyLocalTrackPaths([
        { index: downloaded.index, localPath: downloaded.localPath },
      ]);
      const updated = this.tracks.find((track) => track.trackIndex === downloaded.index);
      if (updated && downloaded.bytes > 0) {
        updated.byteSize = downloaded.bytes;
      }
    } catch (err) {
      if (this.bookId === bookId) {
        this.offlineDownloadError = err instanceof Error ? err.message : String(err);
      }
    } finally {
      this.downloadingChapterIndices = this.downloadingChapterIndices.filter(
        (idx) => idx !== trackIndex,
      );
    }
  }

  async deleteChapterDownload(trackIndex: number): Promise<void> {
    if (!this.bookId) return;
    const bookId = this.bookId;
    const target = this.tracks.find((track) => track.trackIndex === trackIndex);
    if (!target) return;
    const remoteUrl = (target.remoteUrl ?? '').trim();
    if (target.localPath.trim() === '' || remoteUrl === '') return;
    const deleteChapterFn = this.deps.deleteChapterDownload;
    if (!deleteChapterFn) return;

    this.offlineDownloadError = null;
    try {
      await deleteChapterFn(bookId, trackIndex);
      if (this.bookId !== bookId) return;
      const track = this.tracks.find((candidate) => candidate.trackIndex === trackIndex);
      if (track && (track.remoteUrl ?? '').trim() !== '') {
        track.localPath = '';
        track.url = track.remoteUrl!;
      }
      if (!this.isFullyOffline) {
        this.audioGraph?.dispose();
        this.audioGraph = null;
        this.restorePlaybackRate();
      }
    } catch (err) {
      if (this.bookId === bookId) {
        this.offlineDownloadError = err instanceof Error ? err.message : String(err);
      }
    }
  }

  async removeOfflineAudio(): Promise<void> {
    if (!this.bookId || this.isRemovingOfflineAudio || !this.hasRemovableOfflineAudio) return;
    const bookId = this.bookId;
    const removeFn = this.deps.removeOfflineAudio;
    if (!removeFn) return;

    this.isRemovingOfflineAudio = true;
    this.offlineDownloadError = null;
    try {
      await removeFn(bookId);
      if (this.bookId !== bookId) return;
      for (const track of this.tracks) {
        const remoteUrl = (track.remoteUrl ?? '').trim();
        if (remoteUrl !== '') {
          track.localPath = '';
          track.url = remoteUrl;
        }
      }
      if (!this.isFullyOffline) {
        this.audioGraph?.dispose();
        this.audioGraph = null;
        this.restorePlaybackRate();
      }
    } catch (err) {
      if (this.bookId === bookId) {
        this.offlineDownloadError = err instanceof Error ? err.message : String(err);
      }
    } finally {
      this.isRemovingOfflineAudio = false;
    }
  }

  async togglePlayPause(): Promise<void> {
    if (this.isPlaying) {
      this.pausePlayback();
      return;
    }
    await this.playPlayback();
  }

  async playPlayback(): Promise<void> {
    if (!this.bookId || !this.audio) return;
    if (
      !this.isPlaying &&
      this.pausedAtMs !== null &&
      !this.manualSeekWhilePaused &&
      this.now() - this.pausedAtMs >= SMART_REWIND_THRESHOLD_MS
    ) {
      const rewoundMs = Math.max(0, this.positionMs - SMART_REWIND_AMOUNT_MS);
      this.positionMs = rewoundMs;
      try {
        this.audio.currentTime = rewoundMs / 1000;
      } catch {}
    }
    this.pausedAtMs = null;
    this.manualSeekWhilePaused = false;
    try {
      this.audioGraph?.resume();
      await this.audio.play();
      if (!this.bookId || this.audio?.paused) return;
      this.applyPlayingState();
    } catch {
      this.error = 'playback-failed';
      this.isPlaying = false;
      this.stopProgressTimer();
      this.stopSleepTick();
    }
  }

  pausePlayback(): void {
    if (!this.bookId) return;
    try {
      this.audio?.pause();
    } catch {}
    this.applyPausedState();
    this.persistProgress();
    this.endListeningSession();
  }

  seekTo(trackIndex: number, positionMs: number): void {
    if (this.tracks.length === 0) return;
    if (!this.isPlaying) {
      this.manualSeekWhilePaused = true;
    }
    const index = clamp(Math.trunc(trackIndex), 0, this.tracks.length - 1);
    const track = this.tracks[index]!;
    const maxPosition = toTrackDuration(track.durationMs) || Number.MAX_SAFE_INTEGER;
    const position = clamp(Math.round(positionMs), 0, maxPosition);

    if (index === this.currentTrackIndex && this.audio) {
      this.positionMs = position;
      try {
        this.audio.currentTime = position / 1000;
      } catch {}
      this.updateMediaPositionState();
      this.persistProgress();
      return;
    }

    void this.startTrack(index, position, this.isPlaying, true);
  }

  setSkipBackSeconds(seconds: number): void {
    if (!isValidSkipInterval(seconds)) return;
    this.skipBackSeconds = seconds;
    writeSkipBackSeconds(seconds);
  }

  setSkipForwardSeconds(seconds: number): void {
    if (!isValidSkipInterval(seconds)) return;
    this.skipForwardSeconds = seconds;
    writeSkipForwardSeconds(seconds);
  }

  skipBack(seconds: number = this.skipBackSeconds): void {
    if (this.tracks.length === 0) return;
    const deltaMs = Math.max(1, Math.round(seconds * 1000));
    const target = this.positionMs - deltaMs;
    if (target >= 0) {
      this.seekTo(this.currentTrackIndex, target);
      return;
    }
    const previousIndex = this.currentTrackIndex - 1;
    if (previousIndex < 0) {
      this.seekTo(0, 0);
      return;
    }
    if (!this.isPlaying) {
      this.manualSeekWhilePaused = true;
    }
    const previous = this.tracks[previousIndex]!;
    const previousDuration = toTrackDuration(previous.durationMs);
    const previousPosition = Math.max(0, previousDuration + target);
    void this.startTrack(previousIndex, previousPosition, this.isPlaying, true);
  }

  skipForward(seconds: number = this.skipForwardSeconds): void {
    if (this.tracks.length === 0) return;
    const deltaMs = Math.max(1, Math.round(seconds * 1000));
    const current = this.tracks[this.currentTrackIndex]!;
    const currentDuration = toTrackDuration(current.durationMs) || this.durationMs;
    const target = this.positionMs + deltaMs;
    if (currentDuration <= 0 || target <= currentDuration) {
      this.seekTo(this.currentTrackIndex, target);
      return;
    }
    const nextIndex = this.currentTrackIndex + 1;
    if (nextIndex >= this.tracks.length) {
      this.seekTo(this.currentTrackIndex, currentDuration);
      return;
    }
    if (!this.isPlaying) {
      this.manualSeekWhilePaused = true;
    }
    const next = this.tracks[nextIndex]!;
    const overflow = target - currentDuration;
    const nextDuration = toTrackDuration(next.durationMs);
    const nextPosition = nextDuration > 0 ? Math.min(overflow, nextDuration) : overflow;
    void this.startTrack(nextIndex, nextPosition, this.isPlaying, true);
  }

  skipBack15s(): void {
    this.skipBack();
  }

  skipForward30s(): void {
    this.skipForward();
  }

  nextChapter(): void {
    if (this.tracks.length === 0) return;
    const nextIndex = this.currentTrackIndex + 1;
    if (nextIndex >= this.tracks.length) return;
    void this.startTrack(nextIndex, 0, this.isPlaying, true);
  }

  previousChapter(): void {
    if (this.tracks.length === 0) return;
    if (this.currentTrackIndex <= 0) {
      this.seekTo(0, 0);
      return;
    }
    void this.startTrack(this.currentTrackIndex - 1, 0, this.isPlaying, true);
  }

  setPlaybackRate(rate: number): void {
    if (!isValidPlaybackRate(rate)) return;
    const normalized = normalizePlaybackRate(rate);
    this.playbackRate = normalized;
    if (this.bookId) writePlaybackRateForBook(this.bookId, normalized);
    if (this.audio && !this.silenceBoostActive) this.audio.playbackRate = normalized;
    this.updateMediaPositionState();
  }

  setVolumeBoost(level: number): void {
    if (!(AUDIOBOOK_VOLUME_BOOST_LEVELS as readonly number[]).includes(level)) return;
    this.volumeBoost = level as AudiobookVolumeBoost;
    writeVolumeBoostPreference(this.volumeBoost);
    this.audioGraph?.setGain(this.volumeBoost);
  }

  cycleVolumeBoost(): void {
    const index = (AUDIOBOOK_VOLUME_BOOST_LEVELS as readonly number[]).indexOf(this.volumeBoost);
    const next = AUDIOBOOK_VOLUME_BOOST_LEVELS[(index + 1) % AUDIOBOOK_VOLUME_BOOST_LEVELS.length]!;
    this.setVolumeBoost(next);
  }

  setSkipSilence(enabled: boolean): void {
    this.skipSilence = enabled;
    writeSkipSilencePreference(enabled);
    this.audioGraph?.setSkipSilenceEnabled(enabled);
    if (!enabled) this.restorePlaybackRate();
  }

  toggleSkipSilence(): void {
    this.setSkipSilence(!this.skipSilence);
  }

  private restorePlaybackRate(): void {
    this.silenceBoostActive = false;
    if (this.audio) this.audio.playbackRate = this.playbackRate;
  }

  private handleSilenceChange(silent: boolean): void {
    if (silent && this.skipSilence && this.isPlaying && this.audio) {
      this.silenceBoostActive = true;
      this.audio.playbackRate = SILENCE_BOOST_PLAYBACK_RATE;
    } else if (!silent || !this.skipSilence || !this.isPlaying) {
      this.restorePlaybackRate();
    }
  }

  private ensureAudioGraph(audio: AudioEngine): void {
    if (this.audioGraph || !this.deps.createAudioGraph) return;
    const src = audio.src ?? '';
    if (!this.isFullyOffline && !src.startsWith('blob:') && !src.startsWith('data:')) return;
    const graph = this.deps.createAudioGraph(audio, (silent) => this.handleSilenceChange(silent), {
      initialGain: this.volumeBoost,
      skipSilenceEnabled: this.skipSilence,
    });
    if (!graph) return;
    this.audioGraph = graph;
    graph.setGain(this.volumeBoost);
    graph.setSkipSilenceEnabled(this.skipSilence);
  }

  private revokeActiveBlobUrl(): void {
    if (!this.activeBlobUrl) return;
    const url = this.activeBlobUrl;
    this.activeBlobUrl = null;
    try {
      URL.revokeObjectURL(url);
    } catch {
      // Best-effort cleanup.
    }
  }

  private resetAudioElement(): void {
    this.audioGraph?.dispose();
    this.audioGraph = null;
    this.silenceBoostActive = false;
    try {
      this.audio?.pause();
    } catch {}
    if (this.audio) {
      for (const { type, listener } of this.audioHandlers) {
        try {
          this.audio.removeEventListener(type, listener);
        } catch {}
      }
      try {
        this.audio.src = '';
      } catch {}
    }
    this.audioHandlers = [];
    this.audio = null;
  }

  setSleepTimer(mode: SleepTimerMode, minutes?: number): void {
    if (mode === 'off') {
      this.clearSleepTimer();
      return;
    }
    if (mode === 'end_of_chapter') {
      this.stopSleepTick();
      this.sleepTimerMode = 'end_of_chapter';
      this.sleepTimerRemainingMs = null;
      this.sleepTimerMinutes = null;
      return;
    }
    const totalMinutes =
      minutes === undefined || !Number.isFinite(minutes) || minutes <= 0 ? 30 : minutes;
    const totalMs = Math.round(totalMinutes * 60_000);
    if (totalMs > SLEEP_TIMER_FADE_OUT_MS) {
      this.restoreSleepFadeVolume();
    }
    this.sleepTimerMode = 'minutes';
    this.sleepTimerMinutes = totalMinutes;
    this.sleepTimerRemainingMs = totalMs;
    this.stopSleepTick();
    if (this.isPlaying) this.startSleepTick();
  }

  closePlayer(): void {
    this.openToken += 1;
    this.teardown(true);
  }

  private teardown(persist: boolean): void {
    if (persist && this.bookId) this.persistProgress();
    if (this.tracker.activeBookId) this.endListeningSession();
    this.stopProgressTimer();
    this.stopSleepTick();
    this.clearSleepTimer();
    this.detachUnloadListener();
    this.detachMediaSessionHandlers();
    this.clearMediaSessionState();
    this.trackLoadToken += 1;
    this.resetAudioElement();
    this.revokeActiveBlobUrl();
    this.pendingSeekMs = null;
    this.pausedAtMs = null;
    this.manualSeekWhilePaused = false;
    this.sleepFadeOriginalVolume = null;
    this.isPlaying = false;
    this.bookId = null;
    this.title = '';
    this.author = '';
    this.coverUrl = null;
    this.tracks = [];
    this.currentTrackIndex = 0;
    this.positionMs = 0;
    this.durationMs = 0;
    this.playbackRate = 1;
    this.error = null;
    this.isLoading = false;
    this.isDownloadingOffline = false;
    this.downloadingChapterIndices = [];
    this.isRemovingOfflineAudio = false;
    this.offlineDownloadError = null;
    this.sleepTimerMode = 'off';
    this.sleepTimerRemainingMs = null;
    this.sleepTimerMinutes = null;
  }

  private ensureAudio(): AudioEngine {
    if (this.audio) return this.audio;
    const audio = this.deps.createAudio();
    this.audio = audio;
    this.audioHandlers = [
      { type: 'timeupdate', listener: () => this.onTimeUpdate() },
      { type: 'ended', listener: () => this.handleTrackEnded() },
      { type: 'play', listener: () => this.applyPlayingState() },
      {
        type: 'pause',
        listener: () => {
          if (this.isPlaying) this.applyPausedState();
        },
      },
      { type: 'loadedmetadata', listener: () => this.onLoadedMetadata() },
      { type: 'durationchange', listener: () => this.onDurationChange() },
      {
        type: 'error',
        listener: () => {
          if (!this.bookId) return;
          this.error = 'playback-failed';
          this.isPlaying = false;
          this.stopProgressTimer();
          this.stopSleepTick();
        },
      },
    ];
    for (const { type, listener } of this.audioHandlers) {
      audio.addEventListener(type, listener);
    }
    return audio;
  }

  private async startTrack(
    index: number,
    positionMs: number,
    shouldPlay: boolean,
    persist: boolean,
  ): Promise<void> {
    if (this.tracks.length === 0) return;
    const clampedIndex = clamp(Math.trunc(index), 0, this.tracks.length - 1);
    const track = this.tracks[clampedIndex]!;
    const maxPosition = toTrackDuration(track.durationMs) || Number.MAX_SAFE_INTEGER;
    const nextPosition = clamp(Math.round(positionMs), 0, maxPosition);

    this.currentTrackIndex = clampedIndex;
    this.positionMs = nextPosition;
    this.durationMs = track.durationMs;

    const loadToken = ++this.trackLoadToken;
    let resolvedSrc = track.url;
    let createdBlobUrl: string | null = null;
    if (
      track.localPath.trim() !== '' &&
      this.deps.readFileBytes &&
      typeof URL !== 'undefined' &&
      typeof URL.createObjectURL === 'function'
    ) {
      try {
        const bytes = await this.deps.readFileBytes(track.localPath);
        if (loadToken !== this.trackLoadToken) return;
        const buffer = new Uint8Array(bytes.byteLength);
        buffer.set(bytes);
        const blob = new Blob([buffer], { type: audioMimeTypeForPath(track.localPath) });
        createdBlobUrl = URL.createObjectURL(blob);
        resolvedSrc = createdBlobUrl;
      } catch {
        if (loadToken !== this.trackLoadToken) return;
        resolvedSrc = track.url;
      }
    }

    if (loadToken !== this.trackLoadToken) {
      if (createdBlobUrl) {
        try {
          URL.revokeObjectURL(createdBlobUrl);
        } catch {}
      }
      return;
    }

    this.revokeActiveBlobUrl();
    this.activeBlobUrl = createdBlobUrl;

    // Never route a cross-origin URL through an already-attached Web Audio
    // MediaElementAudioSourceNode, or WebView2 will zero out the audio output.
    if (this.audioGraph && !isWebAudioSafeSource(resolvedSrc)) {
      this.resetAudioElement();
    }

    const audio = this.ensureAudio();
    this.pendingSeekMs = nextPosition;
    audio.src = resolvedSrc;
    this.silenceBoostActive = false;
    this.ensureAudioGraph(audio);
    this.audioGraph?.resetSilence();
    audio.playbackRate = this.playbackRate;
    try {
      audio.load();
    } catch {}
    try {
      audio.currentTime = nextPosition / 1000;
    } catch {}
    this.updateMediaMetadata();
    this.updateMediaPositionState();

    if (persist) this.persistProgress();

    if (shouldPlay) {
      await this.playPlayback();
    } else {
      try {
        audio.pause();
      } catch {}
      this.applyPausedState();
    }
  }

  private applyPlayingState(): void {
    if (!this.bookId || !this.audio) return;
    if (this.isPlaying) return;
    this.isPlaying = true;
    this.error = null;
    this.startProgressTimer();
    if (this.sleepTimerMode === 'minutes' && this.sleepTimerRemainingMs !== null) {
      this.startSleepTick();
    }
    this.beginListeningSession();
    this.updateMediaPositionState();
  }

  private applyPausedState(): void {
    const wasPlaying = this.isPlaying;
    this.isPlaying = false;
    if (wasPlaying) {
      this.pausedAtMs = this.now();
      this.manualSeekWhilePaused = false;
    }
    this.restorePlaybackRate();
    this.audioGraph?.resetSilence();
    this.stopProgressTimer();
    this.stopSleepTick();
    this.updateMediaPositionState();
  }

  private onTimeUpdate(): void {
    const audio = this.audio;
    if (!audio || !this.bookId) return;
    const currentMs = Number.isFinite(audio.currentTime)
      ? Math.max(0, Math.round(audio.currentTime * 1000))
      : this.positionMs;
    const track = this.tracks[this.currentTrackIndex];
    const limit = Math.max(
      toTrackDuration(this.durationMs),
      track ? toTrackDuration(track.durationMs) : 0,
    );
    this.positionMs = limit > 0 ? clamp(currentMs, 0, limit) : currentMs;
    this.updateMediaPositionState();
  }

  private onLoadedMetadata(): void {
    const audio = this.audio;
    if (!audio) return;
    if (this.pendingSeekMs !== null) {
      const seek = this.pendingSeekMs;
      this.pendingSeekMs = null;
      this.positionMs = seek;
      try {
        audio.currentTime = seek / 1000;
      } catch {}
    }
    this.onDurationChange();
  }

  private onDurationChange(): void {
    const audio = this.audio;
    if (!audio) return;
    if (Number.isFinite(audio.duration) && audio.duration > 0) {
      const ms = Math.round(audio.duration * 1000);
      this.durationMs = ms;
      const track = this.tracks[this.currentTrackIndex];
      if (track && track.durationMs <= 0) track.durationMs = ms;
    }
    this.updateMediaPositionState();
  }

  private handleTrackEnded(): void {
    if (!this.bookId) return;
    if (this.sleepTimerMode === 'end_of_chapter') {
      const endPosition = this.durationMs > 0 ? this.durationMs : this.positionMs;
      this.positionMs = endPosition;
      this.clearSleepTimer();
      try {
        this.audio?.pause();
      } catch {}
      this.applyPausedState();
      this.persistProgress();
      this.endListeningSession();
      return;
    }

    const nextIndex = this.currentTrackIndex + 1;
    if (nextIndex < this.tracks.length) {
      void this.startTrack(nextIndex, 0, true, true);
      return;
    }

    const endPosition = this.durationMs > 0 ? this.durationMs : this.positionMs;
    this.positionMs = endPosition;
    try {
      this.audio?.pause();
    } catch {}
    this.applyPausedState();
    this.persistProgress();
    this.endListeningSession();
  }

  private startProgressTimer(): void {
    this.stopProgressTimer();
    this.progressTimer = setInterval(() => {
      if (!this.isPlaying) return;
      this.persistProgress();
    }, PROGRESS_SYNC_INTERVAL_MS);
  }

  private stopProgressTimer(): void {
    if (this.progressTimer === null) return;
    clearInterval(this.progressTimer);
    this.progressTimer = null;
  }

  private startSleepTick(): void {
    this.stopSleepTick();
    if (this.sleepTimerMode !== 'minutes' || this.sleepTimerRemainingMs === null) return;
    this.lastSleepTickMs = this.now();
    this.sleepTickTimer = setInterval(() => {
      this.tickSleepTimer();
    }, SLEEP_TIMER_TICK_MS);
  }

  private stopSleepTick(): void {
    if (this.sleepTickTimer === null) return;
    clearInterval(this.sleepTickTimer);
    this.sleepTickTimer = null;
  }

  private tickSleepTimer(): void {
    if (
      !this.isPlaying ||
      this.sleepTimerMode !== 'minutes' ||
      this.sleepTimerRemainingMs === null
    ) {
      this.stopSleepTick();
      return;
    }
    const current = this.now();
    const delta = Math.max(0, current - this.lastSleepTickMs);
    this.lastSleepTickMs = current;
    const remaining = Math.max(0, this.sleepTimerRemainingMs - delta);
    this.sleepTimerRemainingMs = remaining;
    if (remaining <= 0) {
      if (this.audio) {
        try {
          this.audio.volume = 0;
        } catch {}
      }
      this.stopSleepTick();
      this.sleepTimerMode = 'off';
      this.sleepTimerRemainingMs = null;
      this.sleepTimerMinutes = null;
      this.pausePlayback();
      this.restoreSleepFadeVolume();
      return;
    }
    if (remaining <= SLEEP_TIMER_FADE_OUT_MS && this.audio) {
      if (this.sleepFadeOriginalVolume === null) {
        const currentVolume =
          typeof this.audio.volume === 'number' && Number.isFinite(this.audio.volume)
            ? clamp(this.audio.volume, 0, 1)
            : 1;
        this.sleepFadeOriginalVolume = currentVolume;
      }
      const factor = clamp(remaining / SLEEP_TIMER_FADE_OUT_MS, 0, 1);
      try {
        this.audio.volume = this.sleepFadeOriginalVolume * factor;
      } catch {}
    }
  }

  private restoreSleepFadeVolume(): void {
    if (this.sleepFadeOriginalVolume !== null && this.audio) {
      try {
        this.audio.volume = this.sleepFadeOriginalVolume;
      } catch {}
    }
    this.sleepFadeOriginalVolume = null;
  }

  private clearSleepTimer(): void {
    this.stopSleepTick();
    this.sleepTimerMode = 'off';
    this.sleepTimerRemainingMs = null;
    this.sleepTimerMinutes = null;
    this.restoreSleepFadeVolume();
  }

  private progressTracks(): AudiobookTrack[] {
    return this.tracks.map((track, index) => ({
      fileName: track.fileName,
      durationMs:
        index === this.currentTrackIndex && track.durationMs <= 0 && this.durationMs > 0
          ? this.durationMs
          : track.durationMs,
    }));
  }

  private currentPercentage(): number {
    return (
      audiobookProgressOf(this.currentTrackIndex, this.positionMs, this.progressTracks())
        ?.percentage ?? 0
    );
  }

  private persistProgress(): void {
    if (!this.bookId) return;
    const progress = audiobookProgressOf(
      this.currentTrackIndex,
      this.positionMs,
      this.progressTracks(),
    );
    if (!progress) return;
    this.activityListeningSession();
    const input: AudiobookProgressSaveInput = {
      bookId: this.bookId,
      cfiLocation: progress.cfiLocation,
      percentage: progress.percentage,
      locatorJson: progress.locatorJson,
      chapterIndex: Math.max(0, this.currentTrackIndex),
    };
    try {
      void Promise.resolve(this.deps.saveProgress(input)).catch(() => {});
    } catch {}
  }

  private beginListeningSession(): void {
    if (!this.bookId) return;
    const closed = this.tracker.start(this.bookId, this.currentPercentage());
    if (closed) this.saveSession(closed);
  }

  private activityListeningSession(): void {
    if (!this.bookId || this.tracker.activeBookId !== this.bookId) return;
    const closed = this.tracker.activity(this.bookId, this.currentPercentage());
    if (closed) this.saveSession(closed);
  }

  private endListeningSession(): void {
    const closed = this.tracker.end();
    if (closed) this.saveSession(closed);
  }

  private saveSession(session: TrackedReadingSession): void {
    const { bookId, ...event } = session;
    try {
      void Promise.resolve(this.deps.saveReadingSession(bookId, event)).catch(() => {});
    } catch {}
  }

  private attachUnloadListener(): void {
    if (this.unloadHandler || typeof window === 'undefined') return;
    this.unloadHandler = () => {
      this.persistProgress();
    };
    window.addEventListener('beforeunload', this.unloadHandler);
  }

  private detachUnloadListener(): void {
    if (!this.unloadHandler || typeof window === 'undefined') return;
    window.removeEventListener('beforeunload', this.unloadHandler);
    this.unloadHandler = null;
  }

  private getMediaSession(): MediaSessionLike | null {
    if (this.deps.getMediaSession) return this.deps.getMediaSession();
    if (typeof navigator === 'undefined') return null;
    return (navigator as unknown as { mediaSession?: MediaSessionLike }).mediaSession ?? null;
  }

  private attachMediaSessionHandlers(): void {
    const session = this.getMediaSession();
    if (!session) return;
    const handlers: Record<MediaSessionActionName, (details?: unknown) => void> = {
      play: () => {
        void this.playPlayback();
      },
      pause: () => {
        this.pausePlayback();
      },
      seekbackward: () => {
        this.skipBack15s();
      },
      seekforward: () => {
        this.skipForward30s();
      },
      seekto: (details) => {
        const seekTime = (details as { seekTime?: unknown } | undefined)?.seekTime;
        if (typeof seekTime !== 'number' || !Number.isFinite(seekTime)) return;
        this.seekTo(this.currentTrackIndex, Math.max(0, seekTime) * 1000);
      },
      previoustrack: () => {
        this.previousChapter();
      },
      nexttrack: () => {
        this.nextChapter();
      },
    };
    for (const action of MEDIA_SESSION_ACTIONS) {
      try {
        session.setActionHandler(action, handlers[action]);
      } catch {}
    }
    this.mediaSessionHandlersAttached = true;
  }

  private detachMediaSessionHandlers(): void {
    if (!this.mediaSessionHandlersAttached) return;
    const session = this.getMediaSession();
    if (session) {
      for (const action of MEDIA_SESSION_ACTIONS) {
        try {
          session.setActionHandler(action, null);
        } catch {}
      }
    }
    this.mediaSessionHandlersAttached = false;
  }

  private clearMediaSessionState(): void {
    const session = this.getMediaSession();
    if (!session) return;
    if (this.bookId !== null) {
      try {
        session.setPositionState?.(undefined);
      } catch {}
    }
    try {
      session.playbackState = 'none';
    } catch {}
    try {
      session.metadata = null;
    } catch {}
  }

  private updateMediaMetadata(): void {
    const session = this.getMediaSession();
    if (!session) return;
    const track = this.tracks[this.currentTrackIndex];
    const metadataInit: {
      title: string;
      artist: string;
      album: string;
      artwork: Array<{ src: string }>;
    } = {
      title: track?.title ?? this.title,
      artist: this.author,
      album: this.title,
      artwork: this.coverUrl ? [{ src: this.coverUrl }] : [],
    };
    const MetadataCtor = (
      globalThis as unknown as {
        MediaMetadata?: new (init: typeof metadataInit) => unknown;
      }
    ).MediaMetadata;
    let metadata: unknown = metadataInit;
    if (MetadataCtor) {
      try {
        metadata = new MetadataCtor(metadataInit);
      } catch {
        metadata = metadataInit;
      }
    }
    try {
      session.metadata = metadata;
    } catch {}
  }

  private updateMediaPositionState(): void {
    const session = this.getMediaSession();
    if (!session || typeof session.setPositionState !== 'function') return;
    const currentDuration = Number.isFinite(this.durationMs) ? this.durationMs : 0;
    const trackDuration = this.currentTrack ? toTrackDuration(this.currentTrack.durationMs) : 0;
    const durationMs = currentDuration > 0 ? currentDuration : trackDuration;
    if (!Number.isFinite(durationMs) || durationMs <= 0) return;
    const positionMs = Number.isFinite(this.positionMs) ? this.positionMs : 0;
    const duration = durationMs / 1000;
    const position = clamp(positionMs, 0, durationMs) / 1000;
    const playbackRate =
      Number.isFinite(this.playbackRate) && this.playbackRate > 0 ? this.playbackRate : 1;
    try {
      session.setPositionState({
        duration,
        position: clamp(position, 0, duration),
        playbackRate,
      });
    } catch {}
  }
}

const viewerPort = new TauriViewerAdapter();
const outboxDao = new SyncOutboxDao();
const libraryAdapter = new TauriLibraryAdapter();

const defaultDeps: AudiobookPlayerDeps = {
  loadBook: (bookId) => {
    const book = libraryState.getBookById(bookId);
    if (!book) return null;
    return {
      id: book.id,
      title: book.title,
      author: book.author,
      coverPath: book.coverPath ?? null,
    };
  },
  loadTracks: (bookId) => getAudiobookTracks(bookId),
  loadLocalProgress: async (bookId) => {
    const row = await viewerPort.getProgress(bookId);
    return row ? { cfiLocation: row.cfiLocation, updatedAt: row.updatedAt } : null;
  },
  loadRemoteProgress: async (bookId) => {
    const userId = authState.userId;
    if (!userId) return null;
    const row = await new SupabaseProgressSync(userId).fetchProgressForBook(bookId);
    return row ? { cfiLocation: row.cfiLocation, updatedAt: row.updatedAt } : null;
  },
  saveProgress: async (input) => {
    await viewerPort.saveProgress({
      bookId: input.bookId,
      cfiLocation: input.cfiLocation,
      percentage: input.percentage,
      chapterIndex: input.chapterIndex,
    });
    const updatedAt = correctedNowIso();
    libraryState.recordProgress(input.bookId, input.percentage, updatedAt);
    const userId = authState.userId;
    if (!userId) return;
    await outboxDao.addCoalesced(
      'READING_PROGRESS',
      input.bookId,
      'UPSERT',
      JSON.stringify({
        userId,
        bookId: input.bookId,
        cfiLocation: input.cfiLocation,
        percentage: input.percentage,
        locatorJson: input.locatorJson,
        updatedAt,
      }),
    );
  },
  saveReadingSession: (bookId, event) => readerState.saveReadingSession(bookId, event),
  createAudio: () => new Audio() as unknown as AudioEngine,
  convertFileSrc: (path) => convertFileSrc(path),
  readFileBytes: (path) => libraryAdapter.getFileBytes(path),
  fileExists: (path) => libraryAdapter.fileExists(path),
  downloadTracks: (input) => downloadAudiobook(input),
  downloadChapter: (input) => downloadAudiobookChapter(input),
  removeOfflineAudio: (bookId) => removeOfflineAudio(bookId),
  deleteChapterDownload: (bookId, trackIndex) => deleteChapterDownload(bookId, trackIndex),
  saveTracks: (bookId, tracks) => saveAudiobookTracks(bookId, tracks),
  createAudioGraph: createWebAudioEffectGraph,
  getMediaSession: () => {
    if (typeof navigator === 'undefined') return null;
    return (navigator as unknown as { mediaSession?: MediaSessionLike }).mediaSession ?? null;
  },
};

export const audiobookPlayerStore = new AudiobookPlayerStore(defaultDeps);
registerAudiobookPlayingCheck(() => audiobookPlayerStore.isPlaying);
