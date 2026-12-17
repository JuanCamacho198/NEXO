/**
 * AddonRegistry — install-by-URL service over the desktop registry store.
 *
 * `manifest_json` keeps whatever the addon served (v2 or v3) and every read
 * goes through the protocol package's `loadManifest`, so a stored v2 row is
 * adapted to `AddonManifestV3` in memory. No SQL migration and no Rust change:
 * the column format never moves.
 *
 * `install(url)`: HTTPS check → platform fetch → `loadManifest` (size cap +
 * content type + shape) → addonId → UPSERT preserving enabled. enable/disable/
 * uninstall mutate rows; the composite's existence-check cache guard (design
 * A1) keeps uninstalled or disabled addon sources from ever serving cached
 * entries.
 *
 * Addon resources never reach the webview: `createAddonResourceTransport`
 * adapts the Rust `fetchAddonResource` command to the protocol package's
 * `ResourceTransport`, adding the per-host concurrency budget and the request
 * deadline the package delegates to each platform.
 */
import { invoke } from '@tauri-apps/api/core';

import { describeError, errorFields } from '$lib/shared/utils/describeError';
import { addonIdFromUrl } from './addonId';
import { addonConsent } from './AddonConsent';
import { enqueueAddonEvent, type AddonSyncEvent } from './AddonSyncQueue';
import {
  AddonFetchError,
  AddonFetchErrorCode,
  assertHttpsInstallUrl,
  type AddonManifest,
} from '@nexo/manifest-validator';
import {
  TtlCache,
  createAddonClient,
  loadManifest,
  resolveConfigureUrl,
  type AddonClient,
  type AddonDescriptor,
  type AddonManifestV3,
  type ResourceTransport,
} from '@nexo/addon-protocol';
import { deriveAddonHealth, type AddonHealth } from './addonHealth';
import {
  ADDON_REFRESH_ERROR_MANIFEST_ID_CHANGED,
  MANIFEST_REFRESH_CONCURRENCY,
  isManifestRefreshDue,
  refreshErrorCode,
  runWithConcurrency,
  type AddonRefreshOptions,
  type AddonRefreshSummary,
} from './addonRefresh';
import {
  AddonResponseCache,
  cachePolicyForBody,
  defaultAddonResponseTtlMs,
  type CachedAddonResponse,
} from './addonResponseCache';

/** Closed set of built-in source names addon manifests must not claim. */
const BUILTIN_SOURCE_NAMES = new Set(['gutendex', 'openlibrary']);

/** The stored column is JSON; the parser reloads the row under this type. */
const STORED_MANIFEST_CONTENT_TYPE = 'application/json';

/** Protocol deadline per addon request (the transport owns cancellation). */
export const DEFAULT_ADDON_TIMEOUT_MS = 8_000;

/** "Max 3 concurrent requests per host" — owned here, where the sockets live. */
export const MAX_CONCURRENT_PER_HOST = 3;

export { AddonFetchErrorCode, AddonFetchError };
export type { AddonManifest };

/**
 * A manifest that declares `behaviorHints.configurationRequired` cannot be
 * installed directly; the user must visit its configure page first and return
 * through the configured manifest URL. Carries the resolved configure URL so
 * the UI can offer the external action without re-fetching the manifest.
 */
export class AddonConfigurationRequiredError extends AddonFetchError {
  readonly configureUrl: string;

  constructor(configureUrl: string) {
    super(AddonFetchErrorCode.CONFIGURATION_REQUIRED, 'addon requires configuration');
    this.name = 'AddonConfigurationRequiredError';
    this.configureUrl = configureUrl;
  }
}

function assertInstallable(manifest: AddonManifestV3, installUrl: string): void {
  if (manifest.behaviorHints?.configurationRequired === true) {
    throw new AddonConfigurationRequiredError(
      resolveConfigureUrl(installUrl, manifest.nexo?.configure),
    );
  }
}
function isReservedAddonId(id: string): boolean {
  return BUILTIN_SOURCE_NAMES.has(id) || id.includes(':') || id.startsWith('builtin');
}

/**
 * A registry entry. `manifest` is the parsed v3 view of `manifestJson`:
 * `loadManifest` adapts a stored v2 row on read, so nothing rewrites the column.
 * The v2 member of the union only exists for callers that hand-build a row from
 * a v2 manifest; every row the registry itself produces is v3.
 */
