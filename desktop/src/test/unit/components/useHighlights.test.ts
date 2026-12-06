import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest';

vi.mock('$lib/shared/api/tauriClient', () => ({
  saveHighlight: vi.fn().mockResolvedValue(undefined),
  deleteHighlight: vi.fn().mockResolvedValue(undefined),
  updateHighlight: vi.fn().mockResolvedValue({}),
  listHighlights: vi.fn().mockResolvedValue([]),
}));

vi.mock('$lib/shared/stores/AuthState.svelte', () => ({
  authState: { userId: 'user-1' },
}));

vi.mock('$lib/shared/stores/ReaderDomainState.svelte', () => ({
  readerState: { locatorJson: '{"href":"a.xhtml"}', highlightsVersion: 1, cfiLocation: '' },
}));

vi.mock('$lib/shared/debug/debugState.svelte', () => ({
  debugState: {
    epub: {
      colorPickCount: 0,
      lastPickedColor: '',
      saveHighlightCallCount: 0,
      saveHighlightLastError: '',
      failedHighlightIds: [] as string[],
      persistedHighlightsCount: 0,
    },
  },
}));

vi.mock('$lib/shared/outbox/SyncOutboxDao', () => ({
  SyncOutboxDao: class {
    add = vi.fn().mockResolvedValue('outbox-id');
  },
}));

