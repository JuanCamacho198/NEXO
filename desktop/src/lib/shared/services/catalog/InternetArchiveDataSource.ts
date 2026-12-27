/**
 * Internet Archive audiobook datasource.
 *
 * Search/browse uses `advancedsearch.php` scoped to `audio_bookspoetry` and
 * explicitly excludes `librivoxaudio` so LibriVox stays owned by its own
 * source. Detail reads `metadata/<identifier>`, keeps one playable MP3/M4B per
 * track (preferring VBR/128Kbps/64Kbps/M4B), sorts tracks and points each one
 * at `archive.org/download/<identifier>/<file>`.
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
  BUILTIN_INTERNET_ARCHIVE,
  type CatalogAudioTrack,
  type CatalogBook,
  type CatalogFilterOptions,
  type CatalogLanguageCode,
  type CatalogSortOrder,
} from './CatalogProvider';

export const INTERNET_ARCHIVE_ADVANCED_SEARCH_URL = 'https://archive.org/advancedsearch.php';
export const INTERNET_ARCHIVE_METADATA_BASE_URL = 'https://archive.org/metadata/';
export const INTERNET_ARCHIVE_DOWNLOAD_BASE_URL = 'https://archive.org/download/';
export const INTERNET_ARCHIVE_COVER_BASE_URL = 'https://archive.org/services/img/';
export const INTERNET_ARCHIVE_ID_PREFIX = 'archive:';

export const INTERNET_ARCHIVE_SEARCH_FIELDS = [
  'identifier',
  'title',
  'creator',
  'language',
  'description',
  'downloads',
  'runtime',
  'item_size',
] as const;

/** Minimum duration (5 minutes) for featured/browse audiobook shelves. */
export const MIN_FEATURED_AUDIOBOOK_SECONDS = 300;

/** Minimum total item size (500 KB) for featured/browse audiobook shelves. */
export const MIN_FEATURED_AUDIOBOOK_BYTES = 500_000;

const OBVIOUS_NOISE_TITLE_RE =
  /\b(test\s+(?:recording|audio|upload|file)|(?:audio|mic|sound)\s+test|prueba\s+de\s+(?:audio|sonido)|sound\s+effects?|ringtones?)\b|^untitled$/i;

const PLACEHOLDER_AUTHOR_RE = /^(unknown|n\/?a|none|null|undefined|-+)$/i;

export const INTERNET_ARCHIVE_LANGUAGES: Readonly<Record<CatalogLanguageCode, readonly string[]>> =
  {
    es: ['Spanish', 'spa'],
    en: ['English', 'eng'],
    fr: ['French', 'fra'],
    de: ['German', 'deu'],
    pt: ['Portuguese', 'por'],
    it: ['Italian', 'ita'],
  };

const LANGUAGE_CODES: Readonly<Record<string, CatalogLanguageCode>> = {
  english: 'en',
  eng: 'en',
  en: 'en',
  spanish: 'es',
  spa: 'es',
  es: 'es',
  french: 'fr',
  fra: 'fr',
  fre: 'fr',
  fr: 'fr',
  german: 'de',
  deu: 'de',
  ger: 'de',
  de: 'de',
  portuguese: 'pt',
  por: 'pt',
  pt: 'pt',
  italian: 'it',
  ita: 'it',
  it: 'it',
};

const AUDIO_FORMAT_PRIORITY: Readonly<Record<string, number>> = {
  'vbr mp3': 0,
  '128kbps mp3': 1,
  '64kbps mp3': 2,
  m4b: 3,
};

const OTHER_MP3_PRIORITY = 4;

export interface ArchiveSearchDoc {
  identifier?: unknown;
  title?: unknown;
  creator?: unknown;
  language?: unknown;
  description?: unknown;
  downloads?: unknown;
  runtime?: unknown;
  item_size?: unknown;
}

