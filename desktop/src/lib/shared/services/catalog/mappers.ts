/**
 * Normalizers, PD predicates, download resolution, merge and pagination math.
 * Pure functions — fully testable offline with fixture JSON.
 */
import { catalogError } from './errors';
import {
  BUILTIN_GUTENDEX,
  BUILTIN_GOOGLEBOOKS,
  BUILTIN_OPENLIBRARY,
  BUILTIN_STANDARD_EBOOKS,
} from './CatalogProvider';
import type {
  CatalogBook,
  CatalogLanguageCode,
  DiscoverFormatFilter,
  DownloadFormat,
  DownloadFormatOption,
  PagedResult,
} from './CatalogProvider';

export interface GutendexAuthor {
  name: string;
}
export interface GutendexRecord {
  id: number;
  title: string;
  authors?: GutendexAuthor[];
  copyright?: boolean | null;
  languages?: string[];
  subjects?: string[];
  formats?: Record<string, string>;
  summaries?: string[];
}

export interface OpenLibraryDoc {
  key: string;
  title: string;
  author_name?: string[];
  cover_i?: number;
  ebook_access?: string;
  language?: string[];
  subject?: string[];
  isbn?: string[];
  ia?: string[];
}

/** Gutendex record is public-domain only when `copyright === false`. */
export function isGutendexPublicDomain(record: GutendexRecord): boolean {
  return record.copyright === false;
}

/** OL doc is usable only with full public ebook access (never borrowable). */
export function isOpenLibraryPublic(doc: OpenLibraryDoc): boolean {
  return doc.ebook_access === 'public';
}

export function openLibraryCoverUrl(coverId: number | undefined): string | null {
  if (typeof coverId !== 'number') return null;
  return `https://covers.openlibrary.org/b/id/${coverId}-M.jpg`;
}

/**
 * Project Gutenberg cover derived from the record id (no mirroring, no HTML
 * scraping). Mirrors Android `gutenbergCoverUrl`.
 */
export function gutenbergCoverUrl(gutenbergId: number): string | null {
  if (!Number.isInteger(gutenbergId) || gutenbergId < 1) return null;
  return `https://www.gutenberg.org/cache/epub/${gutenbergId}/pg${gutenbergId}.cover.medium.jpg`;
}

/** Map a Gutendex record; null when in-copyright (excluded, never surfaced). */
export function mapGutendexBook(record: GutendexRecord): CatalogBook | null {
  if (!isGutendexPublicDomain(record)) return null;
  const formats = record.formats ?? {};
  let downloadUrl: string | null = null;
  try {
    downloadUrl = resolveDownloadUrl(formats, true);
  } catch {
    downloadUrl = null;
  }
  const description =
    (record.summaries ?? []).join('\n\n').trim() === ''
      ? undefined
      : (record.summaries ?? []).join('\n\n');
  return {
    id: `gutendex:${record.id}`,
    provider: BUILTIN_GUTENDEX,
    title: record.title,
    authors: (record.authors ?? []).map((a) => a.name),
    coverUrl: gutenbergCoverUrl(record.id),
    languages: record.languages ?? [],
    subjects: record.subjects ?? [],
    downloadUrl,
    description,
    formats,
    isPublicDomain: record.copyright == null ? null : !record.copyright,
  };
}

/** Map an OL doc; null when borrow-restricted or non-public. */
export function mapOpenLibraryDoc(doc: OpenLibraryDoc): CatalogBook | null {
  if (!isOpenLibraryPublic(doc)) return null;
  return {
    id: `openlibrary:${doc.key}`,
    provider: BUILTIN_OPENLIBRARY,
    title: doc.title,
    authors: doc.author_name ?? [],
    coverUrl: openLibraryCoverUrl(doc.cover_i),
    languages: doc.language ?? [],
    subjects: (doc.subject ?? []).slice(0, 8),
    downloadUrl: null,
    isbn13: firstIsbn13(doc.isbn ?? []),
    isbn10: firstIsbn10(doc.isbn ?? []),
    openLibraryWorkId: doc.key.trim() === '' ? null : doc.key,
    internetArchiveId: (doc.ia ?? [])[0] ?? null,
  };
}

const DOWNLOAD_FORMAT_ORDER: readonly DownloadFormat[] = ['epub', 'pdf', 'html', 'txt', 'md'];
const FALLBACK_FORMAT_ORDER: readonly DownloadFormat[] = ['txt', 'html', 'pdf', 'md', 'epub'];

