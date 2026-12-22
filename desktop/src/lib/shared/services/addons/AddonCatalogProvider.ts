/**
 * Two addon catalog providers share this module.
 *
 * `AddonFanoutCatalogProvider` is the v3 path: it asks the protocol router
 * which installed addons can answer, fans the search out through each addon's
 * memoized `createAddonClient()`, and maps `MetaPreview` onto `CatalogBook`.
 * One addon failing is a non-blocking notice, never a failed search.
 *
 * `AddonCatalogProvider` is the retained v2 single-manifest adapter (one
 * provider per installed addon): it renders the deprecated `searchUrl` /
 * `detailsUrl` / `resolveUrl` endpoint templates. A v3 manifest handed to it
 * stays browse-only, because those fields do not exist in v3.
 */
import { catalogError, mapHttpStatusToCode, type CatalogErrorCode } from '../catalog/errors';
import { backoffDelayMs, MAX_PAGE_SIZE, shouldRetryStatus } from '../catalog/policy';
import {
  consentedCandidates,
  type AddonConsentGate,
  type TorrentConsentGate,
} from './AddonConsent';
import type {
  CatalogBook,
  CatalogFeaturedSort,
  CatalogFilterOptions,
  CatalogProvider,
  CatalogSource,
  CatalogSourceInfo,
  DetailRequestOptions,
  PagedResult,
} from '../catalog/CatalogProvider';
import type { AddonAccessResolution, TorrentAccessOption } from '../catalog/CatalogProvider';
import type { AccessGroup, AccessOption, AccessType } from '../catalog/accessResolver';
import { addonSource } from '../catalog/CatalogProvider';
import { computeNextPage, matchesBookLanguage, resolveDownloadUrl } from '../catalog/mappers';
import { MAX_MANIFEST_BYTES, type AddonManifest } from '@nexo/manifest-validator';
import {
  TYPE_BOOK,
  dedupeStreams,
  selectAddons,
  type AddonClient,
  type AddonDescriptor,
  type AddonFailure,
  type AddonManifestV3,
  type BookStream,
  type MetaPreview,
  type StreamDelivery,
  type StreamItem,
  type TorrentStream,
} from '@nexo/addon-protocol';
import { defaultAddonTransport, type AddonTransport } from './AddonRegistry';
import type { AddonFetchResult } from './AddonRegistry';
import { addonFailureReasonCode } from './addonHealth';

const EMPTY_PAGE: PagedResult = { results: [], nexoPage: null, totalCount: 0 };

