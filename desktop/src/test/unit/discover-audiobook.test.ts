// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { LibraryPort } from '$lib/shared/ports/LibraryPort';
import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import {
  BUILTIN_GUTENDEX,
  BUILTIN_INTERNET_ARCHIVE,
  BUILTIN_INTERNET_ARCHIVE_EBOOKS,
  BUILTIN_LIBRIVOX,
  type CatalogBook,
  type CatalogProvider,
} from '$lib/shared/services/catalog';
import {
  AudiobookDownloadCancelledError,
  audiobookDownloadErrorCode,
  createTauriAudiobookDownload,
  importDiscoverAudiobook,
  importDiscoverAudiobookStreaming,
  isAudiobookDownloadCancelled,
  setDiscoverAudiobookLibraryPort,
  type AudiobookDownloadOutcome,
  type AudiobookDownloadPort,
  type AudiobookDownloadRequest,
} from '$lib/features/discover/discoverAudiobookDownload';
import { DiscoverDomainState } from '$lib/features/discover/DiscoverDomainState.svelte';
import type { AudiobookDownloadProgressPayload } from '$lib/shared/api/audiobookApi';

const mocks = vi.hoisted(() => ({
  listen: vi.fn(),
  downloadAudiobook: vi.fn(),
  cancelAudiobookDownload: vi.fn(),
  saveAudiobookTracks: vi.fn(),
}));

vi.mock('@tauri-apps/api/event', () => ({ listen: mocks.listen }));
vi.mock('$lib/shared/api/audiobookApi', () => ({
  downloadAudiobook: mocks.downloadAudiobook,
  cancelAudiobookDownload: mocks.cancelAudiobookDownload,
  saveAudiobookTracks: mocks.saveAudiobookTracks,
}));

type ProgressHandler = (event: { payload: AudiobookDownloadProgressPayload }) => void;

function captureListener(): {
  handler: () => ProgressHandler | null;
  unlisten: ReturnType<typeof vi.fn>;
} {
  let captured: ProgressHandler | null = null;
  const unlisten = vi.fn();
  mocks.listen.mockImplementation(async (_name: string, cb: ProgressHandler) => {
    captured = cb;
    return unlisten;
  });
  return { handler: () => captured, unlisten };
}

function fakeAudiobook(overrides: Partial<CatalogBook> = {}): CatalogBook {
  return {
    id: 'librivox:123',
    provider: BUILTIN_LIBRIVOX,
    mediaType: 'audiobook',
    title: 'Pride and Prejudice',
    authors: ['Jane Austen'],
    coverUrl: 'https://archive.org/services/img/pride',
    languages: ['en'],
    subjects: [],
    downloadUrl: null,
    durationSeconds: 10800,
    chapterCount: 2,
    tracks: [
      {
        index: 0,
        title: 'Chapter 1',
        remoteUrl: 'https://archive.org/download/pride/001.mp3',
        durationMs: 1800000,
        byteSize: 5000,
      },
      {
        index: 1,
        title: 'Chapter 2',
        remoteUrl: 'https://archive.org/download/pride/002.mp3',
        durationMs: 1800000,
        byteSize: 6000,
      },
    ],
    ...overrides,
  };
}

function fakeOutcome(overrides: Partial<AudiobookDownloadOutcome> = {}): AudiobookDownloadOutcome {
  return {
    directory: '/data/books/audiobooks/book-1',
    chaptersCompleted: 2,
    totalChapters: 2,
    bytesDownloaded: 11000,
    totalBytes: 11000,
    coverPath: '/data/books/audiobooks/book-1/cover.jpg',
    tracks: [
      { index: 0, localPath: '/data/books/audiobooks/book-1/001.mp3', bytes: 5000 },
      { index: 1, localPath: '/data/books/audiobooks/book-1/002.mp3', bytes: 6000 },
    ],
    ...overrides,
  };
}

