/**
 * AddonConsent — per-addon, per-scope network-consent model (slice 8, Domain C).
 *
 * Fail-closed contract (mirrors Android `AddonConsentStore` + the 0018 table):
 * consent is per addon (never global), absent means denied (including newly
 * installed addons), and no consent implies ZERO network/transport I/O from the
 * addon access resolve (a `CONSENT_REQUIRED` outcome).
 *
 * Three scopes, deliberately disjoint:
 *
 * - `stream` gates the `stream` resource, the only one that can point at an
 *   arbitrary third-party file. `AddonCatalogProvider.resolveAddonAccess` and
 *   the v3 fan-out resolve both check this gate BEFORE building or sending a
 *   request.
 * - `library_meta` gates asking a metadata addon about a book the reader
 *   ALREADY OWNS. The request itself is a plain `meta` read, but the payload is
 *   the reader's library, so it is a disclosure the reader makes explicitly.
 *   `stream` consent never implies it, and installing a collection never grants
 *   it: only the per-addon toggle does.
 * - `torrent` gates offering torrent delivery options through the local
 *   torrent client. It defaults off, is never implied by `stream` or
 *   `library_meta`, and additionally requires the global torrent master switch
 *   (T9). Withdrawing it hides the addon's torrent options and invokes the
 *   withdrawal hook (`torrentTransfers.ts`) so NEXO-started torrents for that
 *   addon are paused or stopped.
 *
 * Grants and withdrawals persist durably, so they survive a restart; uninstall
 * clears every scope (`forget`), so a reinstall starts denied and can never
 * inherit consent.
 *
 * Consumers never touch the backend: they depend on the `AddonConsentStore`
 * async persistence port and the sync gates. Production wires
 * `TauriAddonConsentStore` through the `addonConsent` singleton; tests inject
 * `InMemoryAddonConsentStore`.
 */
import { invoke } from '@tauri-apps/api/core';
import { stopAddonTorrents, type TorrentWithdrawalHook } from './torrentTransfers';

export type { TorrentWithdrawalHook };

import { enqueueAddonAfterConsent } from './AddonSyncQueue';

/**
 * `stream` is the original slice-8 grant; `library_meta` is the metadata-addon
 * disclosure added with library enrichment; `torrent` is the torrent-delivery
 * consent added with the torrent feature. Stored as separate rows.
 */
export type AddonConsentScope = 'stream' | 'library_meta' | 'torrent';

/** Async persistence port: the durable consent snapshot (swappable backend). */
export interface AddonConsentStore {
  list(): Promise<{ addonId: string; granted: boolean; scope?: AddonConsentScope }[]>;
  /** `stream` when no scope is given, so existing callers keep their meaning. */
  set(addonId: string, granted: boolean, scope?: AddonConsentScope): Promise<void>;
}

/** Sync, fail-closed gate for providers: unknown / unhydrated ⇒ `false`. */
export interface AddonConsentGate {
  ensureLoaded(): Promise<void>;
  hasConsent(addonId: string): boolean;
}

/** Sync, fail-closed gate for library enrichment (the `library_meta` scope). */
export interface LibraryMetaConsentGate {
  ensureLoaded(): Promise<void>;
  hasLibraryMetaConsent(addonId: string): boolean;
}

/** Sync, fail-closed gate for torrent delivery (the `torrent` scope). */
export interface TorrentConsentGate {
  ensureLoaded(): Promise<void>;
  hasTorrentConsent(addonId: string): boolean;
}

/**
 * The candidates whose addon id holds a grant, in candidate order. Fail-closed
 * by construction: an unknown addon and an unhydrated snapshot both answer
 * "no". Callers must `ensureLoaded()` first and send no request for an addon
 * this drops.
 */
export function consentedCandidates<T extends { id: string }>(
  gate: AddonConsentGate,
  candidates: readonly T[],
): T[] {
  return candidates.filter((candidate) => gate.hasConsent(candidate.id));
}

/** Scope-qualified row key for a store that keeps one flat namespace. */
const SCOPE_KEY_SUFFIX = {
  library_meta: '#library_meta',
  torrent: '#torrent',
} as const;