const DOWNLOAD_FORMAT_LABELS: Readonly<Record<DownloadFormat, string>> = {
  epub: 'EPUB',
  pdf: 'PDF',
  html: 'HTML',
  txt: 'TXT',
  md: 'MD',
};

const UTF8_CHARSET_RE = /charset\s*=\s*utf-?8\b/i;
const ANY_CHARSET_RE = /charset\s*=/i;

function canonicalDownloadFormat(mimeEssence: string): DownloadFormat | null {
  switch (mimeEssence) {
    case 'application/epub+zip':
      return 'epub';
    case 'application/pdf':
      return 'pdf';
    case 'text/html':
    case 'application/xhtml+xml':
      return 'html';
    case 'text/plain':
      return 'txt';
    case 'text/markdown':
    case 'text/x-markdown':
      return 'md';
    default:
      return null;
  }
}

function isZipArchiveUrl(url: string): boolean {
  const withoutHashOrQuery = url.split(/[?#]/, 1)[0] ?? '';
  return withoutHashOrQuery.toLowerCase().endsWith('.zip');
}

function scoreFormatVariant(
  format: DownloadFormat,
  essence: string,
  params: string,
  url: string,
): number {
  let score = 0;
  if (UTF8_CHARSET_RE.test(params)) {
    score += 30;
  } else if (!ANY_CHARSET_RE.test(params)) {
    score += 20;
  } else {
    score += 10;
  }
  if (format === 'html' && essence === 'text/html') {
    score += 2;
  }
  if (!isZipArchiveUrl(url)) {
    score += 5;
  }
  return score;
}

/**
 * Extract all supported, verified HTTPS download options from a `formats` map
 * (e.g. Gutendex or an addon catalog).
 *
 * - Matches MIME types with or without charset parameters.
 * - Excludes `.zip` archive URLs for plain text / HTML / Markdown formats.
 * - Deduplicates by canonical format (`epub`, `pdf`, `html`, `txt`, `md`),
 *   preferring UTF-8 and non-zipped URLs when multiple variants exist.
 * - Orders deterministically: `epub` first (`recommended: true`), then `pdf`,
 *   `html`, `txt`, `md`.
 * - Ignores unsupported formats (e.g. MOBI, RDF, images).
 */
export function resolveDownloadOptions(
  formats: Record<string, string> | undefined,
): DownloadFormatOption[] {
  if (!formats) return [];
  const bestByFormat = new Map<DownloadFormat, { option: DownloadFormatOption; score: number }>();

  for (const [rawMime, rawUrl] of Object.entries(formats)) {
    if (typeof rawUrl !== 'string') continue;
    const url = rawUrl.trim();
    if (!url.startsWith('https://')) continue;

    const semicolon = rawMime.indexOf(';');
    const essence = (semicolon === -1 ? rawMime : rawMime.slice(0, semicolon)).trim().toLowerCase();
    const params = semicolon === -1 ? '' : rawMime.slice(semicolon + 1).trim();

    const format = canonicalDownloadFormat(essence);
    if (format === null) continue;

    // Gutendex often lists `.zip` archives under `text/plain` or `text/html`.
    // The EPUB packager consumes raw text/markup, never a zip container.
    if ((format === 'txt' || format === 'html' || format === 'md') && isZipArchiveUrl(url)) {
      continue;
    }

    const score = scoreFormatVariant(format, essence, params, url);
    const existing = bestByFormat.get(format);
    if (!existing || score > existing.score) {
      bestByFormat.set(format, {
        score,
        option: {
          format,
          label: DOWNLOAD_FORMAT_LABELS[format],
          url,
          mimeType: rawMime.trim(),
          recommended: format === 'epub',
        },
      });
    }
  }

  const ordered: DownloadFormatOption[] = [];
  for (const format of DOWNLOAD_FORMAT_ORDER) {
    const entry = bestByFormat.get(format);
    if (entry) ordered.push(entry.option);
  }
  return ordered;
}

function digitsOf(value: string): string {
  return value.replace(/\D/g, '');
}

/** First ISBN with 13 digits (dashes/spaces ignored); null when absent. */
export function firstIsbn13(isbns: string[]): string | null {
  const found = isbns.find((v) => digitsOf(v).length === 13);
  return found == null ? null : digitsOf(found);
}

/** First ISBN with 10 digits (dashes/spaces ignored); null when absent. */
export function firstIsbn10(isbns: string[]): string | null {
  const found = isbns.find((v) => digitsOf(v).length === 10);
  return found == null ? null : digitsOf(found);
}

/**
 * Deterministic download priority: EPUB-first (or fallback-first when
 * `preferEpub` is false). First supported `https://` match wins (preferring
 * UTF-8 and non-zipped text/markup variants), else UNAVAILABLE_DOWNLOAD.
 */
export function resolveDownloadUrl(formats: Record<string, string>, preferEpub: boolean): string {
  const options = resolveDownloadOptions(formats);
  if (options.length === 0) {
    throw catalogError('UNAVAILABLE_DOWNLOAD', 'no usable format');
  }
  if (preferEpub) return options[0].url;
  const byFormat = new Map(options.map((option) => [option.format, option.url]));
  for (const format of FALLBACK_FORMAT_ORDER) {
    const url = byFormat.get(format);
    if (url !== undefined) return url;
  }
  throw catalogError('UNAVAILABLE_DOWNLOAD', 'no usable format');
}

/** Normalized title+author key used to pair an enrichment doc with a primary book. */
export function normalizeMatchKey(title: string, authors: string[]): string {
  const norm = (s: string): string =>
    s
      .toLowerCase()
      .normalize('NFD')
      .replace(/[̀-ͯ]/g, '')
      .replace(/[^a-z0-9]+/g, ' ')
      .trim();
  // Author names arrive in different orders per source ("Austen, Jane" vs
  // "Jane Austen"), so compare sorted word bags instead of raw strings.
  const authorKey = (s: string): string => norm(s).split(' ').filter(Boolean).sort().join(' ');
  return `${norm(title)}|${authors.map(authorKey).sort().join(',')}`;
}

/**
 * Merge sources: the left-hand (primary) provider wins every field it
 * supplies; an empty primary `coverUrl` is filled from the matching
 * enrichment doc. Identity gaps (isbn13/isbn10/work key/IA id) are filled from
 * the same match — no parallel identity model. Under the default composite
 * fan-out the primary is Google Books (or Gutendex in a keyless build) and the
 * enrichment list is what remains of Open Library.
 */
export function mergeResults(
  primaryBooks: CatalogBook[],
  enrichmentBooks: CatalogBook[],
): CatalogBook[] {
  const enrichmentByKey = new Map(
    enrichmentBooks.map((b) => [normalizeMatchKey(b.title, b.authors), b]),
  );
  const usedKeys = new Set<string>();
  const merged = primaryBooks.map((g) => {
    const key = normalizeMatchKey(g.title, g.authors);
    const match = enrichmentByKey.get(key);
    if (!match) return g;
    usedKeys.add(key);
    return {
      ...g,
      coverUrl: g.coverUrl ?? match.coverUrl,
      isbn13: g.isbn13 ?? match.isbn13 ?? null,
      isbn10: g.isbn10 ?? match.isbn10 ?? null,
      openLibraryWorkId: g.openLibraryWorkId ?? match.openLibraryWorkId ?? null,
      internetArchiveId: g.internetArchiveId ?? match.internetArchiveId ?? null,
    };
  });
  for (const book of enrichmentBooks) {
    if (!usedKeys.has(normalizeMatchKey(book.title, book.authors))) merged.push(book);
  }
  return merged;
}

/** Primary provider's count wins when present, else the enrichment source's. */
export function resolveTotalCount(primaryCount: number | null, enrichmentCount: number): number {
  if (typeof primaryCount === 'number' && primaryCount >= 0) return primaryCount;
  return Math.max(0, enrichmentCount);
}

/** Next 1-based page, or null when `offset + pageLength` reached `totalCount`. */
export function computeNextPage(
  page: number,
  pageLength: number,
  totalCount: number,
): number | null {
  const offset = (page - 1) * pageLength;
  return offset + pageLength < totalCount ? page + 1 : null;
}

// ── Google Books (WU3) ──────────────────────────────────────────────

/** Google Books `industryIdentifiers` entry (`ISBN_10` / `ISBN_13` / other). */
export interface GoogleBooksIndustryIdentifier {
  type?: string | null;
  identifier?: string | null;
}

export interface GoogleBooksImageLinks {
  thumbnail?: string | null;
  smallThumbnail?: string | null;
}

export interface GoogleBooksVolumeInfo {
  title?: string | null;
  authors?: string[] | null;
  description?: string | null;
  language?: string | null;
  categories?: string[] | null;
  imageLinks?: GoogleBooksImageLinks | null;
  industryIdentifiers?: GoogleBooksIndustryIdentifier[] | null;
}

export interface GoogleBooksVolumeItem {
  id?: string | null;
  volumeInfo?: GoogleBooksVolumeInfo | null;
}

export interface GoogleBooksSearchResponse {
  totalItems?: number | null;
  items?: GoogleBooksVolumeItem[] | null;
}

/** Google Books `industryIdentifiers` type literal for ISBN-13. */
const GOOGLE_ISBN13_TYPE = 'ISBN_13';
/** Google Books `industryIdentifiers` type literal for ISBN-10. */
const GOOGLE_ISBN10_TYPE = 'ISBN_10';

/**
 * Normalize a Google Books thumbnail to https (mixed-content safe). The live
 * API returns `http://books.google.com/...`; anything not https afterwards is
 * dropped so the UI falls back to the initial-letter block.
 */
export function googleBooksCoverUrl(thumbnail: string | null | undefined): string | null {
  if (thumbnail == null || thumbnail.trim() === '') return null;
  const https = thumbnail.startsWith('http://')
    ? `https://${thumbnail.slice('http://'.length)}`
    : thumbnail;
  return https.startsWith('https://') ? https : null;
}

/** Blank-safe identifier of `type` from a Google Books `industryIdentifiers` list. */
export function googleIndustryIdentifier(
  identifiers: GoogleBooksIndustryIdentifier[] | null | undefined,
  type: string,
): string | null {
  const found = (identifiers ?? []).find((entry) => entry.type === type)?.identifier;
  return found == null || found.trim() === '' ? null : found;
}

/**
 * Map a Google Books volume; null when the volume carries no usable id/title.
 * Google Books is a metadata/enrichment source — `downloadUrl` is always null,
 * so the in-app download path can never come from a Google Books hit.
 */
export function mapGoogleBooksVolume(item: GoogleBooksVolumeItem): CatalogBook | null {
  const id = (item.id ?? '').trim();
  const info = item.volumeInfo ?? {};
  const title = (info.title ?? '').trim();
  if (id === '' || title === '') return null;
  const isbn13 = digitsOf(
    googleIndustryIdentifier(info.industryIdentifiers, GOOGLE_ISBN13_TYPE) ?? '',
  );
  const isbn10 = digitsOf(
    googleIndustryIdentifier(info.industryIdentifiers, GOOGLE_ISBN10_TYPE) ?? '',
  );
  const language = info.language;
  const description = info.description;
  return {
    id: `googlebooks:${id}`,
    provider: BUILTIN_GOOGLEBOOKS,
    title,
    authors: info.authors ?? [],
    coverUrl: googleBooksCoverUrl(info.imageLinks?.thumbnail ?? info.imageLinks?.smallThumbnail),
    languages: language != null && language.trim() !== '' ? [language] : [],
    subjects: (info.categories ?? []).slice(0, 8),
    downloadUrl: null,
    description: description != null && description.trim() !== '' ? description : undefined,
    isbn13: isbn13.length === 13 ? isbn13 : null,
    isbn10: isbn10.length === 10 ? isbn10 : null,
    isPublicDomain: null,
    googleBooksId: id,
  };
}

export function toPagedResult(
  results: CatalogBook[],
  page: number,
  totalCount: number,
): PagedResult {
  return { results, nexoPage: computeNextPage(page, results.length, totalCount), totalCount };
}

// ── Standard Ebooks (Atom/OPDS acquisition feed) ────────────────────

/** Atom namespace the Standard Ebooks feed declares on every element. */
const ATOM_NS = 'http://www.w3.org/2005/Atom';
const MEDIA_NS = 'http://search.yahoo.com/mrss/';

/** The enclosure title the feed marks as its default EPUB. */
const SE_RECOMMENDED_EPUB = 'Recommended compatible epub';
const SE_EPUB_MIME = 'application/epub+zip';

/**
 * Namespaced book id from the entry permalink
 * (`https://standardebooks.org/ebooks/<author-slug>/<book-slug>[/<translator-slug>]`).
 * The slug pair is stable and unique per work, and the `standard-ebooks:` prefix
 * keeps it from ever colliding with another provider's id space.
 */
export function standardEbooksSlugOf(permalink: string): string | null {
  const marker = '/ebooks/';
  const at = permalink.indexOf(marker);
  if (at === -1) return null;
  const segments = permalink
    .slice(at + marker.length)
    .split('/')
    .map((segment) => segment.trim())
    .filter((segment) => segment !== '');
  // Two segments (author/book) identify the work; a third is the translator and
  // is deliberately dropped so the id stays stable if the editio retranslates.
  if (segments.length < 2) return null;
  return `${segments[0]}/${segments[1]}`;
}

/**
 * First https value of a translated-element text content, or null. `querySelector`
 * is avoided on purpose: the feed's `<content type="html">` carries escaped
 * markup, and selector matching across the whole document would be ambiguous.
 */
function atomText(parent: Element, localName: string): string | null {
  for (const child of Array.from(parent.children)) {
    if (child.localName === localName && child.namespaceURI === ATOM_NS) {
      const text = (child.textContent ?? '').trim();
      return text === '' ? null : text;
    }
  }
  return null;
}

/**
 * Map the Standard Ebooks Atom feed to catalog books. Entries without a title,
 * an author or an https EPUB link are dropped: a rail card needs all three, and
 * a book with no download could never be borrowed or read from here.
 *
 * `languages` stays empty rather than guessed: the feed carries no language
 * element (no `xml:lang`, no `dc:language`), and inventing `['en']` would make
 * the card claim a fact the payload does not state.
 */
export function mapStandardEbooksAtomFeed(xml: string, parser: DOMParser): CatalogBook[] {
  const doc = parser.parseFromString(xml, 'application/xml');
  // `DOMParser` reports malformed XML as a document-level <parsererror>; an empty
  // or wrong-root document is never a legitimate "no books" answer.
  if (doc.getElementsByTagName('parsererror').length > 0) return [];
  const feed = doc.documentElement;
  if (feed === null || feed.localName !== 'feed') return [];
  const entries = Array.from(feed.children).filter(
    (child) => child.localName === 'entry' && child.namespaceURI === ATOM_NS,
  );
  const books: CatalogBook[] = [];
  for (const entry of entries) {
    const title = atomText(entry, 'title');
    const permalink = atomText(entry, 'id');
    if (title === null || permalink === null) continue;
    const slug = standardEbooksSlugOf(permalink);
    if (slug === null) continue;
    const authorNodes = Array.from(entry.children).filter(
      (child) => child.localName === 'author' && child.namespaceURI === ATOM_NS,
    );
    const authors = authorNodes
      .map((author) => atomText(author, 'name'))
      .filter((name): name is string => name !== null);
    if (authors.length === 0) continue;

    const links = Array.from(entry.children).filter(
      (child) => child.localName === 'link' && child.namespaceURI === ATOM_NS,
    );
    const epub = links.find(
      (link) =>
        link.getAttribute('rel') === 'enclosure' &&
        link.getAttribute('type') === SE_EPUB_MIME &&
        link.getAttribute('title') === SE_RECOMMENDED_EPUB,
    );
    // An acquisition URL that is not https is dropped, exactly like
    // `resolveDownloadUrl` treats every other provider's download link.
    const rawDownload = (epub?.getAttribute('href') ?? '').trim();
    const downloadUrl = rawDownload.startsWith('https://') ? rawDownload : null;
    if (downloadUrl === null) continue;

    const thumbnail = Array.from(entry.children).find(
      (child) => child.localName === 'thumbnail' && child.namespaceURI === MEDIA_NS,
    );
    const rawCover = (thumbnail?.getAttribute('url') ?? '').trim();
    const coverUrl = rawCover.startsWith('https://') ? rawCover : null;

    const subjects = Array.from(entry.children)
      .filter((child) => child.localName === 'category' && child.namespaceURI === ATOM_NS)
      .map((category) => (category.getAttribute('term') ?? '').trim())
      .filter((term) => term !== '')
      .slice(0, 8);
    const summary = atomText(entry, 'summary');

    books.push({
      id: `standard-ebooks:${slug}`,
      provider: BUILTIN_STANDARD_EBOOKS,
      title,
      authors,
      coverUrl,
      languages: [],
      subjects,
      downloadUrl,
      description: summary ?? undefined,
      isPublicDomain: true,
    });
  }
  return books;
}

// ── Discover filter helpers (language, downloadability, format) ─────

/** ISO-639-1 → Open Library ISO-639-2/B language code mapping. */
export const ISO1_TO_ISO2_LANGUAGE: Readonly<Record<CatalogLanguageCode, string>> = {
  es: 'spa',
  en: 'eng',
  fr: 'fre',
  de: 'ger',
  pt: 'por',
  it: 'ita',
};

/** Reverse lookup for ISO-639-2 (both B and T variants) → ISO-639-1. */
const ISO2_TO_ISO1_LANGUAGE: Readonly<Record<string, CatalogLanguageCode>> = {
  spa: 'es',
  eng: 'en',
  fre: 'fr',
  fra: 'fr',
  ger: 'de',
  deu: 'de',
  por: 'pt',
  ita: 'it',
};

const SUPPORTED_ISO1_SET: ReadonlySet<string> = new Set<CatalogLanguageCode>([
  'es',
  'en',
  'fr',
  'de',
  'pt',
  'it',
]);

/** Map ISO-639-1 code to Open Library's ISO-639-2 parameter value. */
export function toIso639_2(code: CatalogLanguageCode): string {
  return ISO1_TO_ISO2_LANGUAGE[code];
}

/** Normalize a raw language tag (`en-US`, `spa`, `ES`) to a 2-letter lowercase code when recognized. */
export function normalizeLanguageTag(raw: string): string {
  const cleaned = raw.trim().toLowerCase();
  if (cleaned === '') return '';
  const primary = cleaned.split(/[-_]/, 1)[0] ?? cleaned;
  return ISO2_TO_ISO1_LANGUAGE[primary] ?? primary;
}

/**
 * True when a book matches the selected ISO-639-1 language filter.
 *
 * - Null/undefined language matches every book.
 * - Standard Ebooks is an English-only catalog even though its Atom feed omits
 *   `<dc:language>`, so it matches `'en'` and rejects other languages.
 * - For other providers with an empty `languages` array, returns `true` so
 *   unlabelled results from server-filtered or addon catalogs are not dropped.
 */
export function matchesBookLanguage(
  book: CatalogBook,
  language: CatalogLanguageCode | null | undefined,
): boolean {
  if (!language) return true;
  if (book.provider === BUILTIN_STANDARD_EBOOKS) {
    return language === 'en';
  }
  if (book.languages.length === 0) return true;
  return book.languages.some((tag) => normalizeLanguageTag(tag) === language);
}

/** True when the book exposes at least one verified in-app download option or URL. */
export function isBookDownloadable(book: CatalogBook): boolean {
  if (book.mediaType === 'audiobook') return true;
  if (resolveDownloadOptions(book.formats).length > 0) return true;
  return typeof book.downloadUrl === 'string' && book.downloadUrl.trim() !== '';
}

function inferFormatFromUrl(url: string): DownloadFormat | null {
  const path = (url.split(/[?#]/, 1)[0] ?? '').toLowerCase();
  if (path.endsWith('.epub')) return 'epub';
  if (path.endsWith('.pdf')) return 'pdf';
  if (path.endsWith('.html') || path.endsWith('.htm') || path.endsWith('.xhtml')) return 'html';
  if (path.endsWith('.txt')) return 'txt';
  if (path.endsWith('.md')) return 'md';
  return null;
}

/**
 * True when the book offers the selected downloadable format. Checks
 * `resolveDownloadOptions(book.formats)` first, and falls back to the URL
 * extension of `book.downloadUrl` (e.g. Standard Ebooks `.epub` enclosures).
 */
export function matchesBookFormat(book: CatalogBook, format: DiscoverFormatFilter): boolean {
  if (format === 'all') return true;
  const options = resolveDownloadOptions(book.formats);
  if (options.some((option) => option.format === format)) return true;
  if (typeof book.downloadUrl === 'string' && book.downloadUrl.trim() !== '') {
    return inferFormatFromUrl(book.downloadUrl) === format;
  }
  return false;
}

/** Short 2-letter uppercase language label for card badges (e.g. `'ES'`, `'EN'`), or null. */
export function primaryBookLanguageBadge(book: CatalogBook): string | null {
  for (const raw of book.languages) {
    const normalized = normalizeLanguageTag(raw);
    if (normalized.length === 2 || SUPPORTED_ISO1_SET.has(normalized)) {
      return normalized.toUpperCase();
    }
  }
  if (book.provider === BUILTIN_STANDARD_EBOOKS) return 'EN';
  return null;
}

/** Primary downloadable format label for card badges (e.g. `'EPUB'`, `'PDF'`), or null. */
export function primaryBookFormatLabel(book: CatalogBook): string | null {
  const options = resolveDownloadOptions(book.formats);
  if (options.length > 0) return options[0]!.label;
  if (typeof book.downloadUrl === 'string' && book.downloadUrl.trim() !== '') {
    const inferred = inferFormatFromUrl(book.downloadUrl);
    return inferred ? DOWNLOAD_FORMAT_LABELS[inferred] : null;
  }
  return null;
}