export interface InstalledAddonRow {
  id: string;
  url: string;
  manifest: AddonManifestV3 | AddonManifest;
  enabled: boolean;
  addedAt: number;
  position: number;
  updatedAt: number;
  /** Local-only manifest-reflection metadata (never synced). */
  manifestEtag?: string | null;
  manifestCheckedAt?: number;
  /** Local-only health, derived from lastOkAt/lastErrorAt. */
  health?: AddonHealth;
  lastErrorCode?: string | null;
  lastErrorAt?: number;
  lastOkAt?: number;
}

/** Raw persistence row; mirrors Rust `InstalledAddonDto` / Room `AddonEntity`. */
export interface RegistryStoreRow {
  id: string;
  url: string;
  manifestJson: string;
  enabled: boolean;
  addedAt: number;
  position: number;
  updatedAt: number;
  /** Local-only columns (0037 on desktop); optional so older fakes still compile. */
  manifestEtag?: string | null;
  manifestCheckedAt?: number;
  lastErrorCode?: string | null;
  lastErrorAt?: number;
  lastOkAt?: number;
  health?: AddonHealth | string;
}

export interface AddonRegistryStore {
  listInstalled(): Promise<RegistryStoreRow[]>;
  upsert(row: RegistryStoreRow): Promise<void>;
  setEnabled(id: string, enabled: boolean, updatedAt: number): Promise<void>;
  uninstall(id: string): Promise<void>;
  setPositions?(orderedIds: string[], updatedAt: number): Promise<RegistryStoreRow[]>;
  /** 304 / unchanged manifest check: update checked_at + last_ok_at (+ etag). */
  markManifestChecked?(id: string, etag: string | null, checkedAt: number): Promise<void>;
  /** 2xx changed manifest: replace manifest + etag + timestamps + updated_at. */
  applyManifestRefresh?(
    id: string,
    manifestJson: string,
    etag: string | null,
    checkedAt: number,
    updatedAt: number,
  ): Promise<void>;
  /** Local-only health transition. */
  recordHealth?(id: string, ok: boolean, errorCode: string | null, at: number): Promise<void>;
}

/** Default store: the thin Rust CRUD commands (desktop only). */
class TauriAddonRegistryStore implements AddonRegistryStore {
  async listInstalled(): Promise<RegistryStoreRow[]> {
    return invoke<RegistryStoreRow[]>('listInstalledAddons');
  }

  async upsert(row: RegistryStoreRow): Promise<void> {
    await invoke('upsertInstalledAddon', { addon: row });
  }

  async setEnabled(id: string, enabled: boolean, updatedAt: number): Promise<void> {
    await invoke('setAddonEnabled', { id, enabled, updatedAt });
  }

  async uninstall(id: string): Promise<void> {
    await invoke('deleteInstalledAddon', { id });
  }

  async setPositions(orderedIds: string[], updatedAt: number): Promise<RegistryStoreRow[]> {
    return invoke<RegistryStoreRow[]>('setAddonPositions', { orderedIds, updatedAt });
  }
  async markManifestChecked(id: string, etag: string | null, checkedAt: number): Promise<void> {
    await invoke('markAddonChecked', { id, etag, checkedAt });
  }
  async applyManifestRefresh(
    id: string,
    manifestJson: string,
    etag: string | null,
    checkedAt: number,
    updatedAt: number,
  ): Promise<void> {
    await invoke('applyAddonManifestRefresh', {
      id,
      manifestJson,
      etag,
      checkedAt,
      updatedAt,
    });
  }
  async recordHealth(id: string, ok: boolean, errorCode: string | null, at: number): Promise<void> {
    await invoke('recordAddonHealth', { id, ok, errorCode, at });
  }
}

export interface AddonFetchResult {
  status: number;
  contentType: string | null;
  body: Uint8Array;
  /** Response ETag header, verbatim (including quotes) when the server sent one. */
  etag?: string | null;
}

export interface AddonFetchOptions {
  ifNoneMatch?: string | null;
}

/** Platform network layer seam (desktop: the Rust fetchAddonResource command). */
export type AddonTransport = (
  url: string,
  options?: AddonFetchOptions,
) => Promise<AddonFetchResult>;

/**
 * Platform network layer seam (desktop: the Rust fetchAddonResource command
 * - addon hosts are never fetched from the webview). Used by the install
 * flow and AddonCatalogProvider; tests inject fakes via the constructors.
 */
export function defaultAddonTransport(): AddonTransport {
  return async (url, options) => {
    const ifNoneMatch = options?.ifNoneMatch?.trim();
    const args = ifNoneMatch ? { url, ifNoneMatch } : { url };
    const res = await invoke<{
      status: number;
      contentType: string | null;
      body: number[];
      etag?: string | null;
    }>('fetchAddonResource', args);
    return {
      status: res.status,
      contentType: res.contentType,
      body: new Uint8Array(res.body ?? []),
      etag: res.etag ?? null,
    };
  };
}

