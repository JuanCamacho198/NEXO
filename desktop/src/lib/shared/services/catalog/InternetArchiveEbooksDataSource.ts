/**
 * Internet Archive public-domain eBooks datasource (EPUB & Text PDF).
 *
 * Queries `https://archive.org/advancedsearch.php` for public-domain texts
 * (`mediatype:texts AND format:(EPUB OR "Text PDF") AND possible_copyright_status:not_in_copyright`)
 * with language filtering, keyword search, subject/topic shelves, and direct
 * EPUB/PDF download resolution via `https://archive.org/metadata/{identifier}`
 * -> `https://archive.org/download/{identifier}/{file}`.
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
  INTERNET_ARCHIVE_ADVANCED_SEARCH_URL,
  INTERNET_ARCHIVE_LANGUAGES,
  INTERNET_ARCHIVE_METADATA_BASE_URL,
  archiveCoverUrl,
  archiveDownloadUrl,
  archiveLanguageCode,
  cleanArchiveText,
  type ArchiveFileRecord,
  type ArchiveMetadataResponse,
  type ArchiveSearchDoc,
  type ArchiveSearchResponse,
} from './InternetArchiveDataSource';
import { resolveDownloadUrl } from './mappers';
import {
  BUILTIN_INTERNET_ARCHIVE_EBOOKS,
  type CatalogBook,
  type CatalogFeaturedSort,
  type CatalogFilterOptions,
  type CatalogSortOrder,
} from './CatalogProvider';

export const INTERNET_ARCHIVE_EBOOKS_ID_PREFIX = 'archive-ebook:';

export const INTERNET_ARCHIVE_EBOOKS_BASE_QUERY =
  'mediatype:texts AND format:(EPUB OR "Text PDF") AND possible_copyright_status:not_in_copyright';

export const INTERNET_ARCHIVE_EBOOKS_SEARCH_FIELDS = [
  'identifier',
  'title',
  'creator',
  'language',
  'subject',
  'description',
  'downloads',
  'format',
] as const;

export interface ArchiveEbookSearchDoc extends ArchiveSearchDoc {
  subject?: unknown;
  format?: unknown;
}

export interface ArchiveEbookSearchResponse {
  response?: {
    numFound?: unknown;
    docs?: ArchiveEbookSearchDoc[];
  };
}

export interface ArchiveEbookMetadataResponse extends ArchiveMetadataResponse {
  metadata?: ArchiveMetadataResponse['metadata'] & {
    subject?: unknown;
    isbn?: unknown;
  };
}

function firstText(value: unknown): string {
  if (typeof value === 'string') return value.trim();
  if (typeof value === 'number' && Number.isFinite(value)) return String(value);
  if (Array.isArray(value)) {
    for (const entry of value) {
      const text = firstText(entry);
      if (text !== '') return text;
    }
  }
  return '';
}

function stringList(value: unknown): string[] {
  if (Array.isArray(value)) {
    return value.map((entry) => cleanArchiveText(entry)).filter((entry) => entry !== '');
  }
  const text = cleanArchiveText(value);
  if (text === '') return [];
  return text
    .split(/;/)
    .map((part) => part.trim())
    .filter((part) => part !== '');
}

function parseLanguages(value: unknown): string[] {
  const items = Array.isArray(value) ? value : [value];
  const codes: string[] = [];
  for (const item of items) {
    const text = firstText(item);
    if (text === '') continue;
    const code = archiveLanguageCode(text);
    const normalized = code ?? text;
    if (!codes.includes(normalized)) codes.push(normalized);
  }
  return codes;
}

function escapeLucene(raw: string): string {
  return raw.replace(/["\\]/g, ' ').replace(/\s+/g, ' ').trim();
}

function archiveEbookSortLiteral(sort: CatalogSortOrder): string {
  if (sort === 'newest') return 'publicdate desc';
  return 'downloads desc';
}

export function buildInternetArchiveEbooksQuery(
  query: string,
  filters?: CatalogFilterOptions | null,
  topic?: string | null,
): string {
  const clauses: string[] = [INTERNET_ARCHIVE_EBOOKS_BASE_QUERY];
  if (filters?.language) {
    const names = INTERNET_ARCHIVE_LANGUAGES[filters.language];
    const languageClause = names.map((name) => `language:(${escapeLucene(name)})`).join(' OR ');
    clauses.push(`(${languageClause})`);
  }
  const trimmedTopic = escapeLucene((topic ?? '').trim());
  if (trimmedTopic !== '') {
    clauses.push(`subject:("${trimmedTopic}")`);
  }
  const trimmed = escapeLucene(query.trim());
  if (trimmed !== '') {
    clauses.push(
      `(title:(${trimmed}) OR creator:(${trimmed}) OR subject:(${trimmed}) OR description:(${trimmed}))`,
    );
  }
  return clauses.join(' AND ');
}

export function buildInternetArchiveEbooksSearchUrl(
  query: string,
  page: number,
  pageSize: number,
  filters?: CatalogFilterOptions | null,
  topic?: string | null,
): string {
  const params = new URLSearchParams();
  params.set('q', buildInternetArchiveEbooksQuery(query, filters, topic));
  for (const field of INTERNET_ARCHIVE_EBOOKS_SEARCH_FIELDS) params.append('fl[]', field);
  params.set('rows', String(clampPageSize(pageSize)));
  params.set('page', String(Math.max(1, page)));
  params.set('output', 'json');
  if (filters?.sort) {
    params.set('sort[]', archiveEbookSortLiteral(filters.sort));
  } else if (query.trim() === '') {
    params.set('sort[]', archiveEbookSortLiteral('popular'));
  }
  return `${INTERNET_ARCHIVE_ADVANCED_SEARCH_URL}?${params.toString()}`;
}

function inferSearchFormats(
  identifier: string,
  rawFormats: unknown,
): {
  formats: Record<string, string>;
  downloadUrl: string | null;
} {
  const list = (Array.isArray(rawFormats) ? rawFormats : [rawFormats])
    .map((entry) => firstText(entry).toLowerCase())
    .filter((entry) => entry !== '');
  const formats: Record<string, string> = {};
  const hasEpub = list.some((f) => f === 'epub' || f.includes('epub'));
  const hasPdf = list.some((f) => f.includes('pdf'));

  if (hasEpub) {
    formats['application/epub+zip'] = archiveDownloadUrl(identifier, `${identifier}.epub`);
  }
  if (hasPdf) {
    formats['application/pdf'] = archiveDownloadUrl(identifier, `${identifier}.pdf`);
  }
  if (!hasEpub && !hasPdf) {
    // Base query guarantees EPUB or Text PDF; expose EPUB fallback if format field omitted.
    formats['application/epub+zip'] = archiveDownloadUrl(identifier, `${identifier}.epub`);
  }

  let downloadUrl: string | null = null;
  try {
    downloadUrl = resolveDownloadUrl(formats, true);
  } catch {
    downloadUrl = null;
  }
  return { formats, downloadUrl };
}

/**
 * Resolve the best DRM-free EPUB and PDF files from an Internet Archive
 * `metadata/{identifier}` file listing.
 */
