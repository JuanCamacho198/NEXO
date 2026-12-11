import { describe, expect, it, vi, beforeEach } from 'vitest';
import { readerState } from '$lib/shared/stores/ReaderDomainState.svelte';
import { createPdfDocument } from '$lib/features/reader/viewer-pdf/pdfStreaming';
import type { ReaderBook } from '$lib/shared/types';
import { recordServerDate, resetClockOffsetForTest } from '$lib/shared/stores/clockOffset.svelte';

// ─── Hoisted mock factories ───

const mockReadFile = vi.hoisted(() =>
  vi.fn<(...args: unknown[]) => Promise<Uint8Array>>().mockResolvedValue(new Uint8Array([1, 2, 3])),
);

const mockGetProgress = vi.hoisted(() => vi.fn().mockResolvedValue(null));
const mockSaveProgress = vi.hoisted(() => vi.fn().mockResolvedValue(undefined));
const mockSaveReadingSession = vi.hoisted(() =>
  vi.fn().mockResolvedValue({
    id: 'sess_test',
    durationMinutes: 2,
    date: '2026-08-13T00:00:00.000Z',
    updatedAtEpochMillis: 1786615200000,
  }),
);
const mockUpdateBookProgress = vi.hoisted(() => vi.fn().mockResolvedValue(undefined));
const mockSetReadingStatus = vi.hoisted(() => vi.fn().mockResolvedValue(undefined));
const mockBookSetStatus = vi.hoisted(() => vi.fn().mockResolvedValue(undefined));
const mockUserStates = vi.hoisted(() => ({}) as Record<string, { readingStatus: string | null }>);
const mockFetchProgressForBook = vi.hoisted(() => vi.fn().mockResolvedValue(null));
const mockFetchBookState = vi.hoisted(() =>
  vi.fn().mockResolvedValue({ progress: null, bookmarks: [], highlights: [] }),
);
const mockUpsertRemoteReadingSessions = vi.hoisted(() => vi.fn().mockResolvedValue(0));
const mockFetchReadingSessions = vi.hoisted(() => vi.fn().mockResolvedValue([]));
const mockSubscribeToReadingSessions = vi.hoisted(() =>
  vi.fn((_cb?: (row: unknown) => void) => () => undefined),
);
const mockGetFileBytes = vi.hoisted(() => vi.fn().mockResolvedValue([1, 2, 3]));
const mockUpsertProgress = vi.hoisted(() => vi.fn().mockResolvedValue(undefined));
const mockAuthState = vi.hoisted(() => ({ userId: null as string | null }));
const mockOutboxAddCoalesced = vi.hoisted(() => vi.fn().mockResolvedValue('row-id'));
const mockOutboxAdd = vi.hoisted(() => vi.fn().mockResolvedValue('row-id'));
const mockPushToast = vi.hoisted(() => vi.fn());

// ─── Module mocks ───

vi.mock('@tauri-apps/plugin-fs', () => ({
  readFile: mockReadFile,
  BaseDirectory: { AppData: 'appData', AppConfig: 'appConfig', AppCache: 'appCache' },
}));

vi.mock('$lib/shared/api/tauriClient', () => ({
  getProgress: mockGetProgress,
  saveProgress: mockSaveProgress,
  saveReadingSession: mockSaveReadingSession,
  updateBookProgress: mockUpdateBookProgress,
  setReadingStatus: mockSetReadingStatus,
  upsertRemoteReadingSessions: mockUpsertRemoteReadingSessions,
  getFileBytes: mockGetFileBytes,
  upsertProgress: mockUpsertProgress,
}));

vi.mock('$lib/shared/services/BookUserStateService.svelte', () => ({
  bookUserState: {
    states: mockUserStates,
    loadState: vi.fn().mockResolvedValue(null),
    setStatus: mockBookSetStatus,
  },
}));

vi.mock('$lib/shared/stores/AuthState.svelte', () => ({ authState: mockAuthState }));
vi.mock('$lib/shared/sync/SupabaseProgressSync', () => ({
  SupabaseProgressSync: class {
    fetchBookState = mockFetchBookState;
    fetchProgressForBook = mockFetchProgressForBook;
    subscribeToProgress = vi.fn();
    subscribeToBookmarks = vi.fn();
    subscribeToHighlights = vi.fn();
    fetchReadingSessions = mockFetchReadingSessions;
    subscribeToReadingSessions = mockSubscribeToReadingSessions;
    onChannelRecovered = vi.fn();
  },
}));

vi.mock('$lib/shared/outbox/SyncOutboxDao', () => ({
  SyncOutboxDao: class {
    addCoalesced = mockOutboxAddCoalesced;
    add = mockOutboxAdd;
  },
}));

vi.mock('$lib/shared/stores/ToastQueue.svelte', () => ({ pushToast: mockPushToast }));