/**
 * Fetch what an install link points at. The failure code says whose problem it
 * is: `NETWORK` only when the request never got an answer, `INVALID_MANIFEST`
 * when the server answered with something that is not an addon (404, 500…).
 */
export async function fetchInstallDocument(
  transport: AddonTransport,
  url: string,
): Promise<AddonFetchResult> {
  let fetched: AddonFetchResult;
  try {
    fetched = await transport(url);
  } catch (error) {
    if (error instanceof AddonFetchError) throw error;
    const code = Object.values(AddonFetchErrorCode).find(
      (known) => known === errorFields(error)?.code,
    );
    throw code === undefined ? error : new AddonFetchError(code, describeError(error));
  }
  if (fetched.status < 200 || fetched.status >= 300) {
    throw new AddonFetchError(
      AddonFetchErrorCode.INVALID_MANIFEST,
      `addon fetch status ${fetched.status}`,
    );
  }
  return fetched;
}

/**
 * Rejection name the protocol package classifies as `timeout`; the Tauri
 * command has no cancellable socket, so the adapter owns the deadline.
 */
export class AddonTimeoutError extends Error {
  constructor(timeoutMs: number) {
    super(`addon request deadline of ${timeoutMs}ms elapsed`);
    this.name = 'TimeoutError';
  }
}

export interface AddonResourceTransportOptions {
  /** Platform fetch seam; defaults to the Rust command. */
  fetch?: AddonTransport;
  /** Fallback deadline when the caller passes none. */
  timeoutMs?: number;
  maxConcurrentPerHost?: number;
  /** Hint-aware response cache; defaults to one owned by the transport. */
  responseCache?: AddonResponseCache<CachedAddonResponse>;
  /** Clock seam for cache TTL/SWR tests. */
  now?: () => number;
}
/** Marker for transports that already implement hint-aware response caching. */
const HINT_AWARE_TRANSPORT = Symbol('addonHintAwareTransport');
type HintAwareResourceTransport = ResourceTransport & { [HINT_AWARE_TRANSPORT]?: true };
/** Protocol item cache disabled when the response transport already caches. */
class HintAwareBypassCache extends TtlCache {
  override get(_key: string): unknown {
    return undefined;
  }
  override set(_key: string, _value: unknown, _ttlMs: number): void {
    // The response transport owns caching (including cacheMaxAge: 0 bypass).
  }
  override clear(): void {
    // Nothing is ever stored.
  }
}

/** Per-host gate: at most `limit` requests in flight, FIFO beyond that. */
class HostSlots {
  private active = 0;
  private readonly waiting: Array<() => void> = [];

  constructor(private readonly limit: number) {}

  async run<T>(task: () => Promise<T>): Promise<T> {
    while (this.active >= this.limit) {
      await new Promise<void>((resolve) => this.waiting.push(resolve));
    }
    this.active += 1;
    try {
      return await task();
    } finally {
      this.active -= 1;
      this.waiting.shift()?.();
    }
  }
}

function hostOf(url: string): string | null {
  try {
    return new URL(url).host.toLowerCase();
  } catch {
    return null;
  }
}

function withDeadline<T>(promise: Promise<T>, timeoutMs: number): Promise<T> {
  if (!Number.isFinite(timeoutMs) || timeoutMs <= 0) return promise;
  return new Promise<T>((resolve, reject) => {
    const timer = setTimeout(() => reject(new AddonTimeoutError(timeoutMs)), timeoutMs);
    promise.then(
      (value) => {
        clearTimeout(timer);
        resolve(value);
      },
      (error: unknown) => {
        clearTimeout(timer);
        reject(error);
      },
    );
  });
}

/**
 * Bytes → JSON. A decode failure is reported as a `SyntaxError` so the package
 * classifies it as a payload defect rather than a connectivity one.
 */
function decodeJson(body: Uint8Array): unknown {
  let text: string;
  try {
    text = new TextDecoder('utf-8', { fatal: true }).decode(body);
  } catch {
    throw new SyntaxError('addon payload is not valid UTF-8');
  }
  return JSON.parse(text);
}

/**
 * Protocol transport over the platform fetch. Non-2xx responses return their
 * status with no body (the package reports `status`, not a parse error), every
 * request is bounded by its deadline, and each host is capped at
 * `maxConcurrentPerHost` in-flight requests.
 */