function isNonEmptyString(value: unknown): value is string {
  return typeof value === 'string' && value.length > 0;
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function malformed(detail: string): never {
  throw catalogError('UPSTREAM_ERROR', `malformed addon payload: ${detail}`);
}

/** Substitute `{placeholders}` in a validated endpoint template. */
function renderTemplate(template: string, params: Record<string, string>): string {
  return template.replace(/\{(\w+)\}/g, (match, key: string) => params[key] ?? match);
}

/**
 * Both placeholder vocabularies reach this adapter: v2 endpoints use
 * `{query}`/`{page}`/`{bookId}`, and the v2→v3 adapter rewrites them to
 * `{search}`/`{skip}`/`{id}`. Supplying both keeps one rendering path.
 */
const PLACEHOLDER_ALIASES: ReadonlyArray<readonly [string, string]> = [
  ['search', 'query'],
  ['skip', 'page'],
  ['id', 'bookId'],
];

function templateParams(params: Record<string, string>): Record<string, string> {
  const aliased: Record<string, string> = { ...params };
  for (const [canonical, alias] of PLACEHOLDER_ALIASES) {
    const value = params[canonical] ?? params[alias];
    if (value === undefined) continue;
    aliased[canonical] = value;
    aliased[alias] = value;
  }
  return aliased;
}

/** Optional cover/download URLs: https strings pass, anything else maps to null. */
function httpsOrNull(value: unknown): string | null {
  return typeof value === 'string' && value.startsWith('https://') ? value : null;
}

/** Optional string-array field: absent → []; anything else → stable malformed error. */
function stringArray(value: unknown, field: string): string[] {
  if (value === undefined) return [];
  if (!Array.isArray(value) || !value.every((v) => typeof v === 'string')) {
    malformed(`${field} must be an array of strings`);
  }
  return value as string[];
}

function parseAddonBook(value: unknown, bookId: string, sourceId: string): CatalogBook {
  if (!isPlainObject(value)) malformed('book must be an object');
  if (!isNonEmptyString(value.id) || !isNonEmptyString(value.title)) {
    malformed('book missing id/title');
  }
  return {
    id: bookId,
    provider: sourceId,
    title: value.title,
    authors: stringArray(value.authors, 'authors'),
    coverUrl: httpsOrNull(value.coverUrl),
    languages: stringArray(value.languages, 'languages'),
    subjects: stringArray(value.subjects, 'subjects'),
    downloadUrl: httpsOrNull(value.downloadUrl),
  };
}

function parseSearchPayload(payload: unknown, sourceId: string, page: number): PagedResult {
  if (!isPlainObject(payload) || !Array.isArray(payload.results)) {
    malformed('payload must be an object with a results array');
  }
  let totalCount = payload.results.length;
  if (payload.totalCount !== undefined) {
    if (
      typeof payload.totalCount !== 'number' ||
      !Number.isInteger(payload.totalCount) ||
      payload.totalCount < 0
    ) {
      malformed('totalCount must be a non-negative integer');
    }
    totalCount = payload.totalCount;
  }
  const books = payload.results.map((entry, i) => {
    if (!isPlainObject(entry) || !isNonEmptyString(entry.id)) malformed(`book ${i} missing id`);
    return parseAddonBook(entry, `${sourceId}:${entry.id as string}`, sourceId);
  });
  const clamped = books.slice(0, MAX_PAGE_SIZE);
  return {
    results: clamped,
    nexoPage: computeNextPage(page, clamped.length, totalCount),
    totalCount,
  };
}

/**
 * Fail-closed default gate: a provider built without an explicit consent gate
 * (tests, one-off constructions) denies every resolve. Production providers
 * always receive the shared `addonConsent` singleton via `liveComposite`.
 */
const denyAllAddonConsent: AddonConsentGate = {
  ensureLoaded: () => Promise.resolve(),
  hasConsent: () => false,
};

/**
 * Addon access resolution (slice 9): the consent gate, the no-endpoint and
 * no-capability empty results (all zero I/O), then the `resolveUrl` fetch
 * with access-item parsing, the in-app download gate, and the external
 * options. Re-exports the port types so resolution consumers import one
 * module.
 */
export type { AddonAccessResolution };
export type { AccessOption };

/** Per-item `accessType` wire values (open set on the wire; unknown ⇒ null). */
export type AddonAccessType = 'free' | 'buy' | 'subscribe';

/**
 * Parse a v2 per-item `accessType` wire value (Android
 * `ManifestValidator.parseAccessType` parity: trimmed, case-insensitive).
 * Unknown or missing values return null so resolve callers fail closed
 * (never free).
 */
function parseAccessType(raw: unknown): AddonAccessType | null {
  if (typeof raw !== 'string') return null;
  switch (raw.trim().toLowerCase()) {
    case 'free':
      return 'free';
    case 'buy':
      return 'buy';
    case 'subscribe':
      return 'subscribe';
    default:
      return null;
  }
}

/** License tokens cleared for the in-app download path (closed set, Android parity). */
const LICENSE_CLEARED_TOKENS: ReadonlySet<string> = new Set([
  'public-domain',
  'public domain',
  'cc0',
  'cc0-1.0',
  'pd',
]);

/** True only for license tokens in the closed cleared set (case-insensitive). */
function isLicenseCleared(license: string | null): boolean {
  return license !== null && LICENSE_CLEARED_TOKENS.has(license.trim().toLowerCase());
}

/**
 * One parsed resolve item. `readUrl`/`downloadUrl` are https-only (anything
 * else parsed to null at the boundary); `accessType` is null for unknown
 * wire values (fail closed for the download path at `mayDownloadInApp`).
 */
export interface AddonResolveItem {
  accessType: AddonAccessType | null;
  license: string | null;
  readUrl: string | null;
  downloadUrl: string | null;
  /** Only `free` (or license-cleared) items with an https download may flow in-app. */
  mayDownloadInApp: boolean;
}

function accessGroupOf(accessType: AddonAccessType | null): AccessGroup {
  switch (accessType) {
    case 'buy':
      return 'BUY';
    case 'subscribe':
      return 'SUBSCRIBE';
    default:
      return 'FREE';
  }
}

/** Identity params for a `resolveUrl` template (missing identity ⇒ empty). */
function resolveParams(book: CatalogBook): Record<string, string> {
  return {
    isbn: encodeURIComponent(book.isbn13 ?? book.isbn10 ?? ''),
    title: encodeURIComponent(book.title),
    author: encodeURIComponent(book.authors[0] ?? ''),
    openLibraryId: encodeURIComponent(book.openLibraryWorkId ?? ''),
    googleBooksId: encodeURIComponent(book.googleBooksId ?? ''),
  };
}

/**
 * Parse a resolve payload (`{results: [...]}`) into access items
 * (Android `parseResolvePayload` parity). `accessType`/`license`/`readUrl`/
 * `downloadUrl` are all optional per item; non-https URLs are dropped per
 * item (never fail the whole payload); unknown `accessType` parses to null.
 */
function parseResolvePayload(payload: unknown): AddonResolveItem[] {
  if (!isPlainObject(payload) || !Array.isArray(payload.results)) {
    malformed('resolve payload must be an object with a results array');
  }
  return payload.results.map((entry, i) => {
    if (!isPlainObject(entry)) malformed(`resolve item ${i} must be an object`);
    const accessType = parseAccessType(entry.accessType);
    const license = typeof entry.license === 'string' ? entry.license : null;
    const readUrl = httpsOrNull(entry.readUrl);
    const downloadUrl = httpsOrNull(entry.downloadUrl);
    return {
      accessType,
      license,
      readUrl,
      downloadUrl,
      mayDownloadInApp:
        (accessType === 'free' || isLicenseCleared(license)) && downloadUrl !== null,
    } satisfies AddonResolveItem;
  });
}

/** Empty resolution: no in-app download, no external options, zero I/O. */
export const EMPTY_ADDON_ACCESS: AddonAccessResolution = {
  canDownloadInApp: false,
  downloadUrl: null,
  options: [],
};

/**
 * v3 manifests are the ones carrying `types`; v2 never declares it.
 *
 * A stored v2 row is adapted to v3 on read, and the adapter keeps the v2
 * endpoint templates under `nexo.templates` with `nexo.shape: "legacy-v2"` —
 * that shape is the signal that this class, not the v3 router, owns the addon's
 * catalog/details/resolve requests.
 */
function legacyViewOf(manifest: AddonManifestV3 | AddonManifest): AddonManifest | null {
  return Array.isArray((manifest as AddonManifestV3).types) ? null : (manifest as AddonManifest);
}

/**
 * Endpoint templates for an adapted v2 row. A raw (or Tier B) v3 manifest keeps
 * no endpoints here: the v3 router serves it, so answering it here too would
 * duplicate every result.
 */
function adaptedTemplates(manifest: AddonManifestV3 | AddonManifest): Record<string, string> {
  const v3 = manifest as AddonManifestV3;
  if (legacyViewOf(manifest) !== null) return {};
  if (v3.nexo?.shape !== 'legacy-v2') return {};
  return v3.nexo.templates ?? {};
}

export class AddonCatalogProvider implements CatalogProvider {
  private readonly source: CatalogSourceInfo;
  private readonly addonId: string;
  private readonly legacy: AddonManifest | null;
  private readonly searchUrl?: string;
  private readonly detailsUrl?: string;
  private readonly resolveUrl?: string;
  private readonly consent: AddonConsentGate;

  constructor(
    manifest: AddonManifestV3 | AddonManifest,
    addonId: string,
    private readonly transport: AddonTransport = defaultAddonTransport(),
    private readonly retryDelayMs: number = backoffDelayMs(0),
    consent: AddonConsentGate = denyAllAddonConsent,
    private readonly onOutcome?: (ok: boolean, errorCode: string | null) => void,
  ) {
    this.source = {
      sourceId: addonSource(addonId),
      name: manifest.name,
      kind: 'addon' as const,
    };
    this.addonId = addonId;
    this.legacy = legacyViewOf(manifest);
    const templates = adaptedTemplates(manifest);
    this.searchUrl = this.legacy?.searchUrl ?? templates.catalog;
    this.detailsUrl = this.legacy?.detailsUrl ?? templates.meta;
    // Consent gating is unchanged; the template only supplies the URL, so an
    // adapted v2 row keeps resolving exactly as it did as a v2 row.
    this.resolveUrl = this.legacy?.resolveUrl ?? templates.stream;
    this.consent = consent;
  }

  listSources(): CatalogSourceInfo[] {
    return [this.source];
  }

  async search(query: string, page: number, filters?: CatalogFilterOptions): Promise<PagedResult> {
    if (!this.searchUrl) return EMPTY_PAGE;
    const url = renderTemplate(
      this.searchUrl,
      templateParams({ search: encodeURIComponent(query), skip: String(page) }),
    );
    const payload = await this.fetchJson(url);
    const parsed = parseSearchPayload(payload, this.source.sourceId, page);
    if (!filters?.language) return parsed;
    const filtered = parsed.results.filter((book) => matchesBookLanguage(book, filters.language));
    return { ...parsed, results: filtered };
  }

  async getDetails(id: string): Promise<CatalogBook> {
    const prefix = `${this.source.sourceId}:`;
    if (!id.startsWith(prefix) || id.length <= prefix.length) {
      throw catalogError('NOT_FOUND', `unknown catalog id ${id}`);
    }
    if (!this.detailsUrl) {
      throw catalogError('NOT_FOUND', `addon source has no details endpoint: ${id}`);
    }
    const url = renderTemplate(
      this.detailsUrl,
      templateParams({ id: encodeURIComponent(id.slice(prefix.length)) }),
    );
    return parseAddonBook(await this.fetchJson(url), id, this.source.sourceId);
  }

  /** Addons opt out of featured rails; the rail auto-hides (fail-closed). */
  async featured(_sort: CatalogFeaturedSort, limit: number): Promise<PagedResult> {
    if (!Number.isInteger(limit) || limit < 1) {
      throw catalogError('INVALID_PAGE', `limit must be >= 1, got ${limit}`);
    }
    return EMPTY_PAGE;
  }

  supportsFeatured(_sort: CatalogFeaturedSort): boolean {
    return false;
  }

  /** Addons expose a search template only; no Gutendex-style topic selector. */
  async topic(_term: string, page: number): Promise<PagedResult> {
    if (!Number.isInteger(page) || page < 1) {
      throw catalogError('INVALID_PAGE', `page must be >= 1, got ${page}`);
    }
    return EMPTY_PAGE;
  }

  supportsTopic(): boolean {
    return false;
  }

  /**
   * Per-source search scoped to this addon's own source; anything else fails
   * closed with an empty page (never a crash, never a silent composite search).
   */
  async searchSource(
    sourceId: CatalogSource,
    query: string,
    page: number,
    filters?: CatalogFilterOptions,
  ): Promise<PagedResult> {
    if (sourceId !== this.source.sourceId) {
      return EMPTY_PAGE;
    }
    return this.search(query, page, filters);
  }

  /**
   * Consent-gated resolve (slice 9). Consent gates RESOLVE ONLY:
   * `search` / `getDetails` stay ungated (Android parity + the spec's
   * "resolve operation" phrasing).
   *
   * - No consent ⇒ rejects `CONSENT_REQUIRED` with ZERO transport calls.
   * - No `resolveUrl` (every v1 manifest) ⇒ empty resolution, zero I/O.
   * - Otherwise the `resolveUrl` renders from the book identity and fetches
   *   through the existing transport (retry + 64 KiB cap + JSON parse).
   *
   * The declared-`capabilities` gate is gone: under v3, routing decides who
   * answers a `stream` request, so a v2 row that still carries a resolve
   * endpoint answers it whatever its (advisory) capability list says.
   */
  async resolveAddonAccess(book: CatalogBook): Promise<AddonAccessResolution> {
    await this.consent.ensureLoaded();
    if (!this.consent.hasConsent(this.addonId)) {
      throw catalogError(
        'CONSENT_REQUIRED',
        `addon has no network consent: ${this.source.sourceId}`,
      );
    }
    const resolveUrl = this.resolveUrl;
    if (typeof resolveUrl !== 'string' || resolveUrl.length === 0) {
      return { ...EMPTY_ADDON_ACCESS, options: [] };
    }
    const items = parseResolvePayload(
      await this.fetchJson(renderTemplate(resolveUrl, resolveParams(book))),
    );
    const candidate = items.find((item) => item.mayDownloadInApp)?.downloadUrl ?? null;
    const canDownloadInApp = candidate !== null && book.isPublicDomain === true;
    return {
      canDownloadInApp,
      downloadUrl: canDownloadInApp ? candidate : null,
      options: items.flatMap((item) =>
        item.readUrl === null
          ? []
          : [
              {
                group: accessGroupOf(item.accessType),
                titleKey: 'discover.accessOpen',
                url: item.readUrl,
                opensInApp: false,
              } satisfies AccessOption,
            ],
      ),
    };
  }

  private async fetchJson(url: string): Promise<unknown> {
    try {
      const payload = await this.fetchJsonUnchecked(url);
      this.reportOutcome(true, null);
      return payload;
    } catch (error) {
      const code =
        typeof error === 'object' &&
        error !== null &&
        'code' in error &&
        typeof (error as { code?: unknown }).code === 'string'
          ? (error as { code: string }).code
          : 'UPSTREAM_ERROR';
      this.reportOutcome(false, code);
      throw error;
    }
  }
  private reportOutcome(ok: boolean, errorCode: string | null): void {
    try {
      this.onOutcome?.(ok, errorCode);
    } catch {
      // Health bookkeeping must never fail a catalog request.
    }
  }
  private async fetchJsonUnchecked(url: string): Promise<unknown> {
    let res = await this.callTransport(url);
    if (shouldRetryStatus(res.status)) {
      await new Promise((resolve) => setTimeout(resolve, this.retryDelayMs));
      res = await this.callTransport(url);
    }
    if (res.status < 200 || res.status >= 300) {
      throw catalogError(mapHttpStatusToCode(res.status), `addon payload status ${res.status}`);
    }
    if (res.body.byteLength > MAX_MANIFEST_BYTES) {
      throw catalogError('UPSTREAM_ERROR', 'addon payload exceeds size cap');
    }
    try {
      return JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(res.body));
    } catch {
      throw catalogError('UPSTREAM_ERROR', 'addon payload is not valid JSON');
    }
  }

  private async callTransport(url: string): Promise<AddonFetchResult> {
    try {
      return await this.transport(url);
    } catch {
      throw catalogError('NETWORK_ERROR', 'addon payload request failed');
    }
  }

  resolveDownloadUrl(formats: Record<string, string>, preferEpub: boolean): string {
    return resolveDownloadUrl(formats, preferEpub);
  }
}

