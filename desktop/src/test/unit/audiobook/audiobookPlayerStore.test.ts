import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { audiobookProgressOf } from '$lib/shared/sync/audiobookProgress';
import {
  AUDIOBOOK_PLAYBACK_RATES,
  AUDIOBOOK_PLAYBACK_RATE_STORAGE_KEY,
  AUDIOBOOK_SKIP_BACK_STORAGE_KEY,
  AUDIOBOOK_SKIP_FORWARD_STORAGE_KEY,
  PROGRESS_SYNC_INTERVAL_MS,
  SLEEP_TIMER_FADE_OUT_MS,
  SMART_REWIND_AMOUNT_MS,
  SMART_REWIND_THRESHOLD_MS,
  readPlaybackRateForBook,
} from '$lib/features/audiobook/audiobookPlayerStore.svelte';
import {
  AUDIOBOOK_SKIP_SILENCE_STORAGE_KEY,
  AUDIOBOOK_VOLUME_BOOST_STORAGE_KEY,
  SILENCE_BOOST_PLAYBACK_RATE,
  readVolumeBoostPreference,
  type AudioEffectGraph,
} from '$lib/features/audiobook/audiobookAudioEffects';
import { ReaderDomainState } from '$lib/shared/stores/ReaderDomainState.svelte';
import type { ViewerPort } from '$lib/shared/ports/ViewerPort';
import { cleanupPlayerHarnesses, createPlayerHarness, smallTracks } from './audiobookTestDoubles';

const BOOK_ID = 'book-1';

function progressTracks() {
  return smallTracks().map((track) => ({
    fileName: (track.localPath ?? '').split('/').pop()!,
    durationMs: track.durationMs,
  }));
}