export function createAddonResourceTransport(
  options: AddonResourceTransportOptions = {},
): ResourceTransport {
  const fetchResource = options.fetch ?? defaultAddonTransport();
  const defaultTimeoutMs = options.timeoutMs ?? DEFAULT_ADDON_TIMEOUT_MS;
  const limit = Math.max(1, Math.floor(options.maxConcurrentPerHost ?? MAX_CONCURRENT_PER_HOST));
  const cache =
    options.responseCache ?? new AddonResponseCache<CachedAddonResponse>({ now: options.now });
  const hosts = new Map<string, HostSlots>();
  const refreshes = new Set<string>();

  const slotsFor = (host: string): HostSlots => {
    let slots = hosts.get(host);
    if (slots === undefined) {
      slots = new HostSlots(limit);
      hosts.set(host, slots);
    }
    return slots;
  };

  const storeResponse = (url: string, response: CachedAddonResponse): void => {
    if (response.status < 200 || response.status > 299) return;
    const policy = cachePolicyForBody(response.body, defaultAddonResponseTtlMs(url));
    if (policy.ttlMs <= 0) {
      cache.delete(url);
      return;
    }
    cache.set(url, response, policy.ttlMs, policy.staleWindowMs);
  };

  const fetchAndStore = async (url: string, timeoutMs: number): Promise<CachedAddonResponse> => {
    const request = async (): Promise<CachedAddonResponse> => {
      const response = await withDeadline(fetchResource(url), timeoutMs);
      if (response.status < 200 || response.status > 299) {
        return { status: response.status, body: undefined };
      }
      const decoded: CachedAddonResponse = {
        status: response.status,
        body: decodeJson(response.body),
      };
      storeResponse(url, decoded);
      return decoded;
    };
    const host = hostOf(url);
    return host === null ? request() : slotsFor(host).run(request);
  };

  /** One background refresh per stale key; failure keeps the stale entry. */
  const refreshInBackground = (url: string, timeoutMs: number): void => {
    if (refreshes.has(url)) return;
    refreshes.add(url);
    void (async () => {
      try {
        await fetchAndStore(url, timeoutMs);
      } catch {
        // Keep serving the stale entry until the revalidate window ends.
      } finally {
        refreshes.delete(url);
      }
    })();
  };

  const transport: HintAwareResourceTransport = async (url, opts) => {
    const timeoutMs = opts?.timeoutMs ?? defaultTimeoutMs;
    const cached = cache.lookup(url);
    if (cached?.state === 'fresh') return cached.value;
    if (cached?.state === 'stale') {
      refreshInBackground(url, timeoutMs);
      return cached.value;
    }
    return fetchAndStore(url, timeoutMs);
  };
  transport[HINT_AWARE_TRANSPORT] = true;
  return transport;
}

interface ParsedRow {
  row: RegistryStoreRow;
  manifest: AddonManifestV3;
}

function parseStoredManifest(manifestJson: string): AddonManifestV3 | null {
  try {
    return loadManifest(new TextEncoder().encode(manifestJson), STORED_MANIFEST_CONTENT_TYPE);
  } catch {
    // A row this build cannot parse contributes nothing; it is never rewritten.
    return null;
  }
}

function compareRows(left: ParsedRow, right: ParsedRow): number {
  if (left.row.position !== right.row.position) return left.row.position - right.row.position;
  if (left.row.id === right.row.id) return 0;
  return left.row.id < right.row.id ? -1 : 1;
}

export class AddonRegistry {
  private readonly store: AddonRegistryStore;
  private readonly transport: AddonTransport;
  private readonly resourceTransport: ResourceTransport;
  private readonly hintAwareTransport: boolean;
  private readonly now: () => number;
  private readonly listeners = new Set<(version: number) => void>();
  private readonly clients = new Map<string, AddonClient>();
  private readonly healthStates = new Map<string, { ok: boolean; code: string | null }>();
  private refreshInFlight: Promise<AddonRefreshSummary> | null = null;
  private readonly onUninstalled: ((addonId: string) => Promise<void>) | undefined;
  private readonly onMutation: ((event: AddonSyncEvent) => Promise<void>) | undefined;
  private readonly readConsents: (
    addonId: string,
  ) => Promise<{ stream: boolean; libraryMeta: boolean }>;
  private mutationVersion = 0;

