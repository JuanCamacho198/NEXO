import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { afterEach, describe, expect, it, vi } from 'vitest';
import AudiobookPlayerShell from '$lib/features/audiobook/AudiobookPlayerShell.svelte';
import type { HighlightDto, ReaderBook, SaveHighlightInput } from '$lib/shared/types';
import type { ViewerPort } from '$lib/shared/ports/ViewerPort';
import type { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';
import type { TranslationPort } from '$lib/shared/ports/TranslationPort';
import type { DictionaryActions } from '$lib/shared/dictionary/captureFromSelection';
import {
  createBookmarksState,
  type BookmarkItem,
} from '$lib/features/reader/chrome/bookmarksState.svelte';
import { cleanupPlayerHarnesses, createPlayerHarness } from '../audiobook/audiobookTestDoubles';
import type { AudiobookTranscriptPort } from '$lib/features/audiobook/useAudiobookTranscript.svelte';

type AudiobookBook = ReaderBook & {
  narrator?: string | null;
  narrators?: string[] | null;
  language?: string | null;
};

const t = (key: string): string => key;

function fakeBook(overrides: Partial<AudiobookBook> = {}): AudiobookBook {
  return {
    id: 'book-1',
    title: 'Pride and Prejudice',
    author: 'Jane Austen',
    format: 'audiobook',
    currentPage: 0,
    totalPages: 0,
    progressPercentage: 0,
    coverPath: '/covers/book-1.jpg',
    minutesRead: 0,
    updatedAt: '2026-01-01T00:00:00.000Z',
    createdAt: '2026-01-01T00:00:00.000Z',
    filePath: '/data/books/audiobooks/book-1',
    chapterCount: 2,
    ...overrides,
  };
}

function fakeTracks() {
  return [
    {
      id: 'book-1#0',
      bookId: 'book-1',
      trackIndex: 0,
      title: 'Chapter One',
      localPath: '/data/books/audiobooks/book-1/001.mp3',
      remoteUrl: 'https://example.org/001.mp3',
      durationMs: 754_000,
      byteSize: 1024,
    },
    {
      id: 'book-1#1',
      bookId: 'book-1',
      trackIndex: 1,
      title: 'Chapter Two',
      localPath: '/data/books/audiobooks/book-1/002.mp3',
      remoteUrl: 'https://example.org/002.mp3',
      durationMs: 3_723_000,
      byteSize: 2048,
    },
  ];
}

function selectTextRange(element: Element, start: number, end: number): void {
  const walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT);
  let charIndex = 0;
  let startNode: Text | null = null;
  let startOffset = 0;
  let endNode: Text | null = null;
  let endOffset = 0;
  while (walker.nextNode()) {
    const node = walker.currentNode as Text;
    const length = node.textContent?.length ?? 0;
    const nextIndex = charIndex + length;
    if (!startNode && start >= charIndex && start < nextIndex) {
      startNode = node;
      startOffset = start - charIndex;
    }
    if (startNode && end >= charIndex && end <= nextIndex) {
      endNode = node;
      endOffset = end - charIndex;
      break;
    }
    charIndex = nextIndex;
  }
  if (!startNode || !endNode) throw new Error('Selection offsets not found');
  const range = document.createRange();
  range.setStart(startNode, startOffset);
  range.setEnd(endNode, endOffset);
  const selection = window.getSelection()!;
  selection.removeAllRanges();
  selection.addRange(range);
}

function createFakeBookmarks(initial: BookmarkItem[] = []) {
  const rows = [...initial];
  const listBookmarks = vi.fn(async (bookId?: string) =>
    rows.filter((row) => !bookId || row.bookId === bookId).map((row) => ({ ...row })),
  );
  const saveBookmark = vi.fn(async (input: BookmarkItem) => {
    rows.push({ ...input });
  });
  const deleteBookmark = vi.fn(async (id: string) => {
    const index = rows.findIndex((row) => row.id === id);
    if (index >= 0) rows.splice(index, 1);
  });
  const viewerPort = {
    listBookmarks,
    saveBookmark,
    deleteBookmark,
  } as unknown as ViewerPort;
  const outboxDao = { add: vi.fn().mockResolvedValue('outbox-id') } as unknown as SyncOutboxDao;
  const state = createBookmarksState({ viewerPort, outboxDao });
  return { state, rows, listBookmarks, saveBookmark, deleteBookmark };
}