/** One addon's failure sink: additive, so no caller has to break. */
export type AddonFailureListener = (failures: readonly AddonFailure[]) => void;

export interface AddonFanoutCatalogOptions {
  /** Installed addons as protocol descriptors, in install order. */
  loadAddons: () => Promise<AddonDescriptor[]>;
  /** The registry's memoized protocol client for one addon. */
  clientFor: (addonId: string) => AddonClient;
  /**
   * Non-blocking per-addon failure notice. Called once per failing addon and
   * never allowed to fail the search.
   */
  onFailure?: AddonFailureListener;
  /**
   * Per-addon local health sink: called once per addon outcome with a stable
   * error code on failure. Additive, never allowed to fail the request.
   */
  onAddonHealth?: (addonId: string, ok: boolean, errorCode: string | null) => void;
  /**
   * Per-addon network-consent gate. Consent governs the `stream` resource
   * alone; `catalog` and `meta` are never gated. Omitted ⇒ every resolve is
   * denied (fail-closed default, same contract as the v2 adapter).
   */
  consent?: AddonConsentGate;
  /**
   * Per-addon `torrent` consent gate. Independent from `consent` (`stream`):
   * an addon without this grant never exposes torrent options even when both
   * the master switch is on and it has stream consent. Omitted ⇒ every torrent
   * is hidden (fail-closed).
   */
  torrentConsent?: TorrentConsentGate;
  /**
   * Global torrent master switch input (added in T9 settings). Omitted/false
   * ⇒ every torrent option is hidden. Accepts a getter so a live provider can
   * read the setting at resolve time.
   */
  torrentMasterEnabled?: boolean | (() => boolean);
  /**
   * Local-catalog lookup by `books.source_item_id`. An owned item is flagged
   * and never re-downloaded. Omitted ⇒ nothing is owned (a book with no
   * provenance row can never be "already on the shelf").
   */
  isOwned?: (sourceItemId: string) => Promise<boolean>;
}

