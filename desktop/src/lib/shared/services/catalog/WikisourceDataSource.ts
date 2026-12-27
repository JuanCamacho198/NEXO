/**
 * Wikisource (ES/EN) + ws-export EPUB datasource.
 *
 * Queries the official MediaWiki API (`https://es.wikisource.org/w/api.php`,
 * `https://en.wikisource.org/w/api.php`) for full-work search and curated
 * category listings, and generates direct DRM-free EPUB download links via
 * Wikimedia's `ws-export` service:
 * `https://ws-export.wmcloud.org/?lang={lang}&format=epub&page={encodedTitle}`.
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
  BUILTIN_WIKISOURCE,
  type CatalogBook,
  type CatalogFeaturedSort,
  type CatalogFilterOptions,
  type CatalogLanguageCode,
} from './CatalogProvider';

export const WIKISOURCE_ID_PREFIX = 'wikisource:';
export const WIKISOURCE_WS_EXPORT_URL = 'https://ws-export.wmcloud.org/';
/** Max pages requested per MediaWiki call (matches `pageimages` `pilimit` max of 50) to compensate for filtering coverless entries. */
export const WIKISOURCE_MEDIAWIKI_FETCH_LIMIT = 50;

export const WIKISOURCE_SUPPORTED_LANGS: readonly CatalogLanguageCode[] = [
  'es',
  'en',
  'fr',
  'de',
  'pt',
  'it',
];

const FEATURED_CATEGORY_BY_LANG: Readonly<Record<CatalogLanguageCode, string>> = {
  es: 'Categoría:Novelas',
  en: 'Category:Novels',
  fr: 'Catégorie:Romans',
  de: 'Kategorie:Roman',
  pt: 'Categoria:Romances',
  it: 'Categoria:Romanzi',
};

export interface MediaWikiPageRecord {
  pageid?: number;
  ns?: number;
  title?: string;
  extract?: string;
  missing?: string | boolean;
  thumbnail?: {
    source?: string;
    width?: number;
    height?: number;
  };
  categories?: Array<{ title?: string }>;
}

export interface MediaWikiQueryResponse {
  query?: {
    searchinfo?: {
      totalhits?: number;
    };
    pages?: Record<string, MediaWikiPageRecord> | MediaWikiPageRecord[];
  };
  continue?: {
    gsroffset?: number;
    gcmcontinue?: string;
  };
}

/** Build the MediaWiki API base URL for a supported Wikisource language edition. */
export function wikisourceApiUrl(lang: CatalogLanguageCode): string {
  return `https://${lang}.wikisource.org/w/api.php`;
}

/** Build the direct Wikimedia `ws-export` EPUB download URL for a Wikisource page title. */
export function wsExportEpubUrl(lang: CatalogLanguageCode, title: string): string {
  const normalizedTitle = title.trim().replace(/\s+/g, '_');
  const params = new URLSearchParams({
    lang,
    format: 'epub',
    page: normalizedTitle,
  });
  return `${WIKISOURCE_WS_EXPORT_URL}?${params.toString()}`;
}

/** Build a stable namespaced catalog book id: `wikisource:<lang>:<encodedTitle>`. */
export function wikisourceBookId(lang: CatalogLanguageCode, title: string): string {
  const slug = title.trim().replace(/\s+/g, '_');
  return `${WIKISOURCE_ID_PREFIX}${lang}:${encodeURIComponent(slug)}`;
}

/** Parse a `wikisource:<lang>:<encodedTitle>` book id; returns null if malformed. */
export function parseWikisourceBookId(
  id: string,
): { lang: CatalogLanguageCode; title: string } | null {
  if (!id.startsWith(WIKISOURCE_ID_PREFIX)) return null;
  const rest = id.slice(WIKISOURCE_ID_PREFIX.length);
  const sep = rest.indexOf(':');
  if (sep <= 0) return null;
  const lang = rest.slice(0, sep) as CatalogLanguageCode;
  if (!WIKISOURCE_SUPPORTED_LANGS.includes(lang)) return null;
  const rawTitle = rest.slice(sep + 1);
  if (rawTitle.trim() === '') return null;
  try {
    const decoded = decodeURIComponent(rawTitle).replace(/_/g, ' ').trim();
    if (decoded === '') return null;
    return { lang, title: decoded };
  } catch {
    return null;
  }
}

function normalizeCategories(categories: Array<{ title?: string }> | undefined): string[] {
  if (!Array.isArray(categories)) return [];
  const result: string[] = [];
  for (const cat of categories) {
    const raw = (cat.title ?? '').trim();
    if (raw === '') continue;
    const colon = raw.indexOf(':');
    const clean = (colon >= 0 ? raw.slice(colon + 1) : raw).trim();
    if (clean !== '' && !result.includes(clean)) {
      result.push(clean);
      if (result.length >= 8) break;
    }
  }
  return result;
}

