/**
 * DOAB / OAPEN Open Access eBooks datasource (DRM-free EPUB & PDF).
 *
 * Combines two official Open Access endpoints:
 * - DOAB REST Search API (`https://directory.doabooks.org/rest/search?query=...&expand=metadata,bitstreams`)
 *   for keyword search, language filtering (ES/EN/multi) and item detail lookup.
 * - OAPEN OPDS 1.2 feed (`https://library.oapen.org/opds`) parsed via the shared
 *   `OpdsCatalogParser` for curated/featured Open Access shelves and browsing.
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
import {
  firstIsbn10,
  firstIsbn13,
  normalizeLanguageTag,
  resolveDownloadUrl,
  toIso639_2,
} from './mappers';
import {
  BUILTIN_DOAB_OAPEN,
  type CatalogBook,
  type CatalogFeaturedSort,
  type CatalogFilterOptions,
} from './CatalogProvider';

export const DOAB_BASE_URL = 'https://directory.doabooks.org';
export const DOAB_REST_SEARCH_URL = `${DOAB_BASE_URL}/rest/search`;
export const DOAB_REST_ITEMS_URL = `${DOAB_BASE_URL}/rest/items`;
export const OAPEN_OPDS_URL = 'https://library.oapen.org/opds';

export const DOAB_OAPEN_ID_PREFIX = 'doab-oapen:';
const DOAB_ITEM_PREFIX = `${DOAB_OAPEN_ID_PREFIX}doab:`;
const OAPEN_ITEM_PREFIX = `${DOAB_OAPEN_ID_PREFIX}oapen:`;

export interface DoabMetadataEntry {
  key?: string | null;
  value?: string | null;
  language?: string | null;
}

export interface DoabBitstream {
  uuid?: string | null;
  name?: string | null;
  bundleName?: string | null;
  mimeType?: string | null;
  retrieveLink?: string | null;
}

export interface DoabItemRecord {
  uuid?: string | null;
  id?: string | number | null;
  handle?: string | null;
  name?: string | null;
  metadata?: DoabMetadataEntry[] | null;
  bitstreams?: DoabBitstream[] | null;
}

function metaValues(metadata: readonly DoabMetadataEntry[], keys: readonly string[]): string[] {
  const out: string[] = [];
  for (const entry of metadata) {
    const key = (entry.key ?? '').trim().toLowerCase();
    if (!keys.includes(key)) continue;
    const val = (entry.value ?? '').trim();
    if (val !== '' && !out.includes(val)) out.push(val);
  }
  return out;
}

function resolveDoabUrl(raw: string | null | undefined): string | null {
  const trimmed = (raw ?? '').trim();
  if (trimmed === '') return null;
  if (trimmed.startsWith('https://')) return trimmed;
  if (trimmed.startsWith('/')) return `${DOAB_BASE_URL}${trimmed}`;
  return null;
}

function escapeLucene(raw: string): string {
  return raw.replace(/["\\]/g, ' ').replace(/\s+/g, ' ').trim();
}

export function buildDoabSearchUrl(
  query: string,
  page: number,
  pageSize: number,
  filters?: CatalogFilterOptions | null,
): string {
  const limit = clampPageSize(pageSize);
  const offset = (Math.max(1, page) - 1) * limit;
  const clauses: string[] = [];
  const trimmed = escapeLucene(query.trim());
  if (trimmed !== '') {
    clauses.push(trimmed);
  }
  if (filters?.language) {
    const iso2 = toIso639_2(filters.language);
    clauses.push(`(dc.language:${filters.language} OR dc.language:${iso2})`);
  }
  const lucene = clauses.length > 0 ? clauses.join(' AND ') : '*:*';
  const params = new URLSearchParams({
    query: lucene,
    expand: 'metadata,bitstreams',
    limit: String(limit),
    offset: String(offset),
  });
  return `${DOAB_REST_SEARCH_URL}?${params.toString()}`;
}

/** Map a DOAB REST item record into a `CatalogBook`; returns null if no DRM-free file is present. */
export function mapDoabItem(item: DoabItemRecord): CatalogBook | null {
  const rawId = String(item.uuid ?? item.handle ?? item.id ?? '').trim();
  if (rawId === '') return null;

  const metadata = item.metadata ?? [];
  const title = metaValues(metadata, ['dc.title'])[0] ?? (item.name ?? '').trim();
  if (title === '') return null;

  const authors = metaValues(metadata, [
    'dc.contributor.author',
    'dc.contributor.editor',
    'dc.creator',
  ]);
  const descriptions = metaValues(metadata, ['dc.description.abstract', 'dc.description']);
  const languages = metaValues(metadata, ['dc.language', 'dc.language.iso'])
    .map(normalizeLanguageTag)
    .filter((code, idx, arr) => code !== '' && arr.indexOf(code) === idx);
  const subjects = metaValues(metadata, ['dc.subject', 'dc.subject.classification']).slice(0, 8);
  const isbns = metaValues(metadata, [
    'oapen.identifier.isbn',
    'dc.identifier.isbn',
    'oapen.relation.isbn',
  ]);

  const formats: Record<string, string> = {};
  let coverUrl: string | null = null;

  for (const bs of item.bitstreams ?? []) {
    const bundle = (bs.bundleName ?? '').trim().toUpperCase();
    const mime = (bs.mimeType ?? '').trim().toLowerCase();
    const url = resolveDoabUrl(bs.retrieveLink);
    if (!url) continue;

    if (bundle === 'THUMBNAIL' && coverUrl === null) {
      coverUrl = url;
      continue;
    }
    if (bundle === 'ORIGINAL' || bundle === '') {
      if (mime === 'application/epub+zip' && !formats['application/epub+zip']) {
        formats['application/epub+zip'] = url;
      } else if (mime === 'application/pdf' && !formats['application/pdf']) {
        formats['application/pdf'] = url;
      }
    }
  }

  // Fallback: some DOAB records list direct file URLs in metadata (`oapen.file.url` / `dc.identifier.uri`).
  if (Object.keys(formats).length === 0) {
    const candidateUrls = metaValues(metadata, ['oapen.file.url', 'dc.identifier.uri']);
    for (const candidate of candidateUrls) {
      if (!candidate.startsWith('https://')) continue;
      const lower = candidate.toLowerCase();
      if (lower.endsWith('.epub') && !formats['application/epub+zip']) {
        formats['application/epub+zip'] = candidate;
      } else if (lower.endsWith('.pdf') && !formats['application/pdf']) {
        formats['application/pdf'] = candidate;
      }
    }
  }

  let downloadUrl: string | null = null;
  try {
    downloadUrl = resolveDownloadUrl(formats, true);
  } catch {
    downloadUrl = null;
  }
  if (downloadUrl === null) return null;

  return {
    id: `${DOAB_ITEM_PREFIX}${encodeURIComponent(rawId)}`,
    provider: BUILTIN_DOAB_OAPEN,
    mediaType: 'book',
    title,
    authors,
    coverUrl,
    languages,
    subjects,
    downloadUrl,
    formats,
    description: descriptions[0],
    isbn13: firstIsbn13(isbns),
    isbn10: firstIsbn10(isbns),
    isPublicDomain: true,
  };
}

