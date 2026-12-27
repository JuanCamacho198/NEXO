/**
 * CatalogProvider port — identical contract on desktop (TS) and Android (Kotlin).
 * Gutendex is metadata/download authority; Open Library enriches + cover fallback.
 */
import type { StreamAccessType, StreamFormat } from '@nexo/addon-protocol';
import { catalogError, type CatalogErrorCode } from './errors';
import type { AccessOption } from './accessResolver';

/**
 * Strict catalog source ids: 'builtin:<name>' for first-party sources,
 * 'addon:<addonId>' for registry addons (addonId = sha256(url)[0..16]).
 * Exact-prefix parsing only — no tolerant parsing, malformed ids rejected.
 */
export type CatalogSource = string & { readonly __catalogSource: true };

export const BUILTIN_GUTENDEX = 'builtin:gutendex' as CatalogSource;
export const BUILTIN_OPENLIBRARY = 'builtin:openlibrary' as CatalogSource;
/**
 * Key-gated Google Books source. Registered in the closed built-in registry so
 * `parseCatalogSource('builtin:googlebooks')` accepts it, but the provider is
 * only constructed when `VITE_GOOGLE_BOOKS_KEY` is non-blank (fail-closed).
 */
export const BUILTIN_GOOGLEBOOKS = 'builtin:googlebooks' as CatalogSource;
/**
 * Standard Ebooks source: a first-party OPDS catalog served from
 * standardebooks.org's Atom feed. Unlike the other curated entries this one has
 * a real provider, so it is routable for detail and download resolution.
 */
export const BUILTIN_STANDARD_EBOOKS = 'builtin:standard-ebooks' as CatalogSource;
/**
 * LibriVox source: public-domain audiobooks from librivox.org's feed API. Its
 * books are `mediaType: 'audiobook'` with a track per chapter; the audio player
 * that plays them arrives in WU4A.
 */
export const BUILTIN_LIBRIVOX = 'builtin:librivox' as CatalogSource;
/** Internet Archive public-domain audiobooks (excluding librivoxaudio). */
export const BUILTIN_INTERNET_ARCHIVE = 'builtin:internet-archive' as CatalogSource;
/** Internet Archive public-domain eBooks (EPUB / Text PDF, not in copyright). */
export const BUILTIN_INTERNET_ARCHIVE_EBOOKS = 'builtin:internet-archive-ebooks' as CatalogSource;
/** Project Gutenberg official OPDS 1.2 catalog (DRM-free EPUB). */
export const BUILTIN_GUTENBERG_OPDS = 'builtin:gutenberg-opds' as CatalogSource;
/** Wikisource (ES/EN) via MediaWiki API + ws-export EPUB generation. */
export const BUILTIN_WIKISOURCE = 'builtin:wikisource' as CatalogSource;
/** DOAB / OAPEN Open Access eBooks (DRM-free EPUB & PDF). */
export const BUILTIN_DOAB_OAPEN = 'builtin:doab-oapen' as CatalogSource;

/**
 * Closed registry of first-party built-in source names (curated bundle included).
 * Every name here must be answerable by a registered provider: an entry with no
 * provider accepts a source id that can never return a book.
 */
const KNOWN_BUILTIN_NAMES = [
  'gutendex',
  'openlibrary',
  'googlebooks',
  'standard-ebooks',
  'librivox',
  'internet-archive',
  'internet-archive-ebooks',
  'gutenberg-opds',
  'wikisource',
  'doab-oapen',
] as const;

/** addonId = sha256(url) first 16 hex chars (design A6) — lowercase only. */
const ADDON_ID_RE = /^[0-9a-f]{16}$/;

export function addonSource(addonId: string): CatalogSource {
  return `addon:${addonId}` as CatalogSource;
}

/** Extract the addonId from an addon source id; null for non-addon sources. */
export function addonSourceIdOf(source: string): string | null {
  if (!source.startsWith('addon:')) return null;
  const id = source.slice('addon:'.length);
  return ADDON_ID_RE.test(id) ? id : null;
}

/** Exact-prefix parse: built-ins are a closed registry; addons require 16-hex ids. */
export function parseCatalogSource(raw: string): CatalogSource {
  if (raw.startsWith('builtin:')) {
    const name = raw.slice('builtin:'.length);
    if ((KNOWN_BUILTIN_NAMES as readonly string[]).includes(name)) {
      return raw as CatalogSource;
    }
  } else if (raw.startsWith('addon:') && ADDON_ID_RE.test(raw.slice('addon:'.length))) {
    return raw as CatalogSource;
  }
  throw catalogError('NOT_FOUND', `unknown catalog source ${raw}`);
}

export type CatalogSourceKind = 'builtin' | 'curated' | 'addon';

export interface CatalogSourceInfo {
  sourceId: CatalogSource;
  name: string;
  kind: CatalogSourceKind;
}

