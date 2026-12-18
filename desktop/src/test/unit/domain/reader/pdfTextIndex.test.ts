import { describe, expect, it, vi } from 'vitest';
import {
  indexPdfTextIfNeeded,
  pageTextFromItems,
  pdfPageOf,
  type PdfTextSource,
} from '$lib/features/reader/viewer-pdf/pdfTextIndex';

const docWithPages = (pages: unknown[][]): PdfTextSource => ({
  numPages: pages.length,
  getPage: async (n: number) => ({ getTextContent: async () => ({ items: pages[n - 1] }) }),
});

const port = (indexed = false) => ({
  hasBookTextIndex: vi.fn(async () => indexed),
  indexBookText: vi.fn(async () => {}),
});

describe('pageTextFromItems', () => {
  it('joins items like pdf.js find does and collapses whitespace', () => {
    const items = [{ str: 'Sleep ' }, { str: 'pressure', hasEOL: true }, { str: 'builds  up' }];
    expect(pageTextFromItems(items)).toBe('Sleep pressure builds up');
  });

  it('ignores marked-content entries that carry no text', () => {
    expect(pageTextFromItems([{ type: 'beginMarkedContent' }, { str: 'word' }])).toBe('word');
  });
});

describe('pdfPageOf', () => {
  it('reads the page of a PDF locator and rejects others', () => {
    expect(pdfPageOf('page:12')).toBe(12);
    expect(pdfPageOf('OEBPS/ch1.xhtml')).toBeNull();
  });
});

describe('indexPdfTextIfNeeded', () => {
  it('indexes one chunk per page that has text, located by page', async () => {
    const p = port();
    const doc = docWithPages([[{ str: 'first page' }], [], [{ str: 'third page' }]]);

    await expect(indexPdfTextIfNeeded(doc, 'book-1', p, () => false)).resolves.toBe('indexed');

    expect(p.indexBookText).toHaveBeenCalledWith({
      bookId: 'book-1',
      chunks: [
        { locator: 'page:1', chunkIndex: 1, textContent: 'first page' },
        { locator: 'page:3', chunkIndex: 3, textContent: 'third page' },
      ],
    });
  });

  it('leaves a book that already has an index alone', async () => {
    const p = port(true);
    const outcome = await indexPdfTextIfNeeded(docWithPages([[{ str: 'x' }]]), 'b', p, () => false);
    expect(outcome).toBe('already-indexed');
    expect(p.indexBookText).not.toHaveBeenCalled();
  });

  it('stops without writing when the book is closed mid-way', async () => {
    const p = port();
    let reads = 0;
    const doc: PdfTextSource = {
      numPages: 5,
      getPage: async () => {
        reads += 1;
        return { getTextContent: async () => ({ items: [{ str: 'text' }] }) };
      },
    };
    const outcome = await indexPdfTextIfNeeded(doc, 'b-closed', p, () => reads >= 2);
    expect(outcome).toBe('cancelled');
    expect(p.indexBookText).not.toHaveBeenCalled();
  });

  it('does not re-read a scanned book with no text layer in the same session', async () => {
    const p = port();
    const doc = docWithPages([[], []]);
    await expect(indexPdfTextIfNeeded(doc, 'scan', p, () => false)).resolves.toBe('no-text');
    await expect(indexPdfTextIfNeeded(doc, 'scan', p, () => false)).resolves.toBe('no-text');
    expect(p.hasBookTextIndex).toHaveBeenCalledTimes(1);
  });

  it('calls pdfPage.cleanup() on background pages while preserving the active page', async () => {
    const p = port();
    const cleanups = [vi.fn(), vi.fn(), vi.fn()];
    const doc: PdfTextSource = {
      numPages: 3,
      getPage: async (n: number) => ({
        getTextContent: async () => ({ items: [{ str: `page ${n}` }] }),
        cleanup: cleanups[n - 1],
      }),
    };
    await expect(
      indexPdfTextIfNeeded(doc, 'book-cleanup', p, () => false, { getCurrentPage: () => 2 }),
    ).resolves.toBe('indexed');
    expect(cleanups[0]).toHaveBeenCalledTimes(1);
    expect(cleanups[1]).not.toHaveBeenCalled();
    expect(cleanups[2]).toHaveBeenCalledTimes(1);
  });
});