function pagesOf(response: MediaWikiQueryResponse): MediaWikiPageRecord[] {
  const pages = response.query?.pages;
  if (!pages) return [];
  if (Array.isArray(pages)) return pages;
  return Object.values(pages);
}

/** Map a MediaWiki page record into a downloadable `CatalogBook`. */
export function mapWikisourcePage(
  page: MediaWikiPageRecord,
  lang: CatalogLanguageCode,
): CatalogBook | null {
  if (page.missing !== undefined && page.missing !== false) return null;
  const title = (page.title ?? '').trim();
  if (title === '') return null;
  // Skip chapter subpages (`Work/Chapter 1`) so rails and search surface complete works.
  if (title.includes('/')) return null;

  const downloadUrl = wsExportEpubUrl(lang, title);
  const rawThumb = (page.thumbnail?.source ?? '').trim();
  const coverUrl = rawThumb.startsWith('https://') ? rawThumb : null;
  const extract = (page.extract ?? '').trim();

  return {
    id: wikisourceBookId(lang, title),
    provider: BUILTIN_WIKISOURCE,
    mediaType: 'book',
    title,
    authors: [],
    coverUrl,
    languages: [lang],
    subjects: normalizeCategories(page.categories),
    downloadUrl,
    formats: { 'application/epub+zip': downloadUrl },
    description: extract !== '' ? extract : undefined,
    isPublicDomain: true,
  };
}

export function buildWikisourceSearchUrl(
  lang: CatalogLanguageCode,
  query: string,
  page: number,
  pageSize: number,
): string {
  const limit = clampPageSize(pageSize);
  const fetchLimit = Math.max(limit, WIKISOURCE_MEDIAWIKI_FETCH_LIMIT);
  const offset = (Math.max(1, page) - 1) * fetchLimit;
  const params = new URLSearchParams({
    action: 'query',
    generator: 'search',
    gsrsearch: query.trim(),
    gsrnamespace: '0',
    gsrlimit: String(fetchLimit),
    gsroffset: String(offset),
    prop: 'pageimages|extracts|categories',
    exintro: '1',
    explaintext: '1',
    exchars: '320',
    piprop: 'thumbnail',
    pithumbsize: '400',
    pilimit: String(fetchLimit),
    cllimit: '8',
    format: 'json',
    origin: '*',
  });
  return `${wikisourceApiUrl(lang)}?${params.toString()}`;
}

export function buildWikisourceCategoryUrl(
  lang: CatalogLanguageCode,
  categoryTitle: string,
  pageSize: number,
): string {
  const limit = clampPageSize(pageSize);
  const fetchLimit = Math.max(limit, WIKISOURCE_MEDIAWIKI_FETCH_LIMIT);
  const params = new URLSearchParams({
    action: 'query',
    generator: 'categorymembers',
    gcmtitle: categoryTitle,
    gcmnamespace: '0',
    gcmtype: 'page',
    gcmlimit: String(fetchLimit),
    prop: 'pageimages|extracts|categories',
    exintro: '1',
    explaintext: '1',
    exchars: '320',
    piprop: 'thumbnail',
    pithumbsize: '400',
    pilimit: String(fetchLimit),
    cllimit: '8',
    format: 'json',
    origin: '*',
  });
  return `${wikisourceApiUrl(lang)}?${params.toString()}`;
}

export function buildWikisourceDetailUrl(lang: CatalogLanguageCode, title: string): string {
  const params = new URLSearchParams({
    action: 'query',
    titles: title.trim(),
    prop: 'pageimages|extracts|categories',
    exintro: '1',
    explaintext: '1',
    piprop: 'thumbnail',
    pithumbsize: '400',
    cllimit: '8',
    format: 'json',
    origin: '*',
  });
  return `${wikisourceApiUrl(lang)}?${params.toString()}`;
}

function interleave(a: CatalogBook[], b: CatalogBook[], limit: number): CatalogBook[] {
  const out: CatalogBook[] = [];
  const max = Math.max(a.length, b.length);
  for (let i = 0; i < max && out.length < limit; i++) {
    if (i < a.length) out.push(a[i]!);
    if (out.length < limit && i < b.length) out.push(b[i]!);
  }
  return out;
}