// Mock pdfStreaming for startReading PDF path
vi.mock('$lib/features/reader/viewer-pdf/pdfStreaming', () => ({
  createPdfDocument: vi.fn().mockResolvedValue({ numPages: 10 }),
}));

// ─── Helpers ───

const makeBook = (overrides: Partial<ReaderBook> = {}): ReaderBook => ({
  id: 'book-1',
  title: 'Test Book',
  author: 'Test Author',
  filePath: '/test/book.epub',
  format: 'epub',
  currentPage: 0,
  totalPages: 100,
  progressPercentage: 0,
  coverPath: null,
  minutesRead: 0,
  updatedAt: '2026-01-01T00:00:00.000Z',
  createdAt: '2026-01-01T00:00:00.000Z',
  collectionIds: [],
  ...overrides,
});

function resetReaderState(): void {
  readerState.activeReadingBookId = null;
  readerState.cfiLocation = '';
  readerState.percentage = 0;
  readerState.readerError = null;
  readerState.onStatsRefreshNeeded = null;
  readerState.onPageChangeCallback = null;
  readerState.onPdfPageRestored = null;
  mockGetProgress.mockResolvedValue(null);
  mockFetchProgressForBook.mockResolvedValue(null);
  readerState.unsubscribeFromAllRemoteChanges();
  mockAuthState.userId = null;
  mockFetchBookState.mockResolvedValue({ progress: null, bookmarks: [], highlights: [] });
  mockFetchReadingSessions.mockResolvedValue([]);
  mockSubscribeToReadingSessions.mockImplementation(() => () => undefined);
  mockUpsertRemoteReadingSessions.mockResolvedValue(0);
}

// ─── Tests ───

