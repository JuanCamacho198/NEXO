import { invoke } from '$lib/shared/api/invokeWrapper';
import { SupabaseUserStateSync } from './SupabaseUserStateSync';
import {
  OUTBOX_BOOK_STATE,
  OUTBOX_COLLECTION,
  OUTBOX_COLLECTION_BOOK,
  bookUserState,
  type BookUserState,
} from '$lib/shared/services/BookUserStateService.svelte';
import { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';
import type { CollectionDto } from '$lib/shared/types';

const backfillKey = (userId: string): string => `sync.userStateBackfill.${userId}`;

export const USER_STATE_PULL_OVERLAP_MS = 5000;

export function userStateCursorKey(userId: string): string {
  return `sync.userStateCursor.${userId}`;
}

/**
 * The marker is the highest server `synced_at` seen, so it is immune to device clocks. A short
 * overlap covers commit-order skew between concurrent transactions; the local merge is per-row
 * last-write-wins, hence idempotent. No marker (first run after upgrade) pulls everything.
 */
export function userStatePullSince(cursor: string | null): string {
  const ms = cursor ? Date.parse(cursor) : NaN;
  if (Number.isNaN(ms)) return new Date(0).toISOString();
  return new Date(Math.max(0, ms - USER_STATE_PULL_OVERLAP_MS)).toISOString();
}

/**
 * Applies remote rating / status / favorite / collections changed since the stored server-time
 * marker. Merging is done by the local store per field (newer remote stamp wins), so a pull never
 * overwrites a newer local edit. Throws on a failed fetch so the marker stays where it was.
 */
export async function pullUserState(
  userId: string,
  sync: Pick<SupabaseUserStateSync, 'fetchChangesSince'> = new SupabaseUserStateSync(userId),
  storage: Pick<Storage, 'getItem' | 'setItem'> = localStorage,
): Promise<void> {
  const cursor = storage.getItem(userStateCursorKey(userId));
  const changes = await sync.fetchChangesSince(userStatePullSince(cursor));
  if (!changes) return;
  const touchesBooks = changes.books.some(
    (b) => b.ratingUpdatedAt || b.readingStatusUpdatedAt || b.favoriteUpdatedAt,
  );
  if (touchesBooks) {
    await invoke('applyRemoteBookUserStates', { rows: changes.books });
  }
  if (changes.bookMetadata.length > 0) {
    await invoke('applyRemoteBookMetadata', { rows: changes.bookMetadata });
  }
  if (changes.collections.length > 0 || changes.memberships.length > 0) {
    await invoke('applyRemoteCollections', {
      collections: changes.collections,
      memberships: changes.memberships,
    });
  }
  if (touchesBooks || changes.collections.length > 0 || changes.memberships.length > 0) {
    await bookUserState.refreshAll();
  }
  if (changes.syncedUntil) storage.setItem(userStateCursorKey(userId), changes.syncedUntil);
}

/** One-time: queue what existed locally before sync was introduced. Remote stamps still arbitrate. */
export async function backfillUserState(
  userId: string,
  dao: Pick<SyncOutboxDao, 'addCoalesced'> = new SyncOutboxDao(),
  storage: Pick<Storage, 'getItem' | 'setItem'> = localStorage,
): Promise<number> {
  if (storage.getItem(backfillKey(userId))) return 0;
  const add = (type: string, id: string, payload: Record<string, unknown>): Promise<string> =>
    dao.addCoalesced(type, id, 'UPSERT', JSON.stringify({ userId, ...payload }));
  let queued = 0;

  const states = await invoke<BookUserState[]>('listStampedBookUserStates');
  for (const s of states) {
    const fields: [string, number | string | boolean | null, string | null][] = [
      ['rating', s.rating, s.ratingUpdatedAt],
      ['readingStatus', s.readingStatus, s.readingStatusUpdatedAt],
      ['favorite', s.isFavorite, s.favoriteUpdatedAt],
    ];
    for (const [field, value, updatedAt] of fields) {
      if (!updatedAt) continue;
      await add(OUTBOX_BOOK_STATE, `${s.bookId}:${field}`, {
        bookId: s.bookId,
        field,
        value,
        updatedAt,
      });
      queued++;
    }
  }

  const collections = (await invoke<CollectionDto[]>('listCollections')) ?? [];
  for (const c of collections) {
    if (c.isSystem || !c.remoteId || !c.updatedAt) continue;
    await add(OUTBOX_COLLECTION, c.remoteId, {
      name: c.name,
      color: c.color,
      createdAt: c.createdAt,
      deletedAt: null,
      updatedAt: c.updatedAt,
    });
    queued++;
  }
  const memberships = await invoke<
    { collectionRemoteId: string; bookId: string; updatedAt: string }[]
  >('listCollectionMemberships');
  for (const m of memberships) {
    await add(OUTBOX_COLLECTION_BOOK, `${m.collectionRemoteId}:${m.bookId}`, {
      collectionId: m.collectionRemoteId,
      bookId: m.bookId,
      deletedAt: null,
      updatedAt: m.updatedAt,
    });
    queued++;
  }

  storage.setItem(backfillKey(userId), new Date().toISOString());
  return queued;
}