describe('AudiobookPlayerStore', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    globalThis.localStorage?.removeItem(AUDIOBOOK_SKIP_SILENCE_STORAGE_KEY);
    globalThis.localStorage?.removeItem(AUDIOBOOK_VOLUME_BOOST_STORAGE_KEY);
    globalThis.localStorage?.removeItem(AUDIOBOOK_PLAYBACK_RATE_STORAGE_KEY);
    globalThis.localStorage?.removeItem(AUDIOBOOK_SKIP_BACK_STORAGE_KEY);
    globalThis.localStorage?.removeItem(AUDIOBOOK_SKIP_FORWARD_STORAGE_KEY);
  });

  afterEach(() => {
    cleanupPlayerHarnesses();
    globalThis.localStorage?.removeItem(AUDIOBOOK_SKIP_SILENCE_STORAGE_KEY);
    globalThis.localStorage?.removeItem(AUDIOBOOK_PLAYBACK_RATE_STORAGE_KEY);
    vi.clearAllTimers();
    vi.useRealTimers();
  });

  it('loads offline tracks, resolves cover and starts playback', async () => {
    const harness = createPlayerHarness();
    const { store, audio, mediaSession } = harness;

    await store.openAndPlay(BOOK_ID);

    expect(harness.loadBook).toHaveBeenCalledWith(BOOK_ID);
    expect(harness.loadTracks).toHaveBeenCalledWith(BOOK_ID);
    expect(harness.convertFileSrc).toHaveBeenCalledWith('/data/books/audiobooks/book-1/001.mp3');
    expect(harness.convertFileSrc).toHaveBeenCalledWith('/data/books/audiobooks/book-1/002.mp3');
    expect(harness.convertFileSrc).toHaveBeenCalledWith('/covers/book-1.jpg');

    expect(store.bookId).toBe(BOOK_ID);
    expect(store.title).toBe('Pride and Prejudice');
    expect(store.author).toBe('Jane Austen');
    expect(store.coverUrl).toBe('asset://localhost/%2Fcovers%2Fbook-1.jpg');
    expect(store.tracks).toHaveLength(2);
    expect(store.tracks[0]!.url).toBe(
      'asset://localhost/%2Fdata%2Fbooks%2Faudiobooks%2Fbook-1%2F001.mp3',
    );
    expect(store.tracks[0]!.fileName).toBe('001.mp3');
    expect(store.currentTrackIndex).toBe(0);
    expect(store.positionMs).toBe(0);
    expect(store.durationMs).toBe(60_000);
    expect(store.totalDurationMs).toBe(90_000);
    expect(store.totalElapsedMs).toBe(0);
    expect(store.isPlaying).toBe(true);
    expect(store.error).toBeNull();
    expect(store.isLoading).toBe(false);

    expect(audio.play).toHaveBeenCalledTimes(1);
    expect(audio.src).toBe(store.tracks[0]!.url);
    expect(audio.playbackRate).toBe(1);

    const metadata = mediaSession.metadata as {
      title: string;
      artist: string;
      album: string;
      artwork: Array<{ src: string }>;
    };
    expect(metadata.title).toBe('Chapter One');
    expect(metadata.artist).toBe('Jane Austen');
    expect(metadata.album).toBe('Pride and Prejudice');
    expect(metadata.artwork).toEqual([{ src: store.coverUrl }]);
    for (const action of [
      'play',
      'pause',
      'seekbackward',
      'seekforward',
      'previoustrack',
      'nexttrack',
    ]) {
      expect(mediaSession.handlers.has(action)).toBe(true);
      expect(typeof mediaSession.handlers.get(action)).toBe('function');
    }
  });

  it('resumes from the newer remote position chosen by audiobookOpenPosition', async () => {
    const harness = createPlayerHarness({
      local: { cfiLocation: 'audio:0:5000', updatedAt: '2026-01-01T00:00:00.000Z' },
      remote: { cfiLocation: 'audio:1:12000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });

    await harness.store.openAndPlay(BOOK_ID);

    expect(harness.store.currentTrackIndex).toBe(1);
    expect(harness.store.positionMs).toBe(12_000);
    expect(harness.store.totalElapsedMs).toBe(72_000);
    expect(harness.audio.src).toBe(harness.store.tracks[1]!.url);
    expect(harness.audio.currentTime).toBe(12);
  });

  it('keeps the newer local position over an older remote row', async () => {
    const harness = createPlayerHarness({
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-03T00:00:00.000Z' },
      remote: { cfiLocation: 'audio:1:12000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });

    await harness.store.openAndPlay(BOOK_ID);

    expect(harness.store.currentTrackIndex).toBe(0);
    expect(harness.store.positionMs).toBe(20_000);
    expect(harness.audio.currentTime).toBe(20);
  });

  it('auto-advances on track ended and persists the chapter change', async () => {
    const harness = createPlayerHarness();
    const { store, audio, saveProgress, mediaSession } = harness;

    await store.openAndPlay(BOOK_ID);
    saveProgress.mockClear();

    audio.currentTime = 54;
    audio.emit('timeupdate');
    expect(store.positionMs).toBe(54_000);

    audio.emit('ended');

    expect(store.currentTrackIndex).toBe(1);
    expect(store.positionMs).toBe(0);
    expect(store.durationMs).toBe(30_000);
    expect(store.isPlaying).toBe(true);
    expect(audio.src).toBe(store.tracks[1]!.url);
    expect(audio.play).toHaveBeenCalledTimes(2);
    expect(saveProgress).toHaveBeenCalledWith(
      expect.objectContaining({
        bookId: BOOK_ID,
        cfiLocation: audiobookProgressOf(1, 0, progressTracks())!.cfiLocation,
        percentage: audiobookProgressOf(1, 0, progressTracks())!.percentage,
        locatorJson: audiobookProgressOf(1, 0, progressTracks())!.locatorJson,
        chapterIndex: 1,
      }),
    );
    const metadata = mediaSession.metadata as { title: string };
    expect(metadata.title).toBe('Chapter Two');
  });

  it('stops cleanly at the end of the last chapter', async () => {
    const harness = createPlayerHarness();
    const { store, audio, saveProgress } = harness;

    await store.openAndPlay(BOOK_ID);
    store.seekTo(1, 0);
    saveProgress.mockClear();

    audio.emit('ended');

    expect(store.currentTrackIndex).toBe(1);
    expect(store.isPlaying).toBe(false);
    expect(store.positionMs).toBe(30_000);
    expect(audio.pause).toHaveBeenCalled();
    expect(saveProgress).toHaveBeenCalledWith(
      expect.objectContaining({
        cfiLocation: 'audio:1:30000',
        percentage: 100,
        chapterIndex: 1,
      }),
    );
  });

  it('pauses cleanly at end of chapter with the sleep timer and clears it', async () => {
    const harness = createPlayerHarness();
    const { store, audio, saveProgress } = harness;

    await store.openAndPlay(BOOK_ID);
    store.setSleepTimer('end_of_chapter');
    expect(store.sleepTimerMode).toBe('end_of_chapter');
    saveProgress.mockClear();

    audio.emit('ended');

    expect(store.currentTrackIndex).toBe(0);
    expect(store.isPlaying).toBe(false);
    expect(store.sleepTimerMode).toBe('off');
    expect(store.sleepTimerRemainingMs).toBeNull();
    expect(audio.pause).toHaveBeenCalled();
    expect(saveProgress).toHaveBeenCalledWith(
      expect.objectContaining({ cfiLocation: 'audio:0:60000', percentage: 66.67 }),
    );
  });

  it('counts down a minutes sleep timer while playing and pauses on expiry', async () => {
    const harness = createPlayerHarness();
    const { store, audio, saveProgress } = harness;

    await store.openAndPlay(BOOK_ID);
    store.setSleepTimer('minutes', 15);
    expect(store.sleepTimerMode).toBe('minutes');
    expect(store.sleepTimerMinutes).toBe(15);
    expect(store.sleepTimerRemainingMs).toBe(900_000);

    await vi.advanceTimersByTimeAsync(14 * 60_000);
    expect(store.isPlaying).toBe(true);
    expect(store.sleepTimerRemainingMs).toBe(60_000);

    saveProgress.mockClear();
    await vi.advanceTimersByTimeAsync(60_000);

    expect(store.isPlaying).toBe(false);
    expect(store.sleepTimerMode).toBe('off');
    expect(store.sleepTimerRemainingMs).toBeNull();
    expect(audio.pause).toHaveBeenCalled();
    expect(saveProgress).toHaveBeenCalled();
  });

  it('updates playback speed for supported rates and ignores unsupported ones', async () => {
    const harness = createPlayerHarness();
    const { store, audio } = harness;

    await store.openAndPlay(BOOK_ID);

    for (const rate of AUDIOBOOK_PLAYBACK_RATES) {
      store.setPlaybackRate(rate);
      expect(store.playbackRate).toBe(rate);
      expect(audio.playbackRate).toBe(rate);
    }

    store.setPlaybackRate(1.5);
    store.setPlaybackRate(3);
    expect(store.playbackRate).toBe(1.5);
    expect(audio.playbackRate).toBe(1.5);
  });

  it('remembers playback speed per book without overwriting other books', async () => {
    const harness = createPlayerHarness();
    const { store, audio } = harness;

    await store.openAndPlay('book-a');
    store.setPlaybackRate(1.5);
    expect(store.playbackRate).toBe(1.5);
    expect(audio.playbackRate).toBe(1.5);
    expect(readPlaybackRateForBook('book-a')).toBe(1.5);

    await store.openAndPlay('book-b');
    expect(store.playbackRate).toBe(1);
    store.setPlaybackRate(2);
    expect(store.playbackRate).toBe(2);
    expect(readPlaybackRateForBook('book-b')).toBe(2);
    expect(readPlaybackRateForBook('book-a')).toBe(1.5);

    await store.openAndPlay('book-a');
    expect(store.playbackRate).toBe(1.5);
    expect(audio.playbackRate).toBe(1.5);

    await store.openAndPlay('book-b');
    expect(store.playbackRate).toBe(2);
    expect(audio.playbackRate).toBe(2);
  });

  it('falls back to 1.0x for books without a saved speed', async () => {
    const harness = createPlayerHarness();
    const { store, audio } = harness;

    await store.openAndPlay('fresh-book');
    expect(store.playbackRate).toBe(1);
    expect(audio.playbackRate).toBe(1);
  });

  it('syncs progress every 10 seconds while playing and immediately on pause', async () => {
    const harness = createPlayerHarness();
    const { store, audio, saveProgress } = harness;

    await store.openAndPlay(BOOK_ID);
    audio.currentTime = 30;
    audio.emit('timeupdate');
    expect(store.positionMs).toBe(30_000);

    saveProgress.mockClear();
    await vi.advanceTimersByTimeAsync(PROGRESS_SYNC_INTERVAL_MS);

    const expected = audiobookProgressOf(0, 30_000, progressTracks())!;
    expect(saveProgress).toHaveBeenCalledTimes(1);
    expect(saveProgress).toHaveBeenCalledWith({
      bookId: BOOK_ID,
      cfiLocation: expected.cfiLocation,
      percentage: expected.percentage,
      locatorJson: expected.locatorJson,
      chapterIndex: 0,
    });

    saveProgress.mockClear();
    store.pausePlayback();

    expect(store.isPlaying).toBe(false);
    expect(saveProgress).toHaveBeenCalledTimes(1);
    expect(saveProgress).toHaveBeenCalledWith(
      expect.objectContaining({ cfiLocation: expected.cfiLocation }),
    );

    saveProgress.mockClear();
    await vi.advanceTimersByTimeAsync(PROGRESS_SYNC_INTERVAL_MS * 3);
    expect(saveProgress).not.toHaveBeenCalled();
  });

  it('persists seek and skip operations immediately and crosses chapter boundaries', async () => {
    const harness = createPlayerHarness();
    const { store, audio, saveProgress } = harness;

    await store.openAndPlay(BOOK_ID);
    saveProgress.mockClear();

    store.seekTo(0, 20_000);
    expect(store.positionMs).toBe(20_000);
    expect(audio.currentTime).toBe(20);
    expect(saveProgress).toHaveBeenLastCalledWith(
      expect.objectContaining({ cfiLocation: 'audio:0:20000', chapterIndex: 0 }),
    );

    saveProgress.mockClear();
    store.skipForward30s();
    expect(store.positionMs).toBe(50_000);
    expect(saveProgress).toHaveBeenLastCalledWith(
      expect.objectContaining({ cfiLocation: 'audio:0:50000' }),
    );

    saveProgress.mockClear();
    store.skipForward30s();
    expect(store.currentTrackIndex).toBe(1);
    expect(store.positionMs).toBe(20_000);
    expect(saveProgress).toHaveBeenLastCalledWith(
      expect.objectContaining({ cfiLocation: 'audio:1:20000', chapterIndex: 1 }),
    );

    saveProgress.mockClear();
    store.skipBack15s();
    expect(store.currentTrackIndex).toBe(1);
    expect(store.positionMs).toBe(5_000);
    expect(saveProgress).toHaveBeenLastCalledWith(
      expect.objectContaining({ cfiLocation: 'audio:1:5000' }),
    );

    saveProgress.mockClear();
    store.skipBack15s();
    expect(store.currentTrackIndex).toBe(0);
    expect(store.positionMs).toBe(50_000);
    expect(saveProgress).toHaveBeenLastCalledWith(
      expect.objectContaining({ cfiLocation: 'audio:0:50000' }),
    );

    saveProgress.mockClear();
    store.nextChapter();
    expect(store.currentTrackIndex).toBe(1);
    expect(store.positionMs).toBe(0);
    expect(saveProgress).toHaveBeenLastCalledWith(
      expect.objectContaining({ cfiLocation: 'audio:1:0' }),
    );

    saveProgress.mockClear();
    store.previousChapter();
    expect(store.currentTrackIndex).toBe(0);
    expect(store.positionMs).toBe(0);
    expect(saveProgress).toHaveBeenLastCalledWith(
      expect.objectContaining({ cfiLocation: 'audio:0:0' }),
    );
  });

  it('persists on close, stops audio and clears state and media session', async () => {
    const harness = createPlayerHarness();
    const { store, audio, saveProgress, mediaSession } = harness;

    await store.openAndPlay(BOOK_ID);
    audio.currentTime = 30;
    audio.emit('timeupdate');
    saveProgress.mockClear();

    store.closePlayer();

    expect(saveProgress).toHaveBeenCalledWith(
      expect.objectContaining({ cfiLocation: 'audio:0:30000' }),
    );
    expect(audio.pause).toHaveBeenCalled();
    expect(store.bookId).toBeNull();
    expect(store.title).toBe('');
    expect(store.author).toBe('');
    expect(store.coverUrl).toBeNull();
    expect(store.tracks).toEqual([]);
    expect(store.currentTrackIndex).toBe(0);
    expect(store.positionMs).toBe(0);
    expect(store.durationMs).toBe(0);
    expect(store.isPlaying).toBe(false);
    expect(store.playbackRate).toBe(1);
    expect(store.sleepTimerMode).toBe('off');
    expect(mediaSession.metadata).toBeNull();
    for (const handler of mediaSession.handlers.values()) {
      expect(handler).toBeNull();
    }

    saveProgress.mockClear();
    window.dispatchEvent(new Event('beforeunload'));
    expect(saveProgress).not.toHaveBeenCalled();
  });

  it('persists immediately when the window fires beforeunload', async () => {
    const harness = createPlayerHarness();
    const { store, audio, saveProgress } = harness;

    await store.openAndPlay(BOOK_ID);
    audio.currentTime = 10;
    audio.emit('timeupdate');
    saveProgress.mockClear();

    window.dispatchEvent(new Event('beforeunload'));

    expect(saveProgress).toHaveBeenCalledWith(
      expect.objectContaining({ cfiLocation: 'audio:0:10000' }),
    );
  });

  it('records a listening session when playback pauses', async () => {
    const harness = createPlayerHarness();
    const { store, saveReadingSession } = harness;

    await store.openAndPlay(BOOK_ID);
    await vi.advanceTimersByTimeAsync(60_000);
    saveReadingSession.mockClear();

    store.pausePlayback();

    expect(saveReadingSession).toHaveBeenCalledWith(
      BOOK_ID,
      expect.objectContaining({
        durationSeconds: 60,
        startPercentage: 0,
      }),
    );
  });

  it('dispatches OS media session action handlers to playback controls', async () => {
    const harness = createPlayerHarness();
    const { store, mediaSession } = harness;

    await store.openAndPlay(BOOK_ID);
    const handlers = mediaSession.handlers;

    handlers.get('pause')?.();
    expect(store.isPlaying).toBe(false);

    handlers.get('play')?.();
    await Promise.resolve();
    expect(store.isPlaying).toBe(true);

    harness.audio.currentTime = 30;
    harness.audio.emit('timeupdate');
    handlers.get('seekforward')?.();
    expect(store.positionMs).toBe(60_000);

    handlers.get('seekbackward')?.();
    expect(store.positionMs).toBe(45_000);

    handlers.get('nexttrack')?.();
    expect(store.currentTrackIndex).toBe(1);

    handlers.get('previoustrack')?.();
    expect(store.currentTrackIndex).toBe(0);
  });

  it('syncs OS position state on play, pause, seek, speed change and time updates', async () => {
    const harness = createPlayerHarness();
    const { store, mediaSession, audio } = harness;

    await store.openAndPlay(BOOK_ID);
    expect(mediaSession.setPositionState).toHaveBeenLastCalledWith({
      duration: 60,
      position: 0,
      playbackRate: 1,
    });

    mediaSession.setPositionState.mockClear();
    audio.currentTime = 30;
    audio.emit('timeupdate');
    expect(mediaSession.setPositionState).toHaveBeenLastCalledWith({
      duration: 60,
      position: 30,
      playbackRate: 1,
    });

    store.seekTo(0, 125_000);
    expect(mediaSession.setPositionState).toHaveBeenLastCalledWith({
      duration: 60,
      position: 60,
      playbackRate: 1,
    });

    store.setPlaybackRate(1.5);
    expect(mediaSession.setPositionState).toHaveBeenLastCalledWith({
      duration: 60,
      position: 60,
      playbackRate: 1.5,
    });

    store.pausePlayback();
    expect(mediaSession.setPositionState).toHaveBeenLastCalledWith({
      duration: 60,
      position: 60,
      playbackRate: 1.5,
    });

    await store.playPlayback();
    expect(mediaSession.setPositionState).toHaveBeenLastCalledWith({
      duration: 60,
      position: 60,
      playbackRate: 1.5,
    });

    store.seekTo(0, -5_000);
    expect(mediaSession.setPositionState).toHaveBeenLastCalledWith({
      duration: 60,
      position: 0,
      playbackRate: 1.5,
    });
  });

  it('skips OS position state when duration is zero or NaN', async () => {
    const track = smallTracks()[0]!;
    const zeroHarness = createPlayerHarness({ tracks: [{ ...track, durationMs: 0 }] });

    await zeroHarness.store.openAndPlay(BOOK_ID);
    expect(zeroHarness.mediaSession.setPositionState).not.toHaveBeenCalled();
    zeroHarness.store.setPlaybackRate(1.25);
    zeroHarness.store.seekTo(0, 10_000);
    zeroHarness.store.durationMs = Number.NaN;
    zeroHarness.audio.duration = Number.NaN;
    zeroHarness.audio.currentTime = 5;
    zeroHarness.audio.emit('timeupdate');
    zeroHarness.audio.emit('durationchange');

    expect(zeroHarness.mediaSession.setPositionState).not.toHaveBeenCalled();
  });

  it('registers a seekto handler that seeks to the requested chapter time', async () => {
    const harness = createPlayerHarness();
    const { store, mediaSession } = harness;

    await store.openAndPlay(BOOK_ID);
    const seekto = mediaSession.handlers.get('seekto');
    expect(typeof seekto).toBe('function');

    seekto?.({ seekTime: 25 });
    expect(store.positionMs).toBe(25_000);
    expect(harness.audio.currentTime).toBe(25);

    seekto?.({ seekTime: 999 });
    expect(store.positionMs).toBe(60_000);

    seekto?.({ seekTime: -10 });
    expect(store.positionMs).toBe(0);

    seekto?.({ seekTime: Number.NaN });
    expect(store.positionMs).toBe(0);
  });

  it('clears OS position state and playback state when the player closes', async () => {
    const harness = createPlayerHarness();
    const { store, mediaSession } = harness;

    await store.openAndPlay(BOOK_ID);
    mediaSession.setPositionState.mockClear();

    store.closePlayer();

    expect(mediaSession.setPositionState).toHaveBeenCalledWith(undefined);
    expect(mediaSession.playbackState).toBe('none');
  });

  it('works safely when navigator.mediaSession is absent', async () => {
    const harness = createPlayerHarness({ mediaSession: null });

    await expect(harness.store.openAndPlay(BOOK_ID)).resolves.toBeUndefined();
    expect(harness.store.isPlaying).toBe(true);
  });

  it('reports empty tracks as the empty error state', async () => {
    const harness = createPlayerHarness({ tracks: [] });

    await harness.store.openAndPlay(BOOK_ID);

    expect(harness.store.error).toBe('empty');
    expect(harness.store.bookId).toBeNull();
    expect(harness.store.isLoading).toBe(false);
  });

  it('streams remote_url when localPath is empty instead of converting an empty path', async () => {
    const harness = createPlayerHarness({
      tracks: [
        {
          id: 'book-1#0',
          bookId: 'book-1',
          trackIndex: 0,
          title: 'Chapter One',
          localPath: '',
          remoteUrl: 'https://archive.org/download/item/001.mp3',
          durationMs: 60_000,
          byteSize: 1024,
        },
      ],
    });
    await harness.store.openAndPlay(BOOK_ID);

    expect(harness.store.tracks[0]!.localPath).toBe('');
    expect(harness.store.tracks[0]!.remoteUrl).toBe('https://archive.org/download/item/001.mp3');
    expect(harness.store.tracks[0]!.url).toBe('https://archive.org/download/item/001.mp3');
    expect(harness.audio.src).toBe('https://archive.org/download/item/001.mp3');
    expect(harness.convertFileSrc).not.toHaveBeenCalledWith('');
    expect(harness.store.isFullyOffline).toBe(false);
    expect(harness.store.missingOfflineCount).toBe(1);
  });

  it('falls back to remote_url when the recorded local file no longer exists', async () => {
    const harness = createPlayerHarness({
      tracks: [
        {
          id: 'book-1#0',
          bookId: 'book-1',
          trackIndex: 0,
          title: 'Chapter One',
          localPath: '/data/books/audiobooks/book-1/001.mp3',
          remoteUrl: 'https://archive.org/download/item/001.mp3',
          durationMs: 60_000,
          byteSize: 1024,
        },
      ],
      fileExists: async () => false,
    });
    await harness.store.openAndPlay(BOOK_ID);

    expect(harness.store.tracks[0]!.url).toBe('https://archive.org/download/item/001.mp3');
    expect(harness.audio.src).toBe('https://archive.org/download/item/001.mp3');
  });

  it('downloads only missing tracks and persists merged local paths', async () => {
    const harness = createPlayerHarness({
      tracks: [
        {
          id: 'book-1#0',
          bookId: 'book-1',
          trackIndex: 0,
          title: 'Chapter One',
          localPath: '/data/books/audiobooks/book-1/001.mp3',
          remoteUrl: 'https://archive.org/download/item/001.mp3',
          durationMs: 60_000,
          byteSize: 1024,
        },
        {
          id: 'book-1#1',
          bookId: 'book-1',
          trackIndex: 1,
          title: 'Chapter Two',
          localPath: '',
          remoteUrl: 'https://archive.org/download/item/002.mp3',
          durationMs: 30_000,
          byteSize: 2048,
        },
      ],
      downloadTracks: async () => ({
        bookId: BOOK_ID,
        directory: '/data/books/audiobooks/book-1',
        chaptersCompleted: 1,
        totalChapters: 1,
        bytesDownloaded: 2048,
        totalBytes: 2048,
        tracks: [
          {
            index: 1,
            localPath: '/data/books/audiobooks/book-1/002.mp3',
            bytes: 2048,
          },
        ],
        coverPath: null,
      }),
    });
    await harness.store.openAndPlay(BOOK_ID);

    expect(harness.store.missingOfflineCount).toBe(1);
    await harness.store.downloadMissingTracks();

    expect(harness.downloadTracks).toHaveBeenCalledWith(
      expect.objectContaining({
        bookId: BOOK_ID,
        preserveExisting: true,
        tracks: [
          {
            index: 1,
            remoteUrl: 'https://archive.org/download/item/002.mp3',
            byteSize: 2048,
          },
        ],
      }),
    );
    expect(harness.saveTracks).toHaveBeenCalledWith(BOOK_ID, [
      expect.objectContaining({
        trackIndex: 0,
        localPath: '/data/books/audiobooks/book-1/001.mp3',
      }),
      expect.objectContaining({
        trackIndex: 1,
        localPath: '/data/books/audiobooks/book-1/002.mp3',
      }),
    ]);
    expect(harness.store.tracks[1]!.localPath).toBe('/data/books/audiobooks/book-1/002.mp3');
    expect(harness.store.tracks[1]!.url).toBe(
      'asset://localhost/%2Fdata%2Fbooks%2Faudiobooks%2Fbook-1%2F002.mp3',
    );
    expect(harness.store.isFullyOffline).toBe(true);
    expect(harness.store.isDownloadingOffline).toBe(false);
  });

  it('cycles Voice Boost levels through the gain graph and degrades cleanly without Web Audio', async () => {
    const graph: AudioEffectGraph = {
      setGain: vi.fn(),
      setSkipSilenceEnabled: vi.fn(),
      resume: vi.fn(),
      resetSilence: vi.fn(),
      dispose: vi.fn(),
    };
    const harness = createPlayerHarness({ createAudioGraph: () => graph });
    await harness.store.openAndPlay(BOOK_ID);

    expect(harness.createAudioGraph).toHaveBeenCalledWith(
      harness.audio,
      expect.any(Function),
      expect.objectContaining({ initialGain: 1, skipSilenceEnabled: false }),
    );
    expect(harness.store.volumeBoost).toBe(1);
    expect(harness.store.hasAudioEffectGraph).toBe(true);

    harness.store.setVolumeBoost(1.5);
    expect(harness.store.volumeBoost).toBe(1.5);
    expect(graph.setGain).toHaveBeenLastCalledWith(1.5);

    harness.store.cycleVolumeBoost();
    expect(harness.store.volumeBoost).toBe(2);
    expect(graph.setGain).toHaveBeenLastCalledWith(2);
    expect(harness.audio.playbackRate).toBe(1);

    harness.store.cycleVolumeBoost();
    expect(harness.store.volumeBoost).toBe(1);
    harness.store.setVolumeBoost(99);
    expect(harness.store.volumeBoost).toBe(1);

    cleanupPlayerHarnesses();
    const noGraphHarness = createPlayerHarness();
    await noGraphHarness.store.openAndPlay(BOOK_ID);
    expect(noGraphHarness.store.hasAudioEffectGraph).toBe(false);
    expect(() => noGraphHarness.store.setVolumeBoost(2)).not.toThrow();
    expect(noGraphHarness.store.volumeBoost).toBe(2);
    expect(noGraphHarness.store.isPlaying).toBe(true);
  });

  it('boosts playback to 2.5x during sustained silence and restores the user rate immediately', async () => {
    globalThis.localStorage?.setItem(AUDIOBOOK_SKIP_SILENCE_STORAGE_KEY, 'true');
    let silenceCallback: ((silent: boolean) => void) | null = null;
    const graph: AudioEffectGraph = {
      setGain: vi.fn(),
      setSkipSilenceEnabled: vi.fn(),
      resume: vi.fn(),
      resetSilence: vi.fn(),
      dispose: vi.fn(),
    };
    const harness = createPlayerHarness({
      createAudioGraph: (_audio, callback) => {
        silenceCallback = callback;
        return graph;
      },
    });

    expect(harness.store.skipSilence).toBe(true);
    await harness.store.openAndPlay(BOOK_ID);
    expect(harness.createAudioGraph).toHaveBeenCalledWith(
      harness.audio,
      expect.any(Function),
      expect.objectContaining({ skipSilenceEnabled: true }),
    );
    expect(graph.setSkipSilenceEnabled).toHaveBeenLastCalledWith(true);

    harness.store.setPlaybackRate(1.5);
    expect(harness.audio.playbackRate).toBe(1.5);
    expect(silenceCallback).not.toBeNull();
    silenceCallback!(true);
    expect(harness.store.isSilenceBoosted).toBe(true);
    expect(harness.audio.playbackRate).toBe(SILENCE_BOOST_PLAYBACK_RATE);
    expect(harness.store.playbackRate).toBe(1.5);

    harness.store.setPlaybackRate(2);
    expect(harness.audio.playbackRate).toBe(SILENCE_BOOST_PLAYBACK_RATE);

    silenceCallback!(false);
    expect(harness.store.isSilenceBoosted).toBe(false);
    expect(harness.audio.playbackRate).toBe(2);

    silenceCallback!(true);
    expect(harness.audio.playbackRate).toBe(SILENCE_BOOST_PLAYBACK_RATE);
    harness.store.toggleSkipSilence();
    expect(harness.store.skipSilence).toBe(false);
    expect(globalThis.localStorage?.getItem(AUDIOBOOK_SKIP_SILENCE_STORAGE_KEY)).toBe('false');
    expect(graph.setSkipSilenceEnabled).toHaveBeenLastCalledWith(false);
    expect(harness.store.isSilenceBoosted).toBe(false);
    expect(harness.audio.playbackRate).toBe(2);

    harness.store.setSkipSilence(true);
    silenceCallback!(true);
    expect(harness.store.isSilenceBoosted).toBe(true);
    harness.store.pausePlayback();
    expect(harness.store.isSilenceBoosted).toBe(false);
    expect(harness.audio.playbackRate).toBe(2);
  });

  it('feeds audiobook listening sessions through ReaderDomainState into reading session persistence', async () => {
    const saveSession = vi.fn(async () => ({
      id: 'audio-session-1',
      durationMinutes: 1,
      date: '2026-12-23',
      updatedAtEpochMillis: 1,
    }));
    const viewerPort = {
      saveReadingSession: saveSession,
    } as unknown as ViewerPort;
    const reader = new ReaderDomainState({ viewerPort });
    const statsRefresh = vi.fn(async () => {});
    reader.onStatsRefreshNeeded = statsRefresh;
    const harness = createPlayerHarness({
      saveReadingSession: (bookId, event) => reader.saveReadingSession(bookId, event),
    });

    await harness.store.openAndPlay(BOOK_ID);
    await vi.advanceTimersByTimeAsync(60_000);
    harness.store.pausePlayback();
    await vi.advanceTimersByTimeAsync(0);

    expect(saveSession).toHaveBeenCalledWith(
      expect.objectContaining({
        bookId: BOOK_ID,
        durationSeconds: 60,
        startPercentage: 0,
        endPercentage: expect.any(Number),
      }),
    );
    expect(statsRefresh).toHaveBeenCalledWith(BOOK_ID);
  });

  it('persists volumeBoost in localStorage and exposes effectsRequireOffline when streaming', async () => {
    const first = createPlayerHarness();
    expect(first.store.volumeBoost).toBe(1);

    first.store.setVolumeBoost(1.5);
    expect(globalThis.localStorage?.getItem(AUDIOBOOK_VOLUME_BOOST_STORAGE_KEY)).toBe('1.5');
    expect(readVolumeBoostPreference()).toBe(1.5);

    const restored = createPlayerHarness();
    expect(restored.store.volumeBoost).toBe(1.5);

    const streaming = createPlayerHarness({
      tracks: [
        {
          id: 'stream#0',
          bookId: 'stream',
          trackIndex: 0,
          title: 'Streaming Chapter',
          localPath: '',
          remoteUrl: 'https://example.org/001.mp3',
          durationMs: 60_000,
        },
      ],
    });
    await streaming.store.openAndPlay('stream');
    expect(streaming.store.isFullyOffline).toBe(false);
    expect(streaming.store.effectsRequireOffline).toBe(true);

    await restored.store.openAndPlay(BOOK_ID);
    expect(restored.store.isFullyOffline).toBe(true);
    expect(restored.store.effectsRequireOffline).toBe(false);
  });

  it('applies Smart Rewind (-4s clamped >= 0) only after >= 60s paused without manual seek', async () => {
    let clock = 1_000_000;
    const { store, audio } = createPlayerHarness({ now: () => clock });
    await store.openAndPlay(BOOK_ID);
    store.seekTo(0, 20_000);

    // Paused < 60s -> no rewind
    store.pausePlayback();
    clock += SMART_REWIND_THRESHOLD_MS - 1;
    await store.playPlayback();
    expect(store.positionMs).toBe(20_000);
    expect(audio.currentTime).toBe(20);

    // Paused >= 60s -> rewinds 4s
    store.pausePlayback();
    clock += SMART_REWIND_THRESHOLD_MS;
    await store.playPlayback();
    expect(store.positionMs).toBe(20_000 - SMART_REWIND_AMOUNT_MS);
    expect(audio.currentTime).toBe((20_000 - SMART_REWIND_AMOUNT_MS) / 1000);

    // Clamps to 0 when position < 4s
    store.seekTo(0, 2_000);
    store.pausePlayback();
    clock += SMART_REWIND_THRESHOLD_MS + 10_000;
    await store.playPlayback();
    expect(store.positionMs).toBe(0);
    expect(audio.currentTime).toBe(0);

    // Manual seek while paused suppresses Smart Rewind
    store.seekTo(0, 25_000);
    store.pausePlayback();
    store.seekTo(0, 35_000);
    clock += SMART_REWIND_THRESHOLD_MS + 10_000;
    await store.playPlayback();
    expect(store.positionMs).toBe(35_000);
    expect(audio.currentTime).toBe(35);
  });

  it('fades out volume over the final 5s of sleep timer, pauses at 0, and restores original volume', async () => {
    let clock = 10_000;
    const { store, audio } = createPlayerHarness({ now: () => clock });
    audio.volume = 0.8;
    await store.openAndPlay(BOOK_ID);

    store.setSleepTimer('minutes', 7 / 60);
    expect(audio.volume).toBeCloseTo(0.8, 5);

    clock += 1_000;
    vi.advanceTimersByTime(1_000);
    expect(audio.volume).toBeCloseTo(0.8, 5);

    clock += 2_000;
    vi.advanceTimersByTime(2_000);
    expect(audio.volume).toBeCloseTo(0.8 * (4_000 / SLEEP_TIMER_FADE_OUT_MS), 4);
    expect(store.isPlaying).toBe(true);

    clock += 2_000;
    vi.advanceTimersByTime(2_000);
    expect(audio.volume).toBeCloseTo(0.8 * (2_000 / SLEEP_TIMER_FADE_OUT_MS), 4);

    clock += 2_000;
    vi.advanceTimersByTime(2_000);
    expect(store.isPlaying).toBe(false);
    expect(store.sleepTimerMode).toBe('off');
    expect(audio.volume).toBeCloseTo(0.8, 5);
  });

  it('restores original volume when sleep timer is cancelled during fade-out', async () => {
    let clock = 10_000;
    const { store, audio } = createPlayerHarness({ now: () => clock });
    audio.volume = 0.6;
    await store.openAndPlay(BOOK_ID);

    store.setSleepTimer('minutes', 4 / 60);
    clock += 2_000;
    vi.advanceTimersByTime(2_000);
    expect(audio.volume).toBeLessThan(0.6);

    store.setSleepTimer('off');
    expect(audio.volume).toBeCloseTo(0.6, 5);
  });

  it('supports configurable skip intervals persisted in localStorage', async () => {
    const first = createPlayerHarness();
    expect(first.store.skipBackSeconds).toBe(15);
    expect(first.store.skipForwardSeconds).toBe(30);

    first.store.setSkipBackSeconds(10);
    first.store.setSkipForwardSeconds(45);
    expect(globalThis.localStorage?.getItem(AUDIOBOOK_SKIP_BACK_STORAGE_KEY)).toBe('10');
    expect(globalThis.localStorage?.getItem(AUDIOBOOK_SKIP_FORWARD_STORAGE_KEY)).toBe('45');

    first.store.setSkipBackSeconds(25);
    expect(first.store.skipBackSeconds).toBe(10);

    const second = createPlayerHarness();
    expect(second.store.skipBackSeconds).toBe(10);
    expect(second.store.skipForwardSeconds).toBe(45);

    await second.store.openAndPlay(BOOK_ID);
    second.store.seekTo(0, 12_000);
    second.store.skipBack();
    expect(second.store.positionMs).toBe(2_000);

    second.store.skipForward();
    expect(second.store.positionMs).toBe(47_000);
  });

  it('downloads a single chapter offline, persists track manifest, and updates in-memory url', async () => {
    const streamingTracks = smallTracks().map((track) => ({ ...track, localPath: '' }));
    const harness = createPlayerHarness({
      tracks: streamingTracks,
      downloadChapter: async (input) => ({
        index: input.track.index,
        localPath: `/data/books/audiobooks/${input.bookId}/00${input.track.index + 1}.mp3`,
        bytes: 4096,
      }),
    });
    const { store, downloadChapter, saveTracks } = harness;

    await store.openAndPlay(BOOK_ID);
    expect(store.tracks[1]!.localPath).toBe('');
    expect(store.tracks[1]!.url).toBe('https://example.org/002.mp3');
    expect(store.hasRemovableOfflineAudio).toBe(false);

    await store.downloadChapter(1);

    expect(downloadChapter).toHaveBeenCalledWith(
      expect.objectContaining({
        bookId: BOOK_ID,
        track: expect.objectContaining({
          index: 1,
          remoteUrl: 'https://example.org/002.mp3',
        }),
      }),
    );
    expect(saveTracks).toHaveBeenCalledWith(
      BOOK_ID,
      expect.arrayContaining([
        expect.objectContaining({ trackIndex: 0, localPath: '' }),
        expect.objectContaining({
          trackIndex: 1,
          localPath: '/data/books/audiobooks/book-1/002.mp3',
          byteSize: 4096,
        }),
      ]),
    );
    expect(store.tracks[1]!.localPath).toBe('/data/books/audiobooks/book-1/002.mp3');
    expect(store.tracks[1]!.url).toBe(
      'asset://localhost/%2Fdata%2Fbooks%2Faudiobooks%2Fbook-1%2F002.mp3',
    );
    expect(store.tracks[0]!.localPath).toBe('');
    expect(store.downloadingChapterIndices).toEqual([]);
    expect(store.hasRemovableOfflineAudio).toBe(true);
    expect(store.offlineDownloadError).toBeNull();
  });

  it('deletes a single chapter download while keeping remoteUrl for streaming', async () => {
    const harness = createPlayerHarness({
      deleteChapterDownload: async (bookId) => ({
        bookId,
        removedFiles: 1,
        bytesFreed: 1024,
      }),
    });
    const { store, deleteChapterDownload } = harness;

    await store.openAndPlay(BOOK_ID);
    expect(store.isFullyOffline).toBe(true);

    await store.deleteChapterDownload(0);

    expect(deleteChapterDownload).toHaveBeenCalledWith(BOOK_ID, 0);
    expect(store.tracks[0]!.localPath).toBe('');
    expect(store.tracks[0]!.url).toBe('https://example.org/001.mp3');
    expect(store.tracks[1]!.localPath).toBe('/data/books/audiobooks/book-1/002.mp3');
    expect(store.isFullyOffline).toBe(false);
    expect(store.hasRemovableOfflineAudio).toBe(true);
  });

  it('removes all offline audio while keeping streaming tracks and preserving local-only tracks', async () => {
    const mixedTracks = [
      ...smallTracks(),
      {
        id: 'book-1#2',
        bookId: BOOK_ID,
        trackIndex: 2,
        title: 'Local Bonus',
        localPath: '/data/books/audiobooks/book-1/003.mp3',
        remoteUrl: null,
        durationMs: 15_000,
        byteSize: 512,
      },
    ];
    const harness = createPlayerHarness({
      tracks: mixedTracks,
      removeOfflineAudio: async (bookId) => ({
        bookId,
        removedFiles: 2,
        bytesFreed: 3072,
      }),
    });
    const { store, removeOfflineAudio } = harness;

    await store.openAndPlay(BOOK_ID);
    expect(store.hasRemovableOfflineAudio).toBe(true);

    await store.removeOfflineAudio();

    expect(removeOfflineAudio).toHaveBeenCalledWith(BOOK_ID);
    expect(store.tracks[0]!.localPath).toBe('');
    expect(store.tracks[0]!.url).toBe('https://example.org/001.mp3');
    expect(store.tracks[1]!.localPath).toBe('');
    expect(store.tracks[1]!.url).toBe('https://example.org/002.mp3');
    expect(store.tracks[2]!.localPath).toBe('/data/books/audiobooks/book-1/003.mp3');
    expect(store.hasRemovableOfflineAudio).toBe(false);
    expect(store.isRemovingOfflineAudio).toBe(false);
  });

  it('disposes audioGraph when deleting offline audio transitions to streaming', async () => {
    const dispose = vi.fn();
    const createAudioGraph = vi.fn(() => ({
      setGain: vi.fn(),
      setSkipSilenceEnabled: vi.fn(),
      resetSilence: vi.fn(),
      resume: vi.fn(),
      dispose,
    }));

    const chapterHarness = createPlayerHarness({
      createAudioGraph,
      deleteChapterDownload: async (bookId) => ({
        bookId,
        removedFiles: 1,
        bytesFreed: 1024,
      }),
    });
    await chapterHarness.store.openAndPlay(BOOK_ID);
    expect(chapterHarness.store.hasAudioEffectGraph).toBe(true);

    await chapterHarness.store.deleteChapterDownload(0);
    expect(chapterHarness.store.isFullyOffline).toBe(false);
    expect(chapterHarness.store.hasAudioEffectGraph).toBe(false);
    expect(dispose).toHaveBeenCalledTimes(1);

    const bookHarness = createPlayerHarness({
      createAudioGraph,
      removeOfflineAudio: async (bookId) => ({
        bookId,
        removedFiles: 2,
        bytesFreed: 2048,
      }),
    });
    await bookHarness.store.openAndPlay(BOOK_ID);
    expect(bookHarness.store.hasAudioEffectGraph).toBe(true);

    await bookHarness.store.removeOfflineAudio();
    expect(bookHarness.store.isFullyOffline).toBe(false);
    expect(bookHarness.store.hasAudioEffectGraph).toBe(false);
    expect(dispose).toHaveBeenCalledTimes(2);
  });

  it('rejects cross-origin asset.localhost URLs in isWebAudioSafeSource and loads local tracks as revocable blob URLs', async () => {
    const { isWebAudioSafeSource } = await import('$lib/features/audiobook/audiobookAudioEffects');
    expect(isWebAudioSafeSource('blob:http://tauri.localhost/abc-123')).toBe(true);
    expect(isWebAudioSafeSource('http://asset.localhost/C%3A/books/001.mp3')).toBe(false);
    expect(isWebAudioSafeSource('https://archive.org/download/item/001.mp3')).toBe(false);

    const createObjectURL = vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:local-track-1');
    const revokeObjectURL = vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => undefined);
    try {
      const harness = createPlayerHarness({
        readFileBytes: vi.fn().mockResolvedValue(new Uint8Array([1, 2, 3, 4])),
      });
      await harness.store.openAndPlay(BOOK_ID);
      expect(createObjectURL).toHaveBeenCalledTimes(1);
      expect(harness.audio.src).toBe('blob:local-track-1');

      harness.store.closePlayer();
      expect(revokeObjectURL).toHaveBeenCalledWith('blob:local-track-1');
    } finally {
      createObjectURL.mockRestore();
      revokeObjectURL.mockRestore();
    }
  });
});