/** `accessType` → the option group the sheet renders under. */
function groupOfAccessType(accessType: AccessType): AccessGroup {
  switch (accessType) {
    case 'purchase':
      return 'BUY';
    // A loan behaves like a lending subscription: there is deliberately no
    // separate LEND group (Android parity).
    case 'borrow':
      return 'SUBSCRIBE';
    default:
      return 'FREE';
  }
}

/** Whether a stream option may be shown to the user. */
export interface StreamVisibilityFlags {
  /** Global torrent master switch (T9 settings); omitted/false ⇒ off. */
  torrentMasterEnabled?: boolean;
  /** Per-addon `torrent` consent check; omitted ⇒ every addon denied. */
  hasTorrentConsent?: (addonId: string) => boolean;
}

/**
 * Torrent options are exposed only when the global torrent master switch is on
 * AND the originating addon holds the `torrent` consent scope. Direct-file and
 * external-page streams always pass through untouched (same order, same list).
 * Runs BEFORE cross-addon dedupe so contributors and unioned trackers only
 * come from addons whose torrent options are actually exposed.
 */
export function visibleStreamOptions<T extends StreamDelivery>(
  streams: readonly T[],
  flags: StreamVisibilityFlags = {},
): T[] {
  const masterEnabled = flags.torrentMasterEnabled === true;
  const hasTorrentConsent = flags.hasTorrentConsent;
  return streams.filter((stream) => {
    if (stream.source !== 'torrent') return true;
    if (!masterEnabled || hasTorrentConsent === undefined) return false;
    return stream.addonId !== undefined && hasTorrentConsent(stream.addonId);
  });
}

