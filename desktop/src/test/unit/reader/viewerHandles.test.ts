import { describe, expect, it, vi } from 'vitest';
import { BOOK_FORMATS } from '$lib/shared/books/bookFormat';
import { VIEWER_FACTORIES, createViewerSelection } from '$lib/features/reader/viewer-shared/Viewer';
import {
  createPdfViewerHandle,
  type PdfViewerApi,
} from '$lib/features/reader/viewer-pdf/pdfViewerHandle';
import {
  createEpubViewerHandle,
  type EpubViewerApi,
} from '$lib/features/reader/viewer-epub/epubViewerHandle';

type Refs = Parameters<typeof createViewerSelection>[0] extends () => infer R ? R : never;

function pdfStub(cur: number, total: number): Required<PdfViewerApi> {
  return {
    navigateToPage: vi.fn(async () => true),
    getCurrentPage: () => cur,
    getTotalPages: () => total,
    setScale: vi.fn(),
    getScale: () => 1.256,
  };
}

describe('VIEWER_FACTORIES', () => {
  it('gives every BookFormat a viewer of that format', () => {
    const refs = (): Refs => ({ pdf: null, epub: null });
    for (const format of BOOK_FORMATS) {
      expect(VIEWER_FACTORIES[format](refs).kind).toBe(format);
    }
  });
});

describe('createPdfViewerHandle', () => {
  it('turns pages inside the document and refuses past either end', () => {
    const middle = pdfStub(3, 10);
    const handle = createPdfViewerHandle(() => middle);
    void handle.navigatePrev();
    void handle.navigateNext();
    expect(middle.navigateToPage).toHaveBeenNthCalledWith(1, 2);
    expect(middle.navigateToPage).toHaveBeenNthCalledWith(2, 4);

    expect(createPdfViewerHandle(() => pdfStub(1, 10)).navigatePrev()).toBe(false);
    expect(createPdfViewerHandle(() => pdfStub(10, 10)).navigateNext()).toBe(false);
  });

  it('answers can-go from the page numbers, and never knows a chapter', () => {
    const first = createPdfViewerHandle(() => pdfStub(1, 10));
    expect(first.getCanGoPrev()).toBe(false);
    expect(first.getCanGoNext()).toBe(true);
    const last = createPdfViewerHandle(() => pdfStub(10, 10));
    expect(last.getCanGoNext()).toBe(false);
    expect(last.getChapterPagesLeft()).toBeNull();
  });

  it('maps zoom percent to scale and back', () => {
    const pdf = pdfStub(1, 1);
    const handle = createPdfViewerHandle(() => pdf);
    handle.setScaleOrZoom(150);
    expect(pdf.setScale).toHaveBeenCalledWith(1.5);
    expect(handle.getScaleOrZoom()).toBe(126);
  });

  it('falls back to defaults with no viewer mounted', async () => {
    const handle = createPdfViewerHandle(() => null);
    expect(handle.navigatePrev()).toBe(false);
    expect(handle.navigateNext()).toBe(false);
    await expect(handle.goToPage(3)).resolves.toBe(false);
    expect(handle.getScaleOrZoom()).toBe(100);
    expect(handle.getCurrentPage()).toBe(1);
    expect(handle.getTotalForHeader()).toBe(0);
    expect(handle.getCanGoNext()).toBe(true);
    expect(handle.getCanGoPrev()).toBe(false);
  });
});

describe('createEpubViewerHandle', () => {
  it('turns back even on the first column of a chapter', () => {
    const epub: EpubViewerApi = { goToPrev: vi.fn(), getCurrentPage: () => 1 };
    expect(createEpubViewerHandle(() => epub).navigatePrev()).toBe(true);
    expect(epub.goToPrev).toHaveBeenCalledOnce();
  });

  it('delegates zoom, pages and chapter pages to the viewer', async () => {
    const epub: EpubViewerApi = {
      goToNext: vi.fn(),
      handleGoToPage: vi.fn(async () => true),
      setZoom: vi.fn(),
      getZoomPercent: () => 120,
      getCurrentPage: () => 4,
      getTotalPages: () => 30,
      getCanGoNext: () => false,
      getCanGoPrev: () => false,
      getChapterPagesLeft: () => ({ count: 2, exact: true }),
    };
    const handle = createEpubViewerHandle(() => epub);
    expect(handle.navigateNext()).toBe(true);
    await expect(handle.goToPage(7)).resolves.toBe(true);
    expect(epub.handleGoToPage).toHaveBeenCalledWith(7);
    handle.setScaleOrZoom(110);
    expect(epub.setZoom).toHaveBeenCalledWith(110);
    expect(handle.getScaleOrZoom()).toBe(120);
    expect(handle.getCurrentPage()).toBe(4);
    expect(handle.getTotalForHeader()).toBe(30);
    expect(handle.getCanGoNext()).toBe(false);
    expect(handle.getCanGoPrev()).toBe(false);
    expect(handle.getChapterPagesLeft()).toEqual({ count: 2, exact: true });
  });

  it('prefers the header total over the page total', () => {
    const handle = createEpubViewerHandle(() => ({
      getTotalForHeader: () => 12,
      getTotalPages: () => 30,
    }));
    expect(handle.getTotalForHeader()).toBe(12);
  });

  it('does not block a turn the viewer cannot answer about', () => {
    const handle = createEpubViewerHandle(() => null);
    expect(handle.navigatePrev()).toBe(false);
    expect(handle.getCanGoNext()).toBe(true);
    expect(handle.getCanGoPrev()).toBe(true);
    expect(handle.getScaleOrZoom()).toBe(100);
    expect(handle.getChapterPagesLeft()).toBeNull();
  });
});

describe('createViewerSelection', () => {
  it("routes to the active book's format, re-read on every call", () => {
    let format = 'pdf';
    const pdf = pdfStub(2, 5);
    const epub: EpubViewerApi = { getCurrentPage: () => 9 };
    const viewer = createViewerSelection(
      () => ({ pdf, epub }) as unknown as Refs,
      () => ({ format }) as never,
    );
    expect(viewer.kind).toBe('pdf');
    expect(viewer.getCurrentPage()).toBe(2);
    format = 'epub';
    expect(viewer.kind).toBe('epub');
    expect(viewer.getCurrentPage()).toBe(9);
  });

  it('falls back to the mounted viewer, else reports no kind', () => {
    const epub: EpubViewerApi = { getCurrentPage: () => 9 };
    const mounted = createViewerSelection(
      () => ({ pdf: null, epub }) as unknown as Refs,
      () => ({ format: 'mobi' }) as never,
    );
    expect(mounted.kind).toBe('epub');

    const none = createViewerSelection(
      () => ({ pdf: null, epub: null }),
      () => ({ format: 'mobi' }) as never,
    );
    expect(none.kind).toBeNull();
    expect(none.navigateNext()).toBe(false);
    expect(none.getScaleOrZoom()).toBe(100);
    expect(none.getTotalForHeader()).toBe(0);
    expect(none.getCanGoNext?.()).toBe(true);
    expect(none.getChapterPagesLeft?.()).toBeNull();
  });
});