/** Map an OAPEN OPDS 1.2 entry into a `CatalogBook`; returns null if no DRM-free download exists. */
export function mapOapenOpdsEntry(entry: OpdsEntry): CatalogBook | null {
  const { formats, downloadUrl } = extractOpdsFormats(entry.acquisitions);
  if (downloadUrl === null) return null;

  const isbns = entry.identifiers.map((raw) => raw.replace(/^urn:isbn:/i, '').trim());

  return {
    id: `${OAPEN_ITEM_PREFIX}${encodeURIComponent(entry.id)}`,
    provider: BUILTIN_DOAB_OAPEN,
    mediaType: 'book',
    title: entry.title,
    authors: entry.authors,
    coverUrl: entry.coverUrl ?? entry.thumbnailUrl,
    languages: entry.languages,
    subjects: entry.subjects,
    downloadUrl,
    formats,
    description: entry.summary ?? undefined,
    isbn13: firstIsbn13(isbns),
    isbn10: firstIsbn10(isbns),
    isPublicDomain: true,
  };
}

export class DoabOapenDataSource {
  constructor(
    private readonly fetchFn: typeof fetch = catalogFeedFetch,
    private readonly userAgent: string = DESKTOP_USER_AGENT,
    private readonly parserFactory: () => DOMParser = opdsXmlParser,
  ) {}

