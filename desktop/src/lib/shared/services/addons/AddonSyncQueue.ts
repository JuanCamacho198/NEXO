/**
 * Addon sync outbox payloads: every registry/consent mutation enqueues the full
 * `user_addons` row snapshot under the `ADDON` entity type. The outbox row is
 * owner-scoped (payload carries `userId`) and coalesced per addon so rapid
 * toggles/reorders collapse onto one latest-stamped upsert. Oversize payloads
 * (a manifest near the 64 KiB manifest cap) fall back to a plain enqueue
 * because the coalescing path has a 64 KiB payload limit.
 */
import { invoke } from '@tauri-apps/api/core';

import { authState } from '$lib/shared/stores/AuthState.svelte';
import { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';

export const OUTBOX_ADDON = 'ADDON';

/** Below the Rust 64 KiB coalescing limit, keeping room for the wrapper fields. */
const COALESCE_PAYLOAD_BUDGET = 60_000;

export interface AddonSyncEvent {
  addonId: string;
  url: string;
  manifestJson: string;
  enabled: boolean;
  position: number;
  updatedAt: number;
  deletedAt: number | null;
  streamConsent: boolean;
  libraryMetaConsent: boolean;
}

export interface AddonOutboxDao {
  addCoalesced(
    entityType: string,
    entityId: string,
    operation: 'UPSERT',
    payloadJson: string,
  ): Promise<string>;
  add(
    entityType: string,
    entityId: string | null,
    operation: 'UPSERT' | 'DELETE',
    payloadJson: string,
  ): Promise<string>;
}

export interface AddonQueueDeps {
  dao?: AddonOutboxDao;
  userId?: () => string | null;
}

const isoOrNull = (stamp: number | null): string | null =>
  stamp === null ? null : new Date(stamp).toISOString();

export function addonOutboxPayload(userId: string, event: AddonSyncEvent): string {
  return JSON.stringify({
    userId,
    addonId: event.addonId,
    url: event.url,
    manifestJson: event.manifestJson,
    enabled: event.enabled,
    position: event.position,
    streamConsent: event.streamConsent,
    libraryMetaConsent: event.libraryMetaConsent,
    updatedAt: new Date(event.updatedAt).toISOString(),
    deletedAt: isoOrNull(event.deletedAt),
  });
}

export async function enqueueAddonEvent(
  event: AddonSyncEvent,
  deps: AddonQueueDeps = {},
): Promise<void> {
  const userId = (deps.userId ?? (() => authState.userId))();
  if (!userId) return;
  const dao = deps.dao ?? new SyncOutboxDao();
  const payload = addonOutboxPayload(userId, event);
  if (payload.length <= COALESCE_PAYLOAD_BUDGET) {
    await dao.addCoalesced(OUTBOX_ADDON, event.addonId, 'UPSERT', payload);
  } else {
    await dao.add(OUTBOX_ADDON, event.addonId, 'UPSERT', payload);
  }
}

interface LocalAddonRow {
  id: string;
  url: string;
  manifestJson: string;
  enabled: boolean;
  position: number;
  updatedAt: number;
}

/**
 * Consent mutations run in Rust (which bumps the addon's updated_at); re-read
 * the bumped row and enqueue it with the new consent booleans. Uninstalled
 * addons have no row, so no upsert is queued after the tombstone.
 */
export async function enqueueAddonAfterConsent(
  addonId: string,
  streamConsent: boolean,
  libraryMetaConsent: boolean,
  deps: AddonQueueDeps = {},
): Promise<void> {
  const userId = (deps.userId ?? (() => authState.userId))();
  if (!userId) return;
  const rows = await invoke<LocalAddonRow[]>('listInstalledAddons');
  const row = rows.find((candidate) => candidate.id === addonId);
  if (!row) return;
  await enqueueAddonEvent(
    {
      addonId: row.id,
      url: row.url,
      manifestJson: row.manifestJson,
      enabled: row.enabled,
      position: row.position,
      updatedAt: row.updatedAt,
      deletedAt: null,
      streamConsent,
      libraryMetaConsent,
    },
    { ...deps, userId: () => userId },
  );
}