/** Canonical downloadable formats supported by the desktop download + import pipeline. */
export type DownloadFormat = 'epub' | 'pdf' | 'html' | 'txt' | 'md';

/** Supported ISO-639-1 language codes for Discover catalog filtering. */
export type CatalogLanguageCode = 'es' | 'en' | 'fr' | 'de' | 'pt' | 'it';

/** Language filter state (`'all'` = no language restriction). */
export type DiscoverLanguageFilter = 'all' | CatalogLanguageCode;

/** Sort order for Discover search and scoped section views. */
export type CatalogSortOrder = 'relevance' | 'popular' | 'newest';

/** Downloadable format filter state (`'all'` = no format restriction). */
export type DiscoverFormatFilter = 'all' | 'epub' | 'pdf' | 'html' | 'txt';

/**
 * Optional server-side / client-side filter parameters forwarded to catalog
 * providers. Omitted or default values preserve existing provider URLs and
 * cache keys byte-for-byte.
 */
export interface CatalogFilterOptions {
  /** ISO-639-1 language code (`'es'`, `'en'`, ...); omit or null for all languages. */
  language?: CatalogLanguageCode | null;
  /** Sort order (`'relevance'` | `'popular'` | `'newest'`). */
  sort?: CatalogSortOrder;
}

/** One selectable, verified HTTPS download option extracted from `CatalogBook.formats`. */
export interface DownloadFormatOption {
  format: DownloadFormat;
  label: string;
  url: string;
  mimeType: string;
  recommended: boolean;
}

export interface CatalogBook {
  id: string;
  provider: string;
  title: string;
  authors: string[];
  coverUrl: string | null;
  languages: string[];
  subjects: string[];
  downloadUrl: string | null;
  /**
   * WU1 additive-optional enrichment (Android parity). All optional so
   * existing providers, fixtures, and cached payloads keep compiling.
   */
  description?: string | null;
  formats?: Record<string, string>;
  isbn10?: string | null;
  isbn13?: string | null;
  isPublicDomain?: boolean | null;
  openLibraryWorkId?: string | null;
  internetArchiveId?: string | null;
  googleBooksId?: string | null;
  /**
   * What the catalog entry delivers: a readable `book` (epub/pdf/…) or an
   * `audiobook`. Omitted by the text providers, which predate the field.
   */
  mediaType?: 'book' | 'audiobook';
  /** Whole-book audio length in seconds (audiobooks). */
  durationSeconds?: number;
  /** People who perform the narration, in the catalog's order (audiobooks). */
  narrators?: string[];
  /** How many tracks the audiobook publishes. */
  chapterCount?: number;
  /** The audiobook's playable tracks, in feed order. */
  tracks?: CatalogAudioTrack[];
}

/** One playable track of an audiobook catalog entry. */
export interface CatalogAudioTrack {
  /** Zero-based position in the book's track list. */
  index: number;
  title: string;
  remoteUrl: string;
  /** Track length in milliseconds. */
  durationMs: number;
  /** Size of the remote file in bytes. */
  byteSize: number;
}

export interface PagedResult {
  results: CatalogBook[];
  /** Next 1-based page, or null when the last page was reached. */
  nexoPage: number | null;
  totalCount: number;
}

/**
 * One validated torrent delivery option exposed after the torrent gate passed
 * (per-addon `torrent` consent AND the global master switch). `infoHash` is
 * the normalized 40-char lowercase hex v1 hash; `sources` are validated http(s)
 * trackers; `contributors` lists every addon that offered the hash, winner
 * first (cross-addon dedupe).
 */
export interface TorrentAccessOption {
  source: 'torrent';
  addonId?: string;
  infoHash: string;
  name?: string;
  title?: string;
  accessType: StreamAccessType;
  format: StreamFormat;
  formatHint?: string;
  fileIdx?: number;
  fileMustInclude?: string;
  sources: string[];
  contributors: string[];
}

/**
 * Addon access resolution (slice 9): the in-app download gate plus the
 * external-open options. `downloadUrl` is non-null only when
 * `canDownloadInApp` is true. `options` reuses the `AccessOption` shape with
 * `titleKey: 'discover.accessOpen'` and `opensInApp: false`.
 */
export interface AddonAccessResolution {
  canDownloadInApp: boolean;
  downloadUrl: string | null;
  options: AccessOption[];
  /**
   * Additive torrent delivery options, present only when at least one torrent
   * passed the consent + master-switch gate. Omitted otherwise, so the direct
   * `options` shape is exactly what it was before torrents.
   */
  torrentOptions?: TorrentAccessOption[];
  /**
   * True when the local library already holds this item (a `books.source_item_id`
   * match). Flagged, never hidden: the options stay, the re-download does not.
   * Absent ⇒ not known to be owned (the v2 adapter never consults the library).
   */
  owned?: boolean;
}

