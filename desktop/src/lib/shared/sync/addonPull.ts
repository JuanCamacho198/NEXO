/**
 * Per-account addon pull + first-sync reconciliation.
 *
 * Remote `user_addons` rows are applied locally through local LWW
 * (`updated_at` epoch ms): tombstones delete the local row and both consent
 * scopes; live rows must pass the same id/url/v3 manifest checks the install
 * path uses before touching SQLite. Pull application does zero network I/O for
 * the snapshot itself. The pull cursor is the highest server `synced_at`, stored
 * next to the other sync cursors under a per-account localStorage key.
 */
import { invoke as tauriInvoke } from '@tauri-apps/api/core';

import { addonIdFromUrl } from '$lib/shared/services/addons/addonId';
import { addonConsent } from '$lib/shared/services/addons/AddonConsent';
import { enqueueAddonEvent, type AddonOutboxDao } from '$lib/shared/services/addons/AddonSyncQueue';
import { getAddonRegistry } from '$lib/shared/services/addons/AddonRegistry';
import { SupabaseAddonSync, type RemoteAddonRow } from './SupabaseAddonSync';
import { assertHttpsInstallUrl } from '@nexo/manifest-validator';
import { loadManifest } from '@nexo/addon-protocol';

export const ADDON_PULL_OVERLAP_MS = 5000;

const LIBRARY_META_KEY_SUFFIX = '#library_meta';
const BUILTIN_SOURCE_NAMES = new Set(['gutendex', 'openlibrary']);
const STORED_MANIFEST_CONTENT_TYPE = 'application/json';

export function addonCursorKey(userId: string): string {
  return `sync.addonCursor.${userId}`;
}

const addonBackfillKey = (userId: string): string => `sync.addonBackfill.${userId}`;

/** Same overlap rationale as user-state pull: server-time cursor + idempotent merge. */
export function addonPullSince(cursor: string | null): string {
  const ms = cursor ? Date.parse(cursor) : NaN;
  if (Number.isNaN(ms)) return new Date(0).toISOString();
  return new Date(Math.max(0, ms - ADDON_PULL_OVERLAP_MS)).toISOString();
}

export interface LocalAddonDto {
  id: string;
  url: string;
  manifestJson: string;
  enabled: boolean;
  addedAt: number;
  position: number;
  updatedAt: number;
}

type InvokeFn = (command: string, args?: Record<string, unknown>) => Promise<unknown>;

export interface AddonPullDeps {
  sync?: Pick<SupabaseAddonSync, 'fetchChangesSince'>;
  storage?: Pick<Storage, 'getItem' | 'setItem'>;
  invoke?: InvokeFn;
  consent?: { reload(): Promise<void> };
  onApplied?: () => void | Promise<void>;
}

export interface AddonApplyArgs {
  addonId: string;
  url: string;
  manifestJson: string;
  enabled: boolean;
  position: number;
  addedAt: number | null;
  updatedAt: number;
  deleted: boolean;
  streamConsent: boolean;
  libraryMetaConsent: boolean;
}

const wrapInvoke: InvokeFn = (command, args) => tauriInvoke(command, args);

async function validateRemoteRow(row: RemoteAddonRow): Promise<{ manifestJson: string } | null> {
  if (typeof row.url !== 'string' || row.url.length === 0) return null;
  if (row.addonId.length === 0) return null;
  try {
    assertHttpsInstallUrl(row.url);
  } catch {
    return null;
  }
  const computed = await addonIdFromUrl(row.url);
  if (computed !== row.addonId) return null;
  const manifest = row.manifestJson;
  if (manifest === null || typeof manifest !== 'object' || Array.isArray(manifest)) return null;
  const manifestJson = JSON.stringify(manifest);
  try {
    const parsed = loadManifest(
      new TextEncoder().encode(manifestJson),
      STORED_MANIFEST_CONTENT_TYPE,
    );
    if (
      BUILTIN_SOURCE_NAMES.has(parsed.id) ||
      parsed.id.includes(':') ||
      parsed.id.startsWith('builtin')
    ) {
      return null;
    }
  } catch {
    return null;
  }
  return { manifestJson };
}

/**
 * Pull changed addon rows since the stored cursor, validate them and apply the
 * newer ones locally with LWW. Returns the number of rows applied/retired.
 */