function fakeLibraryPort(): {
  port: LibraryPort;
  upsertBook: ReturnType<typeof vi.fn>;
  upsertBookCover: ReturnType<typeof vi.fn>;
  findLibraryBookForDownload: ReturnType<typeof vi.fn>;
  getFileBytes: ReturnType<typeof vi.fn>;
} {
  const upsertBook = vi.fn(async () => undefined);
  const upsertBookCover = vi.fn(async () => undefined);
  const findLibraryBookForDownload = vi.fn(async () => null);
  const getFileBytes = vi.fn(async () => new Uint8Array([1, 2, 3]));
  const port = {
    upsertBook,
    upsertBookCover,
    findLibraryBookForDownload,
    getFileBytes,
  } as unknown as LibraryPort;
  return { port, upsertBook, upsertBookCover, findLibraryBookForDownload, getFileBytes };
}

describe('audiobook download bridge', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('relays matching progress events and ignores other transfers/terminal phases', async () => {
    const { handler, unlisten } = captureListener();
    mocks.downloadAudiobook.mockResolvedValue({
      bookId: 'book-1',
      directory: '/books/audiobooks/book-1',
      chaptersCompleted: 2,
      totalChapters: 2,
      bytesDownloaded: 11000,
      totalBytes: 11000,
      tracks: [{ index: 0, localPath: '/books/audiobooks/book-1/001.mp3', bytes: 11000 }],
      coverPath: null,
    });
    const port = createTauriAudiobookDownload();
    const progress = vi.fn();
    const promise = port.download(
      {
        transferId: 't1',
        bookId: 'book-1',
        tracks: [{ index: 0, remoteUrl: 'https://example.org/001.mp3', byteSize: 11000 }],
      },
      progress,
    );
    await vi.waitFor(() => expect(handler()).not.toBeNull());
    handler()!({
      payload: {
        transferId: 'other',
        bookId: 'book-1',
        chaptersCompleted: 1,
        totalChapters: 2,
        bytesDownloaded: 1,
        totalBytes: 2,
        fraction: 0.5,
        phase: 'progress',
      },
    });
    handler()!({
      payload: {
        transferId: 't1',
        bookId: 'book-1',
        chaptersCompleted: 1,
        totalChapters: 2,
        bytesDownloaded: 5000,
        totalBytes: 11000,
        fraction: 0.45,
        phase: 'progress',
      },
    });
    handler()!({
      payload: {
        transferId: 't1',
        bookId: 'book-1',
        chaptersCompleted: 2,
        totalChapters: 2,
        bytesDownloaded: 11000,
        totalBytes: 11000,
        fraction: 1,
        phase: 'completed',
      },
    });
    const outcome = await promise;
    expect(outcome.directory).toBe('/books/audiobooks/book-1');
    expect(outcome.tracks[0]).toEqual({
      index: 0,
      localPath: '/books/audiobooks/book-1/001.mp3',
      bytes: 11000,
    });
    expect(progress).toHaveBeenCalledTimes(1);
    expect(progress).toHaveBeenCalledWith({
      chaptersCompleted: 1,
      totalChapters: 2,
      bytesDownloaded: 5000,
      totalBytes: 11000,
      fraction: 0.45,
    });
    expect(unlisten).toHaveBeenCalledTimes(1);
  });

  it('maps cancellation and backend codes deterministically', async () => {
    captureListener();
    mocks.downloadAudiobook.mockRejectedValueOnce(new Error('AUDIOBOOK_DOWNLOAD_CANCELLED'));
    const port = createTauriAudiobookDownload();
    await expect(
      port.download({ transferId: 't1', bookId: 'b', tracks: [] }, () => undefined),
    ).rejects.toBeInstanceOf(AudiobookDownloadCancelledError);

    mocks.downloadAudiobook.mockRejectedValueOnce({ code: 'AUDIOBOOK_DOWNLOAD_HTTP_404' });
    await expect(
      port.download({ transferId: 't2', bookId: 'b', tracks: [] }, () => undefined),
    ).rejects.toThrow('AUDIOBOOK_DOWNLOAD_HTTP_404');

    expect(audiobookDownloadErrorCode({ code: 'AUDIOBOOK_DOWNLOAD_NETWORK' })).toBe(
      'AUDIOBOOK_DOWNLOAD_NETWORK',
    );
    expect(isAudiobookDownloadCancelled(new Error('AUDIOBOOK_DOWNLOAD_CANCELLED'))).toBe(true);
  });

  it('cancels through the native command', async () => {
    mocks.cancelAudiobookDownload.mockResolvedValue(true);
    const port = createTauriAudiobookDownload();
    await port.cancel('t9');
    expect(mocks.cancelAudiobookDownload).toHaveBeenCalledWith('t9');
  });
});