function isBookStream(stream: StreamDelivery): stream is BookStream {
  return stream.source !== 'torrent';
}

function isTorrentStream(stream: StreamDelivery): stream is TorrentStream {
  return stream.source === 'torrent';
}

/**
 * Human label for a stream: the addon's own title when non-blank, else the
 * format name (`EPUB`/`PDF`) so an option is never anonymous.
 */
function streamLabelOf(stream: BookStream): string {
  const title = stream.title?.trim();
  if (title !== undefined && title !== '') return title;
  return stream.format.toUpperCase();
}

/**
 * One stream → one option. `externalUrl` is set only for a stream that opens
 * in the browser; a `download` stream keeps its file URL in `url` and is
 * marked `downloadable` unless the book is already owned. `label` carries the
 * addon's human title (or its format).
 */
function toStreamOption(stream: BookStream, owned: boolean): AccessOption {
  const option: AccessOption = {
    group: groupOfAccessType(stream.accessType),
    titleKey: 'discover.accessOpen',
    url: stream.url,
    opensInApp: false,
    accessType: stream.accessType,
    label: streamLabelOf(stream),
    downloadable: stream.source === 'download' && !owned,
  };
  if (stream.source === 'external') option.externalUrl = stream.url;
  return option;
}

function toTorrentOption(stream: TorrentStream): TorrentAccessOption {
  const option: TorrentAccessOption = {
    source: 'torrent',
    infoHash: stream.infoHash,
    accessType: stream.accessType,
    format: stream.format,
    sources: [...stream.sources],
    contributors: [
      ...(stream.contributors ?? (stream.addonId === undefined ? [] : [stream.addonId])),
    ],
  };
  if (stream.addonId !== undefined) option.addonId = stream.addonId;
  if (stream.name !== undefined) option.name = stream.name;
  if (stream.title !== undefined) option.title = stream.title;
  if (stream.formatHint !== undefined) option.formatHint = stream.formatHint;
  if (stream.fileIdx !== undefined) option.fileIdx = stream.fileIdx;
  if (stream.fileMustInclude !== undefined) option.fileMustInclude = stream.fileMustInclude;
  return option;
}

/** First occurrence wins, so a duplicate link keeps its better-ranked option. */
function uniqueByUrl(streams: StreamDelivery[]): StreamDelivery[] {
  const seen = new Set<string>();
  const unique: StreamDelivery[] = [];
  for (const stream of streams) {
    if (stream.source === 'torrent') {
      unique.push(stream);
      continue;
    }
    if (seen.has(stream.url)) continue;
    seen.add(stream.url);
    unique.push(stream);
  }
  return unique;
}