function storeKey(addonId: string, scope: AddonConsentScope): string {
  return scope === 'stream' ? addonId : `${addonId}${SCOPE_KEY_SUFFIX[scope]}`;
}

function parseStoreKey(key: string): { addonId: string; scope: AddonConsentScope } {
  for (const scope of ['library_meta', 'torrent'] as const) {
    const suffix = SCOPE_KEY_SUFFIX[scope];
    if (key.endsWith(suffix)) {
      return { addonId: key.slice(0, -suffix.length), scope };
    }
  }
  return { addonId: key, scope: 'stream' };
}

/** Process-local store: one grant per addon id and scope (tests / fallback). */
export class InMemoryAddonConsentStore implements AddonConsentStore {
  private readonly grantedKeys = new Set<string>();

  async list(): Promise<{ addonId: string; granted: boolean; scope: AddonConsentScope }[]> {
    return [...this.grantedKeys].map((key) => ({ ...parseStoreKey(key), granted: true }));
  }

  async set(addonId: string, granted: boolean, scope: AddonConsentScope = 'stream'): Promise<void> {
    const key = storeKey(addonId, scope);
    if (granted) this.grantedKeys.add(key);
    else this.grantedKeys.delete(key);
  }
}

/**
 * Durable store over the Rust `listAddonConsents` / `setAddonConsent` commands
 * (migration 0018). Withdrawal keeps the row with `granted = 0`, so the denial
 * itself survives a restart.
 *
 * The `library_meta` and `torrent` scopes ride the same table under
 * scope-qualified keys because the table has one boolean column per addon id
 * and 0018 is shipped: adding a scope column would be a schema migration for a
 * consent marker. The uninstall path calls `forget`, which clears every scope,
 * so the 0018 invariant ("a reinstall starts denied") still holds.
 */
export class TauriAddonConsentStore implements AddonConsentStore {
  async list(): Promise<{ addonId: string; granted: boolean; scope: AddonConsentScope }[]> {
    const rows = await invoke<{ addonId: string; granted: boolean }[]>('listAddonConsents');
    return rows.map((row) => ({ ...parseStoreKey(row.addonId), granted: row.granted }));
  }

  async set(addonId: string, granted: boolean, scope: AddonConsentScope = 'stream'): Promise<void> {
    await invoke('setAddonConsent', { id: storeKey(addonId, scope), granted });
  }
}

