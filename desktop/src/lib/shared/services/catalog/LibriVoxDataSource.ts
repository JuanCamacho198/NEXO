/**
 * LibriVox datasource — the public-domain audiobook catalog.
 *
 * The JSON API lives at `https://librivox.org/api/feed/audiobooks/` and answers
 * `format=json&extended=1` with `{books: [...]}`; one book's chapter list is
 * its RSS document (`url_rss`), whose `<item>` elements carry the enclosure URL,
 * byte length and `<itunes:duration>`.
 *
 * Transport: the default is the Rust `fetchCatalogFeed` command
 * (`catalogFeedTransport`), the same wire the Standard Ebooks feed uses — no
 * webview `fetch`, so a missing CORS header can never decide whether the
 * catalog loads. Tests and scripts inject their own `fetch`, which is why the
 * parameter is still there.
 *
 * Normalization is the contract `librivox-catalog.json`: the pure
 * `mapLibriVoxBook` turns one API record plus its RSS document into a
 * `CatalogBook` of `mediaType: 'audiobook'` with one `CatalogAudioTrack` per
 * feed item, in feed order.
 */
import { catalogError, isCatalogError } from './errors';
import {
  DESKTOP_USER_AGENT,
  DETAIL_DEADLINE_MS,
  SEARCH_DEADLINE_MS,
  clampPageSize,
  fetchWithRetry,
  toCatalogError,
} from './policy';
import { catalogFeedFetch } from './catalogFeedTransport';
import {
  BUILTIN_LIBRIVOX,
  type CatalogAudioTrack,
  type CatalogBook,
  type CatalogFilterOptions,
  type CatalogLanguageCode,
  type CatalogSortOrder,
} from './CatalogProvider';

export const LIBRIVOX_API_BASE_URL = 'https://librivox.org/api/feed/audiobooks/';

/** Book ids are `librivox:<api id>`; the composite routes on the same prefix. */
export const LIBRIVOX_ID_PREFIX = 'librivox:';

/** NEXO language code -> the LibriVox `lang` selector literal. */
export const LIBRIVOX_LANGUAGES: Readonly<Record<CatalogLanguageCode, string>> = {
  es: 'Spanish',
  en: 'English',
  fr: 'French',
  de: 'German',
  pt: 'Portuguese',
  it: 'Italian',
};

/** LibriVox's English language names -> NEXO's ISO-639-1 codes. */
const LIBRIVOX_LANGUAGE_CODES: Readonly<Record<string, CatalogLanguageCode>> = {
  english: 'en',
  spanish: 'es',
  french: 'fr',
  german: 'de',
  portuguese: 'pt',
  italian: 'it',
};

export interface LibriVoxAuthorRecord {
  id?: string;
  first_name?: string;
  last_name?: string;
}

/** One element of the API's `books` array (`extended=1`). */
export interface LibriVoxBookRecord {
  id?: string | number;
  title?: string;
  description?: string;
  language?: string;
  num_sections?: string | number;
  url_rss?: string;
  url_librivox?: string;
  url_iarchive?: string;
  totaltime?: string;
  totaltimesecs?: string | number;
  authors?: LibriVoxAuthorRecord[];
}

export interface LibriVoxFeedResponse {
  books?: LibriVoxBookRecord[];
}

/**
 * `DOMParser` from the host realm. Read lazily so importing this module in a
 * non-DOM context (node during a build step) never throws at module load.
 */
export function librivoxXmlParser(): DOMParser {
  const Parser = (globalThis as { DOMParser?: typeof DOMParser }).DOMParser;
  if (typeof Parser !== 'function') {
    throw catalogError('UPSTREAM_ERROR', 'DOMParser unavailable for the LibriVox RSS feed');
  }
  return new Parser();
}

/** `https://archive.org/services/img/<identifier>` for a `url_iarchive`; null when absent. */
export function librivoxCoverUrl(urlIarchive: string | null | undefined): string | null {
  const raw = (urlIarchive ?? '').trim();
  if (raw === '') return null;
  const marker = '/details/';
  const at = raw.indexOf(marker);
  if (at < 0) return null;
  const identifier = raw.slice(at + marker.length).replace(/\/+$/, '');
  if (identifier === '') return null;
  return `https://archive.org/services/img/${identifier}`;
}