/** The error the sheet reports when no addon could say what it offers. */
function accessFailureCode(failures: readonly AddonFailure[]): CatalogErrorCode {
  if (failures.some((failure) => failure.reason === 'timeout')) return 'UPSTREAM_TIMEOUT';
  if (failures.some((failure) => failure.reason === 'network')) return 'NETWORK_ERROR';
  return 'UPSTREAM_ERROR';
}

function torrentMasterSwitchOf(value: boolean | (() => boolean) | undefined): boolean {
  if (typeof value === 'function') {
    try {
      return value() === true;
    } catch {
      return false;
    }
  }
  return value === true;
}

/** `MetaPreview` → the internal catalog shape. Ids stay namespaced. */
function toCatalogBook(meta: MetaPreview, provider: CatalogSource): CatalogBook {
  return {
    // `gutenberg:1342` stays intact: `meta` and `stream` route on this id.
    id: meta.id,
    provider,
    title: meta.name,
    authors: meta.authors,
    coverUrl: httpsOrNull(meta.poster),
    languages: meta.languages,
    subjects: meta.subjects,
    downloadUrl: null,
    description: meta.description ?? null,
    isbn13: meta.isbn13 ?? null,
  };
}

interface AddonSearchOutcome {
  addonId: string;
  books: CatalogBook[];
  failure?: AddonFailure;
  contacted: boolean;
}

/**
 * One provider for every installed addon. The router decides candidacy
 * (`selectAddons`), each addon answers through its own memoized client, and the
 * pages union in install order with the namespaced ids preserved.
 *
 * Sources are listed synchronously from the snapshot loaded by `ready()`;
 * the composite is rebuilt whenever the registry mutates, which is what keeps
 * that snapshot fresh.
 */
export class AddonFanoutCatalogProvider implements CatalogProvider {
  private addons: AddonDescriptor[] | null = null;
  private loading: Promise<void> | null = null;

  constructor(private readonly options: AddonFanoutCatalogOptions) {}

  /** Load the installed addons once per provider instance. */
  ready(): Promise<void> {
    this.loading ??= this.options.loadAddons().then(
      (addons) => {
        this.addons = addons;
      },
      () => {
        // A registry read failure is an empty addon set, never a broken screen.
        this.addons = [];
      },
    );
    return this.loading;
  }

  listSources(): CatalogSourceInfo[] {
    return this.enabledAddons().map((addon) => ({
      sourceId: addonSource(addon.id),
      name: addon.manifest.name,
      kind: 'addon' as const,
    }));
  }

  async search(query: string, page: number, filters?: CatalogFilterOptions): Promise<PagedResult> {
    if (!Number.isInteger(page) || page < 1) {
      throw catalogError('INVALID_PAGE', `page must be >= 1, got ${page}`);
    }
    await this.ready();
    const result = await this.fanOut(this.catalogCandidates(), query, page);
    if (!filters?.language) return result;
    return {
      ...result,
      results: result.results.filter((book) => matchesBookLanguage(book, filters.language)),
    };
  }

  /**
   * Per-source search: the source chip filter. An unknown or disabled source
   * fails closed with an empty page and zero I/O.
   */
  async searchSource(
    sourceId: CatalogSource,
    query: string,
    page: number,
    filters?: CatalogFilterOptions,
  ): Promise<PagedResult> {
    await this.ready();
    const target = this.catalogCandidates().filter((addon) => addonSource(addon.id) === sourceId);
    if (target.length === 0) return EMPTY_PAGE;
    const result = await this.fanOut(target, query, page);
    if (!filters?.language) return result;
    return {
      ...result,
      results: result.results.filter((book) => matchesBookLanguage(book, filters.language)),
    };
  }

  /** Addons opt out of featured rails; the rail auto-hides (fail-closed). */
  async featured(_sort: CatalogFeaturedSort, limit: number): Promise<PagedResult> {
    if (!Number.isInteger(limit) || limit < 1) {
      throw catalogError('INVALID_PAGE', `limit must be >= 1, got ${limit}`);
    }
    return EMPTY_PAGE;
  }

  supportsFeatured(_sort: CatalogFeaturedSort): boolean {
    return false;
  }

  /** Addons expose a search template only; no Gutendex-style topic selector. */
  async topic(_term: string, page: number): Promise<PagedResult> {
    if (!Number.isInteger(page) || page < 1) {
      throw catalogError('INVALID_PAGE', `page must be >= 1, got ${page}`);
    }
    return EMPTY_PAGE;
  }

  supportsTopic(): boolean {
    return false;
  }