export function resolveArchiveEbookFiles(
  identifier: string,
  files: readonly ArchiveFileRecord[],
): { formats: Record<string, string>; downloadUrl: string | null } {
  let bestEpub: { name: string; score: number } | null = null;
  let bestPdf: { name: string; score: number } | null = null;

  for (const file of files) {
    const name = firstText(file.name);
    if (name === '') continue;
    const lowerName = name.toLowerCase();
    const format = firstText(file.format).toLowerCase();

    // Never select DRM / encrypted derivatives.
    if (
      lowerName.includes('encrypted') ||
      lowerName.includes('_lcp') ||
      format.includes('encrypted')
    ) {
      continue;
    }

    if (lowerName.endsWith('.epub') || format === 'epub') {
      let score = 10;
      if (format === 'epub') score += 5;
      if (lowerName === `${identifier.toLowerCase()}.epub`) score += 5;
      if (!lowerName.includes('/')) score += 2;
      if (!bestEpub || score > bestEpub.score) {
        bestEpub = { name, score };
      }
    } else if (lowerName.endsWith('.pdf') || format.includes('pdf')) {
      if (!lowerName.endsWith('.pdf')) continue;
      let score = 10;
      if (format === 'text pdf') score += 10;
      else if (format === 'additional text pdf') score += 7;
      else if (format.includes('pdf')) score += 4;
      if (lowerName === `${identifier.toLowerCase()}.pdf`) score += 5;
      if (lowerName.endsWith('_bw.pdf') || lowerName.endsWith('_text.pdf')) score -= 3;
      if (!lowerName.includes('/')) score += 2;
      if (!bestPdf || score > bestPdf.score) {
        bestPdf = { name, score };
      }
    }
  }

  const formats: Record<string, string> = {};
  if (bestEpub) {
    formats['application/epub+zip'] = archiveDownloadUrl(identifier, bestEpub.name);
  }
  if (bestPdf) {
    formats['application/pdf'] = archiveDownloadUrl(identifier, bestPdf.name);
  }

  let downloadUrl: string | null = null;
  try {
    downloadUrl = resolveDownloadUrl(formats, true);
  } catch {
    downloadUrl = null;
  }
  return { formats, downloadUrl };
}

function isPdfDriveTitle(title: string): boolean {
  return title.toLowerCase().includes('pdfdrive');
}

export function mapArchiveEbookSearchDoc(doc: ArchiveEbookSearchDoc): CatalogBook | null {
  const identifier = firstText(doc.identifier);
  if (identifier === '') return null;
  const title = cleanArchiveText(doc.title) || identifier;
  if (isPdfDriveTitle(title)) return null;
  const { formats, downloadUrl } = inferSearchFormats(identifier, doc.format);
  const book: CatalogBook = {
    id: `${INTERNET_ARCHIVE_EBOOKS_ID_PREFIX}${identifier}`,
    provider: BUILTIN_INTERNET_ARCHIVE_EBOOKS,
    mediaType: 'book',
    title,
    authors: stringList(doc.creator),
    coverUrl: archiveCoverUrl(identifier),
    languages: parseLanguages(doc.language),
    subjects: stringList(doc.subject).slice(0, 8),
    downloadUrl,
    formats,
    isPublicDomain: true,
    internetArchiveId: identifier,
  };
  const description = cleanArchiveText(doc.description);
  if (description !== '') book.description = description;
  return book;
}