export interface ArchiveSearchResponse {
  response?: {
    numFound?: unknown;
    docs?: ArchiveSearchDoc[];
  };
}

export interface ArchiveFileRecord {
  name?: unknown;
  format?: unknown;
  size?: unknown;
  length?: unknown;
  track?: unknown;
  title?: unknown;
}

export interface ArchiveMetadataResponse {
  metadata?: {
    identifier?: unknown;
    title?: unknown;
    creator?: unknown;
    language?: unknown;
    description?: unknown;
    narrator?: unknown;
    narrators?: unknown;
  };
  files?: ArchiveFileRecord[];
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

function decodeEntities(text: string): string {
  return text
    .replace(/&nbsp;/gi, ' ')
    .replace(/&amp;/gi, '&')
    .replace(/&lt;/gi, '<')
    .replace(/&gt;/gi, '>')
    .replace(/&quot;/gi, '"')
    .replace(/&#39;/gi, "'")
    .replace(/&#x27;/gi, "'");
}

export function cleanArchiveText(value: unknown): string {
  const raw = Array.isArray(value)
    ? value
        .map((entry) => firstText(entry))
        .filter((entry) => entry !== '')
        .join('\n')
    : firstText(value);
  if (raw === '') return '';
  return decodeEntities(
    raw
      .replace(/<br\s*\/?>/gi, '\n')
      .replace(/<\/p>/gi, '\n\n')
      .replace(/<[^>]+>/g, ''),
  )
    .replace(/[ \t]+\n/g, '\n')
    .replace(/\n{3,}/g, '\n\n')
    .replace(/[ \t]{2,}/g, ' ')
    .trim();
}

function parseCreators(value: unknown): string[] {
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

export function archiveLanguageCode(raw: string | null | undefined): CatalogLanguageCode | null {
  const value = (raw ?? '').trim().toLowerCase();
  if (value === '') return null;
  return LANGUAGE_CODES[value.split(/[-_]/)[0] ?? value] ?? null;
}

function parseLanguages(value: unknown): string[] {
  const items = Array.isArray(value) ? value : [value];
  const codes: string[] = [];
  for (const item of items) {
    const text = firstText(item);
    if (text === '') continue;
    const code = archiveLanguageCode(text);
    const normalized = code ?? text;
    if (code) {
      if (!codes.includes(code)) codes.push(code);
    } else if (normalized.length > 0 && !codes.includes(normalized)) {
      codes.push(normalized);
    }
  }
  return codes;
}

function escapeLucene(raw: string): string {
  return raw.replace(/["\\]/g, ' ').replace(/\s+/g, ' ').trim();
}

export function buildInternetArchiveQuery(
  query: string,
  filters?: CatalogFilterOptions | null,
): string {
  const clauses = [
    'collection:(audio_bookspoetry)',
    'mediatype:(audio)',
    'NOT collection:(librivoxaudio)',
  ];
  if (filters?.language) {
    const names = INTERNET_ARCHIVE_LANGUAGES[filters.language];
    const languageClause = names.map((name) => `language:(${escapeLucene(name)})`).join(' OR ');
    clauses.push(`(${languageClause})`);
  }
  const trimmed = escapeLucene(query.trim());
  if (trimmed !== '') {
    clauses.push(`(title:(${trimmed}) OR creator:(${trimmed}) OR description:(${trimmed}))`);
  }
  return clauses.join(' AND ');
}

export function buildInternetArchiveSearchUrl(
  query: string,
  page: number,
  pageSize: number,
  filters?: CatalogFilterOptions | null,
): string {
  const params = new URLSearchParams();
  params.set('q', buildInternetArchiveQuery(query, filters));
  for (const field of INTERNET_ARCHIVE_SEARCH_FIELDS) params.append('fl[]', field);
  params.set('rows', String(clampPageSize(pageSize)));
  params.set('page', String(Math.max(1, page)));
  params.set('output', 'json');
  params.set('sort[]', archiveSortLiteral(filters?.sort ?? 'popular'));
  return `${INTERNET_ARCHIVE_ADVANCED_SEARCH_URL}?${params.toString()}`;
}

function archiveSortLiteral(sort: CatalogSortOrder): string {
  if (sort === 'popular') return 'downloads desc';
  if (sort === 'newest') return 'publicdate desc';
  return 'downloads desc';
}

export function archiveCoverUrl(identifier: string): string {
  return `${INTERNET_ARCHIVE_COVER_BASE_URL}${encodeURIComponent(identifier)}`;
}

export function archiveDownloadUrl(identifier: string, fileName: string): string {
  const encodedName = fileName
    .split('/')
    .map((segment) => encodeURIComponent(segment))
    .join('/');
  return `${INTERNET_ARCHIVE_DOWNLOAD_BASE_URL}${encodeURIComponent(identifier)}/${encodedName}`;
}

export function mapArchiveSearchDoc(doc: ArchiveSearchDoc): CatalogBook | null {
  const identifier = firstText(doc.identifier);
  if (identifier === '') return null;
  const title = cleanArchiveText(doc.title) || identifier;
  const book: CatalogBook = {
    id: `${INTERNET_ARCHIVE_ID_PREFIX}${identifier}`,
    provider: BUILTIN_INTERNET_ARCHIVE,
    mediaType: 'audiobook',
    title,
    authors: parseCreators(doc.creator),
    coverUrl: archiveCoverUrl(identifier),
    languages: parseLanguages(doc.language),
    subjects: [],
    downloadUrl: null,
    chapterCount: 0,
    tracks: [],
  };
  const description = cleanArchiveText(doc.description);
  if (description !== '') book.description = description;
  const runtimeMs = parseArchiveLengthMs(doc.runtime);
  if (runtimeMs > 0) book.durationSeconds = Math.round(runtimeMs / 1000);
  return book;
}

function hasUsefulAuthor(authors: readonly string[]): boolean {
  return authors.some((author) => {
    const trimmed = author.trim();
    return trimmed !== '' && !PLACEHOLDER_AUTHOR_RE.test(trimmed);
  });
}

function isNoiseDoc(doc: ArchiveSearchDoc, book: CatalogBook): boolean {
  if (OBVIOUS_NOISE_TITLE_RE.test(book.title)) return true;
  const rawTitle = cleanArchiveText(doc.title);
  if (rawTitle === '' && !hasUsefulAuthor(book.authors)) return true;
  return false;
}

function isTooShortForFeatured(doc: ArchiveSearchDoc): boolean {
  const runtimeMs = parseArchiveLengthMs(doc.runtime);
  if (runtimeMs > 0 && runtimeMs / 1000 < MIN_FEATURED_AUDIOBOOK_SECONDS) return true;
  const itemSize = toNonNegativeInt(doc.item_size);
  if (itemSize > 0 && itemSize < MIN_FEATURED_AUDIOBOOK_BYTES) return true;
  return false;
}

/**
 * Post-response quality filter for Internet Archive audiobook listings.
 * - Featured/browse (`isFeatured = true`): drops clips shorter than 5 minutes
 *   or smaller than 500 KB, drops obvious noise titles, and prefers entries
 *   with a useful author when at least one survives.
 * - Direct search (`isFeatured = false`): stays flexible on duration/size,
 *   drops obvious noise only when clean results exist, and stably ranks entries
 *   with a useful author ahead of authorless uploads.
 */
export function filterArchiveSearchDocs(
  docs: readonly ArchiveSearchDoc[],
  isFeatured: boolean,
): CatalogBook[] {
  const candidates: Array<{ doc: ArchiveSearchDoc; book: CatalogBook }> = [];
  for (const doc of docs) {
    const book = mapArchiveSearchDoc(doc);
    if (book !== null) candidates.push({ doc, book });
  }
  if (candidates.length === 0) return [];

  if (isFeatured) {
    const nonNoise = candidates.filter(
      ({ doc, book }) => !isTooShortForFeatured(doc) && !isNoiseDoc(doc, book),
    );
    const withAuthor = nonNoise.filter(({ book }) => hasUsefulAuthor(book.authors));
    const chosen = withAuthor.length > 0 ? withAuthor : nonNoise;
    return chosen.map(({ book }) => book);
  }

  const nonNoise = candidates.filter(({ doc, book }) => !isNoiseDoc(doc, book));
  const pool = nonNoise.length > 0 ? nonNoise : candidates;
  const withAuthor = pool.filter(({ book }) => hasUsefulAuthor(book.authors));
  const withoutAuthor = pool.filter(({ book }) => !hasUsefulAuthor(book.authors));
  return [...withAuthor, ...withoutAuthor].map(({ book }) => book);
}

export function parseArchiveLengthMs(raw: unknown): number {
  if (typeof raw === 'number') {
    return Number.isFinite(raw) && raw > 0 ? Math.round(raw * 1000) : 0;
  }
  const value = firstText(raw);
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

function toNonNegativeInt(raw: unknown): number {
  const value = Number(firstText(raw));
  return Number.isFinite(value) && value > 0 ? Math.round(value) : 0;
}

function playableFormatPriority(format: string): number | null {
  const normalized = format.trim().toLowerCase();
  if (normalized in AUDIO_FORMAT_PRIORITY) return AUDIO_FORMAT_PRIORITY[normalized]!;
  if (normalized.includes('mp3')) return OTHER_MP3_PRIORITY;
  if (normalized === 'm4b' || normalized.includes('m4b')) return AUDIO_FORMAT_PRIORITY.m4b;
  return null;
}

function trackKey(file: ArchiveFileRecord): string {
  const track = firstText(file.track);
  if (track !== '') return `track:${track.replace(/^0+(?=\d)/, '')}`;
  const name = firstText(file.name).toLowerCase();
  const withoutExtension = name.replace(/\.[a-z0-9]+$/i, '');
  const withoutBitrate = withoutExtension
    .replace(/(?:[_\-\s.()]*(?:vbr|\d+\s*kbps|\d+\s*kb|\d+\s*k))+$/i, '')
    .replace(/[_\-\s.()]+$/i, '');
  return `name:${withoutBitrate || withoutExtension}`;
}

function trackTitleFromFile(file: ArchiveFileRecord): string {
  const explicit = cleanArchiveText(file.title);
  if (explicit !== '') return explicit;
  const name = firstText(file.name);
  const leaf = name.split('/').pop() ?? name;
  return (
    leaf
      .replace(/\.[a-z0-9]+$/i, '')
      .replace(/_/g, ' ')
      .trim() || leaf
  );
}

function trackOrderKey(file: ArchiveFileRecord): { number: number | null; name: string } {
  const track = firstText(file.track);
  if (track !== '') {
    const numeric = Number(track);
    if (Number.isFinite(numeric)) return { number: numeric, name: firstText(file.name) };
    return { number: null, name: track };
  }
  return { number: null, name: firstText(file.name) };
}

export function mapArchiveAudioFiles(
  identifier: string,
  files: readonly ArchiveFileRecord[],
): CatalogAudioTrack[] {
  const byTrack = new Map<string, { file: ArchiveFileRecord; priority: number }>();
  for (const file of files) {
    const name = firstText(file.name);
    const format = firstText(file.format);
    if (name === '' || format === '') continue;
    const priority = playableFormatPriority(format);
    if (priority === null) continue;
    const key = trackKey(file);
    const current = byTrack.get(key);
    if (!current || priority < current.priority) {
      byTrack.set(key, { file, priority });
    }
  }
  const selected = [...byTrack.values()].sort((first, second) => {
    const firstKey = trackOrderKey(first.file);
    const secondKey = trackOrderKey(second.file);
    if (firstKey.number !== null && secondKey.number !== null) {
      return firstKey.number - secondKey.number;
    }
    if (firstKey.number !== null) return -1;
    if (secondKey.number !== null) return 1;
    return firstKey.name.localeCompare(secondKey.name, undefined, { numeric: true });
  });
  return selected.map(({ file }, index) => {
    const fileName = firstText(file.name);
    return {
      index,
      title: trackTitleFromFile(file),
      remoteUrl: archiveDownloadUrl(identifier, fileName),
      durationMs: parseArchiveLengthMs(file.length),
      byteSize: toNonNegativeInt(file.size),
    };
  });
}

export function mapArchiveMetadata(
  requestedIdentifier: string,
  response: ArchiveMetadataResponse,
): CatalogBook | null {
  const metadata = response.metadata;
  const identifier =
    firstText(metadata?.identifier) ||
    (Array.isArray(response.files) && response.files.length > 0 ? requestedIdentifier : '');
  if (identifier === '') return null;
  const tracks = mapArchiveAudioFiles(identifier, response.files ?? []);
  const title = cleanArchiveText(metadata?.title) || identifier;
  const book: CatalogBook = {
    id: `${INTERNET_ARCHIVE_ID_PREFIX}${identifier}`,
    provider: BUILTIN_INTERNET_ARCHIVE,
    mediaType: 'audiobook',
    title,
    authors: parseCreators(metadata?.creator),
    coverUrl: archiveCoverUrl(identifier),
    languages: parseLanguages(metadata?.language),
    subjects: [],
    downloadUrl: null,
    chapterCount: tracks.length,
    tracks,
  };
  const description = cleanArchiveText(metadata?.description);
  if (description !== '') book.description = description;
  const narrators = parseCreators(metadata?.narrators ?? metadata?.narrator);
  if (narrators.length > 0) book.narrators = narrators;
  const durationSeconds = tracks.reduce((total, track) => total + track.durationMs, 0) / 1000;
  if (durationSeconds > 0) book.durationSeconds = Math.round(durationSeconds);
  return book;
}

export class InternetArchiveDataSource {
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
      toCatalogError(err, 'internet archive request failed');
    }
    try {
      return JSON.parse(body) as T;
    } catch {
      throw catalogError('UPSTREAM_ERROR', 'internet archive answered a body that is not JSON');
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
    const url = buildInternetArchiveSearchUrl(query, page, limit, filters);
    const payload = await this.getJson<ArchiveSearchResponse>(url, SEARCH_DEADLINE_MS);
    const docs = payload.response?.docs ?? [];
    const books = filterArchiveSearchDocs(docs, query.trim() === '');
    const rawTotal = Number(payload.response?.numFound);
    const totalCount =
      Number.isFinite(rawTotal) && rawTotal >= 0 ? Math.round(rawTotal) : offset + books.length;
    return { books, totalCount };
  }

  async getBookDetail(identifier: string): Promise<CatalogBook> {
    const raw = identifier.trim();
    const trimmed = raw.startsWith(INTERNET_ARCHIVE_ID_PREFIX)
      ? raw.slice(INTERNET_ARCHIVE_ID_PREFIX.length).trim()
      : raw;
    if (trimmed === '') throw catalogError('NOT_FOUND', 'internet archive identifier is empty');
    const url = `${INTERNET_ARCHIVE_METADATA_BASE_URL}${encodeURIComponent(trimmed)}`;
    const payload = await this.getJson<ArchiveMetadataResponse>(url, DETAIL_DEADLINE_MS);
    if (!payload.metadata && !payload.files) {
      throw catalogError('NOT_FOUND', `internet archive item ${trimmed} unavailable`);
    }
    const book = mapArchiveMetadata(trimmed, payload);
    if (!book) throw catalogError('NOT_FOUND', `internet archive item ${trimmed} unavailable`);
    return book;
  }
}
