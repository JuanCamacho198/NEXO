// Tests for the outbound payloads, as `PdfJsMessage.kt` parses them.
//
// These import the module that ships — no DOM, no WebView, no fake pdf.js. Every
// assertion is about one of the four things the reader has broken on before: the
// page convention (1-based), the rect coordinate space (page-relative, scale 1),
// the two shapes of a selection (empty vs filled), and the two shapes of a search
// answer (count-only vs rows).

import { describe, expect, it } from 'vitest';

import {
  clampZoom,
  collectRows,
  emptySelectionMessage,
  errorMessage,
  excerpt,
  loadedMessage,
  outlineMessage,
  pageMessage,
  pageRects,
  pageSizeOf,
  parseViewParams,
  sanitizeView,
  searchCountsMessage,
  searchResultsMessage,
  searchRow,
  selectionMessage,
  SNIPPET_CONTEXT_CHARS,
  textExtent,
  textFitScale,
  unionExtent,
  viewportMessage,
  zoomMessage,
} from '../../app/src/main/assets/pdfjs/messages.mjs';

// A page element at rest: 400x600 CSS px, sitting at (20, 100) in the viewport.
const PAGE_RECT = { left: 20, top: 100, width: 400, height: 600 };

const rect = (left, top, width, height) => ({ left, top, width, height });

describe('selection payload', () => {
  it('keeps the page number PDF.js reports, 1-based', () => {
    const message = selectionMessage({
      pageNumber: 7,
      text: 'divinal Odiseo',
      rects: [rect(30, 120, 100, 18)],
      bounds: { left: 50, top: 220, right: 370, bottom: 238 },
      pageSize: { width: 400, height: 600 },
      scale: 1,
    });

    expect(message.type).toBe('selection');
    expect(message.empty).toBe(false);
    expect(message.pageNumber).toBe(7);
  });

  it('carries page-relative, scale-1 rects built from the page box', () => {
    // The viewer measures at currentScale 2, with the page starting at (20, 100).
    const scale = 2;
    const rects = pageRects([rect(320, 452, 100, 56)], PAGE_RECT, scale);

    expect(rects).toEqual([{ x: 150, y: 176, width: 50, height: 28 }]);
    // Reading that back the way Kotlin paints it: pageRect.left + x * currentScale.
    expect(PAGE_RECT.left + rects[0].x * scale).toBe(320);
    expect(PAGE_RECT.top + rects[0].y * scale).toBe(452);
  });

  it('carries the viewport bounds, page size and scale the paint needs', () => {
    const scale = 1.5;
    const message = selectionMessage({
      pageNumber: 3,
      text: 'x',
      rects: pageRects([rect(50, 250, 60, 30)], PAGE_RECT, scale),
      bounds: { left: 50, top: 250, right: 110, bottom: 280 },
      pageSize: pageSizeOf(PAGE_RECT, scale),
      scale,
    });

    expect(message.bounds).toEqual({ left: 50, top: 250, right: 110, bottom: 280 });
    expect(message.pageSize).toEqual({ width: 400 / 1.5, height: 600 / 1.5 });
    expect(message.scale).toBe(1.5);
  });

  it('posts an empty selection with no page and no text', () => {
    const message = emptySelectionMessage();

    expect(message).toEqual({ type: 'selection', empty: true });
    expect('pageNumber' in message).toBe(false);
    expect('text' in message).toBe(false);
    expect('rects' in message).toBe(false);
  });
});

describe('rect normalisation', () => {
  it('drops an inverted client rect instead of emitting a negative size', () => {
    // A range spanning CSS columns comes back with width and height below zero.
    const rects = pageRects([rect(120, 240, -80, -20), rect(40, 160, 60, 20)], PAGE_RECT, 1);

    expect(rects).toEqual([{ x: 20, y: 60, width: 60, height: 20 }]);
  });

  it('drops degenerate rects on either axis', () => {
    const rects = pageRects([rect(30, 130, 0, 20), rect(30, 130, 20, 0), rect(30, 130, 20, 20)], PAGE_RECT, 1);

    expect(rects).toHaveLength(1);
    expect(rects[0]).toEqual({ x: 10, y: 30, width: 20, height: 20 });
  });

  it('drops a malformed entry alone, keeping the rest of the selection', () => {
    // No width/height: `undefined > 0` is false, so the comparison already excludes it.
    const rects = pageRects([{ left: 30, top: 130 }, {}, { width: 'wide' }], PAGE_RECT, 1);

    expect(rects).toEqual([]);

    const mixed = pageRects([{ left: 30, top: 130 }, rect(30, 130, 20, 20), { width: 'wide' }], PAGE_RECT, 1);

    expect(mixed).toEqual([{ x: 10, y: 30, width: 20, height: 20 }]);
  });

  it('accepts an empty selection of rects', () => {
    expect(pageRects([], PAGE_RECT, 1)).toEqual([]);
  });
});