  constructor(
    options: {
      store?: AddonRegistryStore;
      transport?: AddonTransport;
      /** Protocol-level transport (timeout + per-host budget already applied). */
      resourceTransport?: ResourceTransport;
      now?: () => number;
      /**
       * Uninstall hook: consent is per addon and outlives the row, so the
       * caller that owns consent clears both scopes here. Omitted ⇒ nothing to
       * clear (tests, one-off registries).
       */
      onUninstalled?: (addonId: string) => Promise<void>;
      /** Sync hook: enqueues the full-row outbox payload after every mutation. */
      onMutation?: (event: AddonSyncEvent) => Promise<void>;
      /** Consent snapshot reader included in pushed addon rows. */
      readConsents?: (addonId: string) => Promise<{ stream: boolean; libraryMeta: boolean }>;
    } = {},
  ) {
    this.store = options.store ?? new TauriAddonRegistryStore();
    this.transport = options.transport ?? defaultAddonTransport();
    const resourceTransport = options.resourceTransport ?? createAddonResourceTransport();
    this.resourceTransport = resourceTransport;
    this.hintAwareTransport =
      (resourceTransport as HintAwareResourceTransport)[HINT_AWARE_TRANSPORT] === true;
    this.now = options.now ?? (() => Date.now());
    this.onUninstalled = options.onUninstalled;
    this.onMutation = options.onMutation;
    this.readConsents =
      options.readConsents ?? (async () => ({ stream: false, libraryMeta: false }));
  }

  async install(url: string): Promise<AddonManifestV3> {
    assertHttpsInstallUrl(url);
    const fetched = await fetchInstallDocument(this.transport, url);
    // Cap, content type and shape are all enforced before anything is stored.
    const manifest = loadManifest(fetched.body, fetched.contentType);
    assertInstallable(manifest, url);
    const raw = new TextDecoder('utf-8').decode(fetched.body);
    return this.persist(url, raw, manifest, {
      etag: fetched.etag ?? null,
      checkedAt: this.now(),
    });
  }

  /** Install with a manifest already fetched + validated (deep-link preview flow). */
  async installManifest(
    url: string,
    manifest: AddonManifestV3 | AddonManifest,
  ): Promise<AddonManifestV3> {
    const json = JSON.stringify(manifest);
    const parsed = loadManifest(new TextEncoder().encode(json), STORED_MANIFEST_CONTENT_TYPE);
    assertInstallable(parsed, url);
    return this.persist(url, json, parsed, { etag: null, checkedAt: this.now() });
  }

  async listInstalled(): Promise<InstalledAddonRow[]> {
    const rows = await this.readRows();
    return rows.map(({ row, manifest }) => ({
      id: row.id,
      url: row.url,
      manifest,
      enabled: row.enabled,
      addedAt: row.addedAt,
      position: row.position,
      updatedAt: row.updatedAt,
      manifestEtag: row.manifestEtag ?? null,
      manifestCheckedAt: row.manifestCheckedAt ?? 0,
      health: deriveAddonHealth(row),
      lastErrorCode: row.lastErrorCode ?? null,
      lastErrorAt: row.lastErrorAt ?? 0,
      lastOkAt: row.lastOkAt ?? 0,
    }));
  }

  /**
   * The rows as protocol descriptors, ordered by priority. The protocol sorts
   * candidates/streams by `addedAt` as its addon tiebreak; desktop passes the
   * local `position` rank there so user priority (position ASC, id ASC) drives
   * catalog fan-out and stream option ordering without changing the package.
   */
  async listDescriptors(): Promise<AddonDescriptor[]> {
    const rows = await this.readRows();
    return rows.map(({ row, manifest }) => ({
      id: row.id,
      installUrl: row.url,
      addedAt: row.position,
      enabled: row.enabled,
      manifest,
    }));
  }

  /**
   * Memoized protocol client per addon: one cache and one circuit breaker per
   * addon, so a dead addon never cools a healthy one.
   */
  addonClient(addonId: string): AddonClient {
    let client = this.clients.get(addonId);
    if (client === undefined) {
      client = createAddonClient({
        transport: this.resourceTransport,
        // The desktop response transport applies cache hints and SWR; the
        // package's item cache would otherwise hide cacheMaxAge: 0.
        ...(this.hintAwareTransport ? { cache: new HintAwareBypassCache() } : {}),
      });
      this.clients.set(addonId, client);
    }
    return client;
  }

  /**
   * Refresh installed manifests. Due by the 24h TTL unless `force`; bounded
   * concurrency keeps the network quiet and every failure is isolated: the
   * previously stored manifest stays active and only local health flips.
   * A 2xx with a changed valid manifest replaces the snapshot, bumps
   * updated_at and enqueues the ADDON outbox row; a 304 only records the check.
   */
  async refreshManifests(options: AddonRefreshOptions = {}): Promise<AddonRefreshSummary> {
    if (this.refreshInFlight !== null) return this.refreshInFlight;
    const run = this.performRefresh(options);
    this.refreshInFlight = run;
    try {
      return await run;
    } finally {
      if (this.refreshInFlight === run) this.refreshInFlight = null;
    }
  }

