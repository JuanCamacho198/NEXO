import { getSessionClient, hasLiveSession } from '$lib/services/supabase';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import { logger } from '$lib/shared/logger/Logger';
import type { SupabaseClient } from '@supabase/supabase-js';
import { collectKeysetPages, keysetAfterFilter } from './keysetPaging';
import { maxSyncedAt } from './SupabaseUserStateSync';

/** Full-row payload carried in the ADDON outbox and pushed to `user_addons`. */
export interface AddonPush {
  addonId: string;
  url: string;
  manifestJson: string;
  enabled: boolean;
  position: number;
  streamConsent: boolean;
  libraryMetaConsent: boolean;
  updatedAt: string;
  deletedAt: string | null;
}

/** Pull-side remote row mapped from snake_case and ready for validation/apply. */
export interface RemoteAddonRow {
  addonId: string;
  url: string;
  manifestJson: unknown;
  enabled: boolean;
  position: number;
  streamConsent: boolean;
  libraryMetaConsent: boolean;
  updatedAt: string;
  deletedAt: string | null;
}

export interface AddonChanges {
  rows: RemoteAddonRow[];
  /** Highest server `synced_at` among returned rows; null when nothing came back. */
  syncedUntil: string | null;
}

const PAGE_SIZE = 500;

/** Diagnostic counters for push payloads dropped before they reach Supabase. */
export const addonPushStats = {
  droppedMalformedManifest: 0,
};

function parseManifestObject(manifestJson: string): Record<string, unknown> | null {
  try {
    const parsed: unknown = JSON.parse(manifestJson);
    if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) return null;
    return parsed as Record<string, unknown>;
  } catch {
    return null;
  }
}

export class SupabaseAddonSync {
  private supabase: SupabaseClient;

  constructor(private readonly userId: string) {
    this.supabase = getSessionClient();
  }

  private isGated(): boolean {
    return !hasLiveSession() || this.userId !== authState.userId;
  }

  /**
   * Blind upsert keyed `(user_id, addon_id)` with the client LWW stamp; the
   * server trigger drops stale writes. `synced_at` is server-owned and never
   * sent. Stored manifest text that is not a JSON object is dropped (counted +
   * logged) instead of corrupting the remote row.
   */
  async pushAddon(push: AddonPush): Promise<boolean> {
    if (this.isGated()) return false;
    const manifest = parseManifestObject(push.manifestJson);
    if (manifest === null) {
      addonPushStats.droppedMalformedManifest += 1;
      logger.warn(
        '[addon-sync] dropping push with malformed manifest snapshot',
        { addonId: push.addonId },
        'sync',
      );
      return false;
    }
    const { error } = await this.supabase.from('user_addons').upsert(
      {
        user_id: this.userId,
        addon_id: push.addonId,
        url: push.url,
        manifest_json: manifest,
        enabled: push.enabled,
        position: push.position,
        stream_consent: push.streamConsent,
        library_meta_consent: push.libraryMetaConsent,
        updated_at: push.updatedAt,
        deleted_at: push.deletedAt,
      },
      { onConflict: 'user_id,addon_id' },
    );
    if (error) throw error;
    return true;
  }

  async fetchChangesSince(since: string): Promise<AddonChanges | null> {
    if (this.isGated()) return null;
    const rows = await collectKeysetPages(
      PAGE_SIZE,
      (row: Record<string, unknown>) => ({
        updatedAt: String(row.synced_at ?? ''),
        id: String(row.addon_id ?? ''),
      }),
      async (cursor) => {
        let query = this.supabase
          .from('user_addons')
          .select('*')
          .eq('user_id', this.userId)
          .gt('synced_at', since);
        if (cursor) query = query.or(keysetAfterFilter(cursor, 'synced_at', 'addon_id'));
        const { data, error } = await query
          .order('synced_at', { ascending: true })
          .order('addon_id', { ascending: true })
          .limit(PAGE_SIZE);
        if (error) throw error;
        return (data ?? []) as unknown as Record<string, unknown>[];
      },
    );
    return {
      syncedUntil: maxSyncedAt(rows),
      rows: rows.map((row) => ({
        addonId: String(row.addon_id ?? ''),
        url: String(row.url ?? ''),
        manifestJson: row.manifest_json,
        enabled: Boolean(row.enabled),
        position: Number(row.position ?? 0),
        streamConsent: Boolean(row.stream_consent),
        libraryMetaConsent: Boolean(row.library_meta_consent),
        updatedAt: String(row.updated_at ?? ''),
        deletedAt: row.deleted_at != null ? String(row.deleted_at) : null,
      })),
    };
  }
}