  /**
   * Detail for one namespaced addon id, through the `meta` resource. Catalog
   * ids are namespaced (`gutenberg:1342`), so no source prefix owns them; the
   * composite's prefix routing cannot pick an owner and delegates here.
   *
   * `meta` carries no consent requirement: it is a read-only description, and
   * the addon already answered `catalog` for it. Returns `null` - never throws -
   * when no addon can describe the id.
   */
  async getMeta(id: string, opts: DetailRequestOptions = {}): Promise<CatalogBook | null> {
    await this.ready();
    const candidates = selectAddons(this.enabledAddons(), {
      resource: 'meta',
      type: TYPE_BOOK,
      id,
    });
    if (candidates.length === 0) return null;

    const settled = await Promise.allSettled(
      candidates.map((addon) =>
        this.options
          .clientFor(addon.id)
          .getMeta([addon], { id, ...(opts.background === true ? { background: true } : {}) }),
      ),
    );
    const failures: AddonFailure[] = [];
    let book: CatalogBook | null = null;
    settled.forEach((outcome, index) => {
      const addon = candidates[index] as AddonDescriptor;
      if (outcome.status === 'rejected') {
        failures.push({ addonId: addon.id, reason: 'payload' });
        this.reportHealth(addon.id, false, addonFailureReasonCode('payload'));
        return;
      }
      failures.push(...outcome.value.failures);
      const failure = outcome.value.failures.find((entry) => entry.addonId === addon.id);
      if (failure !== undefined) {
        this.reportHealth(addon.id, false, addonFailureReasonCode(failure.reason));
      } else {
        this.reportHealth(addon.id, true, null);
      }
      const [meta] = outcome.value.items;
      if (book === null && meta !== undefined) {
        book = toCatalogBook(meta, addonSource(addon.id));
      }
    });
    this.reportFailures(failures);
    return book;
  }

  async getDetails(id: string, opts?: DetailRequestOptions): Promise<CatalogBook> {
    const book = await this.getMeta(id, opts);
    if (book === null) {
      throw catalogError('NOT_FOUND', `unknown catalog id ${id}`);
    }
    return book;
  }

  /** Namespaced addon ids are not source-prefixed: the composite delegates here. */
  servesNamespacedIds(): boolean {
    return true;
  }

  /**
   * Reading access for one book, through the `stream` resource.
   *
   * - No addon declares `stream` for this id ⇒ empty resolution, zero I/O.
   * - Consent is checked BEFORE any transport call and only here: `stream` is
   *   the one resource that can point at an arbitrary third-party file. When
   *   no candidate holds a grant the resolve rejects `CONSENT_REQUIRED` with
   *   zero I/O; an unconsented addon is skipped while a consented one still
   *   answers.
   * - Every answering addon contributes, ordered by the product rule
   *   (`dedupeStreams`/`orderStreams`): access type, then format, then install
   *   time, then id. Torrent options collapse by infoHash with `contributors`.
   *   One addon failing is a notice, never an empty list.
   * - Torrent options are exposed only when the addon holds `torrent` consent
   *   AND the global master switch is on; direct/external options are not
   *   affected by either flag.
   * - An owned book (local catalog match on `sourceItemId`) keeps its options
   *   but is never downloaded again.
   * - Opening the options is an explicit user action, so the request is forced
   *   through an open circuit. With nothing to offer and at least one addon
   *   that failed or was not asked, the resolve rejects: "no options" may only
   *   be said when every addon answered.
   */
  async resolveAddonAccess(book: CatalogBook): Promise<AddonAccessResolution> {
    await this.ready();
    const candidates = selectAddons(this.enabledAddons(), {
      resource: 'stream',
      type: TYPE_BOOK,
      id: book.id,
    });
    if (candidates.length === 0) return { ...EMPTY_ADDON_ACCESS };

    const gate = this.options.consent ?? denyAllAddonConsent;
    await gate.ensureLoaded();
    const consented = consentedCandidates(gate, candidates);
    if (consented.length === 0) {
      // Same outcome the v2 adapter produced for a denied resolve: no request.
      throw catalogError('CONSENT_REQUIRED', `no addon consented to stream ${book.id}`);
    }

    const torrentGate = this.options.torrentConsent;
    await torrentGate?.ensureLoaded();
    const settled = await Promise.allSettled(
      consented.map((addon) =>
        this.options.clientFor(addon.id).getStreams([addon], { id: book.id, force: true }),
      ),
    );
    const failures: AddonFailure[] = [];
    const streams: StreamItem[] = [];
    let skipped = 0;
    settled.forEach((outcome, index) => {
      const addon = consented[index] as AddonDescriptor;
      if (outcome.status === 'rejected') {
        failures.push({ addonId: addon.id, reason: 'payload' });
        this.reportHealth(addon.id, false, addonFailureReasonCode('payload'));
        return;
      }
      failures.push(...outcome.value.failures);
      const failure = outcome.value.failures.find((entry) => entry.addonId === addon.id);
      if (failure !== undefined) {
        this.reportHealth(addon.id, false, addonFailureReasonCode(failure.reason));
      } else {
        this.reportHealth(addon.id, true, null);
      }
      skipped += outcome.value.skipped;
      streams.push(...outcome.value.items);
    });
    this.reportFailures(failures);

    // Torrents are gated per addon before cross-addon dedupe, so a hidden
    // addon never contributes fields, trackers or a contributor entry.
    const visibleStreams = visibleStreamOptions(streams, {
      torrentMasterEnabled: torrentMasterSwitchOf(this.options.torrentMasterEnabled),
      hasTorrentConsent: (addonId) => torrentGate?.hasTorrentConsent(addonId) === true,
    });
    // `dedupeStreams` re-orders the union by the product rule and collapses
    // torrents by infoHash across addons, keeping contributors.
    const ordered = uniqueByUrl(dedupeStreams(visibleStreams));
    if (ordered.length === 0 && (failures.length > 0 || skipped > 0)) {
      throw catalogError(
        accessFailureCode(failures),
        `stream unavailable: ${failures.length} failed, ${skipped} skipped`,
      );
    }
    const directStreams = ordered.filter(isBookStream);
    const owned = await this.ownedByLocalCatalog(book.id);
    const downloadable = directStreams.find((stream) => stream.source === 'download');
    const canDownloadInApp = downloadable !== undefined && !owned;
    const torrentOptions = ordered.filter(isTorrentStream).map(toTorrentOption);

    return {
      canDownloadInApp,
      downloadUrl: canDownloadInApp && downloadable !== undefined ? downloadable.url : null,
      owned,
      options: directStreams.map((stream) => toStreamOption(stream, owned)),
      ...(torrentOptions.length > 0 ? { torrentOptions } : {}),
    };
  }