/** The NEXO ISO-639-1 code for a LibriVox language name (or code); null when unknown. */
export function librivoxLanguageCode(raw: string | null | undefined): CatalogLanguageCode | null {
  const value = (raw ?? '').trim().toLowerCase();
  if (value === '') return null;
  const byName = LIBRIVOX_LANGUAGE_CODES[value];
  if (byName) return byName;
  return value in LIBRIVOX_LANGUAGES ? (value as CatalogLanguageCode) : null;
}

/**
 * `<itunes:duration>` in milliseconds: `HH:MM:SS`, `MM:SS` or raw seconds. A
 * blank or malformed value is 0, never NaN — a track without a length still
 * plays, it just cannot be placed on the progress bar.
 */
export function parseItunesDuration(raw: string | null | undefined): number {
  const value = (raw ?? '').trim();
  if (value === '') return 0;
  const parts = value.split(':').map((part) => Number(part.trim()));
  if (parts.some((part) => !Number.isFinite(part) || part < 0)) return 0;
  if (parts.length === 1) return Math.round(parts[0]! * 1000);
  if (parts.length === 2) return Math.round((parts[0]! * 60 + parts[1]!) * 1000);
  if (parts.length === 3) {
    return Math.round((parts[0]! * 3600 + parts[1]! * 60 + parts[2]!) * 1000);
  }
  return 0;
}

function toNonNegativeInt(raw: string | number | null | undefined): number | null {
  if (raw === null || raw === undefined || raw === '') return null;
  const value = Number(raw);
  return Number.isFinite(value) ? Math.max(0, Math.round(value)) : null;
}

function textOf(element: Element | null): string {
  return element?.textContent?.trim() ?? '';
}

/** First direct child with the given local name (namespace prefix ignored). */
function childElement(parent: Element, localName: string): Element | null {
  for (const child of Array.from(parent.children)) {
    if (child.localName === localName) return child;
  }
  return null;
}

function parseRssTracks(xml: string, parser: () => DOMParser): CatalogAudioTrack[] {
  if (xml.trim() === '') return [];
  const doc = parser().parseFromString(xml, 'application/xml');
  if (doc.getElementsByTagName('parsererror').length > 0) return [];
  const tracks: CatalogAudioTrack[] = [];
  for (const item of Array.from(doc.getElementsByTagName('item'))) {
    const enclosure = childElement(item, 'enclosure');
    const remoteUrl = enclosure?.getAttribute('url')?.trim() ?? '';
    // An item without an enclosure has no playable track.
    if (remoteUrl === '') continue;
    const length = Number.parseInt(enclosure?.getAttribute('length') ?? '', 10);
    tracks.push({
      index: tracks.length,
      title: textOf(childElement(item, 'title')),
      remoteUrl,
      durationMs: parseItunesDuration(textOf(childElement(item, 'duration'))),
      byteSize: Number.isFinite(length) ? Math.max(0, length) : 0,
    });
  }
  return tracks;
}

/**
 * Normalizes one LibriVox API record plus its RSS document into a NEXO audio
 * catalog entry. `rssXml` may be blank for a search result (the feed listing
 * does not carry chapter durations), in which case the track list is empty and
 * the chapter count falls back to `num_sections`.
 */
export function mapLibriVoxBook(
  record: LibriVoxBookRecord,
  rssXml: string,
  parser: () => DOMParser = librivoxXmlParser,
): CatalogBook | null {
  const rawId = record.id === undefined || record.id === null ? '' : String(record.id).trim();
  if (rawId === '') return null;

  const tracks = parseRssTracks(rssXml, parser);
  const chaptersFromFeed = tracks.length > 0 ? tracks.length : null;
  const chapterCount = chaptersFromFeed ?? toNonNegativeInt(record.num_sections) ?? 0;
  const authors = (record.authors ?? [])
    .map((author) =>
      [author.first_name, author.last_name]
        .map((part) => (part ?? '').trim())
        .filter((part) => part !== '')
        .join(' '),
    )
    .filter((name) => name !== '');
  const language = librivoxLanguageCode(record.language);
  const durationSeconds = toNonNegativeInt(record.totaltimesecs);

  const book: CatalogBook = {
    id: `${LIBRIVOX_ID_PREFIX}${rawId}`,
    provider: BUILTIN_LIBRIVOX,
    mediaType: 'audiobook',
    title: (record.title ?? '').trim(),
    authors,
    languages: language ? [language] : [],
    coverUrl: librivoxCoverUrl(record.url_iarchive),
    subjects: [],
    downloadUrl: null,
    chapterCount,
    tracks,
  };
  if (durationSeconds !== null) book.durationSeconds = durationSeconds;
  return book;
}

