import { describe, expect, it } from 'vitest';
import {
  bookmarkLocator,
  bookmarkOnPdfPage,
  bookmarkPercent,
  bookmarkTitle,
  inBookOrder,
  savedAgo,
  type BookmarkLike,
} from '$lib/features/reader/chrome/bookmarkSpots';
import {
  firstVisibleCharOffset,
  visibleRegionOf,
} from '$lib/features/reader/viewer-epub/epubVisiblePosition';
import { fastOutLinearIn, springDrop } from '$lib/features/reader/chrome/ribbonMotion';

const bm = (over: Partial<BookmarkLike>): BookmarkLike => ({
  id: over.id ?? 'b',
  pageNumber: 1,
  createdAt: '2026-11-30T10:00:00Z',
  ...over,
});
const progressed = (id: string, totalProgression: number): BookmarkLike =>
  bm({ id, locatorJson: JSON.stringify({ href: 'c.xhtml', locations: { totalProgression } }) });

describe('bookmark spots', () => {
  it('orders PDF bookmarks by page, reading Android’s zero-based form too', () => {
    const list = [
      bm({ id: 'p9', pageNumber: 9 }),
      bm({ id: 'p3', cfiLocation: 'pdfpage:2' }),
      bm({ id: 'p5', pageNumber: 5 }),
    ];
    expect(inBookOrder(list, 'pdf').map((b) => b.id)).toEqual(['p3', 'p5', 'p9']);
  });

  it('orders EPUB bookmarks by place in the book, unknown places last and newest first', () => {
    const list = [
      bm({ id: 'old-unknown', createdAt: '2026-01-01T00:00:00Z' }),
      progressed('late', 0.8),
      bm({ id: 'new-unknown', createdAt: '2026-06-01T00:00:00Z' }),
      progressed('early', 0.1),
    ];
    expect(inBookOrder(list, 'epub').map((b) => b.id)).toEqual([
      'early',
      'late',
      'new-unknown',
      'old-unknown',
    ]);
  });

  it('finds the bookmark on the PDF page being read', () => {
    const list = [bm({ id: 'a', pageNumber: 4 }), bm({ id: 'b', cfiLocation: 'pdfpage:10' })];
    expect(bookmarkOnPdfPage(list, 11)?.id).toBe('b');
    expect(bookmarkOnPdfPage(list, 5)).toBeNull();
  });

  it('hides the English "Page N" title older builds stored', () => {
    expect(bookmarkTitle(bm({ title: 'Page 11' }))).toBeNull();
    expect(bookmarkTitle(bm({ title: '  ' }))).toBeNull();
    expect(bookmarkTitle(bm({ title: 'Capítulo 3' }))).toBe('Capítulo 3');
  });

  it('re-points the reader’s locator at the page’s first character and adds the book progression', () => {
    const json = bookmarkLocator(
      '{"href":"c3.xhtml","type":"application/xhtml+xml","locations":{"progression":0.2,"fragment":"epubcfi(/6/8!/4/2/1:0)"}}',
      'epubcfi(/6/8!/4/2/1:57)',
      31.4,
    );
    const locator = JSON.parse(json);
    expect(locator.href).toBe('c3.xhtml');
    expect(locator.locations).toEqual({
      progression: 0.2,
      fragment: 'epubcfi(/6/8!/4/2/1:57)',
      totalProgression: 0.314,
    });
    expect(bookmarkPercent(bm({ locatorJson: json }))).toBe(31);
  });

  it('says how long ago, and leaves "just now" to the caller under a minute', () => {
    const now = Date.parse('2026-11-30T12:00:00Z');
    expect(savedAgo('2026-11-30T11:59:30Z', 'es', now)).toBeNull();
    expect(savedAgo('2026-11-30T11:55:00Z', 'es', now)).toBe('hace 5 minutos');
    expect(savedAgo('2026-11-29T12:00:00Z', 'en', now)).toBe('yesterday');
  });
});

describe('first visible character', () => {
  // Characters 0..9 laid out one per 10px column band; the page starts at x=40.
  const rectOf = (i: number) => ({ left: i * 10, right: i * 10 + 10, top: 0, bottom: 20 });
  const page = { left: 40, right: 400, top: 0, bottom: 600 };

  it('skips the part of a paragraph that is still on the previous page', () => {
    expect(firstVisibleCharOffset(10, rectOf, page, 'inline')).toBe(4);
  });

  it('is the first character when the whole node is on screen', () => {
    expect(firstVisibleCharOffset(10, rectOf, { ...page, left: 0 }, 'inline')).toBe(0);
  });
});

describe('visible region of the chapter frame', () => {
  const rect = (left: number, top: number, width: number, height: number) =>
    ({ left, top, right: left + width, bottom: top + height, width, height }) as DOMRect;

  it('scrolling: the frame is as tall as the chapter, the container shows a band of it', () => {
    // Container at y=124, 571 tall, scrolled 2600px: the frame starts 2600px above it.
    const iframe = {
      getBoundingClientRect: () => rect(40, 124 - 2600, 1120, 27000),
      offsetWidth: 1120,
      clientWidth: 1120,
      clientHeight: 27000,
    } as unknown as HTMLIFrameElement;
    const container = { getBoundingClientRect: () => rect(40, 124, 1120, 571) } as HTMLElement;
    expect(visibleRegionOf(iframe, container)).toEqual({
      left: 0,
      top: 2600,
      right: 1120,
      bottom: 3171,
    });
  });

  it('maps the container through the reader zoom', () => {
    // Zoomed to 200%: the frame box is twice its layout width.
    const iframe = {
      getBoundingClientRect: () => rect(0, -400, 2000, 4000),
      offsetWidth: 1000,
      clientWidth: 1000,
      clientHeight: 2000,
    } as unknown as HTMLIFrameElement;
    const container = { getBoundingClientRect: () => rect(0, 0, 1000, 600) } as HTMLElement;
    expect(visibleRegionOf(iframe, container)).toEqual({
      left: 0,
      top: 200,
      right: 500,
      bottom: 500,
    });
  });
});

describe('ribbon motion', () => {
  it('drops from above, overshoots once and settles hanging', () => {
    expect(springDrop(0)).toBeCloseTo(0, 5);
    expect(springDrop(1)).toBeCloseTo(1, 2);
    const peak = Math.max(...Array.from({ length: 101 }, (_, i) => springDrop(i / 100)));
    expect(peak).toBeGreaterThan(1.1);
    expect(peak).toBeLessThan(1.2);
  });

  it('lifts on a fast-out-linear-in curve', () => {
    expect(fastOutLinearIn(0)).toBeCloseTo(0, 3);
    expect(fastOutLinearIn(1)).toBeCloseTo(1, 3);
    expect(fastOutLinearIn(0.5)).toBeLessThan(0.5);
  });
});