  /** Local catalog match on the provenance item id; a failed lookup owns nothing. */
  private async ownedByLocalCatalog(sourceItemId: string): Promise<boolean> {
    const lookup = this.options.isOwned;
    if (lookup === undefined) return false;
    try {
      return await lookup(sourceItemId);
    } catch {
      return false;
    }
  }

  /** The notice sink must never fail an operation that already has results. */
  private reportFailures(failures: readonly AddonFailure[]): void {
    if (failures.length === 0) return;
    try {
      this.options.onFailure?.(failures);
    } catch {
      // Swallowed on purpose: a broken notice sink is not a broken resolve.
    }
  }
  /** Local health sink: never allowed to fail the catalog operation. */
  private reportHealth(addonId: string, ok: boolean, errorCode: string | null): void {
    try {
      this.options.onAddonHealth?.(addonId, ok, errorCode);
    } catch {
      // Swallowed on purpose: health bookkeeping is best-effort.
    }
  }

  resolveDownloadUrl(formats: Record<string, string>, preferEpub: boolean): string {
    return resolveDownloadUrl(formats, preferEpub);
  }

  private enabledAddons(): AddonDescriptor[] {
    return (this.addons ?? []).filter((addon) => addon.enabled);
  }

  /** Enabled addons that declare the catalog resource for `book`. */
  private catalogCandidates(): AddonDescriptor[] {
    return selectAddons(this.enabledAddons(), { resource: 'catalog', type: TYPE_BOOK });
  }

  private async fanOut(
    candidates: AddonDescriptor[],
    query: string,
    page: number,
  ): Promise<PagedResult> {
    const outcomes = await Promise.all(
      candidates.map((addon) => this.searchAddon(addon, query, page)),
    );

    const failures = new Map<string, AddonFailure>();
    const results: CatalogBook[] = [];
    const seenIds = new Set<string>();
    let truncated = false;

    for (const outcome of outcomes) {
      if (outcome.failure !== undefined) failures.set(outcome.failure.addonId, outcome.failure);
      if (outcome.contacted) {
        if (outcome.failure !== undefined) {
          this.reportHealth(outcome.addonId, false, addonFailureReasonCode(outcome.failure.reason));
        } else {
          this.reportHealth(outcome.addonId, true, null);
        }
      }
      for (const book of outcome.books) {
        if (seenIds.has(book.id)) continue;
        seenIds.add(book.id);
        if (results.length >= MAX_PAGE_SIZE) {
          truncated = true;
          continue;
        }
        results.push(book);
      }
    }

    if (failures.size > 0) {
      try {
        this.options.onFailure?.([...failures.values()]);
      } catch {
        // A notice sink must never fail a search that already has results.
      }
    }

    return {
      results,
      nexoPage: truncated ? page + 1 : null,
      totalCount: results.length,
    };
  }

  /**
   * One addon, every book catalog it declares. `search` is always sent;
   * `skip` only past the first page, and the package drops any argument the
   * catalog did not declare.
   */
  private async searchAddon(
    addon: AddonDescriptor,
    query: string,
    page: number,
  ): Promise<AddonSearchOutcome> {
    const catalogs = addon.manifest.catalogs;
    if (catalogs.length === 0) {
      return { addonId: addon.id, books: [], contacted: false };
    }

    const client = this.options.clientFor(addon.id);
    const extra: Record<string, string | number> =
      page > 1 ? { search: query, skip: (page - 1) * MAX_PAGE_SIZE } : { search: query };
    const provider = addonSource(addon.id);
    const settled = await Promise.allSettled(
      catalogs.map((catalog) => client.searchCatalog([addon], { catalogId: catalog.id, extra })),
    );

    const books: CatalogBook[] = [];
    let failure: AddonFailure | undefined;
    for (const outcome of settled) {
      if (outcome.status === 'rejected') {
        failure ??= { addonId: addon.id, reason: 'payload' };
        continue;
      }
      failure ??= outcome.value.failures[0];
      for (const item of outcome.value.items) books.push(toCatalogBook(item, provider));
    }
    return { addonId: addon.id, books, failure, contacted: true };
  }
}