  private async getJson<T>(url: string, deadlineMs: number): Promise<T> {
    let body: string;
    try {
      const response = await fetchWithRetry(
        url,
        { headers: { 'User-Agent': this.userAgent, Accept: 'application/json' } },
        this.fetchFn,
        deadlineMs,
      );
      body = await response.text();
    } catch (err) {
      if (isCatalogError(err)) throw err;
      toCatalogError(err, 'doab request failed');
    }
    try {
      return JSON.parse(body) as T;
    } catch {
      throw catalogError('UPSTREAM_ERROR', 'doab answered a body that is not JSON');
    }
  }

  private async getXml(url: string, deadlineMs: number): Promise<string> {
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
      toCatalogError(err, 'oapen opds request failed');
    }
  }

  /** Fetch the OAPEN OPDS feed (`https://library.oapen.org/opds`) via `OpdsCatalogParser`. */
  async oapenFeed(
    page = 1,
    pageSize = 24,
    filters?: CatalogFilterOptions,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    const limit = clampPageSize(pageSize);
    const url = page > 1 ? `${OAPEN_OPDS_URL}?page=${page}` : OAPEN_OPDS_URL;
    const xml = await this.getXml(url, SEARCH_DEADLINE_MS);
    const feed = parseOpdsFeed(xml, url, this.parserFactory());
    let books = feed.entries
      .map(mapOapenOpdsEntry)
      .filter((book): book is CatalogBook => book !== null);
    if (filters?.language) {
      const lang = filters.language;
      books = books.filter(
        (book) => book.languages.length === 0 || book.languages.includes(lang),
      );
    }
    const sliced = books.slice(0, limit);
    const offset = (Math.max(1, page) - 1) * Math.max(sliced.length, 1);
    const totalCount =
      feed.totalResults !== null
        ? feed.totalResults
        : feed.nextUrl !== null
          ? offset + sliced.length + 1
          : offset + sliced.length;
    return { books: sliced, totalCount };
  }

  /** Search Open Access books via DOAB REST Search API. */
  async search(
    query: string,
    page: number,
    pageSize = 24,
    filters?: CatalogFilterOptions,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    const limit = clampPageSize(pageSize);
    const offset = (Math.max(1, page) - 1) * limit;
    const url = buildDoabSearchUrl(query, page, limit, filters);
    const payload = await this.getJson<DoabItemRecord[] | { items?: DoabItemRecord[] }>(
      url,
      SEARCH_DEADLINE_MS,
    );
    const items = Array.isArray(payload) ? payload : (payload.items ?? []);
    const books = items
      .map(mapDoabItem)
      .filter((book): book is CatalogBook => book !== null)
      .slice(0, limit);
    // DOAB REST search returns an array without a total header; signal next page when full.
    const totalCount = items.length >= limit ? offset + books.length + 1 : offset + books.length;
    return { books, totalCount };
  }

  /** Featured Open Access shelf: uses OAPEN OPDS feed by default, or DOAB search when language-filtered. */
  async featured(
    _sort: CatalogFeaturedSort,
    page: number,
    pageSize = 24,
    filters?: CatalogFilterOptions,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    if (filters?.language) {
      return this.search('', page, pageSize, filters);
    }
    return this.oapenFeed(page, pageSize);
  }

  /** Fetch detail by `doab-oapen:doab:<uuid>` or `doab-oapen:oapen:<encodedId>`. */
  async getBookDetail(id: string): Promise<CatalogBook> {
    if (id.startsWith(DOAB_ITEM_PREFIX)) {
      const encoded = id.slice(DOAB_ITEM_PREFIX.length).trim();
      if (encoded === '') throw catalogError('NOT_FOUND', `unknown doab id ${id}`);
      const uuid = decodeURIComponent(encoded);
      const url = `${DOAB_REST_ITEMS_URL}/${encodeURIComponent(uuid)}?expand=metadata,bitstreams`;
      const item = await this.getJson<DoabItemRecord>(url, DETAIL_DEADLINE_MS);
      const book = mapDoabItem(item);
      if (!book) throw catalogError('NOT_FOUND', `doab item ${id} unavailable`);
      return book;
    }
    if (id.startsWith(OAPEN_ITEM_PREFIX)) {
      const { books } = await this.oapenFeed(1, 32);
      const found = books.find((b) => b.id === id);
      if (!found) throw catalogError('NOT_FOUND', `oapen item ${id} unavailable`);
      return found;
    }
    throw catalogError('NOT_FOUND', `unknown doab/oapen id ${id}`);
  }
}