  /** Catalog/meta/stream success sink (local health only, transition-throttled). */
  async markAddonOk(id: string): Promise<void> {
    await this.applyHealth(id, true, null, true, true, this.now());
  }

  /** Catalog/meta/stream failure sink (local health only, transition-throttled). */
  async markAddonError(id: string, code: string): Promise<void> {
    await this.applyHealth(id, false, code, true, true, this.now());
  }

  private async performRefresh(options: AddonRefreshOptions): Promise<AddonRefreshSummary> {
    const force = options.force === true;
    let rows: RegistryStoreRow[];
    try {
      rows = await this.store.listInstalled();
    } catch {
      return { total: 0, attempted: 0, updated: 0, notModified: 0, failed: 0, skipped: 0 };
    }
    if (options.addonId !== undefined) {
      rows = rows.filter((row) => row.id === options.addonId);
    }
    const now = this.now();
    const due = rows.filter(
      (row) =>
        parseStoredManifest(row.manifestJson) !== null &&
        isManifestRefreshDue(row.manifestCheckedAt, now, force),
    );
    const summary: AddonRefreshSummary = {
      total: rows.length,
      attempted: due.length,
      updated: 0,
      notModified: 0,
      failed: 0,
      skipped: rows.length - due.length,
    };
    if (due.length === 0) return summary;
    const outcomes = await runWithConcurrency(
      due,
      MANIFEST_REFRESH_CONCURRENCY,
      async (
        row,
      ): Promise<{ kind: 'updated' | 'notModified' | 'failed'; healthChanged: boolean }> => {
        try {
          return await this.refreshOneManifest(row);
        } catch (error) {
          const healthChanged = await this.applyHealth(
            row.id,
            false,
            refreshErrorCode(error),
            true,
            false,
            this.now(),
          );
          return { kind: 'failed', healthChanged };
        }
      },
    );
    let anyHealthChanged = false;
    for (const outcome of outcomes) {
      if (outcome.kind === 'updated') summary.updated += 1;
      else if (outcome.kind === 'notModified') summary.notModified += 1;
      else summary.failed += 1;
      if (outcome.healthChanged) anyHealthChanged = true;
    }
    if (summary.updated > 0 || anyHealthChanged) this.notifyChanged();
    return summary;
  }

  private async refreshOneManifest(
    row: RegistryStoreRow,
  ): Promise<{ kind: 'updated' | 'notModified' | 'failed'; healthChanged: boolean }> {
    const existing = parseStoredManifest(row.manifestJson);
    if (existing === null) {
      const healthChanged = await this.applyHealth(
        row.id,
        false,
        AddonFetchErrorCode.INVALID_MANIFEST,
        true,
        false,
        this.now(),
      );
      return { kind: 'failed', healthChanged };
    }
    let fetched: AddonFetchResult;
    try {
      const etag = row.manifestEtag?.trim() || null;
      fetched = await withDeadline(
        this.transport(row.url, etag ? { ifNoneMatch: etag } : undefined),
        DEFAULT_ADDON_TIMEOUT_MS,
      );
    } catch (error) {
      const healthChanged = await this.applyHealth(
        row.id,
        false,
        refreshErrorCode(error),
        true,
        false,
        this.now(),
      );
      return { kind: 'failed', healthChanged };
    }
    const checkedAt = this.now();
    if (fetched.status === 304) {
      await this.store.markManifestChecked?.(row.id, fetched.etag ?? null, checkedAt);
      const healthChanged = await this.applyHealth(row.id, true, null, false, false, checkedAt);
      return { kind: 'notModified', healthChanged };
    }
    if (fetched.status < 200 || fetched.status >= 300) {
      const healthChanged = await this.applyHealth(
        row.id,
        false,
        `HTTP_${fetched.status}`,
        true,
        false,
        checkedAt,
      );
      return { kind: 'failed', healthChanged };
    }
    let manifest: AddonManifestV3;
    try {
      manifest = loadManifest(fetched.body, fetched.contentType);
    } catch (error) {
      const code =
        error instanceof AddonFetchError ? error.code : AddonFetchErrorCode.INVALID_MANIFEST;
      const healthChanged = await this.applyHealth(row.id, false, code, true, false, checkedAt);
      return { kind: 'failed', healthChanged };
    }
    if (isReservedAddonId(manifest.id) || manifest.id !== existing.id) {
      const code =
        manifest.id !== existing.id
          ? ADDON_REFRESH_ERROR_MANIFEST_ID_CHANGED
          : AddonFetchErrorCode.INVALID_MANIFEST;
      const healthChanged = await this.applyHealth(row.id, false, code, true, false, checkedAt);
      return { kind: 'failed', healthChanged };
    }
    const rawJson = new TextDecoder('utf-8').decode(fetched.body);
    if (rawJson === row.manifestJson) {
      await this.store.markManifestChecked?.(row.id, fetched.etag ?? null, checkedAt);
      const healthChanged = await this.applyHealth(row.id, true, null, false, false, checkedAt);
      return { kind: 'notModified', healthChanged };
    }
    const updatedAt = checkedAt;
    if (this.store.applyManifestRefresh) {
      await this.store.applyManifestRefresh(
        row.id,
        rawJson,
        fetched.etag ?? null,
        checkedAt,
        updatedAt,
      );
    } else {
      await this.store.upsert({
        ...row,
        manifestJson: rawJson,
        updatedAt,
        manifestEtag: fetched.etag ?? null,
        manifestCheckedAt: checkedAt,
        lastOkAt: checkedAt,
      });
    }
    this.clients.delete(row.id);
    await this.emitMutation({
      addonId: row.id,
      url: row.url,
      manifestJson: rawJson,
      enabled: row.enabled,
      position: row.position,
      updatedAt,
      deletedAt: null,
    });
    const healthChanged = await this.applyHealth(row.id, true, null, false, false, checkedAt);
    return { kind: 'updated', healthChanged };
  }