function numericLibriVoxId(book: CatalogBook): number {
  const raw = book.id.startsWith(LIBRIVOX_ID_PREFIX)
    ? book.id.slice(LIBRIVOX_ID_PREFIX.length)
    : book.id;
  const parsed = Number.parseInt(raw, 10);
  return Number.isFinite(parsed) ? parsed : 0;
}

function titleMatchRank(title: string, queryLower: string): number {
  const normalized = title.trim().toLowerCase();
  if (normalized === queryLower) return 0;
  if (normalized.startsWith(queryLower)) return 1;
  return 2;
}

/**
 * Merges parallel title and author search results, deduplicating by book id
 * while prioritizing exact/prefix title matches first and capping to `limit`.
 */
export function mergeLibriVoxSearchResults(
  query: string,
  titleBooks: readonly CatalogBook[],
  authorBooks: readonly CatalogBook[],
  limit: number,
): CatalogBook[] {
  const queryLower = query.trim().toLowerCase();
  const rankedTitle = [...titleBooks].sort(
    (a, b) => titleMatchRank(a.title, queryLower) - titleMatchRank(b.title, queryLower),
  );
  const seen = new Set<string>();
  const merged: CatalogBook[] = [];
  for (const book of [...rankedTitle, ...authorBooks]) {
    if (seen.has(book.id)) continue;
    seen.add(book.id);
    merged.push(book);
    if (merged.length >= limit) break;
  }
  return merged;
}

/**
 * Orders a LibriVox featured page according to `sort`:
 * - `newest`: descending numeric LibriVox id (most recently catalogued first).
 * - `popular`: descending total duration (`totaltimesecs`) so full audiobooks
 *   surface ahead of short clips, with newer id as tie-breaker.
 * - `relevance` / omitted: preserves feed order.
 */
export function sortLibriVoxFeatured(
  books: readonly CatalogBook[],
  sort?: CatalogSortOrder,
): CatalogBook[] {
  if (sort === 'newest') {
    return [...books].sort((a, b) => numericLibriVoxId(b) - numericLibriVoxId(a));
  }
  if (sort === 'popular') {
    return [...books].sort((a, b) => {
      const durationDiff = (b.durationSeconds ?? 0) - (a.durationSeconds ?? 0);
      if (durationDiff !== 0) return durationDiff;
      return numericLibriVoxId(b) - numericLibriVoxId(a);
    });
  }
  return [...books];
}

export class LibriVoxDataSource {
  constructor(
    // Rust-backed by default: the default transport is `fetchCatalogFeed`, the
    // same origin-free wire Standard Ebooks uses. Tests inject their own fetch.
    private readonly fetchFn: typeof fetch = catalogFeedFetch,
    private readonly userAgent: string = DESKTOP_USER_AGENT,
  ) {}

  private async getText(url: string, deadlineMs: number, accept: string): Promise<string> {
    try {
      const res = await fetchWithRetry(
        url,
        { headers: { 'User-Agent': this.userAgent, Accept: accept } },
        this.fetchFn,
        deadlineMs,
      );
      return await res.text();
    } catch (err) {
      if (isCatalogError(err)) throw err;
      toCatalogError(err, 'librivox request failed');
    }
  }

  private async getFeed(
    params: URLSearchParams,
    deadlineMs: number,
  ): Promise<LibriVoxFeedResponse> {
    const body = await this.getText(
      `${LIBRIVOX_API_BASE_URL}?${params.toString()}`,
      deadlineMs,
      'application/json',
    );
    try {
      return JSON.parse(body) as LibriVoxFeedResponse;
    } catch {
      throw catalogError('UPSTREAM_ERROR', 'librivox answered a body that is not JSON');
    }
  }

