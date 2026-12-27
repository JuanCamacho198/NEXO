/**
 * Project Gutenberg official OPDS 1.2 datasource.
 *
 * Consumes Project Gutenberg's official OPDS Atom feeds:
 * - Catalog/popular feed: `https://m.gutenberg.org/ebooks.opds/`
 * - Search feed: `https://www.gutenberg.org/ebooks/search.opds/?query=...`
 * - Item detail feed: `https://www.gutenberg.org/ebooks/{id}.opds`
 *
 * Uses the shared `OpdsCatalogParser` for Atom/OPDS 1.2 XML parsing and
 * `catalogFeedFetch` by default so webview CORS never blocks the feed.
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
  extractOpdsFormats,
  opdsXmlParser,
  parseOpdsFeed,
  type OpdsEntry,
} from './OpdsCatalogParser';
import { gutenbergCoverUrl } from './mappers';
import {
  BUILTIN_GUTENBERG_OPDS,
  type CatalogBook,
  type CatalogFeaturedSort,
  type CatalogFilterOptions,
} from './CatalogProvider';

export const GUTENBERG_OPDS_CATALOG_URL = 'https://m.gutenberg.org/ebooks.opds/';
export const GUTENBERG_OPDS_SEARCH_URL = 'https://www.gutenberg.org/ebooks/search.opds/';
export const GUTENBERG_OPDS_BOOK_BASE_URL = 'https://www.gutenberg.org/ebooks/';
export const GUTENBERG_OPDS_ID_PREFIX = 'gutenberg-opds:';

/** Default Gutenberg OPDS page size (upstream serves 25 entries per page). */
const GUTENBERG_OPDS_PAGE_SIZE = 25;

/**
 * Extract the numeric Gutenberg ebook id from an OPDS entry id or link
 * (e.g. `https://www.gutenberg.org/ebooks/1342.opds`, `http://www.gutenberg.org/ebooks/1342`,
 * or `urn:gutenberg:1342`).
 */
export function extractGutenbergOpdsId(entry: OpdsEntry): string | null {
  const candidates = [entry.id, ...entry.links.map((l) => l.href)];
  for (const candidate of candidates) {
    const ebooksMatch = /\/ebooks\/(\d+)(?:\b|\.|$)/i.exec(candidate);
    if (ebooksMatch?.[1]) return ebooksMatch[1];
    const urnMatch = /urn:gutenberg:(\d+)/i.exec(candidate);
    if (urnMatch?.[1]) return urnMatch[1];
  }
  return null;
}

/** Map a single Gutenberg OPDS entry into a `CatalogBook`; returns null if no DRM-free download exists. */
export function mapGutenbergOpdsEntry(entry: OpdsEntry): CatalogBook | null {
  const rawId = extractGutenbergOpdsId(entry);
  if (rawId === null) return null;

  const { formats, downloadUrl } = extractOpdsFormats(entry.acquisitions);
  if (downloadUrl === null) return null;

  const numericId = Number.parseInt(rawId, 10);
  const coverUrl =
    entry.coverUrl ??
    entry.thumbnailUrl ??
    (Number.isInteger(numericId) && numericId > 0 ? gutenbergCoverUrl(numericId) : null);

  return {
    id: `${GUTENBERG_OPDS_ID_PREFIX}${rawId}`,
    provider: BUILTIN_GUTENBERG_OPDS,
    mediaType: 'book',
    title: entry.title,
    authors: entry.authors,
    coverUrl,
    languages: entry.languages,
    subjects: entry.subjects,
    downloadUrl,
    formats,
    description: entry.summary ?? undefined,
    isPublicDomain: true,
  };
}

export function buildGutenbergOpdsSearchUrl(
  query: string,
  page: number,
  filters?: CatalogFilterOptions | null,
): string {
  const parts: string[] = [];
  const trimmed = query.trim();
  if (trimmed !== '') parts.push(trimmed);
  if (filters?.language) parts.push(`l.${filters.language}`);

  const params = new URLSearchParams();
  if (parts.length > 0) {
    params.set('query', parts.join(' '));
  }
  if (filters?.sort === 'newest') {
    params.set('sort_order', 'release_date');
  } else if (filters?.sort === 'popular' || trimmed === '') {
    params.set('sort_order', 'downloads');
  }
  if (page > 1) {
    const startIndex = (page - 1) * GUTENBERG_OPDS_PAGE_SIZE + 1;
    params.set('start_index', String(startIndex));
  }
  const qs = params.toString();
  return qs === '' ? GUTENBERG_OPDS_SEARCH_URL : `${GUTENBERG_OPDS_SEARCH_URL}?${qs}`;
}