describe('audiobook import persistence', () => {
  let library: ReturnType<typeof fakeLibraryPort>;

  beforeEach(() => {
    vi.clearAllMocks();
    library = fakeLibraryPort();
    setDiscoverAudiobookLibraryPort(library.port);
  });

  afterEach(() => {
    setDiscoverAudiobookLibraryPort(new TauriLibraryAdapter());
    vi.restoreAllMocks();
  });

  it('inserts the book row, saves tracks and cover, and mirrors to Supabase', async () => {
    vi.spyOn(authState, 'userId', 'get').mockReturnValue('user-1');
    const saveTracks = vi.fn(async () => undefined);
    const syncBook = vi.fn(async () => undefined);
    const readFile = vi.fn(async () => new Uint8Array([9, 8, 7]));

    const result = await importDiscoverAudiobook(
      fakeAudiobook(),
      fakeOutcome(),
      { saveTracks, syncBook, readFile },
      'book-1',
    );

    expect(result).toEqual({ ok: true, error: null, bookId: 'book-1' });
    expect(library.upsertBook).toHaveBeenCalledWith(
      expect.objectContaining({
        id: 'book-1',
        title: 'Pride and Prejudice',
        author: 'Jane Austen',
        filePath: '/data/books/audiobooks/book-1',
        format: 'audiobook',
        syncStatus: 'local',
        currentPage: 0,
        totalPages: 2,
        createdAt: expect.any(String),
        updatedAt: expect.any(String),
        genre: null,
        language: 'en',
        publicationDate: null,
        sourceAddonId: null,
        sourceItemId: 'librivox:123',
      }),
    );
    expect(saveTracks).toHaveBeenCalledWith('book-1', [
      {
        trackIndex: 0,
        title: 'Chapter 1',
        localPath: '/data/books/audiobooks/book-1/001.mp3',
        remoteUrl: 'https://archive.org/download/pride/001.mp3',
        durationMs: 1800000,
        byteSize: 5000,
      },
      {
        trackIndex: 1,
        title: 'Chapter 2',
        localPath: '/data/books/audiobooks/book-1/002.mp3',
        remoteUrl: 'https://archive.org/download/pride/002.mp3',
        durationMs: 1800000,
        byteSize: 6000,
      },
    ]);
    expect(readFile).toHaveBeenCalledWith('/data/books/audiobooks/book-1/cover.jpg');
    expect(library.upsertBookCover).toHaveBeenCalledWith({
      bookId: 'book-1',
      data: [9, 8, 7],
      mimeType: 'image/jpeg',
    });
    expect(syncBook).toHaveBeenCalledWith(
      expect.objectContaining({
        id: 'book-1',
        userId: 'user-1',
        format: 'audiobook',
        filePath: '/data/books/audiobooks/book-1',
        sourceItemId: 'librivox:123',
      }),
    );
  });

  it('keeps the book when the cover import fails (non-fatal)', async () => {
    vi.spyOn(authState, 'userId', 'get').mockReturnValue(null);
    const saveTracks = vi.fn(async () => undefined);
    const syncBook = vi.fn(async () => undefined);
    const readFile = vi.fn(async () => {
      throw new Error('cover missing');
    });
    const warnSpy = vi.spyOn(console, 'warn').mockImplementation(() => undefined);

    const result = await importDiscoverAudiobook(
      fakeAudiobook(),
      fakeOutcome(),
      { saveTracks, syncBook, readFile },
      'book-1',
    );

    expect(result.ok).toBe(true);
    expect(saveTracks).toHaveBeenCalledTimes(1);
    expect(syncBook).not.toHaveBeenCalled();
    warnSpy.mockRestore();
  });

  it('uses the saved track override instead of the module bridge', async () => {
    const saveTracks = vi.fn(async () => undefined);
    await importDiscoverAudiobook(
      fakeAudiobook(),
      fakeOutcome(),
      { saveTracks, syncBook: vi.fn(async () => undefined) },
      'book-1',
    );
    expect(mocks.saveAudiobookTracks).not.toHaveBeenCalled();
    expect(saveTracks).toHaveBeenCalledTimes(1);
  });

  it('saves remote-only tracks for instant streaming', async () => {
    vi.spyOn(authState, 'userId', 'get').mockReturnValue(null);
    const saveTracks = vi.fn(async () => undefined);
    const result = await importDiscoverAudiobookStreaming(
      fakeAudiobook(),
      { saveTracks },
      'book-stream',
    );
    expect(result).toEqual({ ok: true, error: null, bookId: 'book-stream' });
    expect(library.upsertBook).toHaveBeenCalledWith(
      expect.objectContaining({
        id: 'book-stream',
        title: 'Pride and Prejudice',
        author: 'Jane Austen',
        format: 'audiobook',
        filePath: 'audiobooks/book-stream',
        syncStatus: 'local',
        currentPage: 0,
        totalPages: 2,
        createdAt: expect.any(String),
        updatedAt: expect.any(String),
        genre: null,
        language: 'en',
        publicationDate: null,
        sourceAddonId: null,
        sourceItemId: 'librivox:123',
      }),
    );
    expect(saveTracks).toHaveBeenCalledWith('book-stream', [
      {
        trackIndex: 0,
        title: 'Chapter 1',
        localPath: '',
        remoteUrl: 'https://archive.org/download/pride/001.mp3',
        durationMs: 1800000,
        byteSize: 5000,
      },
      {
        trackIndex: 1,
        title: 'Chapter 2',
        localPath: '',
        remoteUrl: 'https://archive.org/download/pride/002.mp3',
        durationMs: 1800000,
        byteSize: 6000,
      },
    ]);
    expect(library.upsertBookCover).not.toHaveBeenCalled();
  });
});

