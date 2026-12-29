/**
 * Series / volume grouping and next-volume resolution for comics & manga.
 *
 * Reads series metadata from (in priority order):
 * 1. Embedded `ComicInfo.xml` (`series` + `number`) when open in `CbzViewer`
 * 2. Explicit `series` / `seriesIndex` fields on the book DTO (when present)
 * 3. Canonical `"<Series> #<Number>"` tag written by Rust `book_metadata.rs`
 * 4. Common title volume conventions (`Vol. 2`, `Tomo 2`, `#02`, `v2`, etc.)
 */
import type { CbzComicInfo } from '$lib/shared/api/cbzApi';
import type { LibraryBookDto } from '$lib/shared/types/library';

export type SeriesBookCandidate = Pick<
  LibraryBookDto,
  'id' | 'title' | 'format' | 'tags' | 'filePath'
> & {
  series?: string | null;
  seriesIndex?: number | string | null;
};

export type ParsedSeriesInfo = {
  readonly series: string;
  readonly normalizedSeries: string;
  readonly index: number;
};

const SERIES_TAG_RE = /^(.+?)\s+#(\d+(?:\.\d+)?)\s*$/;
const EXPLICIT_VOLUME_RE =
  /^(.+?)\s*(?:[-–—:|,]?\s*)?(?:#|vol\.?|volume|tomo|t\.|book|bk\.?|issue|no\.?|n[úu]m\.?|ch\.?|cap\.?|cap[íi]tulo|v)\s*0*(\d+(?:\.\d+)?)\b/i;
const TRAILING_NUMBER_RE = /^(.+?)\s+0*(\d+(?:\.\d+)?)\s*$/;

/** Canonical comparison key for a series name (case-, accent-, and punctuation-insensitive). */
export function normalizeSeriesName(raw: string): string {
  return raw
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

function parseFiniteVolumeNumber(raw: number | string | null | undefined): number | null {
  if (typeof raw === 'number') {
    return Number.isFinite(raw) && raw >= 0 ? raw : null;
  }
  if (typeof raw !== 'string') return null;
  const trimmed = raw.trim().replace(/^#/, '');
  if (!/^\d+(?:\.\d+)?$/.test(trimmed)) return null;
  const parsed = Number.parseFloat(trimmed);
  return Number.isFinite(parsed) && parsed >= 0 ? parsed : null;
}

function makeParsedSeries(series: string, index: number): ParsedSeriesInfo | null {
  const trimmed = series.trim();
  const normalizedSeries = normalizeSeriesName(trimmed);
  if (!normalizedSeries) return null;
  return { series: trimmed, normalizedSeries, index };
}

/**
 * Extracts `{ series, normalizedSeries, index }` for a book from ComicInfo,
 * explicit DTO fields, series tags, or title volume patterns.
 */
export function extractSeriesInfo(
  book: SeriesBookCandidate | null | undefined,
  comicInfo?: CbzComicInfo | null,
): ParsedSeriesInfo | null {
  if (!book) return null;

  // 1. Live ComicInfo.xml metadata (highest fidelity for open comics)
  if (comicInfo?.series) {
    const idx = parseFiniteVolumeNumber(comicInfo.number);
    if (idx !== null) {
      const parsed = makeParsedSeries(comicInfo.series, idx);
      if (parsed) return parsed;
    }
  }

  // 2. Explicit `series` + `seriesIndex` fields
  if (book.series) {
    const idx = parseFiniteVolumeNumber(book.seriesIndex);
    if (idx !== null) {
      const parsed = makeParsedSeries(book.series, idx);
      if (parsed) return parsed;
    }
  }

  // 3. Canonical `"<Series> #<Number>"` tag from Rust metadata extractor
  if (Array.isArray(book.tags)) {
    for (const tag of book.tags) {
      const match = SERIES_TAG_RE.exec(tag.trim());
      if (!match?.[1] || !match[2]) continue;
      const idx = parseFiniteVolumeNumber(match[2]);
      if (idx !== null) {
        const parsed = makeParsedSeries(match[1], idx);
        if (parsed) return parsed;
      }
    }
  }

  // 4. Title-based fallback (`One Piece Vol. 02`, `Akira #3`, `Berserk Tomo 4`)
  const title = book.title?.trim() ?? '';
  if (!title) return null;

  const explicit = EXPLICIT_VOLUME_RE.exec(title);
  if (explicit?.[1] && explicit[2]) {
    const idx = parseFiniteVolumeNumber(explicit[2]);
    if (idx !== null) {
      const parsed = makeParsedSeries(explicit[1], idx);
      if (parsed) return parsed;
    }
  }

  const trailing = TRAILING_NUMBER_RE.exec(title);
  if (trailing?.[1] && trailing[2]) {
    const idx = parseFiniteVolumeNumber(trailing[2]);
    // Ignore plausible publication years (`1900..2099`) when unprefixed.
    if (idx !== null && !(Number.isInteger(idx) && idx >= 1900 && idx <= 2099)) {
      const parsed = makeParsedSeries(trailing[1], idx);
      if (parsed) return parsed;
    }
  }

  return null;
}

/** Groups books that belong to identifiable series, sorted ascending by volume index. */
export function groupBooksBySeries<T extends SeriesBookCandidate>(
  books: readonly T[],
): Map<string, T[]> {
  const buckets = new Map<string, Array<{ book: T; info: ParsedSeriesInfo }>>();
  for (const book of books) {
    const info = extractSeriesInfo(book);
    if (!info) continue;
    const list = buckets.get(info.normalizedSeries) ?? [];
    list.push({ book, info });
    buckets.set(info.normalizedSeries, list);
  }

  const result = new Map<string, T[]>();
  for (const [key, items] of buckets.entries()) {
    items.sort((a, b) => a.info.index - b.info.index || a.book.title.localeCompare(b.book.title));
    result.set(
      key,
      items.map((item) => item.book),
    );
  }
  return result;
}

/**
 * Finds the immediate next volume in the same series inside `allBooks`
 * (strictly greater `index`, same format, non-empty `filePath` when present).
 */
export function findNextVolumeInSeries<T extends SeriesBookCandidate>(
  currentBook: T | null | undefined,
  allBooks: readonly T[],
  currentComicInfo?: CbzComicInfo | null,
): T | null {
  if (!currentBook || allBooks.length === 0) return null;
  const currentInfo = extractSeriesInfo(currentBook, currentComicInfo);
  if (!currentInfo) return null;

  const currentFormat = currentBook.format?.trim().toLowerCase();
  const candidates: Array<{ book: T; index: number }> = [];

  for (const candidate of allBooks) {
    if (candidate.id === currentBook.id) continue;
    // Skip sync stubs with an explicit empty filePath (not downloaded locally).
    if (candidate.filePath !== undefined && candidate.filePath.trim() === '') continue;
    if (currentFormat && candidate.format?.trim().toLowerCase() !== currentFormat) continue;

    const info = extractSeriesInfo(candidate);
    if (!info) continue;
    if (info.normalizedSeries !== currentInfo.normalizedSeries) continue;
    if (info.index <= currentInfo.index) continue;

    candidates.push({ book: candidate, index: info.index });
  }

  if (candidates.length === 0) return null;
  candidates.sort((a, b) => a.index - b.index || a.book.title.localeCompare(b.book.title));
  return candidates[0]?.book ?? null;
}