export class ProjectGutenbergOpdsDataSource {
  constructor(
    private readonly fetchFn: typeof fetch = catalogFeedFetch,
    private readonly userAgent: string = DESKTOP_USER_AGENT,
    private readonly parserFactory: () => DOMParser = opdsXmlParser,
  ) {}

  private async fetchXml(url: string, deadlineMs: number): Promise<string> {
    try {
      const response = await fetchWithRetry(
        url,
        {
          headers: {
            'User-Agent': this.userAgent,
            Accept: 'application/atom+xml, application/xml;q=0.9, */*;q=0.8',
          },
        },
        this.fetchFn,
        deadlineMs,
      );
      return await response.text();
    } catch (err) {
      if (isCatalogError(err)) throw err;
      toCatalogError(err, 'gutenberg opds request failed');
    }
  }

  private parsePage(
    xml: string,
    baseUrl: string,
    page: number,
    pageSize: number,
  ): { books: CatalogBook[]; totalCount: number; nextUrl: string | null } {
    const feed = parseOpdsFeed(xml, baseUrl, this.parserFactory());
    const limit = clampPageSize(pageSize);
    const books = feed.entries
      .map(mapGutenbergOpdsEntry)
      .filter((book): book is CatalogBook => book !== null)
      .slice(0, limit);
    const offset = (Math.max(1, page) - 1) * Math.max(books.length, 1);
    const totalCount =
      feed.totalResults !== null
        ? feed.totalResults
        : feed.nextUrl !== null
          ? offset + books.length + 1
          : offset + books.length;
    return { books, totalCount, nextUrl: feed.nextUrl };
  }

  /** Fetch the official root OPDS catalog feed (`https://m.gutenberg.org/ebooks.opds/`). */
  async catalog(page = 1, pageSize = 24): Promise<{ books: CatalogBook[]; totalCount: number }> {
    if (page !== 1) {
      return this.search('', page, pageSize, { sort: 'popular' });
    }
    const xml = await this.fetchXml(GUTENBERG_OPDS_CATALOG_URL, SEARCH_DEADLINE_MS);
    const { books, totalCount } = this.parsePage(xml, GUTENBERG_OPDS_CATALOG_URL, 1, pageSize);
    return { books, totalCount };
  }

  /** Search Project Gutenberg via the official OPDS search endpoint. */
  async search(
    query: string,
    page: number,
    pageSize = 24,
    filters?: CatalogFilterOptions,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    const url = buildGutenbergOpdsSearchUrl(query, page, filters);
    const xml = await this.fetchXml(url, SEARCH_DEADLINE_MS);
    const { books, totalCount } = this.parsePage(xml, url, page, pageSize);
    return { books, totalCount };
  }

  /** Featured rail (POPULAR / NEWEST) via OPDS search ordering or root catalog. */
  async featured(
    sort: CatalogFeaturedSort,
    page: number,
    pageSize = 24,
    filters?: CatalogFilterOptions,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    if (sort === 'POPULAR' && page === 1 && !filters?.language) {
      const root = await this.catalog(1, pageSize);
      if (root.books.length > 0) return root;
    }
    return this.search('', page, pageSize, {
      ...filters,
      sort: sort === 'NEWEST' ? 'newest' : 'popular',
    });
  }

  /** Fetch a single book entry by numeric Gutenberg id. */
  async getById(numericId: number): Promise<CatalogBook> {
    if (!Number.isInteger(numericId) || numericId < 1) {
      throw catalogError('NOT_FOUND', `invalid gutenberg opds id ${numericId}`);
    }
    const url = `${GUTENBERG_OPDS_BOOK_BASE_URL}${numericId}.opds`;
    const xml = await this.fetchXml(url, DETAIL_DEADLINE_MS);
    const feed = parseOpdsFeed(xml, url, this.parserFactory());
    for (const entry of feed.entries) {
      const mapped = mapGutenbergOpdsEntry(entry);
      if (mapped !== null) return mapped;
    }
    throw catalogError('NOT_FOUND', `gutenberg opds book ${numericId} unavailable`);
  }
}