describe('other envelopes', () => {
  it('posts the loaded and page counts as numbers', () => {
    expect(loadedMessage(214)).toEqual({ type: 'loaded', numPages: 214 });
    expect(pageMessage(1, 214)).toEqual({ type: 'page', page: 1, total: 214 });
  });

  it('posts the viewport box untouched, in view space', () => {
    expect(viewportMessage(2, PAGE_RECT, 1.25)).toEqual({
      type: 'viewport',
      page: 2,
      pageRect: PAGE_RECT,
      scale: 1.25,
      pages: [{ page: 2, pageRect: PAGE_RECT }],
    });
  });

  it('posts every visible page alongside the current one', () => {
    const next = { ...PAGE_RECT, top: PAGE_RECT.top + 900 };
    const pages = [
      { page: 2, pageRect: PAGE_RECT },
      { page: 3, pageRect: next },
    ];
    expect(viewportMessage(2, PAGE_RECT, 1.25, pages).pages).toEqual(pages);
  });

  it('stringifies an error without touching the payload', () => {
    expect(errorMessage(new Error('worker failed'))).toEqual({ type: 'error', message: 'Error: worker failed' });
    expect(errorMessage(undefined)).toEqual({ type: 'error', message: 'undefined' });
  });

  it('posts an outline as a flat list of rows', () => {
    const items = [{ title: 'Chapter 1', depth: 0, page: 1 }];

    expect(outlineMessage(items)).toEqual({ type: 'outline', items });
  });
});

describe('search results', () => {
  it('posts a count-only answer with no items key', () => {
    const message = searchCountsMessage({ query: 'odiseo', total: 214, current: 3, page: 8, pending: false });

    expect(message).toEqual({
      type: 'searchResults',
      query: 'odiseo',
      total: 214,
      current: 3,
      page: 8,
      pending: false,
    });
    // Kotlin reads an absent `items` as "keep the rows you have".
    expect('items' in message).toBe(false);
  });

  it('zeros the counts of a pending answer and keeps it rowless', () => {
    const message = searchCountsMessage({ query: 'odiseo', total: 0, current: 0, page: 0, pending: true });

    expect(message.pending).toBe(true);
    expect(message.total).toBe(0);
    expect(message.current).toBe(0);
    expect('items' in message).toBe(false);
  });

  it('posts rows in the shape Kotlin stores', () => {
    const message = searchResultsMessage({
      query: 'odiseo',
      total: 1,
      current: 1,
      page: 4,
      items: [searchRow(3, '…divinal Odiseo…')],
    });

    expect(message).toEqual({
      type: 'searchResults',
      query: 'odiseo',
      total: 1,
      current: 1,
      page: 4,
      pending: false,
      items: [{ pageIndex: 3, pageLabel: '', snippet: '…divinal Odiseo…' }],
    });
    // Rows are the one place the page index is 0-based; the envelope's page is not.
    expect(message.items[0].pageIndex).toBe(3);
    expect(message.page).toBe(4);
  });

  it('posts an empty items array when the query found nothing', () => {
    const message = searchResultsMessage({ query: 'nothing', total: 0, current: 0, page: 0, items: [] });

    expect('items' in message).toBe(true);
    expect(message.items).toEqual([]);
  });
});

describe('excerpt', () => {
  const text = 'a'.repeat(60) + 'MATCH' + 'b'.repeat(60);

  it('keeps both edges visible when the hit sits mid-string', () => {
    expect(excerpt(text, 60, 5)).toBe(`…${'a'.repeat(48)}MATCH${'b'.repeat(48)}…`);
  });

  it('omits the ellipsis on an edge that is the start of the text', () => {
    expect(excerpt('MATCH and more', 0, 5)).toBe('MATCH and more');
  });

  it('collapses whitespace and returns nothing for empty text', () => {
    expect(excerpt('line one\n\n  line two', 0, 8)).toBe('line one line two');
    expect(excerpt('', 0, 5)).toBe('');
    expect(excerpt(undefined, 0, 5)).toBe('');
  });
});