import { createSpineResolver } from '$lib/features/reader/chrome/useSpineResolver.svelte';
import { createHighlights } from '$lib/features/reader/chrome/useHighlights.svelte';
import { listHighlights, saveHighlight } from '$lib/shared/api/tauriClient';
import { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';

describe('useHighlights', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.clearAllMocks();
  });
  afterEach(() => {
    vi.useRealTimers();
  });

  it('single-flight 32ms: duplicate reloadHighlights collapse to 1 DB read, queued follow-up makes 2', async () => {
    const listMock = vi.mocked(listHighlights);
    // delayed resolve to keep in-flight
    let resolveFirst: (v: unknown) => void = () => {};
    listMock.mockImplementationOnce(
      () =>
        new Promise((res) => {
          resolveFirst = res as unknown as (v: unknown) => void;
        }),
    );
    listMock.mockResolvedValueOnce([]);

    const spine = createSpineResolver({ parseEpub: vi.fn().mockResolvedValue({ spineHrefs: [] }) });
    const outbox = new SyncOutboxDao();
    const book = {
      id: 'book-1',
      filePath: 'C:/book.epub',
      format: 'epub',
    } as unknown as ReturnType<typeof createHighlights> extends never ? never : any;
    const getBook = vi.fn().mockReturnValue(book);
    const h = createHighlights({ getBook: () => book, spine, outbox });

    // trigger 3 times within 32ms window
    h.reloadHighlights();
    h.reloadHighlights();
    h.reloadHighlights();
    // advance 32ms -> one run starts (in-flight)
    vi.advanceTimersByTime(32);
    await Promise.resolve();
    expect(listMock).toHaveBeenCalledTimes(1);

    // while in-flight, queue another reload
    h.reloadHighlights();
    vi.advanceTimersByTime(32);
    await Promise.resolve();
    // should be queued, not immediate second call until first resolves
    expect(listMock).toHaveBeenCalledTimes(1);

    resolveFirst([]);
    await Promise.resolve();
    // allow queued run to start (next tick)
    await vi.advanceTimersByTimeAsync(32);
    await Promise.resolve();
    // queued follow-up should have triggered second DB read
    expect(listMock).toHaveBeenCalledTimes(2);

    h.cleanup();
  });

  it('race: handleColorSelect uses capturedData after lastSelectionData = null (220ms)', async () => {
    const saveMock = vi.mocked(saveHighlight);
    saveMock.mockResolvedValue(undefined);
    const spine = createSpineResolver({ parseEpub: vi.fn().mockResolvedValue({ spineHrefs: [] }) });
    const outbox = new SyncOutboxDao();
    const book = { id: 'book-1', filePath: 'C:/book.pdf', format: 'pdf' } as unknown as never;
    const h = createHighlights({ getBook: () => book as any, spine, outbox });

    const captured = {
      text: 'selected text',
      bounds: { left: 0, top: 0, right: 100, bottom: 20 },
      rects: [{ left: 0, top: 0, width: 100, height: 20 }],
      pageNumber: 3,
      cfi: null,
    };

    // simulate global lastSelectionData already nulled by selectionchange
    // but captured data still passed
    await h.handleColorSelect('#facc15', captured as never);
    // optimistic push happens immediately
    expect(h.persistedHighlights).toHaveLength(1);
    expect(h.persistedHighlights[0].text).toBe('selected text');
    expect(h.persistedHighlights[0].pageNumber).toBe(3);
    expect(saveMock).toHaveBeenCalledWith(
      expect.objectContaining({ text: 'selected text', pageNumber: 3 }),
    );

    // 220ms timeout clears selection range without needing lastSelectionData
    const removeAllRanges = vi.fn();
    Object.defineProperty(window, 'getSelection', {
      configurable: true,
      value: () => ({ removeAllRanges }),
    });
    vi.advanceTimersByTime(220);
    expect(removeAllRanges).toHaveBeenCalled();

    h.cleanup();
  });

  it('persists the PDF rect list as rect_json, rounded to 2 decimals', async () => {
    const saveMock = vi.mocked(saveHighlight);
    const spine = createSpineResolver({ parseEpub: vi.fn().mockResolvedValue({ spineHrefs: [] }) });
    const outbox = new SyncOutboxDao();
    const book = { id: 'book-pdf', filePath: 'C:/book.pdf', format: 'pdf' } as unknown as never;
    const h = createHighlights({ getBook: () => book as any, spine, outbox });

    await h.handleColorSelect('#facc15', {
      text: 'selected text',
      bounds: { left: 10, top: 20, right: 160, bottom: 56 },
      rects: [
        { left: 10.1234, top: 20.005, width: 150.999, height: 12 },
        { left: 10.1234, top: 36, width: 90.5, height: 12 },
      ],
      pageNumber: 4,
      cfi: null,
    } as never);

    expect(saveMock).toHaveBeenCalledWith(
      expect.objectContaining({
        pageNumber: 4,
        rectJson:
          '{"v":1,"rects":[{"left":10.12,"top":20.01,"width":151,"height":12},{"left":10.12,"top":36,"width":90.5,"height":12}]}',
      }),
    );
    h.cleanup();
  });

  it('never writes rect_json for an EPUB highlight', async () => {
    const saveMock = vi.mocked(saveHighlight);
    const spine = createSpineResolver({ parseEpub: vi.fn().mockResolvedValue({ spineHrefs: [] }) });
    const outbox = new SyncOutboxDao();
    const book = { id: 'book-epub', filePath: 'C:/book.epub', format: 'epub' } as unknown as never;
    const h = createHighlights({ getBook: () => book as any, spine, outbox });

    await h.handleColorSelect('#facc15', {
      text: 'selected text',
      bounds: { left: 0, top: 0, right: 100, bottom: 20 },
      rects: [{ left: 0, top: 0, width: 100, height: 20 }],
      pageNumber: 2,
      cfi: 'epubcfi(/6/4!/4/2/2:0)',
    } as never);

    expect(saveMock).toHaveBeenCalledWith(expect.objectContaining({ rectJson: null }));
    h.cleanup();
  });

  it('round-trips a created PDF highlight back into the same rects', async () => {
    const saveMock = vi.mocked(saveHighlight);
    const spine = createSpineResolver({ parseEpub: vi.fn().mockResolvedValue({ spineHrefs: [] }) });
    const outbox = new SyncOutboxDao();
    const book = { id: 'book-pdf', filePath: 'C:/book.pdf', format: 'pdf' } as unknown as never;
    const h = createHighlights({ getBook: () => book as any, spine, outbox });
    const rects = [
      { left: 10, top: 20, width: 100, height: 12 },
      { left: 10, top: 36, width: 60.5, height: 12 },
    ];

    await h.handleColorSelect('#facc15', {
      text: 'selected text',
      bounds: { left: 10, top: 20, right: 110, bottom: 48 },
      rects,
      pageNumber: 7,
      cfi: null,
    } as never);

    const saved = saveMock.mock.calls[0][0];
    // Stand-in for the Rust row: only rectJson may carry the per-line geometry.
    vi.mocked(listHighlights).mockResolvedValue([
      pdfRow({
        id: saved.id,
        bookId: 'book-pdf',
        color: saved.color,
        text: saved.text,
        pageNumber: saved.pageNumber,
        rectJson: saved.rectJson,
      }),
    ]);

    h.reloadHighlights();
    vi.advanceTimersByTime(32);
    await Promise.resolve();
    await Promise.resolve();
    await vi.advanceTimersByTimeAsync(10);

    expect(h.persistedHighlights).toHaveLength(1);
    expect(h.persistedHighlights[0].rects).toEqual(rects);
    h.cleanup();
  });

  it.each([
    ['epub', 'C:/book.epub', 'epubcfi(/6/4!/4/2/2:0)', null],
    ['pdf', 'C:/book.pdf', null, '{"v":1,"rects":[{"left":0,"top":0,"width":100,"height":20}]}'],
  ])(
    'a colour edit of a fresh %s highlight pushes the rect_json its create pushed',
    async (format, filePath, cfi, expectedRectJson) => {
      const spine = createSpineResolver({
        parseEpub: vi.fn().mockResolvedValue({ spineHrefs: [] }),
      });
      const outbox = new SyncOutboxDao();
      const book = { id: `book-${format}`, filePath, format } as unknown as never;
      const h = createHighlights({ getBook: () => book as any, spine, outbox });

      await h.handleColorSelect('#facc15', {
        text: 'selected text',
        bounds: { left: 0, top: 0, right: 100, bottom: 20 },
        rects: [{ left: 0, top: 0, width: 100, height: 20 }],
        pageNumber: 2,
        cfi,
      } as never);
      h.enqueueHighlightUpdate(h.persistedHighlights[0].id, { color: '#22c55e' });

      const pushed = vi
        .mocked(outbox.add)
        .mock.calls.map((call) => JSON.parse(call[3] as string).rectJson);
      expect(pushed).toEqual([expectedRectJson, expectedRectJson]);
      h.cleanup();
    },
  );

  it('ensureSpineHrefs called before reload maps readium href -> spine idx', async () => {
    const listMock = vi.mocked(listHighlights);
    listMock.mockResolvedValue([
      {
        id: 'h1',
        bookId: 'book-1',
        text: 'hi',
        color: '#facc15',
        pageNumber: 99,
        cfi: 'readium:OEBPS/Text/cap1.xhtml',
        note: null,
        createdAt: '',
        updatedAt: '',
      } as never,
    ]);
    const parseMock = vi
      .fn()
      .mockResolvedValue({ spineHrefs: ['OEBPS/Text/cap1.xhtml', 'OEBPS/Text/cap2.xhtml'] });
    const spine = createSpineResolver({ parseEpub: parseMock });
    const outbox = new SyncOutboxDao();
    const book = { id: 'book-1', filePath: 'C:/book.epub', format: 'epub' } as unknown as never;
    const h = createHighlights({ getBook: () => book as any, spine, outbox });

    h.reloadHighlights();
    vi.advanceTimersByTime(32);
    // need to flush async ensureSpine + list
    await Promise.resolve();
    await Promise.resolve();
    // wait for runReloadHighlights to complete (uses saga)
    await vi.advanceTimersByTimeAsync(10);
    await Promise.resolve();

    expect(parseMock).toHaveBeenCalled();
    // pageNumber 99 should be fixed to 0 via spine mapping
    expect(h.persistedHighlights[0].pageNumber).toBe(0);

    h.cleanup();
  });

  it('optimistic merge preserves not-yet-in-DB highlights', async () => {
    const listMock = vi.mocked(listHighlights);
    listMock.mockResolvedValue([
      {
        id: 'h-db',
        bookId: 'b1',
        text: 'db',
        color: '#facc15',
        pageNumber: 1,
        note: null,
        createdAt: '',
        updatedAt: '',
        cfi: null,
      } as never,
    ]);
    const spine = createSpineResolver({ parseEpub: vi.fn().mockResolvedValue({ spineHrefs: [] }) });
    const outbox = new SyncOutboxDao();
    const book = { id: 'b1', filePath: 'C:/book.pdf', format: 'pdf' } as unknown as never;
    const h = createHighlights({ getBook: () => book as any, spine, outbox });
    // optimistic highlight already in memory not yet in DB
    h.persistedHighlights = [
      {
        id: 'h-opt',
        color: '#facc15',
        pageNumber: 2,
        rects: [],
        cfi: null,
        text: 'opt',
        note: null,
      },
    ];
    h.reloadHighlights();
    vi.advanceTimersByTime(32);
    await Promise.resolve();
    await Promise.resolve();
    await vi.advanceTimersByTimeAsync(10);
    expect(h.persistedHighlights.map((x) => x.id).sort()).toEqual(['h-db', 'h-opt'].sort());
    h.cleanup();
  });

  const pdfRow = (overrides: Record<string, unknown> = {}): never =>
    ({
      id: 'h-pdf',
      bookId: 'b-pdf',
      text: 'db',
      color: '#facc15',
      pageNumber: 4,
      note: null,
      createdAt: '',
      updatedAt: '',
      cfi: null,
      rectJson: null,
      ...overrides,
    }) as never;

  async function loadForBook(
    book: Record<string, unknown>,
  ): Promise<ReturnType<typeof createHighlights>['persistedHighlights']> {
    const spine = createSpineResolver({ parseEpub: vi.fn().mockResolvedValue({ spineHrefs: [] }) });
    const outbox = new SyncOutboxDao();
    const h = createHighlights({ getBook: () => book as any, spine, outbox });
    h.reloadHighlights();
    vi.advanceTimersByTime(32);
    await Promise.resolve();
    await Promise.resolve();
    await vi.advanceTimersByTimeAsync(10);
    const loaded = h.persistedHighlights;
    h.cleanup();
    return loaded;
  }

  it('restores the persisted rect list on a PDF reload (D3B-T2)', async () => {
    vi.mocked(listHighlights).mockResolvedValue([
      pdfRow({
        rectJson:
          '{"v":1,"rects":[{"left":12.5,"top":40,"width":210.75,"height":14},{"left":12.5,"top":56,"width":80,"height":14}]}',
      }),
    ]);

    const loaded = await loadForBook({ id: 'b-pdf', filePath: 'C:/book.pdf', format: 'pdf' });

    expect(loaded).toHaveLength(1);
    expect(loaded[0].pageNumber).toBe(4);
    expect(loaded[0].rects).toEqual([
      { left: 12.5, top: 40, width: 210.75, height: 14 },
      { left: 12.5, top: 56, width: 80, height: 14 },
    ]);
  });

  it('loads a legacy PDF row with no rect_json as empty geometry, without throwing', async () => {
    vi.mocked(listHighlights).mockResolvedValue([pdfRow()]);

    const loaded = await loadForBook({ id: 'b-pdf', filePath: 'C:/book.pdf', format: 'pdf' });

    expect(loaded).toHaveLength(1);
    expect(loaded[0].rects).toEqual([]);
  });

  it('keeps EPUB highlights on the empty rect list', async () => {
    vi.mocked(listHighlights).mockResolvedValue([
      pdfRow({
        bookId: 'b-epub',
        cfi: 'epubcfi(/6/4!/4/2/2:0)',
        rectJson: '{"v":1,"rects":[{"left":1,"top":2,"width":3,"height":4}]}',
      }),
    ]);

    const loaded = await loadForBook({ id: 'b-epub', filePath: 'C:/book.epub', format: 'epub' });

    expect(loaded).toHaveLength(1);
    expect(loaded[0].rects).toEqual([]);
  });
});