export class WikisourceDataSource {
  constructor(
    private readonly fetchFn: typeof fetch = catalogFeedFetch,
    private readonly userAgent: string = DESKTOP_USER_AGENT,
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
      toCatalogError(err, 'wikisource request failed');
    }
    try {
      return JSON.parse(body) as T;
    } catch {
      throw catalogError('UPSTREAM_ERROR', 'wikisource answered a body that is not JSON');
    }
  }

  private async searchOneLang(
    lang: CatalogLanguageCode,
    query: string,
    page: number,
    pageSize: number,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    const limit = clampPageSize(pageSize);
    const url = buildWikisourceSearchUrl(lang, query, page, limit);
    const payload = await this.getJson<MediaWikiQueryResponse>(url, SEARCH_DEADLINE_MS);
    const books = pagesOf(payload)
      .map((record) => mapWikisourcePage(record, lang))
      .filter((book): book is CatalogBook => book !== null && book.coverUrl !== null)
      .slice(0, limit);
    const offset = (Math.max(1, page) - 1) * limit;
    const totalCount =
      payload.continue?.gsroffset !== undefined
        ? Math.max(payload.continue.gsroffset + 1, offset + books.length + 1)
        : offset + books.length;
    return { books, totalCount };
  }

  private async categoryOneLang(
    lang: CatalogLanguageCode,
    pageSize: number,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    const limit = clampPageSize(pageSize);
    const category = FEATURED_CATEGORY_BY_LANG[lang];
    const url = buildWikisourceCategoryUrl(lang, category, limit);
    const payload = await this.getJson<MediaWikiQueryResponse>(url, SEARCH_DEADLINE_MS);
    const books = pagesOf(payload)
      .map((record) => mapWikisourcePage(record, lang))
      .filter((book): book is CatalogBook => book !== null && book.coverUrl !== null)
      .slice(0, limit);
    return { books, totalCount: books.length };
  }

  async search(
    query: string,
    page: number,
    pageSize = 24,
    filters?: CatalogFilterOptions,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    const trimmed = query.trim();
    if (trimmed === '') {
      return this.featured('POPULAR', page, pageSize, filters);
    }
    const limit = clampPageSize(pageSize);
    if (filters?.language) {
      return this.searchOneLang(filters.language, trimmed, page, limit);
    }
    // Bilingual default: query ES and EN Wikisource in parallel and interleave.
    const [esResult, enResult] = await Promise.allSettled([
      this.searchOneLang('es', trimmed, page, limit),
      this.searchOneLang('en', trimmed, page, limit),
    ]);
    if (esResult.status === 'rejected' && enResult.status === 'rejected') {
      throw esResult.reason;
    }
    const esBooks = esResult.status === 'fulfilled' ? esResult.value.books : [];
    const enBooks = enResult.status === 'fulfilled' ? enResult.value.books : [];
    const esTotal = esResult.status === 'fulfilled' ? esResult.value.totalCount : 0;
    const enTotal = enResult.status === 'fulfilled' ? enResult.value.totalCount : 0;
    return {
      books: interleave(esBooks, enBooks, limit),
      totalCount: esTotal + enTotal,
    };
  }

  async featured(
    _sort: CatalogFeaturedSort,
    page: number,
    pageSize = 24,
    filters?: CatalogFilterOptions,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    if (page !== 1) return { books: [], totalCount: 0 };
    const limit = clampPageSize(pageSize);
    if (filters?.language) {
      return this.categoryOneLang(filters.language, limit);
    }
    const [esResult, enResult] = await Promise.allSettled([
      this.categoryOneLang('es', limit),
      this.categoryOneLang('en', limit),
    ]);
    if (esResult.status === 'rejected' && enResult.status === 'rejected') {
      throw esResult.reason;
    }
    const esBooks = esResult.status === 'fulfilled' ? esResult.value.books : [];
    const enBooks = enResult.status === 'fulfilled' ? enResult.value.books : [];
    return {
      books: interleave(esBooks, enBooks, limit),
      totalCount: esBooks.length + enBooks.length,
    };
  }

  async getBookDetail(id: string): Promise<CatalogBook> {
    const parsed = parseWikisourceBookId(id);
    if (!parsed) {
      throw catalogError('NOT_FOUND', `unknown wikisource id ${id}`);
    }
    const url = buildWikisourceDetailUrl(parsed.lang, parsed.title);
    const payload = await this.getJson<MediaWikiQueryResponse>(url, DETAIL_DEADLINE_MS);
    const page = pagesOf(payload)[0];
    if (!page) {
      throw catalogError('NOT_FOUND', `wikisource page ${id} unavailable`);
    }
    const book = mapWikisourcePage(page, parsed.lang);
    if (!book) {
      throw catalogError('NOT_FOUND', `wikisource page ${id} unavailable`);
    }
    return book;
  }
}