  private buildBaseParams(
    limit: number,
    offset: number,
    filters?: CatalogFilterOptions,
  ): URLSearchParams {
    const params = new URLSearchParams({
      format: 'json',
      extended: '1',
      limit: String(limit),
      offset: String(offset),
    });
    if (filters?.language) params.set('lang', LIBRIVOX_LANGUAGES[filters.language]);
    return params;
  }

  private mapFeedBooks(
    feed: LibriVoxFeedResponse,
    language?: CatalogLanguageCode | null,
  ): CatalogBook[] {
    // LibriVox's `/api/feed/audiobooks/` endpoint ignores the `lang` query
    // parameter and returns mixed languages. Strictly filter records whose
    // `language` metadata is present so foreign-language audiobooks never leak
    // into a language-scoped shelf or filter.
    const records = feed.books ?? [];
    const matching = language
      ? records.filter((record) => {
          const raw = (record.language ?? '').trim();
          if (raw === '') return true;
          return librivoxLanguageCode(raw) === language;
        })
      : records;
    return matching
      .map((record) => mapLibriVoxBook(record, ''))
      .filter((book): book is CatalogBook => book !== null);
  }

  /**
   * Search (by title and author in parallel) or browse the catalog. `page` is
   * 1-based; the API's `offset`/`limit` pair carry it. `totalCount` is what the
   * page proved exists, since the API reports no grand total.
   */
  async search(
    query: string,
    page: number,
    pageSize = 24,
    filters?: CatalogFilterOptions,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    const limit = clampPageSize(pageSize);
    const offset = (Math.max(1, page) - 1) * limit;
    const trimmed = query.trim();
    if (trimmed === '') {
      const params = this.buildBaseParams(limit, offset, filters);
      const feed = await this.getFeed(params, SEARCH_DEADLINE_MS);
      const books = this.mapFeedBooks(feed, filters?.language);
      return { books, totalCount: offset + books.length };
    }

    const titleParams = this.buildBaseParams(limit, offset, filters);
    titleParams.set('title', trimmed);
    const authorParams = this.buildBaseParams(limit, offset, filters);
    authorParams.set('author', trimmed);

    const [titleResult, authorResult] = await Promise.allSettled([
      this.getFeed(titleParams, SEARCH_DEADLINE_MS),
      this.getFeed(authorParams, SEARCH_DEADLINE_MS),
    ]);

    if (titleResult.status === 'rejected' && authorResult.status === 'rejected') {
      throw titleResult.reason;
    }

    const titleBooks =
      titleResult.status === 'fulfilled'
        ? this.mapFeedBooks(titleResult.value, filters?.language)
        : [];
    const authorBooks =
      authorResult.status === 'fulfilled'
        ? this.mapFeedBooks(authorResult.value, filters?.language)
        : [];
    const books = mergeLibriVoxSearchResults(trimmed, titleBooks, authorBooks, limit);
    return { books, totalCount: offset + books.length };
  }

  /**
   * Idle Discover browse (empty query): the LibriVox feed is already a curated
   * public-domain catalog with no keyword filter, optionally narrowed by the
   * active language filter and ordered by `filters.sort`.
   */
  async featured(
    page = 1,
    pageSize = 24,
    filters?: CatalogFilterOptions,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    const result = await this.search('', page, pageSize, filters);
    return {
      books: sortLibriVoxFeatured(result.books, filters?.sort),
      totalCount: result.totalCount,
    };
  }

  /**
   * One book by its numeric LibriVox id: the API record plus the RSS document
   * that carries the track list. A missing record surfaces NOT_FOUND.
   */
  async getBookDetail(numericId: number): Promise<CatalogBook> {
    const params = new URLSearchParams({
      format: 'json',
      extended: '1',
      id: String(numericId),
    });
    const feed = await this.getFeed(params, DETAIL_DEADLINE_MS);
    const record = (feed.books ?? [])[0];
    if (!record) throw catalogError('NOT_FOUND', `librivox book ${numericId} unavailable`);
    const rssUrl = (record.url_rss ?? '').trim();
    const rssXml =
      rssUrl === '' ? '' : await this.getText(rssUrl, DETAIL_DEADLINE_MS, 'application/rss+xml');
    const book = mapLibriVoxBook(record, rssXml);
    if (!book) throw catalogError('NOT_FOUND', `librivox book ${numericId} unavailable`);
    return book;
  }
}