  private async applyHealth(
    id: string,
    ok: boolean,
    code: string | null,
    writeStore: boolean,
    notify: boolean,
    at: number,
  ): Promise<boolean> {
    const nextCode = ok ? null : code;
    const previous = this.healthStates.get(id);
    if (previous !== undefined && previous.ok === ok && previous.code === nextCode) {
      return false;
    }
    this.healthStates.set(id, { ok, code: nextCode });
    if (writeStore) {
      try {
        await this.store.recordHealth?.(id, ok, nextCode, at);
      } catch {
        // Health is best-effort local bookkeeping; it never fails a request.
      }
    }
    if (notify) this.notifyChanged();
    return true;
  }

  async setEnabled(id: string, enabled: boolean): Promise<void> {
    const existing = (await this.store.listInstalled()).find((row) => row.id === id);
    const updatedAt = this.now();
    try {
      await this.store.setEnabled(id, enabled, updatedAt);
      if (existing) {
        await this.emitMutation({
          addonId: existing.id,
          url: existing.url,
          manifestJson: existing.manifestJson,
          enabled,
          position: existing.position,
          updatedAt,
          deletedAt: null,
        });
      }
    } finally {
      this.notifyChanged();
    }
  }

  async uninstall(id: string): Promise<void> {
    const existing = (await this.store.listInstalled()).find((row) => row.id === id);
    const consent = existing ? await this.readConsents(id) : null;
    const updatedAt = this.now();
    try {
      await this.store.uninstall(id);
    } finally {
      this.clients.delete(id);
      this.healthStates.delete(id);
      // Consent is per addon and survives the row unless it is cleared here,
      // so a reinstall would inherit a grant. Both scopes go.
      try {
        await this.onUninstalled?.(id);
      } catch {
        // A consent-clearing failure must not report the uninstall as failed.
      }
      if (existing) {
        await this.emitMutation({
          addonId: existing.id,
          url: existing.url,
          manifestJson: existing.manifestJson,
          enabled: existing.enabled,
          position: existing.position,
          updatedAt,
          deletedAt: updatedAt,
          streamConsent: consent?.stream ?? false,
          libraryMetaConsent: consent?.libraryMeta ?? false,
        });
      }
      this.notifyChanged();
    }
  }

  /** Move an installed addon one slot up or down in the priority list. */
  async reorderAddon(id: string, direction: 'up' | 'down'): Promise<void> {
    const orderedIds = (await this.store.listInstalled())
      .slice()
      .sort((left, right) => {
        if (left.position !== right.position) return left.position - right.position;
        if (left.id === right.id) return 0;
        return left.id < right.id ? -1 : 1;
      })
      .map((row) => row.id);
    const index = orderedIds.indexOf(id);
    if (index < 0) return;
    const target = direction === 'up' ? index - 1 : index + 1;
    if (target < 0 || target >= orderedIds.length) return;
    const next = orderedIds.slice();
    [next[index], next[target]] = [next[target], next[index]];
    await this.setAddonPositions(next);
  }

  /** Persist a complete priority ordering and push the affected rows. */
  async setAddonPositions(orderedIds: string[]): Promise<void> {
    if (!this.store.setPositions) return;
    const updatedAt = this.now();
    const affected = await this.store.setPositions(orderedIds, updatedAt);
    for (const row of affected) {
      await this.emitMutation({
        addonId: row.id,
        url: row.url,
        manifestJson: row.manifestJson,
        enabled: row.enabled,
        position: row.position,
        updatedAt: row.updatedAt > 0 ? row.updatedAt : updatedAt,
        deletedAt: null,
      });
    }
    if (affected.length > 0) this.notifyChanged();
  }