export class AddonConsentService
  implements AddonConsentGate, LibraryMetaConsentGate, TorrentConsentGate
{
  private stream: Map<string, boolean> | null = null;
  private libraryMeta: Map<string, boolean> | null = null;
  private torrent: Map<string, boolean> | null = null;
  private loading: Promise<void> | null = null;

  constructor(
    private readonly store: AddonConsentStore = new InMemoryAddonConsentStore(),
    private readonly onChanged?: (
      addonId: string,
      stream: boolean,
      libraryMeta: boolean,
    ) => Promise<void>,
    private readonly onTorrentRevoked?: TorrentWithdrawalHook,
  ) {}

  /** Re-read the durable snapshot after a remote pull rewrote consent rows. */
  async reload(): Promise<void> {
    this.loading = null;
    this.stream = null;
    this.libraryMeta = null;
    this.torrent = null;
    await this.ensureLoaded();
  }

  private async notifyChanged(addonId: string): Promise<void> {
    if (!this.onChanged) return;
    try {
      await this.onChanged(
        addonId,
        this.stream?.get(addonId) ?? false,
        this.libraryMeta?.get(addonId) ?? false,
      );
    } catch {
      // Sync queue failures must never fail the local consent mutation.
    }
  }

  /**
   * Load the durable snapshot once (memoized: concurrent callers share the
   * single in-flight read, later calls are a no-op). Until it resolves every
   * gate stays fail-closed (`false`).
   */
  ensureLoaded(): Promise<void> {
    this.loading ??= this.store
      .list()
      .then((rows) => {
        const stream = new Map<string, boolean>();
        const libraryMeta = new Map<string, boolean>();
        const torrent = new Map<string, boolean>();
        for (const row of rows) {
          if (row.scope === 'library_meta') libraryMeta.set(row.addonId, row.granted);
          else if (row.scope === 'torrent') torrent.set(row.addonId, row.granted);
          else stream.set(row.addonId, row.granted);
        }
        this.stream = stream;
        this.libraryMeta = libraryMeta;
        this.torrent = torrent;
      })
      .finally(() => {
        // Keep `loading` resolved (not null) so the snapshot is read once;
        // a rejected load leaves every gate fail-closed, never half-hydrated.
        this.stream ??= new Map();
        this.libraryMeta ??= new Map();
        this.torrent ??= new Map();
      });
    return this.loading;
  }

  /** Sync read over the snapshot: unknown / unhydrated ⇒ `false`. */
  hasConsent(addonId: string): boolean {
    return this.stream?.get(addonId) ?? false;
  }

  /**
   * The `library_meta` grant: true only when the reader turned it on for THIS
   * addon. A `stream` grant lives in a different map and can never answer here.
   */
  hasLibraryMetaConsent(addonId: string): boolean {
    return this.libraryMeta?.get(addonId) ?? false;
  }

  /**
   * The `torrent` grant: true only when the reader turned it on for THIS
   * addon. Neither `stream` nor `library_meta` can answer here.
   */
  hasTorrentConsent(addonId: string): boolean {
    return this.torrent?.get(addonId) ?? false;
  }

  /** Grant durably: snapshot + store, so the grant survives a restart. */
  async grant(addonId: string): Promise<void> {
    await this.ensureLoaded();
    await this.store.set(addonId, true);
    this.stream?.set(addonId, true);
    await this.notifyChanged(addonId);
  }

  /** Withdraw durably: snapshot + store, re-blocking immediately. */
  async revoke(addonId: string): Promise<void> {
    await this.ensureLoaded();
    await this.store.set(addonId, false);
    this.stream?.set(addonId, false);
    await this.notifyChanged(addonId);
  }

  /** Grant the library-metadata disclosure. Never implied by `grant`. */
  async grantLibraryMeta(addonId: string): Promise<void> {
    await this.ensureLoaded();
    await this.store.set(addonId, true, 'library_meta');
    this.libraryMeta?.set(addonId, true);
    await this.notifyChanged(addonId);
  }

  /** Withdraw the library-metadata disclosure; the `stream` grant is untouched. */
  async revokeLibraryMeta(addonId: string): Promise<void> {
    await this.ensureLoaded();
    await this.store.set(addonId, false, 'library_meta');
    this.libraryMeta?.set(addonId, false);
    await this.notifyChanged(addonId);
  }

  /** Grant torrent delivery options. Never implied by `stream`/`library_meta`. */
  async grantTorrent(addonId: string): Promise<void> {
    await this.ensureLoaded();
    await this.store.set(addonId, true, 'torrent');
    this.torrent?.set(addonId, true);
  }

  /**
   * Withdraw torrent delivery options. Persists the denial, hides the addon's
   * torrent options on the next resolve, and invokes the withdrawal hook so
   * NEXO-started transfers for this addon are paused or stopped. A hook failure
   * never restores consent or fails the withdrawal.
   */
  async revokeTorrent(addonId: string): Promise<void> {
    await this.ensureLoaded();
    await this.store.set(addonId, false, 'torrent');
    this.torrent?.set(addonId, false);
    await this.notifyTorrentRevoked(addonId);
  }

  private async notifyTorrentRevoked(addonId: string): Promise<void> {
    try {
      await this.onTorrentRevoked?.(addonId);
    } catch {
      // The consent withdrawal already persisted; a broken hook must not undo it.
    }
  }

  /**
   * Drop every grant this addon holds. Uninstall calls it so a reinstall can
   * never inherit any scope, and any NEXO-started torrents for the addon stop.
   */
  async forget(addonId: string): Promise<void> {
    await this.revoke(addonId);
    await this.revokeLibraryMeta(addonId);
    await this.revokeTorrent(addonId);
  }
}

/** Production singleton: durable Tauri store, shared by every consumer. */
export const addonConsent: AddonConsentService = new AddonConsentService(
  new TauriAddonConsentStore(),
  (addonId, stream, libraryMeta) => enqueueAddonAfterConsent(addonId, stream, libraryMeta),
  stopAddonTorrents,
);