describe('collectRows', () => {
  const textOf = (pages) => {
    const calls = [];
    const fn = async (pageIndex) => {
      calls.push(pageIndex);
      return pages[pageIndex] ?? '';
    };
    fn.calls = calls;
    return fn;
  };

  it('emits one row per hit, in page order then text order', async () => {
    const rows = await collectRows({
      matches: [[0, 10], [], [5]],
      pageLengths: [[4, 3], [], [5]],
      textOf: textOf(['hit0 hit0', 'page one', 'hit2 hit2']),
      limit: 10,
    });

    expect(rows.map((r) => [r.pageIndex, r.snippet])).toEqual([
      [0, 'hit0 hit0'],
      [0, 'hit0 hit0'],
      [2, 'hit2 hit2'],
    ]);
  });

  it('never reads a page with no hits', async () => {
    const pages = textOf(['only page zero', 'untouched']);

    await collectRows({ matches: [[0], []], pageLengths: [[4], []], textOf: pages, limit: 10 });

    expect(pages.calls).toEqual([0]);
  });

  it('caps at the limit and stops reading further pages', async () => {
    const rows = await collectRows({
      matches: [[0, 0, 0], [0, 0, 0]],
      pageLengths: [[1, 1, 1], [1, 1, 1]],
      textOf: textOf(['hit', 'hit']),
      limit: 2,
    });

    expect(rows).toHaveLength(2);
    expect(rows.every((r) => r.pageIndex === 0)).toBe(true);
  });

  it('survives a missing page length by excerpting at zero length', async () => {
    const rows = await collectRows({ matches: [[0]], pageLengths: [null], textOf: textOf(['hello world']), limit: 5 });

    expect(rows).toEqual([{ pageIndex: 0, pageLabel: '', snippet: 'hello world' }]);
  });

  it('returns no rows for a document with no matches', async () => {
    expect(await collectRows({ matches: [], pageLengths: [], textOf: textOf([]), limit: 5 })).toEqual([]);
  });
});

describe('zoom payload', () => {
  it('is the percent relative to the fit, under the `zoom` type', () => {
    expect(zoomMessage(135)).toEqual({ type: 'zoom', zoom: 135 });
  });

  it('serialises to exactly two keys', () => {
    expect(Object.keys(JSON.parse(JSON.stringify(zoomMessage(100)))).sort()).toEqual(['type', 'zoom']);
  });
});

describe('view settings', () => {
  it('defaults to text fit, 100%, vertical, light', () => {
    expect(parseViewParams('?page=4')).toEqual({ fit: 'text', zoom: 100, scroll: 'vertical', theme: 'light' });
  });

  it('reads every parameter and clamps the zoom to 50..400', () => {
    expect(parseViewParams('?fit=width&zoom=900&scroll=page&theme=oled')).toEqual({
      fit: 'width',
      zoom: 400,
      scroll: 'page',
      theme: 'oled',
    });
    expect(clampZoom(10)).toBe(50);
  });

  it('falls back to the default for an unknown value', () => {
    expect(parseViewParams('?fit=fancy&zoom=abc&theme=neon')).toEqual({
      fit: 'text',
      zoom: 100,
      scroll: 'vertical',
      theme: 'light',
    });
  });

  it('keeps only the members of a partial update that are valid', () => {
    expect(sanitizeView({ zoom: 150.4, theme: 'x', fit: 'width' })).toEqual({ zoom: 150, fit: 'width' });
    expect(sanitizeView(null)).toEqual({});
  });
});

describe('text fit', () => {
  const identity = (x, y) => [x, y];
  const line = (x, width, str = 'x'.repeat(210)) => ({ str, transform: [10, 0, 0, 10, x, 700], width });

  it('measures the extent of a page with enough text', () => {
    expect(textExtent([line(60, 480)], identity)).toEqual({ min: 60, max: 540 });
  });

  it('ignores a page with fewer than 200 characters', () => {
    expect(textExtent([line(60, 480, 'x'.repeat(199))], identity)).toBeNull();
  });

  it('unions mirrored odd and even margins', () => {
    const odd = { min: 80, max: 540 };
    const even = { min: 40, max: 500 };
    expect(unionExtent([odd, null, even])).toEqual({ min: 40, max: 540 });
    expect(unionExtent([null])).toBeNull();
  });

  it('fills the container minus a 12px gutter each side', () => {
    expect(textFitScale(412, 0.5, { min: 40, max: 540 })).toBeCloseTo((412 - 24) / 500);
  });

  it('never goes below the width fit or above twice it', () => {
    expect(textFitScale(412, 0.9, { min: 0, max: 600 })).toBe(0.9);
    expect(textFitScale(412, 0.5, { min: 100, max: 160 })).toBe(1);
  });

  it('is the width fit for a book with no text', () => {
    expect(textFitScale(412, 0.67, null)).toBe(0.67);
  });
});