  /** Pull applied remote rows outside the registry: rebuild clients + listeners. */
  notifyExternalChange(): void {
    this.clients.clear();
    this.healthStates.clear();
    this.notifyChanged();
  }

  /**
   * Live-composite hook: fires after every registry mutation (install,
   * enable/disable, uninstall) with a monotonically increasing version.
   * Returns an unsubscribe function.
   */
  onChanged(listener: (version: number) => void): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  private async persist(
    url: string,
    manifestJson: string,
    manifest: AddonManifestV3,
    fetchMeta: { etag: string | null; checkedAt: number } = { etag: null, checkedAt: 0 },
  ): Promise<AddonManifestV3> {
    if (isReservedAddonId(manifest.id)) {
      throw new AddonFetchError(
        AddonFetchErrorCode.INVALID_MANIFEST,
        `addon id must not collide with built-in source ids: ${manifest.id}`,
      );
    }
    const addonId = await addonIdFromUrl(url);
    const installed = await this.store.listInstalled();
    const existing = installed.find((row) => row.id === addonId);
    const now = this.now();
    const nextPosition =
      installed.length === 0 ? 0 : Math.max(...installed.map((row) => row.position)) + 1;
    const position = existing ? existing.position : nextPosition;
    const enabled = existing ? existing.enabled : true;
    await this.store.upsert({
      id: addonId,
      url,
      manifestJson,
      enabled,
      addedAt: existing ? existing.addedAt : now,
      position,
      updatedAt: now,
      manifestEtag: fetchMeta.etag,
      manifestCheckedAt: fetchMeta.checkedAt,
      lastOkAt: fetchMeta.checkedAt,
    });
    await this.emitMutation({
      addonId,
      url,
      manifestJson,
      enabled,
      position,
      updatedAt: now,
      deletedAt: null,
    });
    // A reinstalled manifest invalidates that addon's cached pages and breaker.
    this.clients.delete(addonId);
    this.notifyChanged();
    return manifest;
  }

  private async emitMutation(
    event: Omit<AddonSyncEvent, 'streamConsent' | 'libraryMetaConsent'> & {
      streamConsent?: boolean;
      libraryMetaConsent?: boolean;
    },
  ): Promise<void> {
    if (!this.onMutation) return;
    try {
      const consents =
        event.streamConsent !== undefined && event.libraryMetaConsent !== undefined
          ? { stream: event.streamConsent, libraryMeta: event.libraryMetaConsent }
          : await this.readConsents(event.addonId);
      const resolved: AddonSyncEvent = {
        addonId: event.addonId,
        url: event.url,
        manifestJson: event.manifestJson,
        enabled: event.enabled,
        position: event.position,
        updatedAt: event.updatedAt,
        deletedAt: event.deletedAt,
        streamConsent: consents.stream,
        libraryMetaConsent: consents.libraryMeta,
      };
      await this.onMutation(resolved);
    } catch {
      // A sync-queue failure must never fail the local registry mutation.
    }
  }

  private async readRows(): Promise<ParsedRow[]> {
    const rows = await this.store.listInstalled();
    const parsed: ParsedRow[] = [];
    for (const row of rows) {
      const manifest = parseStoredManifest(row.manifestJson);
      if (manifest !== null) parsed.push({ row, manifest });
    }
    return parsed.sort(compareRows);
  }

  private notifyChanged(): void {
    this.mutationVersion += 1;
    for (const listener of [...this.listeners]) {
      try {
        listener(this.mutationVersion);
      } catch {
        // listener failures must never break the mutation flow
      }
    }
  }
}

/** Shared singleton so onChanged listeners stay consistent across consumers */
let sharedRegistry: AddonRegistry | null = null;
export function getAddonRegistry(): AddonRegistry {
  sharedRegistry ??= new AddonRegistry({
    // Uninstall revokes both consent scopes in the same operation, so a
    // reinstall never inherits `stream` OR `library_meta`.
    onUninstalled: (addonId) => addonConsent.forget(addonId),
    onMutation: (event) => enqueueAddonEvent(event),
    readConsents: async (addonId) => {
      await addonConsent.ensureLoaded();
      return {
        stream: addonConsent.hasConsent(addonId),
        libraryMeta: addonConsent.hasLibraryMetaConsent(addonId),
      };
    },
  });
  return sharedRegistry;
}
