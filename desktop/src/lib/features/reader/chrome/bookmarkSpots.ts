/**
 * Pure answers about bookmarks, mirroring Android's `BookmarkSpots`: which one
 * is on the page being read, the order they appear in the book, and how to
 * name where each one is.
 */
import { parseSpineIndex } from '$lib/shared/sync/LocatorCodec';
import { POSITION_CODECS } from '../viewer-shared/readingPosition';
import { getFormatCapabilities, type BookFormat } from '$lib/shared/books/bookFormat';

export type BookmarkLike = {
  id: string;
  pageNumber: number;
  title?: string;
  createdAt: string;
  updatedAt?: string;
  cfiLocation?: string | null;
  locatorJson?: string | null;
};

export type ReaderFormat = BookFormat;

/** The one-based PDF page a bookmark is on. */
export function bookmarkPdfPage(bookmark: BookmarkLike): number {
  return POSITION_CODECS.pdf.decodeBookmark(bookmark).page;
}

/** The one-based CBZ page a bookmark is on. */
export function bookmarkCbzPage(bookmark: BookmarkLike): number {
  return POSITION_CODECS.cbz.decodeBookmark(bookmark).page;
}

/** Whole-book progression 0..1 the locator carries, or null. */
export function totalProgressionOf(bookmark: BookmarkLike): number | null {
  if (!bookmark.locatorJson) return null;
  try {
    const value = (
      JSON.parse(bookmark.locatorJson) as { locations?: { totalProgression?: unknown } }
    )?.locations?.totalProgression;
    return typeof value === 'number' && Number.isFinite(value) && value >= 0 && value <= 1
      ? value
      : null;
  } catch {
    return null;
  }
}

/** The locator saved for "this page": the reader's own, re-pointed at the page's first character. */
export function bookmarkLocator(
  readerLocatorJson: string | null,
  cfi: string,
  bookPercent: number,
): string {
  let locator: { href?: string; type?: string; locations?: Record<string, unknown> } = {};
  try {
    locator = readerLocatorJson ? JSON.parse(readerLocatorJson) : {};
  } catch {
    locator = {};
  }
  const totalProgression = Math.min(1, Math.max(0, bookPercent / 100));
  return JSON.stringify({
    ...locator,
    locations: { ...(locator.locations ?? {}), fragment: cfi, totalProgression },
  });
}

const sortKey = (bookmark: BookmarkLike, format: ReaderFormat): number => {
  if (getFormatCapabilities(format).positionScheme === 'page') {
    return format === 'cbz' ? bookmarkCbzPage(bookmark) : bookmarkPdfPage(bookmark);
  }
  const progression = totalProgressionOf(bookmark);
  if (progression !== null) return progression;
  const spine = parseSpineIndex(bookmark.cfiLocation);
  return spine !== null ? spine / 1e6 : Number.MAX_VALUE;
};

const timeOf = (bookmark: BookmarkLike): number =>
  Date.parse(bookmark.updatedAt ?? bookmark.createdAt) || 0;

/** Book order; where the place is unknown, last and newest first. */
export function inBookOrder<T extends BookmarkLike>(bookmarks: T[], format: ReaderFormat): T[] {
  return [...bookmarks].sort(
    (a, b) => sortKey(a, format) - sortKey(b, format) || timeOf(b) - timeOf(a),
  );
}

/** The bookmark on the PDF page being read, if any. */
export function bookmarkOnPdfPage<T extends BookmarkLike>(bookmarks: T[], page: number): T | null {
  return bookmarks.find((bookmark) => bookmarkPdfPage(bookmark) === page) ?? null;
}

/** The bookmark on the CBZ page being read, if any. */
export function bookmarkOnCbzPage<T extends BookmarkLike>(bookmarks: T[], page: number): T | null {
  return bookmarks.find((bookmark) => bookmarkCbzPage(bookmark) === page) ?? null;
}

// Older desktop builds titled every bookmark "Page N" in English.
const LEGACY_TITLE = /^Page \d+$/;

/** The bookmark's own title, or null when it has none worth showing. */
export function bookmarkTitle(bookmark: BookmarkLike): string | null {
  const title = bookmark.title?.trim() ?? '';
  return title.length > 0 && !LEGACY_TITLE.test(title) ? title : null;
}

/** Whole-book percentage, or null when unknown. */
export function bookmarkPercent(bookmark: BookmarkLike): number | null {
  const progression = totalProgressionOf(bookmark);
  return progression === null ? null : Math.round(progression * 100);
}

const UNITS: Array<[Intl.RelativeTimeFormatUnit, number]> = [
  ['year', 365 * 24 * 3600],
  ['month', 30 * 24 * 3600],
  ['week', 7 * 24 * 3600],
  ['day', 24 * 3600],
  ['hour', 3600],
  ['minute', 60],
];

/** "hace 5 minutos", or null under a minute (the caller says "just now"). */
export function savedAgo(iso: string, locale: string, now = Date.now()): string | null {
  const seconds = Math.round((now - (Date.parse(iso) || now)) / 1000);
  if (seconds < 60) return null;
  const format = new Intl.RelativeTimeFormat(locale, { numeric: 'auto' });
  for (const [unit, size] of UNITS) {
    if (seconds >= size) return format.format(-Math.floor(seconds / size), unit);
  }
  return null;
}