describe('DiscoverDomainState audiobook browsing and download', () => {
  let library: ReturnType<typeof fakeLibraryPort>;

  beforeEach(() => {
    vi.clearAllMocks();
    globalThis.localStorage?.clear();
    library = fakeLibraryPort();
    setDiscoverAudiobookLibraryPort(library.port);
  });

  afterEach(() => {
    setDiscoverAudiobookLibraryPort(new TauriLibraryAdapter());
    vi.restoreAllMocks();
  });

  function recordingProvider(
    book: CatalogBook,
    archiveBooks: CatalogBook[] = [],
  ): {
    provider: CatalogProvider;
    searchSourceCalls: Array<{ sourceId: string; query: string; page: number; filters?: unknown }>;
    searchCalls: Array<{ query: string; filters?: unknown }>;
  } {
    const searchSourceCalls: Array<{
      sourceId: string;
      query: string;
      page: number;
      filters?: unknown;
    }> = [];
    const searchCalls: Array<{ query: string; filters?: unknown }> = [];
    const provider: CatalogProvider = {
      async search(query, _page, filters) {
        searchCalls.push({ query, filters });
        return {
          results: [
            {
              id: 'gutendex:1',
              provider: BUILTIN_GUTENDEX,
              title: 'Text Book',
              authors: ['Author'],
              coverUrl: null,
              languages: ['en'],
              subjects: [],
              downloadUrl: 'https://example.org/book.epub',
            },
          ],
          nexoPage: null,
          totalCount: 1,
        };
      },
      async getDetails(id) {
        if (id !== book.id) throw new Error('not found');
        return book;
      },
      resolveDownloadUrl() {
        throw new Error('unused');
      },
      listSources() {
        return [{ sourceId: BUILTIN_LIBRIVOX, name: 'LibriVox', kind: 'builtin' }];
      },
      async featured() {
        return { results: [], nexoPage: null, totalCount: 0 };
      },
      supportsFeatured() {
        return false;
      },
      async topic() {
        return { results: [], nexoPage: null, totalCount: 0 };
      },
      supportsTopic() {
        return false;
      },
      async searchSource(sourceId, query, page, filters) {
        searchSourceCalls.push({ sourceId, query, page, filters });
        if (sourceId === BUILTIN_INTERNET_ARCHIVE) {
          return { results: archiveBooks, nexoPage: null, totalCount: archiveBooks.length };
        }
        if (sourceId !== BUILTIN_LIBRIVOX) {
          return { results: [], nexoPage: null, totalCount: 0 };
        }
        return { results: [book], nexoPage: null, totalCount: 1 };
      },
    };
    return { provider, searchSourceCalls, searchCalls };
  }

  it('routes audiobook media filter search to LibriVox + Internet Archive and forwards the language filter', async () => {
    const book = fakeAudiobook();
    const { provider, searchSourceCalls, searchCalls } = recordingProvider(book);
    const state = new DiscoverDomainState(provider);

    state.setMediaFilter('audiobook');
    // Idle audiobook browsing stays on the 4 dedicated audiobook rails (no flat search).
    expect(state.status).toBe('idle');
    expect(state.activeFilterCount).toBe(1);

    state.setQuery('pride');
    await state.searchFirstPage();
    expect(state.status).toBe('loaded');
    expect(state.books.map((b) => b.id)).toEqual(['librivox:123']);

    state.setLanguageFilter('es');
    await vi.waitFor(() =>
      expect(
        searchSourceCalls.some(
          (call) =>
            call.sourceId === BUILTIN_LIBRIVOX &&
            call.query === 'pride' &&
            (call.filters as { language?: string } | undefined)?.language === 'es',
        ),
      ).toBe(true),
    );
    expect(searchCalls).toHaveLength(0);

    state.clearFilters();
    expect(state.mediaFilter).toBe('all');
    expect(state.activeFilterCount).toBe(0);
    state.dispose();
  });

  it('unified Internet Archive source queries eBooks, audiobooks, or both according to mediaFilter', async () => {
    const libriBook = fakeAudiobook();
    const archiveAudio = fakeAudiobook({
      id: 'archive:featured-1',
      provider: BUILTIN_INTERNET_ARCHIVE,
      title: 'Featured Archive Audiobook',
    });
    const archiveEbook: CatalogBook = {
      id: 'archive-ebook:quijote',
      provider: BUILTIN_INTERNET_ARCHIVE_EBOOKS,
      mediaType: 'book',
      title: 'Don Quijote IA',
      authors: ['Cervantes'],
      coverUrl: 'https://archive.org/services/img/quijote',
      languages: ['es'],
      subjects: [],
      downloadUrl: 'https://archive.org/download/quijote/quijote.epub',
      isPublicDomain: true,
    };
    const base = recordingProvider(libriBook, [archiveAudio]);
    const provider: CatalogProvider = {
      ...base.provider,
      async searchSource(sourceId, query, page, filters) {
        if (sourceId === BUILTIN_INTERNET_ARCHIVE_EBOOKS) {
          base.searchSourceCalls.push({ sourceId, query, page, filters });
          return { results: [archiveEbook], nexoPage: null, totalCount: 1 };
        }
        return base.provider.searchSource(sourceId, query, page, filters);
      },
    };
    const state = new DiscoverDomainState(provider);
    state.selectSource(BUILTIN_INTERNET_ARCHIVE_EBOOKS);
    expect(state.selectedSource).toBe(BUILTIN_INTERNET_ARCHIVE);

    state.setQuery('quijote');
    await state.searchFirstPage();
    expect(state.books.map((b) => b.id)).toEqual(['archive-ebook:quijote', 'archive:featured-1']);

    state.setMediaFilter('book');
    await vi.waitFor(() => expect(state.books.map((b) => b.id)).toEqual(['archive-ebook:quijote']));

    state.setMediaFilter('audiobook');
    await vi.waitFor(() => expect(state.books.map((b) => b.id)).toEqual(['archive:featured-1']));
    state.dispose();
  });

  it('merges Internet Archive audiobook results and forwards the language filter during search', async () => {
    const libriBook = fakeAudiobook();
    const archiveBook = fakeAudiobook({
      id: 'archive:item-1',
      provider: BUILTIN_INTERNET_ARCHIVE,
      title: 'Archive Audiobook',
      authors: ['Archive Author'],
      coverUrl: 'https://archive.org/services/img/item-1',
    });
    const { provider, searchSourceCalls } = recordingProvider(libriBook, [archiveBook]);
    const state = new DiscoverDomainState(provider);

    state.setMediaFilter('audiobook');
    state.setQuery('archive');
    await state.searchFirstPage();
    expect(state.books.map((book) => book.id)).toEqual(['librivox:123', 'archive:item-1']);

    state.setLanguageFilter('it');
    await vi.waitFor(() =>
      expect(
        searchSourceCalls.some(
          (call) =>
            call.sourceId === BUILTIN_INTERNET_ARCHIVE &&
            (call.filters as { language?: string } | undefined)?.language === 'it',
        ),
      ).toBe(true),
    );
    state.dispose();
  });

  it('waits for seeded enrichment so Internet Archive audiobooks and eBooks download cleanly in-app', async () => {
    let releaseArchiveAudio!: (book: CatalogBook) => void;
    let releaseArchiveEbook!: (book: CatalogBook) => void;
    const seededAudio = fakeAudiobook({
      id: 'archive:audio-42',
      provider: BUILTIN_INTERNET_ARCHIVE,
      tracks: [],
    });
    const enrichedAudio = fakeAudiobook({
      id: 'archive:audio-42',
      provider: BUILTIN_INTERNET_ARCHIVE,
    });
    const seededEbook: CatalogBook = {
      id: 'archive-ebook:ebook-99',
      provider: BUILTIN_INTERNET_ARCHIVE_EBOOKS,
      mediaType: 'book',
      title: 'Archive Classic',
      authors: ['Author'],
      coverUrl: 'https://archive.org/services/img/ebook-99',
      languages: ['en'],
      subjects: [],
      downloadUrl: 'https://archive.org/download/ebook-99/ebook-99.epub',
      formats: {
        'application/epub+zip': 'https://archive.org/download/ebook-99/ebook-99.epub',
      },
      isPublicDomain: true,
    };
    const enrichedEbook: CatalogBook = {
      ...seededEbook,
      downloadUrl: 'https://archive.org/download/ebook-99/real_verified_file.epub',
      formats: {
        'application/epub+zip': 'https://archive.org/download/ebook-99/real_verified_file.epub',
      },
    };
    const provider: CatalogProvider = {
      ...recordingProvider(enrichedAudio).provider,
      getDetails(id) {
        if (id === 'archive:audio-42') {
          return new Promise<CatalogBook>((resolve) => {
            releaseArchiveAudio = resolve;
          });
        }
        return new Promise<CatalogBook>((resolve) => {
          releaseArchiveEbook = resolve;
        });
      },
    };
    const audioTransfer: AudiobookDownloadPort = {
      download: vi.fn(async () => fakeOutcome()),
      cancel: vi.fn(async () => undefined),
    };
    const bookTransfer = {
      download: vi.fn(async () => ({ filePath: '/tmp/real_verified_file.epub', bytes: 10 })),
      cancel: vi.fn(async () => undefined),
    };
    const importFn = vi.fn(async () => ({ bookId: 'local-1', outcome: 'imported' as const }));
    const state = new DiscoverDomainState(provider, {
      audiobookTransfer: audioTransfer,
      audiobookImport: {
        saveTracks: vi.fn(async () => undefined),
        syncBook: vi.fn(async () => undefined),
        readFile: vi.fn(async () => new Uint8Array([1])),
      },
      transfer: bookTransfer,
      importFn: importFn as never,
    });

    // 1. Internet Archive Audiobook clicked from a rail (seeded with empty tracks)
    const openAudio = state.openDetail(seededAudio);
    const startAudio = state.startDownload();
    releaseArchiveAudio(enrichedAudio);
    await Promise.all([openAudio, startAudio]);
    expect(state.downloadState).toBe('imported');
    expect(audioTransfer.download).toHaveBeenCalledTimes(1);

    // 2. Internet Archive eBook clicked from a rail (enrichment resolves real filename)
    const openEbook = state.openDetail(seededEbook);
    const startEbook = state.startDownload({
      format: 'epub',
      label: 'EPUB',
      url: seededEbook.downloadUrl!,
      mimeType: 'application/epub+zip',
      recommended: true,
    });
    releaseArchiveEbook(enrichedEbook);
    await Promise.all([openEbook, startEbook]);
    expect(state.downloadState).toBe('imported');
    expect(bookTransfer.download).toHaveBeenCalledWith(
      expect.objectContaining({
        url: 'https://archive.org/download/ebook-99/real_verified_file.epub',
        format: 'epub',
      }),
      expect.any(Function),
    );
    state.dispose();
  });

  it('saves streamed tracks on listenNow and refreshes the library', async () => {
    const book = fakeAudiobook();
    const { provider } = recordingProvider(book);
    const saveTracks = vi.fn(async () => undefined);
    const refresh = vi.fn(async () => undefined);
    const state = new DiscoverDomainState(provider, {
      audiobookImport: { saveTracks, syncBook: vi.fn(async () => undefined) },
    });
    state.onLibraryRefreshNeeded = refresh;

    await state.openDetail(book);
    const localId = await state.listenNow();

    expect(localId).not.toBeNull();
    expect(localId).toBe((library.upsertBook.mock.calls[0] as unknown as [{ id: string }])[0].id);
    expect(library.upsertBook).toHaveBeenCalledWith(
      expect.objectContaining({
        id: localId,
        format: 'audiobook',
        filePath: `audiobooks/${localId}`,
        sourceItemId: 'librivox:123',
      }),
    );
    expect(saveTracks).toHaveBeenCalledWith(
      localId,
      expect.arrayContaining([
        expect.objectContaining({
          trackIndex: 0,
          localPath: '',
          remoteUrl: 'https://archive.org/download/pride/001.mp3',
        }),
        expect.objectContaining({
          trackIndex: 1,
          localPath: '',
          remoteUrl: 'https://archive.org/download/pride/002.mp3',
        }),
      ]),
    );
    expect(refresh).toHaveBeenCalledTimes(1);
    expect(state.listenNowInFlight).toBe(false);
    state.dispose();
  });

  it('applies the media filter client-side over loaded books', () => {
    const book = fakeAudiobook();
    const textBook: CatalogBook = {
      id: 'gutendex:1',
      provider: BUILTIN_GUTENDEX,
      title: 'Text Book',
      authors: ['Author'],
      coverUrl: null,
      languages: ['en'],
      subjects: [],
      downloadUrl: null,
    };
    const state = new DiscoverDomainState(recordingProvider(book).provider);
    expect(state.applyClientFilters([textBook, book]).map((b) => b.id)).toEqual([
      'gutendex:1',
      'librivox:123',
    ]);
    state.setMediaFilter('book');
    expect(state.applyClientFilters([textBook, book]).map((b) => b.id)).toEqual(['gutendex:1']);
    state.setMediaFilter('audiobook');
    expect(state.applyClientFilters([textBook, book]).map((b) => b.id)).toEqual(['librivox:123']);
    state.dispose();
  });

  it('downloads all chapters, tracks progress and imports the audiobook', async () => {
    const book = fakeAudiobook();
    const { provider } = recordingProvider(book);
    const requests: AudiobookDownloadRequest[] = [];
    const transfer: AudiobookDownloadPort = {
      async download(req, onProgress) {
        requests.push(req);
        onProgress({
          chaptersCompleted: 1,
          totalChapters: 2,
          bytesDownloaded: 5000,
          totalBytes: 11000,
          fraction: 5000 / 11000,
        });
        return fakeOutcome();
      },
      cancel: vi.fn(async () => undefined),
    };
    const saveTracks = vi.fn(async () => undefined);
    const state = new DiscoverDomainState(provider, {
      audiobookTransfer: transfer,
      audiobookImport: {
        saveTracks,
        syncBook: vi.fn(async () => undefined),
        readFile: vi.fn(async () => new Uint8Array([1])),
      },
    });
    const refresh = vi.fn(async () => undefined);
    state.onLibraryRefreshNeeded = refresh;

    await state.openDetail(book);
    await state.startDownload();

    expect(requests).toHaveLength(1);
    expect(requests[0]!.bookId).toBe(
      (library.upsertBook.mock.calls[0] as unknown as [{ id: string }])[0].id,
    );
    expect(requests[0]!.tracks).toEqual([
      { index: 0, remoteUrl: 'https://archive.org/download/pride/001.mp3', byteSize: 5000 },
      { index: 1, remoteUrl: 'https://archive.org/download/pride/002.mp3', byteSize: 6000 },
    ]);
    expect(state.downloadState).toBe('imported');
    expect(state.progressChaptersCompleted).toBe(1);
    expect(state.progressChaptersTotal).toBe(2);
    expect(saveTracks).toHaveBeenCalledTimes(1);
    expect(refresh).toHaveBeenCalledTimes(1);
    expect(library.upsertBook).toHaveBeenCalledWith(
      expect.objectContaining({ format: 'audiobook', sourceItemId: 'librivox:123' }),
    );
    state.dispose();
  });

  it('cancels an in-flight audiobook transfer through the audiobook port', async () => {
    const book = fakeAudiobook();
    const { provider } = recordingProvider(book);
    let rejectDownload: ((err: unknown) => void) | null = null;
    const cancel = vi.fn(async () => undefined);
    const transfer: AudiobookDownloadPort = {
      download(req) {
        return new Promise((_resolve, reject) => {
          rejectDownload = reject;
          void req;
        });
      },
      cancel,
    };
    const state = new DiscoverDomainState(provider, {
      audiobookTransfer: transfer,
      audiobookImport: { saveTracks: vi.fn(async () => undefined) },
    });
    await state.openDetail(book);
    const pending = state.startDownload();
    await vi.waitFor(() => expect(state.downloadState).toBe('downloading'));
    await vi.waitFor(() => expect(rejectDownload).not.toBeNull());
    state.cancelDownload();
    expect(cancel).toHaveBeenCalledTimes(1);
    rejectDownload!(new AudiobookDownloadCancelledError('t'));
    await pending;
    expect(state.downloadState).toBe('cancelled');
    state.dispose();
  });
});