describe('ReaderDomainState', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetReaderState();
  });

  // ─── Initial state ───

  it('has expected initial state', () => {
    expect(readerState.activeReadingBookId).toBeNull();
    expect(readerState.cfiLocation).toBe('');
    expect(readerState.percentage).toBe(0);
    expect(readerState.readerError).toBeNull();
    expect(readerState.onStatsRefreshNeeded).toBeNull();
    expect(readerState.onPageChangeCallback).toBeNull();
  });

  // ─── isValidSessionProgressEvent ───

  it('isValidSessionProgressEvent validates correct events', () => {
    const valid = {
      startedAt: new Date(Date.now() - 60000).toISOString(),
      endedAt: new Date().toISOString(),
      durationSeconds: 60,
      startPercentage: 10,
      endPercentage: 50,
    };
    expect(readerState.isValidSessionProgressEvent(valid)).toBe(true);
  });

  it('isValidSessionProgressEvent rejects missing endedAt', () => {
    expect(
      readerState.isValidSessionProgressEvent({
        startedAt: new Date().toISOString(),
        durationSeconds: 0,
      }),
    ).toBe(false);
  });

  it('isValidSessionProgressEvent rejects zero duration', () => {
    expect(
      readerState.isValidSessionProgressEvent({
        startedAt: new Date().toISOString(),
        endedAt: new Date().toISOString(),
        durationSeconds: 0,
      }),
    ).toBe(false);
  });

  it('isValidSessionProgressEvent rejects endedAt before startedAt', () => {
    expect(
      readerState.isValidSessionProgressEvent({
        startedAt: new Date(Date.now() + 60000).toISOString(),
        endedAt: new Date().toISOString(),
        durationSeconds: 60,
      }),
    ).toBe(false);
  });

  it('isValidSessionProgressEvent rejects invalid percentages', () => {
    expect(
      readerState.isValidSessionProgressEvent({
        startedAt: new Date(Date.now() - 60000).toISOString(),
        endedAt: new Date().toISOString(),
        durationSeconds: 60,
        startPercentage: -1,
        endPercentage: 101,
      }),
    ).toBe(false);
  });

  it('isValidSessionProgressEvent accepts events without percentages', () => {
    expect(
      readerState.isValidSessionProgressEvent({
        startedAt: new Date(Date.now() - 60000).toISOString(),
        endedAt: new Date().toISOString(),
        durationSeconds: 60,
      }),
    ).toBe(true);
  });

  // ─── startReading EPUB ───

  it('startReading with EPUB sets activeReadingBookId', async () => {
    const book = makeBook({ id: 'b1', format: 'epub', filePath: '/test.epub' });
    await readerState.startReading(book);
    expect(readerState.activeReadingBookId).toBe('b1');
  });

  it('startReading does not read an EPUB file the reader never uses', async () => {
    const book = makeBook({ id: 'b1', format: 'epub', filePath: '/test.epub' });
    await readerState.startReading(book);
    expect(mockGetFileBytes).not.toHaveBeenCalled();
  });

  it('startReading with EPUB calls getProgress', async () => {
    const book = makeBook({ id: 'b1', format: 'epub', filePath: '/test.epub' });
    await readerState.startReading(book);
    expect(mockGetProgress).toHaveBeenCalledWith('b1');
  });

  it('startReading with EPUB restores progress from getProgress', async () => {
    mockGetProgress.mockResolvedValueOnce({
      bookId: 'b1',
      cfiLocation: 'epubcfi(/6/2)',
      percentage: 42,
    });
    const book = makeBook({ id: 'b1', format: 'epub', filePath: '/test.epub' });
    await readerState.startReading(book);
    expect(readerState.cfiLocation).toBe('epubcfi(/6/2)');
    expect(readerState.percentage).toBe(42);
  });

  it('startReading with EPUB handles getProgress failure gracefully', async () => {
    mockGetProgress.mockRejectedValueOnce(new Error('DB error'));
    const book = makeBook({ id: 'b1', format: 'epub', filePath: '/test.epub' });
    await readerState.startReading(book);
    expect(readerState.cfiLocation).toBe('');
    expect(readerState.percentage).toBe(0);
  });

  it('applies a newer remote progress and canonical locator after local open', async () => {
    mockAuthState.userId = 'user-1';
    mockGetProgress
      .mockResolvedValueOnce({
        bookId: 'b1',
        cfiLocation: 'local',
        percentage: 10,
        updatedAt: '2026-01-01T00:00:00.000Z',
      })
      .mockResolvedValueOnce({
        bookId: 'b1',
        cfiLocation: 'local',
        percentage: 10,
        updatedAt: '2026-01-01T00:00:00.000Z',
      });
    let release!: (value: unknown) => void;
    mockFetchBookState.mockReturnValueOnce(
      new Promise((resolve) => {
        release = resolve;
      }),
    );
    await readerState.startReading(makeBook({ id: 'b1' }));
    expect(readerState.cfiLocation).toBe('local');
    release({
      progress: {
        bookId: 'b1',
        cfiLocation: 'remote',
        percentage: 80,
        updatedAt: '2026-01-02T00:00:00.000Z',
        locatorJson: '{"href":"chapter-7.xhtml"}',
      },
      bookmarks: [],
      highlights: [],
    });
    await vi.waitFor(() => expect(readerState.cfiLocation).toBe('remote'));
    expect(readerState.locatorJson).toContain('chapter-7');
  });

  it('ignores a stale response from a previous book open', async () => {
    mockAuthState.userId = 'user-1';
    const resolvers: Array<(value: unknown) => void> = [];
    mockFetchBookState.mockImplementation(() => new Promise((resolve) => resolvers.push(resolve)));
    await readerState.startReading(makeBook({ id: 'b1' }));
    await readerState.startReading(makeBook({ id: 'b2' }));
    resolvers[0]({
      progress: {
        bookId: 'b1',
        cfiLocation: 'stale',
        percentage: 90,
        updatedAt: '2026-02-01T00:00:00.000Z',
      },
      bookmarks: [],
      highlights: [],
    });
    await Promise.resolve();
    expect(readerState.activeReadingBookId).toBe('b2');
    expect(readerState.cfiLocation).not.toBe('stale');
  });

  // ─── startReading PDF ───

  it('startReading with PDF sets activeReadingBookId', async () => {
    const book = makeBook({ id: 'b1', format: 'pdf', filePath: '/test.pdf' });
    await readerState.startReading(book);
    expect(readerState.activeReadingBookId).toBe('b1');
  });

  it('startReading warms the PDF document cache instead of reading the file itself', async () => {
    const book = makeBook({ id: 'b1', format: 'pdf', filePath: '/test.pdf' });
    await readerState.startReading(book);
    expect(vi.mocked(createPdfDocument)).toHaveBeenCalledWith('/test.pdf');
    expect(mockGetFileBytes).not.toHaveBeenCalled();
  });

  it('startReading does not throw when warming the PDF cache fails', async () => {
    vi.mocked(createPdfDocument).mockRejectedValueOnce(new Error('PDF load failed'));
    const book = makeBook({ id: 'b1', format: 'pdf', filePath: '/test.pdf' });
    await expect(readerState.startReading(book)).resolves.toBeUndefined();
  });

  // ─── PDF page: open restores the newest, page turns save Android's row ───

  const pdfBook = (currentPage: number) =>
    makeBook({
      id: 'p1',
      format: 'pdf',
      filePath: 'C:\\Books\\Atlas.pdf',
      currentPage,
      totalPages: 10,
    });
  const row = (cfiLocation: string, updatedAt: string) => ({
    bookId: 'p1',
    userId: 'user-1',
    cfiLocation,
    percentage: 0,
    updatedAt,
  });

  it('opening a PDF restores the page saved locally', async () => {
    mockGetProgress.mockResolvedValue(row('pdfpage:6', '2026-01-01T00:00:00.000Z'));
    const restored = vi.fn();
    readerState.onPdfPageRestored = restored;
    await readerState.startReading(pdfBook(1));
    await vi.waitFor(() => expect(restored).toHaveBeenCalledWith('p1', 7));
    expect(mockUpdateBookProgress).toHaveBeenCalledWith('p1', 7);
  });

  it('opening a PDF takes a newer page from the phone and stores it locally', async () => {
    mockAuthState.userId = 'user-1';
    mockGetProgress.mockResolvedValue(row('pdfpage:2', '2026-01-01T00:00:00.000Z'));
    mockFetchProgressForBook.mockResolvedValue(row('pdfpage:8', '2026-01-02T00:00:00.000Z'));
    const restored = vi.fn();
    readerState.onPdfPageRestored = restored;
    await readerState.startReading(pdfBook(3));
    await vi.waitFor(() => expect(restored).toHaveBeenCalledWith('p1', 9));
    expect(mockUpsertProgress).toHaveBeenCalledWith(
      expect.objectContaining({ bookId: 'p1', cfiLocation: 'pdfpage:8' }),
    );
  });

  it('opening a PDF keeps the local page over an older one from the phone', async () => {
    mockAuthState.userId = 'user-1';
    mockGetProgress.mockResolvedValue(row('pdfpage:2', '2026-01-02T00:00:00.000Z'));
    mockFetchProgressForBook.mockResolvedValue(row('pdfpage:8', '2026-01-01T00:00:00.000Z'));
    const restored = vi.fn();
    readerState.onPdfPageRestored = restored;
    await readerState.startReading(pdfBook(3));
    await vi.waitFor(() => expect(mockFetchProgressForBook).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 0));
    expect(restored).not.toHaveBeenCalled();
    expect(mockUpsertProgress).not.toHaveBeenCalled();
  });

  // ─── A PDF read before its page was synced: the book row is the local page ───

  const openWithoutLocalRow = async (book: ReaderBook, remoteCfi: string, remoteAt: string) => {
    mockAuthState.userId = 'user-1';
    mockFetchProgressForBook.mockResolvedValue(row(remoteCfi, remoteAt));
    const restored = vi.fn();
    readerState.onPdfPageRestored = restored;
    await readerState.startReading(book);
    await vi.waitFor(() => expect(mockFetchProgressForBook).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 0));
    return restored;
  };

  it('a book page newer than the phone keeps the reader where they were', async () => {
    const book = { ...pdfBook(5), updatedAt: '2026-03-01T00:00:00.000Z' };
    const restored = await openWithoutLocalRow(book, 'pdfpage:1', '2026-02-01T00:00:00.000Z');
    expect(restored).not.toHaveBeenCalled();
    expect(mockUpsertProgress).not.toHaveBeenCalled();
  });

  it('a phone page newer than the book page wins', async () => {
    const book = { ...pdfBook(5), updatedAt: '2026-01-01T00:00:00.000Z' };
    const restored = await openWithoutLocalRow(book, 'pdfpage:8', '2026-02-01T00:00:00.000Z');
    expect(restored).toHaveBeenCalledWith('p1', 9);
  });

  it('a book page with no time is kept over the phone', async () => {
    const book = { ...pdfBook(5), updatedAt: '' };
    const restored = await openWithoutLocalRow(book, 'pdfpage:8', '2026-02-01T00:00:00.000Z');
    expect(restored).not.toHaveBeenCalled();
    expect(mockUpsertProgress).not.toHaveBeenCalled();
  });

  it('the phone page is used when the desktop has no page at all', async () => {
    const book = { ...pdfBook(0), updatedAt: '' };
    const restored = await openWithoutLocalRow(book, 'pdfpage:8', '2026-02-01T00:00:00.000Z');
    expect(restored).toHaveBeenCalledWith('p1', 9);
  });

  it('a PDF page turn saves the page in the synced format and queues it', async () => {
    mockAuthState.userId = 'user-1';
    await readerState.startReading(pdfBook(1));
    await readerState.handlePdfPageChange('p1', 1, 10);
    expect(mockSaveProgress).toHaveBeenCalledWith({
      bookId: 'p1',
      cfiLocation: 'pdfpage:0',
      percentage: 10,
    });
    const [type, id, op, json] = mockOutboxAddCoalesced.mock.calls.at(-1)!;
    expect([type, id, op]).toEqual(['READING_PROGRESS', 'p1', 'UPSERT']);
    const payload = JSON.parse(json as string);
    expect(payload).toMatchObject({ cfiLocation: 'pdfpage:0', percentage: 10 });
    expect(JSON.parse(payload.locatorJson)).toEqual({
      href: 'Atlas.pdf',
      type: 'application/pdf',
      locations: { position: 1, totalProgression: 0 },
    });
  });

  it('stamps queued progress and sessions with the server-corrected clock', async () => {
    mockAuthState.userId = 'user-1';
    const now = Date.now();
    recordServerDate(new Date(now - 3_600_000).toUTCString(), now, now);
    try {
      await readerState.startReading(pdfBook(1));
      await readerState.handlePdfPageChange('p1', 1, 10);
      const progress = JSON.parse(mockOutboxAddCoalesced.mock.calls.at(-1)![3] as string);
      expect(Math.abs(Date.parse(progress.updatedAt) - (now - 3_600_000))).toBeLessThan(5000);

      await readerState.handlePdfSessionProgress('p1', {
        startedAt: new Date(now - 120000).toISOString(),
        endedAt: new Date(now).toISOString(),
        durationSeconds: 120,
        startPercentage: 10,
        endPercentage: 15,
      });
      const session = JSON.parse(mockOutboxAdd.mock.calls.at(-1)![3] as string);
      expect(Math.abs(session.updatedAtEpochMillis - (now - 3_600_000))).toBeLessThan(5000);
    } finally {
      resetClockOffsetForTest();
    }
  });

  it('the last PDF page saves as 100%', async () => {
    await readerState.startReading(pdfBook(1));
    await readerState.handlePdfPageChange('p1', 10, 10);
    expect(mockSaveProgress).toHaveBeenCalledWith({
      bookId: 'p1',
      cfiLocation: 'pdfpage:9',
      percentage: 100,
    });
  });

  // ─── automatic status: the reader never writes a manual status ───

  it('opening a book and reaching 100% write no manual status', async () => {
    await readerState.startReading(makeBook({ id: 'b1' }));
    await readerState.handleEpubLocationChange('b1', 'epubcfi(/6/4)', 10);
    await readerState.handleEpubLocationChange('b1', 'epubcfi(/6/8)', 100);
    expect(mockSetReadingStatus).not.toHaveBeenCalled();
    expect(mockBookSetStatus).not.toHaveBeenCalled();
  });

  it('a manual "to read" is cleared when progress grows', async () => {
    mockUserStates['b3'] = { readingStatus: 'to_read' };
    await readerState.handleEpubLocationChange('b3', 'epubcfi(/6/4)', 5);
    expect(mockBookSetStatus).not.toHaveBeenCalled();
    await readerState.handleEpubLocationChange('b3', 'epubcfi(/6/6)', 8);
    await vi.waitFor(() => expect(mockBookSetStatus).toHaveBeenCalledWith('b3', null));
  });

  it('a manual "completed" stays when the book is reread', async () => {
    mockUserStates['b2'] = { readingStatus: 'completed' };
    await readerState.handleEpubLocationChange('b2', 'epubcfi(/6/4)', 5);
    await readerState.handleEpubLocationChange('b2', 'epubcfi(/6/6)', 20);
    expect(mockBookSetStatus).not.toHaveBeenCalled();
  });

  // ─── handleEpubLocationChange ───

  it('handleEpubLocationChange updates location and percentage', async () => {
    await readerState.handleEpubLocationChange('b1', 'epubcfi(/6/4)', 45);

    expect(readerState.cfiLocation).toBe('epubcfi(/6/4)');
    expect(readerState.percentage).toBe(45);
    expect(mockSaveProgress).toHaveBeenCalledWith({
      bookId: 'b1',
      cfiLocation: 'epubcfi(/6/4)',
      percentage: 45,
      chapterIndex: null,
    });
  });

  it('handleEpubLocationChange saves the spine chapter with progress', async () => {
    await readerState.handleEpubLocationChange('b1', 'epubcfi(/6/12!/4/2/1:0)', 45);

    expect(mockSaveProgress).toHaveBeenCalledWith(
      expect.objectContaining({ bookId: 'b1', chapterIndex: 12 }),
    );
  });

  it('handleEpubLocationChange clamps percentage', async () => {
    await readerState.handleEpubLocationChange('b1', 'epubcfi(/end)', 150);
    expect(readerState.percentage).toBe(100);

    await readerState.handleEpubLocationChange('b1', 'epubcfi(/start)', -10);
    expect(readerState.percentage).toBe(0);
  });

  it('handleEpubLocationChange calls onStatsRefreshNeeded', async () => {
    const refreshFn = vi.fn().mockResolvedValue(undefined);
    readerState.onStatsRefreshNeeded = refreshFn;

    await readerState.handleEpubLocationChange('b1', 'epubcfi(/6/4)', 45);

    expect(refreshFn).toHaveBeenCalledWith('b1');
  });

  it('handleEpubLocationChange does not throw on save failure', async () => {
    mockSaveProgress.mockRejectedValueOnce(new Error('Save failed'));
    await expect(
      readerState.handleEpubLocationChange('b1', 'epubcfi(/6/4)', 45),
    ).resolves.toBeUndefined();
    expect(readerState.cfiLocation).toBe('epubcfi(/6/4)');
  });

  // ─── handlePdfPageChange ───

  it('handlePdfPageChange calls onPageChangeCallback and updateBookProgress', async () => {
    const pageChangeFn = vi.fn();
    readerState.onPageChangeCallback = pageChangeFn;

    await readerState.handlePdfPageChange('b1', 50, 100);

    expect(pageChangeFn).toHaveBeenCalledWith('b1', 50, 100);
    expect(mockUpdateBookProgress).toHaveBeenCalledWith('b1', 50);
  });

  it('handlePdfPageChange calls onStatsRefreshNeeded', async () => {
    const refreshFn = vi.fn().mockResolvedValue(undefined);
    readerState.onStatsRefreshNeeded = refreshFn;

    await readerState.handlePdfPageChange('b1', 50, 100);

    expect(refreshFn).toHaveBeenCalledWith('b1');
  });

  it('handlePdfPageChange does not throw on failure', async () => {
    mockUpdateBookProgress.mockRejectedValueOnce(new Error('Progress save failed'));
    const pageChangeFn = vi.fn();
    readerState.onPageChangeCallback = pageChangeFn;

    await expect(readerState.handlePdfPageChange('b1', 50, 100)).resolves.toBeUndefined();
    expect(pageChangeFn).toHaveBeenCalled();
  });

  // ─── handlePdfSessionProgress ───

  it('handlePdfSessionProgress saves valid session', async () => {
    const refreshFn = vi.fn().mockResolvedValue(undefined);
    readerState.onStatsRefreshNeeded = refreshFn;
    const startedAt = new Date(Date.now() - 120000).toISOString();
    const endedAt = new Date().toISOString();

    await readerState.handlePdfSessionProgress('b1', {
      startedAt,
      endedAt,
      durationSeconds: 120,
      startPercentage: 10,
      endPercentage: 30,
    });

    expect(mockSaveReadingSession).toHaveBeenCalledWith({
      bookId: 'b1',
      startedAt,
      endedAt,
      durationSeconds: 120,
      startPercentage: 10,
      endPercentage: 30,
      userId: '',
    });
    expect(refreshFn).toHaveBeenCalledWith('b1');
  });

  it('handlePdfSessionProgress rejects invalid session silently', async () => {
    await readerState.handlePdfSessionProgress('b1', {
      startedAt: new Date().toISOString(),
      endedAt: new Date().toISOString(),
      durationSeconds: 0,
    });

    expect(mockSaveReadingSession).not.toHaveBeenCalled();
  });

  it('handlePdfSessionProgress does not throw on save failure', async () => {
    mockSaveReadingSession.mockRejectedValueOnce(new Error('Session save failed'));
    const startedAt = new Date(Date.now() - 60000).toISOString();
    const endedAt = new Date().toISOString();

    await expect(
      readerState.handlePdfSessionProgress('b1', {
        startedAt,
        endedAt,
        durationSeconds: 60,
      }),
    ).resolves.toBeUndefined();
  });

  // ─── handlePdfSessionProgress — 30s threshold + READING_SESSION outbox (D6/D9) ───

  it('drops sub-30s sessions — no save command, no outbox enqueue (SCEN-duration-1)', async () => {
    mockAuthState.userId = 'user-1';
    const startedAt = new Date(Date.now() - 20000).toISOString();
    const endedAt = new Date().toISOString();

    await readerState.handlePdfSessionProgress('b1', {
      startedAt,
      endedAt,
      durationSeconds: 20,
      startPercentage: 0,
      endPercentage: 5,
    });

    expect(mockSaveReadingSession).not.toHaveBeenCalled();
    expect(mockOutboxAdd).not.toHaveBeenCalled();
    expect(mockOutboxAddCoalesced).not.toHaveBeenCalled();
  });

  it('stores 30-59s sessions with durationMinutes 0 and enqueues them (SCEN-duration-2)', async () => {
    mockAuthState.userId = 'user-1';
    const startedAt = new Date(Date.now() - 45000).toISOString();
    const endedAt = new Date().toISOString();
    mockSaveReadingSession.mockResolvedValueOnce({
      id: 'sess_45s',
      durationMinutes: 0,
      date: '2026-08-13T00:00:00.000Z',
      updatedAtEpochMillis: 1786615200000,
    });

    await readerState.handlePdfSessionProgress('b1', {
      startedAt,
      endedAt,
      durationSeconds: 45,
      startPercentage: 10,
      endPercentage: 15,
    });

    expect(mockSaveReadingSession).toHaveBeenCalledTimes(1);
    expect(mockOutboxAdd).toHaveBeenCalledTimes(1);
    const [entityType, entityId, operation, payloadJson] = mockOutboxAdd.mock.calls[0];
    expect(entityType).toBe('READING_SESSION');
    expect(entityId).toBe('b1');
    expect(operation).toBe('UPSERT');
    const payload = JSON.parse(payloadJson as string);
    expect(payload.durationMinutes).toBe(0);
    expect(payload.date).toBe('2026-08-13T00:00:00.000Z');
  });

  it('enqueues the exact READING_SESSION payload via plain add(), never addCoalesced (SCEN-push-1)', async () => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(1786615200000);
    mockAuthState.userId = 'user-1';
    const startedAt = new Date(Date.now() - 120000).toISOString();
    const endedAt = new Date().toISOString();
    mockSaveReadingSession.mockResolvedValueOnce({
      id: 'sess_abc123',
      durationMinutes: 2,
      date: '2026-08-13T00:00:00.000Z',
      updatedAtEpochMillis: 1786615200000,
    });

    await readerState.handlePdfSessionProgress('b1', {
      startedAt,
      endedAt,
      durationSeconds: 120,
      startPercentage: 10,
      endPercentage: 30,
    });

    // Plain add() — bookId-keyed coalesce would collapse distinct sessions (D9).
    expect(mockOutboxAdd).toHaveBeenCalledTimes(1);
    expect(mockOutboxAddCoalesced).not.toHaveBeenCalled();
    const [entityType, entityId, operation, payloadJson] = mockOutboxAdd.mock.calls[0];
    expect(entityType).toBe('READING_SESSION');
    expect(entityId).toBe('b1');
    expect(operation).toBe('UPSERT');
    expect(JSON.parse(payloadJson as string)).toEqual({
      id: 'sess_abc123',
      bookId: 'b1',
      startedAt,
      endedAt,
      durationMinutes: 2,
      date: '2026-08-13T00:00:00.000Z',
      userId: 'user-1',
      updatedAtEpochMillis: 1786615200000,
      startPercentage: 10,
      endPercentage: 30,
    });
    vi.useRealTimers();
  });

  it('local row survives enqueue failure — save precedes enqueue, throw swallowed (SCEN-push-5)', async () => {
    mockAuthState.userId = 'user-1';
    mockOutboxAdd.mockRejectedValueOnce(new Error('outbox write failed'));
    const startedAt = new Date(Date.now() - 60000).toISOString();
    const endedAt = new Date().toISOString();

    await expect(
      readerState.handlePdfSessionProgress('b1', {
        startedAt,
        endedAt,
        durationSeconds: 60,
      }),
    ).resolves.toBeUndefined();

    // Local save already happened before the enqueue attempt (and before the throw).
    expect(mockSaveReadingSession).toHaveBeenCalledTimes(1);
  });

  // ─── handleReaderLocationContext ───

  it('handleReaderLocationContext does not throw', () => {
    expect(() => readerState.handleReaderLocationContext()).not.toThrow();
  });

  // ─── resetReader ───

  it('resetReader clears all reader state', () => {
    readerState.activeReadingBookId = 'b1';
    readerState.cfiLocation = 'epubcfi(/6/2)';
    readerState.percentage = 42;
    readerState.readerError = 'Some error';

    readerState.resetReader();

    expect(readerState.activeReadingBookId).toBeNull();
    expect(readerState.cfiLocation).toBe('');
    expect(readerState.percentage).toBe(0);
    expect(readerState.readerError).toBeNull();
  });

  // ─── Outbox coalesced enqueue (D5, SR-4.1) ───

  it('enqueues READING_PROGRESS via addCoalesced with latest client updatedAt (D5/D6)', async () => {
    mockAuthState.userId = 'user-1';

    await readerState.handleEpubLocationChange('b1', 'epubcfi(/6/4)', 45);

    expect(mockOutboxAdd).not.toHaveBeenCalled();
    expect(mockOutboxAddCoalesced).toHaveBeenCalledTimes(1);
    const [entityType, entityId, operation, payloadJson] = mockOutboxAddCoalesced.mock.calls[0];
    expect(entityType).toBe('READING_PROGRESS');
    expect(entityId).toBe('b1');
    expect(operation).toBe('UPSERT');
    const payload = JSON.parse(payloadJson as string);
    expect(payload.userId).toBe('user-1');
    expect(payload.bookId).toBe('b1');
    expect(payload.cfiLocation).toBe('epubcfi(/6/4)');
    expect(payload.percentage).toBe(45);
    expect(typeof payload.updatedAt).toBe('string');
    expect(Date.parse(payload.updatedAt)).not.toBeNaN();
  });

  it('one coalesced enqueue per location change — the flood stays one IPC per event (SR-4.1)', async () => {
    mockAuthState.userId = 'user-1';

    // 50 rapid location changes for one book: each is a single addCoalesced IPC
    // (the transactional UPDATE-else-INSERT in Rust collapses them to one row).
    for (let i = 0; i < 50; i++) {
      await readerState.handleEpubLocationChange('b1', `epubcfi(/6/${i + 1})`, i + 1);
    }

    expect(mockOutboxAddCoalesced).toHaveBeenCalledTimes(50);
    expect(mockOutboxAdd).not.toHaveBeenCalled();
    // Every enqueue targets the same (entityType, entityId) key — the latest
    // payload holds the newest location.
    const lastPayload = JSON.parse(mockOutboxAddCoalesced.mock.calls[49][3] as string);
    expect(lastPayload.cfiLocation).toBe('epubcfi(/6/50)');
    expect(lastPayload.percentage).toBe(50);
  });

  it('does not enqueue anything when not signed in (gate, SR-1)', async () => {
    mockAuthState.userId = null;

    await readerState.handleEpubLocationChange('b1', 'epubcfi(/6/4)', 45);

    expect(mockOutboxAddCoalesced).not.toHaveBeenCalled();
    expect(mockOutboxAdd).not.toHaveBeenCalled();
  });

  // ─── subscribeToRemoteSessions (D14 — 4th channel, REQ-pull/REQ-refresh) ───

  it('subscribeToRemoteSessions no-ops without a signed-in user', () => {
    mockAuthState.userId = null;

    readerState.subscribeToRemoteSessions();

    expect(mockFetchReadingSessions).not.toHaveBeenCalled();
    expect(mockSubscribeToReadingSessions).not.toHaveBeenCalled();
  });

  it('subscribeToRemoteSessions fetches remote sessions and merges in 500-row chunks (SCEN-pull-1)', async () => {
    mockAuthState.userId = 'user-1';
    const rows = Array.from({ length: 750 }, (_, i) => ({
      id: `sess_${i}`,
      userId: 'user-1',
      bookId: 'b1',
      startedAt: '2026-08-13T10:00:00.000Z',
      durationMinutes: 1,
      date: '2026-08-13T00:00:00.000Z',
      updatedAtEpochMillis: 1786615200000,
      startPercentage: null,
      endPercentage: null,
    }));
    mockFetchReadingSessions.mockResolvedValueOnce(rows);

    readerState.subscribeToRemoteSessions();

    await vi.waitFor(() => {
      expect(mockUpsertRemoteReadingSessions).toHaveBeenCalledTimes(2);
    });
    expect(mockUpsertRemoteReadingSessions.mock.calls[0][0]).toHaveLength(500);
    expect(mockUpsertRemoteReadingSessions.mock.calls[1][0]).toHaveLength(250);
    expect(mockSubscribeToReadingSessions).toHaveBeenCalledTimes(1);
  });

  it('subscribeToRemoteSessions merges a remote insert and refreshes stats (REQ-refresh, SCEN-refresh-1)', async () => {
    mockAuthState.userId = 'user-1';
    const refreshFn = vi.fn().mockResolvedValue(undefined);
    readerState.onStatsRefreshNeeded = refreshFn;

    let sessionCallback: ((row: unknown) => void) | null = null;
    mockSubscribeToReadingSessions.mockImplementation((cb?: (row: unknown) => void) => {
      sessionCallback = cb ?? null;
      return () => undefined;
    });

    readerState.subscribeToRemoteSessions();

    expect(mockSubscribeToReadingSessions).toHaveBeenCalledTimes(1);
    expect(sessionCallback).not.toBeNull();

    const remoteRow = {
      id: 'sess_remote',
      userId: 'user-1',
      bookId: 'b1',
      startedAt: '2026-08-13T10:00:00.000Z',
      durationMinutes: 5,
      date: '2026-08-13T00:00:00.000Z',
      updatedAtEpochMillis: 1786615200000,
      startPercentage: null,
      endPercentage: null,
    };

    sessionCallback!(remoteRow);

    await vi.waitFor(() => {
      expect(mockUpsertRemoteReadingSessions).toHaveBeenCalledWith([remoteRow]);
      expect(refreshFn).toHaveBeenCalledWith('b1');
    });
  });

  it('subscribeToAllRemoteChanges registers the reading-sessions channel too', () => {
    mockAuthState.userId = 'user-1';

    readerState.subscribeToAllRemoteChanges();

    expect(mockSubscribeToReadingSessions).toHaveBeenCalledTimes(1);
  });

  it('unsubscribeFromAllRemoteChanges tears down the reading-sessions channel', () => {
    mockAuthState.userId = 'user-1';
    const unsubscribeSessions = vi.fn();
    mockSubscribeToReadingSessions.mockImplementation(() => unsubscribeSessions);

    readerState.subscribeToAllRemoteChanges();
    readerState.unsubscribeFromAllRemoteChanges();

    expect(unsubscribeSessions).toHaveBeenCalledTimes(1);
  });
});