export async function pullAddons(userId: string, deps: AddonPullDeps = {}): Promise<number> {
  const sync = deps.sync ?? new SupabaseAddonSync(userId);
  const storage = deps.storage ?? localStorage;
  const invoke = deps.invoke ?? wrapInvoke;
  const cursor = storage.getItem(addonCursorKey(userId));
  const changes = await sync.fetchChangesSince(addonPullSince(cursor));
  if (!changes) return 0;

  const localRows = await invoke('listInstalledAddons');
  const localById = new Map<string, LocalAddonDto>();
  for (const row of (localRows ?? []) as LocalAddonDto[]) localById.set(row.id, row);

  let applied = 0;
  let appliedAny = false;
  for (const row of changes.rows) {
    const remoteMs = Date.parse(row.updatedAt);
    if (!Number.isFinite(remoteMs)) continue;
    const local = localById.get(row.addonId);
    const localMs = local?.updatedAt ?? 0;
    if (remoteMs <= localMs) continue;

    if (row.deletedAt !== null) {
      const changed = await invoke('applyRemoteAddon', {
        addon: {
          addonId: row.addonId,
          url: typeof row.url === 'string' ? row.url : '',
          manifestJson: '{}',
          enabled: false,
          position: 0,
          addedAt: null,
          updatedAt: remoteMs,
          deleted: true,
          streamConsent: false,
          libraryMetaConsent: false,
        },
      });
      localById.delete(row.addonId);
      if (changed) {
        applied += 1;
        appliedAny = true;
      }
      continue;
    }

    const validated = await validateRemoteRow(row);
    if (validated === null) continue;
    const changed = await invoke('applyRemoteAddon', {
      addon: {
        addonId: row.addonId,
        url: row.url,
        manifestJson: validated.manifestJson,
        enabled: row.enabled,
        position: Number.isFinite(row.position) ? row.position : 0,
        addedAt: null,
        updatedAt: remoteMs,
        deleted: false,
        streamConsent: row.streamConsent,
        libraryMetaConsent: row.libraryMetaConsent,
      },
    });
    if (changed) {
      localById.set(row.addonId, {
        ...(local ?? {
          id: row.addonId,
          url: row.url,
          manifestJson: validated.manifestJson,
          enabled: row.enabled,
          addedAt: Date.now(),
          position: 0,
          updatedAt: remoteMs,
        }),
        updatedAt: remoteMs,
        position: Number.isFinite(row.position) ? row.position : 0,
        enabled: row.enabled,
      });
      applied += 1;
      appliedAny = true;
    }
  }

  if (appliedAny) {
    await (deps.consent ?? addonConsent).reload();
    await (deps.onApplied ?? (() => getAddonRegistry().notifyExternalChange()))();
  }
  if (changes.syncedUntil) storage.setItem(addonCursorKey(userId), changes.syncedUntil);
  return applied;
}

/**
 * One-time first-sync reconciliation: enqueue every locally installed addon
 * (with its status quo consents) so pre-sync installs reach the account. Local
 * `updated_at`/`position` were initialized by migration 0036.
 */
export async function backfillAddons(
  userId: string,
  deps: {
    dao?: AddonOutboxDao;
    storage?: Pick<Storage, 'getItem' | 'setItem'>;
    invoke?: InvokeFn;
    now?: () => number;
  } = {},
): Promise<number> {
  const storage = deps.storage ?? localStorage;
  if (storage.getItem(addonBackfillKey(userId))) return 0;
  const invoke = deps.invoke ?? wrapInvoke;
  const rows = ((await invoke('listInstalledAddons')) ?? []) as LocalAddonDto[];
  const consentRows = ((await invoke('listAddonConsents')) ?? []) as {
    addonId: string;
    granted: boolean;
  }[];
  const stream = new Map<string, boolean>();
  const libraryMeta = new Map<string, boolean>();
  for (const row of consentRows) {
    if (row.addonId.endsWith(LIBRARY_META_KEY_SUFFIX)) {
      libraryMeta.set(row.addonId.slice(0, -LIBRARY_META_KEY_SUFFIX.length), row.granted);
    } else {
      stream.set(row.addonId, row.granted);
    }
  }
  const now = deps.now ?? (() => Date.now());
  let queued = 0;
  for (const row of rows) {
    const updatedAt = row.updatedAt > 0 ? row.updatedAt : row.addedAt > 0 ? row.addedAt : now();
    await enqueueAddonEvent(
      {
        addonId: row.id,
        url: row.url,
        manifestJson: row.manifestJson,
        enabled: row.enabled,
        position: row.position,
        updatedAt,
        deletedAt: null,
        streamConsent: stream.get(row.id) ?? false,
        libraryMetaConsent: libraryMeta.get(row.id) ?? false,
      },
      { dao: deps.dao, userId: () => userId },
    );
    queued += 1;
  }
  storage.setItem(addonBackfillKey(userId), new Date().toISOString());
  return queued;
}

/** Exposed for apply validation tests without Tauri. */
export const __addonPullInternals = { validateRemoteRow, addonBackfillKey };