describe('AudiobookPlayerShell', () => {
  afterEach(() => cleanupPlayerHarnesses());

  it('renders cover, title, author, narrator, and fires back', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      book: {
        id: 'book-1',
        title: 'Pride and Prejudice',
        author: 'Jane Austen',
        coverPath: '/covers/book-1.jpg',
      },
    });
    const bookmarks = createFakeBookmarks();
    const onBack = vi.fn();
    render(AudiobookPlayerShell, {
      props: {
        book: fakeBook({ narrators: ['Rosalind Clarke'] }),
        t,
        onBack,
        player: harness.store,
        bookmarks: bookmarks.state,
      },
    });

    expect(screen.getByText('Pride and Prejudice')).toBeInTheDocument();
    expect(screen.getByText('Jane Austen')).toBeInTheDocument();
    expect(screen.getByTestId('audiobook-player-narrator')).toBeInTheDocument();
    expect(screen.getByTestId('audiobook-player-cover')).toBeInTheDocument();
    const coverButton = screen.getByTestId('audiobook-player-cover-button');
    await fireEvent.click(coverButton);
    expect(screen.getByTestId('cover-lightbox-modal')).toBeInTheDocument();
    await fireEvent.click(screen.getByTestId('cover-lightbox-close'));
    expect(screen.queryByTestId('cover-lightbox-modal')).not.toBeInTheDocument();
    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-backdrop')).toBeInTheDocument(),
    );
    await waitFor(() => expect(screen.getByText('Chapter One')).toBeInTheDocument());
    expect(screen.getByTestId('audiobook-player-shell')).toHaveAttribute('data-layout', 'audio');
    expect(screen.queryByTestId('audiobook-player-companion')).not.toBeInTheDocument();

    await fireEvent.click(screen.getByTestId('audiobook-player-layout-split'));
    expect(screen.getByTestId('audiobook-player-shell')).toHaveAttribute('data-layout', 'split');
    await waitFor(() => expect(screen.getByText('Chapter Two')).toBeInTheDocument());
    expect(screen.getByTestId('audiobook-player-chapters')).toBeInTheDocument();
    expect(harness.loadTracks).toHaveBeenCalledWith('book-1');
    expect(harness.store.isPlaying).toBe(true);

    await fireEvent.click(screen.getByTestId('audiobook-player-back'));
    expect(onBack).toHaveBeenCalledTimes(1);
    expect(harness.store.isPlaying).toBe(true);
  });

  it('shows the not-found copy when the book row vanished', () => {
    const harness = createPlayerHarness();
    const bookmarks = createFakeBookmarks();
    render(AudiobookPlayerShell, {
      props: { book: null, t, onBack: vi.fn(), player: harness.store, bookmarks: bookmarks.state },
    });
    expect(screen.getByText('audiobook.player.notFound')).toBeInTheDocument();
    expect(harness.loadTracks).not.toHaveBeenCalled();
  });

  it('wires transport, waveform scrubber, quick actions and chapter jump to the store', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const bookmarks = createFakeBookmarks();
    const { store } = harness;
    render(AudiobookPlayerShell, {
      props: { book: fakeBook(), t, onBack: vi.fn(), player: store, bookmarks: bookmarks.state },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    expect(screen.getByTestId('audiobook-player-waveform')).toBeInTheDocument();
    expect(store.positionMs).toBe(20_000);
    expect(screen.getByTestId('audiobook-player-elapsed')).toHaveTextContent('0:20');
    expect(screen.getByTestId('audiobook-player-remaining')).toHaveTextContent('-12:14');
    expect(screen.getByTestId('audiobook-player-progress')).toHaveTextContent(
      'audiobook.player.bookProgress',
    );

    const scrubber = screen.getByTestId('audiobook-player-scrubber') as HTMLInputElement;
    expect(scrubber.value).toBe('20000');
    await fireEvent.input(scrubber, { target: { value: '60000' } });
    expect(store.positionMs).toBe(60_000);

    await fireEvent.click(screen.getByTestId('audiobook-player-skip-forward'));
    expect(store.positionMs).toBe(90_000);
    await fireEvent.click(screen.getByTestId('audiobook-player-skip-back'));
    expect(store.positionMs).toBe(75_000);

    await fireEvent.click(screen.getByTestId('audiobook-player-toggle'));
    await waitFor(() => expect(store.isPlaying).toBe(false));
    await fireEvent.click(screen.getByTestId('audiobook-player-toggle'));
    await waitFor(() => expect(store.isPlaying).toBe(true));

    const speedAction = screen.getByTestId('audiobook-player-action-speed');
    expect(speedAction).toHaveTextContent('1.0x');
    await fireEvent.click(speedAction);
    expect(screen.getByTestId('audiobook-player-speed-menu')).toBeInTheDocument();
    await fireEvent.click(screen.getByTestId('audiobook-player-speed-1.5'));
    expect(store.playbackRate).toBe(1.5);
    expect(screen.getByTestId('audiobook-player-action-speed')).toHaveTextContent('1.5x');

    await fireEvent.click(screen.getByTestId('audiobook-player-action-sleep'));
    await fireEvent.click(screen.getByTestId('audiobook-player-sleep-15'));
    expect(store.sleepTimerMode).toBe('minutes');
    expect(store.sleepTimerMinutes).toBe(15);
    expect(screen.getByTestId('audiobook-player-sleep-badge')).toHaveTextContent('15:00');

    await fireEvent.click(screen.getByTestId('audiobook-player-action-sleep'));
    await fireEvent.click(screen.getByTestId('audiobook-player-sleep-60'));
    expect(store.sleepTimerMinutes).toBe(60);
    expect(screen.getByTestId('audiobook-player-sleep-badge')).toHaveTextContent('1:00:00');

    await fireEvent.click(screen.getByTestId('audiobook-player-action-sleep'));
    await fireEvent.click(screen.getByTestId('audiobook-player-sleep-end_of_chapter'));
    expect(store.sleepTimerMode).toBe('end_of_chapter');
    expect(store.sleepTimerRemainingMs).toBeNull();
    expect(screen.getByTestId('audiobook-player-sleep-badge')).toHaveTextContent(
      'audiobook.player.endOfChapterBadge',
    );

    await fireEvent.click(screen.getByTestId('audiobook-player-action-sleep'));
    await fireEvent.click(screen.getByTestId('audiobook-player-sleep-off'));
    expect(store.sleepTimerMode).toBe('off');
    expect(screen.queryByTestId('audiobook-player-sleep-badge')).not.toBeInTheDocument();

    await fireEvent.click(screen.getByTestId('audiobook-player-action-chapters'));
    expect(screen.getByTestId('audiobook-player-shell')).toHaveAttribute('data-layout', 'split');
    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-chapter-1')).toBeInTheDocument(),
    );
    await fireEvent.click(screen.getByTestId('audiobook-player-chapter-1'));
    expect(store.currentTrackIndex).toBe(1);
    expect(store.positionMs).toBe(0);

    await fireEvent.click(screen.getByTestId('audiobook-player-next-chapter'));
    expect(store.currentTrackIndex).toBe(1);
    await fireEvent.click(screen.getByTestId('audiobook-player-prev-chapter'));
    expect(store.currentTrackIndex).toBe(0);
  });

  it('switches between audio, 50/50 split, text placeholder and fullscreen modes', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const bookmarks = createFakeBookmarks();
    render(AudiobookPlayerShell, {
      props: {
        book: fakeBook(),
        t,
        onBack: vi.fn(),
        player: harness.store,
        bookmarks: bookmarks.state,
      },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    expect(screen.getByTestId('audiobook-player-layout-audio')).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    expect(screen.queryByTestId('audiobook-player-companion')).not.toBeInTheDocument();

    await fireEvent.click(screen.getByTestId('audiobook-player-layout-split'));
    expect(screen.getByTestId('audiobook-player-shell')).toHaveAttribute('data-layout', 'split');
    expect(screen.getByTestId('audiobook-player-companion')).toBeInTheDocument();
    expect(screen.getByTestId('audiobook-player-bookmarks')).toBeInTheDocument();
    expect(screen.getByTestId('audiobook-player-bookmarks-empty')).toBeInTheDocument();

    await fireEvent.click(screen.getByTestId('audiobook-player-companion-tab-text'));
    expect(screen.getByTestId('audiobook-player-follow-along')).toBeInTheDocument();
    expect(screen.getByTestId('audiobook-player-follow-along')).toHaveTextContent(
      'audiobook.player.autoTranscriptTitle',
    );
    expect(screen.getByTestId('audiobook-player-transcript-input')).toBeInTheDocument();

    await fireEvent.click(screen.getByTestId('audiobook-player-companion-tab-chapters'));
    expect(screen.getByTestId('audiobook-player-chapters')).toBeInTheDocument();

    await fireEvent.click(screen.getByTestId('audiobook-player-layout-fullscreen'));
    expect(screen.getByTestId('audiobook-player-shell')).toHaveAttribute(
      'data-layout',
      'fullscreen',
    );
    expect(screen.getByTestId('audiobook-player-companion')).toBeInTheDocument();
    const fullscreenBar = screen.getByTestId('audiobook-player-fullscreen-bar');
    expect(fullscreenBar).toBeInTheDocument();
    expect(screen.getByTestId('audiobook-player-fullscreen-skip-back')).toBeInTheDocument();
    expect(screen.getByTestId('audiobook-player-fullscreen-toggle')).toBeInTheDocument();
    expect(screen.getByTestId('audiobook-player-fullscreen-skip-forward')).toBeInTheDocument();
    expect(fullscreenBar).toHaveTextContent('Chapter One');

    await fireEvent.click(screen.getByTestId('audiobook-player-exit-fullscreen'));
    expect(screen.getByTestId('audiobook-player-shell')).toHaveAttribute('data-layout', 'split');
    expect(screen.queryByTestId('audiobook-player-fullscreen-bar')).not.toBeInTheDocument();
  });

  it('highlights waveform bars for the current chapter and respects reduced motion', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const bookmarks = createFakeBookmarks();
    const { unmount } = render(AudiobookPlayerShell, {
      props: {
        book: fakeBook(),
        t,
        onBack: vi.fn(),
        player: harness.store,
        bookmarks: bookmarks.state,
      },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-waveform')).toBeInTheDocument(),
    );
    const waveform = screen.getByTestId('audiobook-player-waveform');
    const bars = Array.from(waveform.querySelectorAll<HTMLElement>('[data-wave-active]'));
    expect(bars).toHaveLength(24);
    const activeBars = () => bars.filter((bar) => bar.dataset.waveActive === 'true');
    expect(activeBars()).toHaveLength(1);
    expect(waveform.getAttribute('data-visualizer-mode')).not.toBe('idle');

    const scrubber = screen.getByTestId('audiobook-player-scrubber');
    await fireEvent.input(scrubber, { target: { value: '60000' } });
    await waitFor(() => expect(activeBars()).toHaveLength(2));

    unmount();

    const originalMatchMedia = globalThis.matchMedia;
    globalThis.matchMedia = ((query: string) => ({
      matches: true,
      media: query,
      onchange: null,
      addEventListener: () => undefined,
      removeEventListener: () => undefined,
      addListener: () => undefined,
      removeListener: () => undefined,
      dispatchEvent: () => false,
    })) as unknown as typeof window.matchMedia;
    try {
      const reducedHarness = createPlayerHarness({
        tracks: fakeTracks(),
        local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
      });
      render(AudiobookPlayerShell, {
        props: {
          book: fakeBook(),
          t,
          onBack: vi.fn(),
          player: reducedHarness.store,
          bookmarks: createFakeBookmarks().state,
        },
      });
      await waitFor(() =>
        expect(screen.getByTestId('audiobook-player-waveform')).toBeInTheDocument(),
      );
      const reducedWaveform = screen.getByTestId('audiobook-player-waveform');
      expect(reducedWaveform).toHaveAttribute('data-visualizer-mode', 'idle');
    } finally {
      globalThis.matchMedia = originalMatchMedia;
    }
  });

  it('saves an audio bookmark, confirms it and lists it in the companion panel', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const bookmarks = createFakeBookmarks();
    render(AudiobookPlayerShell, {
      props: {
        book: fakeBook(),
        t,
        onBack: vi.fn(),
        player: harness.store,
        bookmarks: bookmarks.state,
      },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    await fireEvent.click(screen.getByTestId('audiobook-player-action-bookmark'));

    await waitFor(() => expect(bookmarks.saveBookmark).toHaveBeenCalledTimes(1));
    const saved = bookmarks.saveBookmark.mock.calls[0]![0] as BookmarkItem;
    expect(saved.bookId).toBe('book-1');
    expect(saved.pageNumber).toBe(0);
    expect(saved.title).toBe('Chapter One');
    expect(saved.cfiLocation).toBe('audio:0:20000');
    expect(saved.locatorJson).toContain('"positionMs":20000');

    const toast = await screen.findByTestId('audiobook-player-bookmark-toast');
    expect(toast).toHaveTextContent('audiobook.player.bookmarkSaved');

    await fireEvent.click(screen.getByTestId('audiobook-player-layout-split'));
    await waitFor(() => expect(bookmarks.listBookmarks).toHaveBeenCalledTimes(2));
    const bookmarkRow = await screen.findByTestId(`audiobook-player-bookmark-${saved.id}`);
    expect(bookmarkRow).toHaveTextContent('Chapter One');
    expect(bookmarkRow).toHaveTextContent('0:20');

    await fireEvent.click(screen.getByTestId('audiobook-player-skip-forward'));
    expect(harness.store.positionMs).toBe(50_000);
    await fireEvent.click(bookmarkRow);
    expect(harness.store.positionMs).toBe(20_000);
  });

  it('shows streaming status and downloads missing tracks for offline listening', async () => {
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
          byteSize: 1000,
        },
        {
          id: 'book-1#1',
          bookId: 'book-1',
          trackIndex: 1,
          title: 'Chapter Two',
          localPath: '',
          remoteUrl: 'https://archive.org/download/item/002.mp3',
          durationMs: 30_000,
          byteSize: 2000,
        },
      ],
      downloadTracks: async () => ({
        bookId: 'book-1',
        directory: '/data/books/audiobooks/book-1',
        chaptersCompleted: 1,
        totalChapters: 1,
        bytesDownloaded: 2000,
        totalBytes: 2000,
        tracks: [
          {
            index: 1,
            localPath: '/data/books/audiobooks/book-1/002.mp3',
            bytes: 2000,
          },
        ],
        coverPath: null,
      }),
    });
    const bookmarks = createFakeBookmarks();
    render(AudiobookPlayerShell, {
      props: {
        book: fakeBook(),
        t,
        onBack: vi.fn(),
        player: harness.store,
        bookmarks: bookmarks.state,
      },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    expect(screen.getByTestId('audiobook-player-streaming')).toBeInTheDocument();
    expect(screen.queryByTestId('audiobook-player-offline-ready')).not.toBeInTheDocument();

    await fireEvent.click(screen.getByTestId('audiobook-player-download-offline'));

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-offline-ready')).toBeInTheDocument(),
    );
    expect(harness.downloadTracks).toHaveBeenCalledWith(
      expect.objectContaining({
        preserveExisting: true,
        tracks: [
          {
            index: 1,
            remoteUrl: 'https://archive.org/download/item/002.mp3',
            byteSize: 2000,
          },
        ],
      }),
    );
    expect(harness.store.isFullyOffline).toBe(true);
  });

  it('loads sidecar cues, highlights the active sentence and seeks when clicked', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const transcriptPort: AudiobookTranscriptPort = {
      fileExists: async (path) => path === '/data/books/audiobooks/book-1/transcript.vtt',
      readText: async () => `WEBVTT

00:00:00.000 --> 00:00:10.000
First sentence.

00:00:10.000 --> 00:00:20.000
Second sentence.

00:00:20.000 --> 00:00:40.000
Third sentence.
`,
    };
    const bookmarks = createFakeBookmarks();
    render(AudiobookPlayerShell, {
      props: {
        book: fakeBook({ description: 'A classic novel.' }),
        t,
        onBack: vi.fn(),
        player: harness.store,
        bookmarks: bookmarks.state,
        transcriptPort,
      },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    await fireEvent.click(screen.getByTestId('audiobook-player-layout-split'));
    await fireEvent.click(screen.getByTestId('audiobook-player-companion-tab-text'));
    await waitFor(() => expect(screen.getByTestId('audiobook-player-cues')).toBeInTheDocument());

    expect(screen.getByTestId('audiobook-player-cue-2')).toHaveAttribute('data-active', 'true');
    expect(screen.getByTestId('audiobook-player-cue-0')).toHaveAttribute('data-active', 'false');

    await fireEvent.click(screen.getByTestId('audiobook-player-cue-0'));
    expect(harness.store.positionMs).toBe(0);
    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-cue-0')).toHaveAttribute('data-active', 'true'),
    );
  });

  it('shows chapter notes and accepts a manually loaded VTT transcript', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const transcriptPort: AudiobookTranscriptPort = {
      fileExists: async () => false,
      readText: async () => '',
    };
    render(AudiobookPlayerShell, {
      props: {
        book: fakeBook({ description: 'Chapter notes from the catalog.' }),
        t,
        onBack: vi.fn(),
        player: harness.store,
        bookmarks: createFakeBookmarks().state,
        transcriptPort,
      },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    await fireEvent.click(screen.getByTestId('audiobook-player-layout-split'));
    await fireEvent.click(screen.getByTestId('audiobook-player-companion-tab-text'));
    expect(screen.getByTestId('audiobook-player-follow-along')).toHaveTextContent(
      'Chapter notes from the catalog.',
    );

    const input = screen.getByTestId('audiobook-player-transcript-input') as HTMLInputElement;
    const fakeFile = {
      name: 'chapter.vtt',
      text: async () =>
        `WEBVTT

00:00:00.000 --> 00:00:10.000
Loaded sentence one.

00:00:10.000 --> 00:00:30.000
Loaded sentence two.
`,
    } as unknown as File;
    Object.defineProperty(input, 'files', { value: [fakeFile], configurable: true });
    await fireEvent.change(input);

    await waitFor(() => expect(screen.getByTestId('audiobook-player-cues')).toBeInTheDocument());
    expect(screen.getByTestId('audiobook-player-cue-1')).toHaveAttribute('data-active', 'true');
    await fireEvent.click(screen.getByTestId('audiobook-player-cue-0'));
    expect(harness.store.positionMs).toBe(0);
  });

  it('shows the generate transcript CTA and guides to model setup when no model is installed', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const transcriptPort: AudiobookTranscriptPort = {
      fileExists: async () => false,
      readText: async () => '',
    };
    const onOpenTranscriptionSettings = vi.fn();
    const transcribeChapter = vi.fn(async () => '');
    render(AudiobookPlayerShell, {
      props: {
        book: fakeBook({ description: 'No transcript yet.' }),
        t,
        onBack: vi.fn(),
        player: harness.store,
        bookmarks: createFakeBookmarks().state,
        transcriptPort,
        transcriptionPort: { transcribeChapter },
        onOpenTranscriptionSettings,
      },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    await fireEvent.click(screen.getByTestId('audiobook-player-layout-split'));
    await fireEvent.click(screen.getByTestId('audiobook-player-companion-tab-text'));
    const cta = await screen.findByTestId('audiobook-player-generate-transcript');
    expect(cta).toHaveTextContent('audiobook.player.transcribeThisChapter');

    await fireEvent.click(cta);
    expect(transcribeChapter).not.toHaveBeenCalled();
    expect(screen.getByTestId('audiobook-player-transcript-model-guide')).toBeInTheDocument();

    await fireEvent.click(screen.getByTestId('audiobook-player-open-transcription-settings'));
    expect(onOpenTranscriptionSettings).toHaveBeenCalledTimes(1);
  });

  it('saves read-along highlights, renders them and plays the selected phrase', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const transcriptPort: AudiobookTranscriptPort = {
      fileExists: async () => true,
      readText: async () => `WEBVTT

00:00:00.000 --> 00:00:10.000
First sentence.

00:00:10.000 --> 00:00:20.000
Second sentence.

00:00:20.000 --> 00:00:40.000
Third sentence.
`,
    };
    const rows: HighlightDto[] = [];
    const saveHighlight = vi.fn(async (input: SaveHighlightInput) => {
      rows.push({
        id: input.id,
        bookId: input.bookId,
        text: input.text,
        color: input.color,
        pageNumber: input.pageNumber,
        note: input.note ?? null,
        createdAt: '2026-01-02T00:00:00.000Z',
        updatedAt: '2026-01-02T00:00:00.000Z',
        cfi: input.cfi,
        rectJson: input.rectJson ?? null,
      });
    });
    const viewerPort = {
      listHighlights: vi.fn(async (bookId?: string) =>
        rows.filter((row) => !bookId || row.bookId === bookId),
      ),
      saveHighlight,
      updateHighlight: vi.fn(),
      deleteHighlight: vi.fn(),
    } as unknown as ViewerPort;
    render(AudiobookPlayerShell, {
      props: {
        book: fakeBook(),
        t,
        onBack: vi.fn(),
        player: harness.store,
        bookmarks: createFakeBookmarks().state,
        transcriptPort,
        viewerPort,
        outboxDao: { add: vi.fn().mockResolvedValue('outbox-id') } as unknown as SyncOutboxDao,
      },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    await fireEvent.click(screen.getByTestId('audiobook-player-layout-split'));
    await fireEvent.click(screen.getByTestId('audiobook-player-companion-tab-text'));
    await waitFor(() => expect(screen.getByTestId('audiobook-player-cues')).toBeInTheDocument());

    await fireEvent.click(screen.getByTestId('audiobook-player-toggle'));
    await waitFor(() => expect(harness.store.isPlaying).toBe(false));

    const selectCue = async (start: number, end: number): Promise<void> => {
      const cue = screen.getByTestId('audiobook-player-cue-0');
      selectTextRange(cue, start, end);
      await fireEvent.mouseUp(cue);
    };

    await selectCue(6, 14);
    await fireEvent.click(screen.getByTestId('audiobook-selection-play'));
    expect(harness.store.positionMs).toBe(0);
    await waitFor(() => expect(harness.store.isPlaying).toBe(true));

    window.getSelection()?.removeAllRanges();
    await selectCue(6, 14);
    await fireEvent.click(screen.getByTestId('audiobook-selection-swatch-green'));
    await waitFor(() => expect(saveHighlight).toHaveBeenCalledTimes(1));
    const input = saveHighlight.mock.calls[0]![0];
    expect(input).toMatchObject({
      bookId: 'book-1',
      text: 'sentence',
      color: '#4ADE80',
      cfi: 'audio:0:0-10000:6-14',
    });
    await waitFor(() =>
      expect(screen.getByTestId(`audiobook-saved-highlight-${input.id}`)).toHaveTextContent(
        'sentence',
      ),
    );
  });

  it('pauses playback while looking up a word and saves it to the dictionary with the audiobook id', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const transcriptPort: AudiobookTranscriptPort = {
      fileExists: async () => true,
      readText: async () => `WEBVTT

00:00:00.000 --> 00:00:10.000
First sentence.

00:00:10.000 --> 00:00:20.000
Second sentence.

00:00:20.000 --> 00:00:40.000
Third sentence.
`,
    };
    const viewerPort = {
      listHighlights: vi.fn(async () => []),
      saveHighlight: vi.fn(),
      updateHighlight: vi.fn(),
      deleteHighlight: vi.fn(),
    } as unknown as ViewerPort;
    const translationPort = {
      getPreferences: vi.fn(async () => ({ sourceLanguage: null, targetLanguage: 'es' })),
      getBookSourceLanguage: vi.fn(async () => null),
      translate: vi.fn(async () => 'oración'),
      saveBookSourceLanguage: vi.fn(async () => ({})),
      savePreferences: vi.fn(async () => ({})),
    } as unknown as TranslationPort;
    const dictionaryActions = {
      words: [],
      add: vi.fn(async (word: string) => ({ id: 'w1', word })),
      capture: vi.fn(),
    } as unknown as DictionaryActions;

    render(AudiobookPlayerShell, {
      props: {
        book: fakeBook({ language: 'en' }),
        t,
        onBack: vi.fn(),
        player: harness.store,
        bookmarks: createFakeBookmarks().state,
        transcriptPort,
        viewerPort,
        translationPort,
        dictionaryActions,
        outboxDao: { add: vi.fn().mockResolvedValue('outbox-id') } as unknown as SyncOutboxDao,
      },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    await fireEvent.click(screen.getByTestId('audiobook-player-layout-split'));
    await fireEvent.click(screen.getByTestId('audiobook-player-companion-tab-text'));
    await waitFor(() => expect(screen.getByTestId('audiobook-player-cues')).toBeInTheDocument());
    expect(harness.store.isPlaying).toBe(true);

    const cue = screen.getByTestId('audiobook-player-cue-0');
    selectTextRange(cue, 6, 14);
    await fireEvent.mouseUp(cue);

    await fireEvent.click(screen.getByTestId('audiobook-selection-lookup'));
    await waitFor(() =>
      expect(screen.getByTestId('audiobook-selection-lookup-panel')).toBeInTheDocument(),
    );
    expect(harness.store.isPlaying).toBe(false);

    await fireEvent.click(screen.getByTestId('audiobook-selection-save-dictionary'));
    await waitFor(() => expect(dictionaryActions.add).toHaveBeenCalledTimes(1));
    expect(dictionaryActions.add).toHaveBeenCalledWith(
      'sentence',
      expect.objectContaining({
        evidence: expect.objectContaining({
          quote: 'sentence',
          sourceBookId: 'book-1',
          sourceBookTitle: 'Pride and Prejudice',
        }),
      }),
    );

    await fireEvent.click(screen.getByRole('button', { name: 'reader.dismissTranslation' }));
    await waitFor(() => expect(harness.store.isPlaying).toBe(true));
    window.getSelection()?.removeAllRanges();
  });

  it('renders word-level karaoke states from inline WebVTT word timestamps', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:1500', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const transcriptPort: AudiobookTranscriptPort = {
      fileExists: async () => true,
      readText: async () => `WEBVTT

00:00:00.000 --> 00:00:10.000
One <00:00:05.000>two <00:00:07.000>three.
`,
    };
    render(AudiobookPlayerShell, {
      props: {
        book: fakeBook(),
        t,
        onBack: vi.fn(),
        player: harness.store,
        bookmarks: createFakeBookmarks().state,
        transcriptPort,
        viewerPort: {
          listHighlights: vi.fn(async () => []),
          saveHighlight: vi.fn(),
          updateHighlight: vi.fn(),
          deleteHighlight: vi.fn(),
        } as unknown as ViewerPort,
        outboxDao: { add: vi.fn().mockResolvedValue('outbox-id') } as unknown as SyncOutboxDao,
      },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    await fireEvent.click(screen.getByTestId('audiobook-player-layout-split'));
    await fireEvent.click(screen.getByTestId('audiobook-player-companion-tab-text'));
    await waitFor(() => expect(screen.getByTestId('audiobook-player-cues')).toBeInTheDocument());
    expect(screen.getByTestId('audiobook-player-cue-0').textContent).toBe('One two three.');

    expect(screen.getByTestId('audiobook-karaoke-word-0')).toHaveAttribute(
      'data-karaoke-state',
      'active',
    );
    expect(screen.getByTestId('audiobook-karaoke-word-1')).toHaveAttribute(
      'data-karaoke-state',
      'upcoming',
    );

    const scrubber = screen.getByTestId('audiobook-player-scrubber');
    await fireEvent.input(scrubber, { target: { value: '6000' } });
    await waitFor(() =>
      expect(screen.getByTestId('audiobook-karaoke-word-1')).toHaveAttribute(
        'data-karaoke-state',
        'active',
      ),
    );
    expect(screen.getByTestId('audiobook-karaoke-word-0')).toHaveAttribute(
      'data-karaoke-state',
      'spoken',
    );
  });

  it('supports Space, ArrowLeft and ArrowRight keyboard shortcuts', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const bookmarks = createFakeBookmarks();
    const { store } = harness;
    render(AudiobookPlayerShell, {
      props: { book: fakeBook(), t, onBack: vi.fn(), player: store, bookmarks: bookmarks.state },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    expect(store.positionMs).toBe(20_000);

    await fireEvent.keyDown(window, { key: ' ' });
    await waitFor(() => expect(store.isPlaying).toBe(false));
    await fireEvent.keyDown(window, { key: ' ' });
    await waitFor(() => expect(store.isPlaying).toBe(true));

    await fireEvent.keyDown(window, { key: 'ArrowLeft' });
    expect(store.positionMs).toBe(5_000);
    await fireEvent.keyDown(window, { key: 'ArrowRight' });
    expect(store.positionMs).toBe(35_000);
  });

  it('renders URL-only chapter descriptions as a discrete source link instead of notes', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const transcriptPort: AudiobookTranscriptPort = {
      fileExists: async () => false,
      readText: async () => '',
    };
    render(AudiobookPlayerShell, {
      props: {
        book: fakeBook({ description: 'https://archive.org/details/pride_and_prejudice' }),
        t,
        onBack: vi.fn(),
        player: harness.store,
        bookmarks: createFakeBookmarks().state,
        transcriptPort,
      },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    await fireEvent.click(screen.getByTestId('audiobook-player-layout-split'));
    await fireEvent.click(screen.getByTestId('audiobook-player-companion-tab-text'));

    const sourceLink = await screen.findByTestId('audiobook-player-source-link');
    expect(sourceLink).toHaveAttribute('href', 'https://archive.org/details/pride_and_prejudice');
    expect(screen.queryByTestId('audiobook-player-chapter-notes')).not.toBeInTheDocument();
  });

  it('supports bookmark counter badge, undo action, and continuous speed controls', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const bookmarks = createFakeBookmarks();
    render(AudiobookPlayerShell, {
      props: {
        book: fakeBook(),
        t,
        onBack: vi.fn(),
        player: harness.store,
        bookmarks: bookmarks.state,
      },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );

    await fireEvent.click(screen.getByTestId('audiobook-player-action-bookmark'));
    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-bookmark-count')).toHaveTextContent('1'),
    );
    await fireEvent.click(screen.getByTestId('audiobook-player-bookmark-undo'));
    await waitFor(() =>
      expect(screen.queryByTestId('audiobook-player-bookmark-count')).not.toBeInTheDocument(),
    );

    await fireEvent.click(screen.getByTestId('audiobook-player-action-speed'));
    await fireEvent.click(screen.getByTestId('audiobook-player-speed-1'));
    expect(harness.store.playbackRate).toBe(1);
    await fireEvent.click(screen.getByTestId('audiobook-player-speed-increase'));
    expect(harness.store.playbackRate).toBe(1.05);
    expect(screen.getByTestId('audiobook-player-speed-value')).toHaveTextContent('1.05x');
    await fireEvent.click(screen.getByTestId('audiobook-player-speed-decrease'));
    expect(harness.store.playbackRate).toBe(1);
  });
});