/**
 * Closed domain of featured orderings: every entry maps to a verified
 * upstream literal, so no caller can ever pass a raw `sort` string through
 * to Gutendex. Mirrors Android `CatalogFeaturedSort`.
 *
 * - `POPULAR` -> `sort=popular` (all-time download count, HTTP 200 verified).
 * - `NEWEST` -> `sort=descending` (newest-by-id, HTTP 200 verified). Note this
 *   is *not* week-scoped: Gutendex exposes no time-windowed ordering.
 */
export type CatalogFeaturedSort = 'POPULAR' | 'NEWEST';

export interface DetailRequestOptions {
  /** Speculative read (card hover): its failure must not cool the source down. */
  background?: boolean;
}

export interface CatalogProvider {
  /** `page` is 1-based; `page < 1` rejects with INVALID_PAGE before any I/O. */
  search(query: string, page: number, filters?: CatalogFilterOptions): Promise<PagedResult>;
  /** Unknown id rejects with NOT_FOUND. */
  getDetails(id: string, opts?: DetailRequestOptions): Promise<CatalogBook>;
  /**
   * Pure function (no I/O): pick a download URL from a Gutendex `formats` map.
   * Throws UNAVAILABLE_DOWNLOAD when no usable URL exists.
   */
  resolveDownloadUrl(formats: Record<string, string>, preferEpub: boolean): string;

  /**
   * Addon-owned access resolve (slice 9, additive + optional): render the
   * addon's `resolveUrl` from the book identity and resolve reading access.
   * Absent ⇒ the book has no addon resolution (empty result, zero I/O).
   * `resolveDownloadUrl` semantics are untouched.
   */
  resolveAddonAccess?(book: CatalogBook): Promise<AddonAccessResolution>;

  /** Pure function (no I/O): the sources this provider can serve, in order. */
  listSources(): CatalogSourceInfo[];

  /**
   * Featured rail page (first slice): `limit` books in `sort` order, page 1.
   * `limit` must be an integer >= 1, else rejects INVALID_PAGE before any I/O.
   *
   * Fail-closed default semantics: a provider with no featured capability
   * returns an empty page, so its rail auto-hides instead of surfacing an
   * error or a placeholder section.
   */
  featured(
    sort: CatalogFeaturedSort,
    limit: number,
    filters?: CatalogFilterOptions,
  ): Promise<PagedResult>;

  /**
   * Fail-closed capability probe: false means "do not build a featured rail"
   * for `sort` with this provider.
   */
  supportsFeatured(sort: CatalogFeaturedSort): boolean;

  /**
   * Closed topic filter, NOT free text. Gutendex's `?topic=` selector is a
   * different parameter from `?search=`: measured live, `topic=science fiction`
   * answers 3 530 books while `search=science fiction` answers 6. `term` must be
   * a member of the closed `TOPIC_ROTATION` table; a raw string must never reach
   * the upstream, exactly like `CatalogFeaturedSort`.
   *
   * Fail-closed: a provider with no topic capability resolves an empty page, so
   * its rail auto-hides instead of erroring.
   */
  topic(term: string, page: number, filters?: CatalogFilterOptions): Promise<PagedResult>;

  /** Fail-closed capability probe: false ⇒ "do not build a topic rail here". */
  supportsTopic(): boolean;

  /**
   * Per-source search scoped to one `sourceId`. Fail-closed: an unsupported
   * id yields an empty page rather than a crash. `page` is 1-based and
   * rejects INVALID_PAGE before any I/O.
   */
  searchSource(
    sourceId: CatalogSource,
    query: string,
    page: number,
    filters?: CatalogFilterOptions,
  ): Promise<PagedResult>;

  /**
   * Fail-closed capability probe: false ⇒ the composite's fan-out `search()`
   * skips this provider. Absent ⇒ true (backward compatible). Only the
   * composite keyword-search fan-out is gated: detail routing, per-source
   * `searchSource`, featured rails and download resolution still see every
   * registered provider.
   */
  supportsCompositeSearch?(): boolean;

  /**
   * Namespaced addon ids (`gutenberg:1342`) carry no source prefix, so the
   * composite's prefix routing can never pick an owner for them. A provider
   * that answers such ids itself opts in here; detail and access routing reach
   * it only after prefix routing found no owner. Absent ⇒ false (prefix
   * routing alone).
   */
  servesNamespacedIds?(): boolean;

  /**
   * Lazy per-book authority resolve (DISC-04c, additive + optional): resolve a
   * book's Gutendex download/public-domain and Open Library work/Internet
   * Archive identity, caching the merged result under the existing detail key
   * so it runs once per book. Absent ⇒ the caller skips the enrichment. The
   * resolve is best-effort: a rejection or an empty result never replaces the
   * seeded detail and is never surfaced as an error.
   */
  resolveBookAuthorities?(book: CatalogBook): Promise<CatalogBook>;
}

export type { CatalogErrorCode };