export function mapArchiveEbookMetadata(
  requestedIdentifier: string,
  response: ArchiveEbookMetadataResponse,
): CatalogBook | null {
  const metadata = response.metadata;
  const identifier =
    firstText(metadata?.identifier) ||
    (Array.isArray(response.files) && response.files.length > 0 ? requestedIdentifier : '');
  if (identifier === '') return null;

  const { formats, downloadUrl } = resolveArchiveEbookFiles(identifier, response.files ?? []);
  const title = cleanArchiveText(metadata?.title) || identifier;
  const book: CatalogBook = {
    id: `${INTERNET_ARCHIVE_EBOOKS_ID_PREFIX}${identifier}`,
    provider: BUILTIN_INTERNET_ARCHIVE_EBOOKS,
    mediaType: 'book',
    title,
    authors: stringList(metadata?.creator),
    coverUrl: archiveCoverUrl(identifier),
    languages: parseLanguages(metadata?.language),
    subjects: stringList(metadata?.subject).slice(0, 8),
    downloadUrl,
    formats,
    isPublicDomain: true,
    internetArchiveId: identifier,
  };
  const description = cleanArchiveText(metadata?.description);
  if (description !== '') book.description = description;
  return book;
}

export class InternetArchiveEbooksDataSource {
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
      toCatalogError(err, 'internet archive ebooks request failed');
    }
    try {
      return JSON.parse(body) as T;
    } catch {
      throw catalogError(
        'UPSTREAM_ERROR',
        'internet archive ebooks answered a body that is not JSON',
      );
    }
  }

  async search(
    query: string,
    page: number,
    pageSize = 24,
    filters?: CatalogFilterOptions,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    const limit = clampPageSize(pageSize);
    const offset = (Math.max(1, page) - 1) * limit;
    const url = buildInternetArchiveEbooksSearchUrl(query, page, limit, filters);
    const payload = await this.getJson<ArchiveEbookSearchResponse>(url, SEARCH_DEADLINE_MS);
    const docs = payload.response?.docs ?? [];
    const books = docs
      .map((doc) => mapArchiveEbookSearchDoc(doc))
      .filter((book): book is CatalogBook => book !== null);
    const rawTotal = Number(payload.response?.numFound);
    const totalCount =
      Number.isFinite(rawTotal) && rawTotal >= 0 ? Math.round(rawTotal) : offset + books.length;
    return { books, totalCount };
  }

  async topic(
    term: string,
    page: number,
    pageSize = 24,
    filters?: CatalogFilterOptions,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    const limit = clampPageSize(pageSize);
    const offset = (Math.max(1, page) - 1) * limit;
    const url = buildInternetArchiveEbooksSearchUrl('', page, limit, filters, term);
    const payload = await this.getJson<ArchiveEbookSearchResponse>(url, SEARCH_DEADLINE_MS);
    const docs = payload.response?.docs ?? [];
    const books = docs
      .map((doc) => mapArchiveEbookSearchDoc(doc))
      .filter((book): book is CatalogBook => book !== null);
    const rawTotal = Number(payload.response?.numFound);
    const totalCount =
      Number.isFinite(rawTotal) && rawTotal >= 0 ? Math.round(rawTotal) : offset + books.length;
    return { books, totalCount };
  }

  async featured(
    sort: CatalogFeaturedSort,
    page: number,
    pageSize = 24,
    filters?: CatalogFilterOptions,
  ): Promise<{ books: CatalogBook[]; totalCount: number }> {
    const mergedFilters: CatalogFilterOptions = {
      ...filters,
      sort: sort === 'NEWEST' ? 'newest' : 'popular',
    };
    return this.search('', page, pageSize, mergedFilters);
  }

  async getBookDetail(identifier: string): Promise<CatalogBook> {
    const raw = identifier.trim();
    const trimmed = raw.startsWith(INTERNET_ARCHIVE_EBOOKS_ID_PREFIX)
      ? raw.slice(INTERNET_ARCHIVE_EBOOKS_ID_PREFIX.length).trim()
      : raw;
    if (trimmed === '')
      throw catalogError('NOT_FOUND', 'internet archive ebook identifier is empty');
    const url = `${INTERNET_ARCHIVE_METADATA_BASE_URL}${encodeURIComponent(trimmed)}`;
    const payload = await this.getJson<ArchiveEbookMetadataResponse>(url, DETAIL_DEADLINE_MS);
    if (!payload.metadata && !payload.files) {
      throw catalogError('NOT_FOUND', `internet archive ebook ${trimmed} unavailable`);
    }
    const book = mapArchiveEbookMetadata(trimmed, payload);
    if (!book) throw catalogError('NOT_FOUND', `internet archive ebook ${trimmed} unavailable`);
    return book;
  }
}

export type { ArchiveSearchResponse };
