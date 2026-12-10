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

/**
 * `updated_at` on these tables is stamped by the writing device's clock, so a row from a phone
 * whose clock runs behind (or whose push was delayed) lands below the shared pull marker and the
 * keyset filter never returns it. Re-reading a wider window is cheap and the local merge is
 * per-row last-write-wins, hence idempotent.
 */
export const USER_STATE_PULL_OVERLAP_MS = 15 * 60 * 1000;

export function userStatePullSince(since: string, now: number = Date.now()): string {
  const floor = now - USER_STATE_PULL_OVERLAP_MS;
  const requested = Date.parse(since);
  return Number.isNaN(requested) || requested <= floor ? since : new Date(floor).toISOString();
}

/**
 * Applies remote rating / status / favorite / collections changed since `since`. Merging is done
 * by the local store per field (newer remote stamp wins), so a pull never overwrites a newer local
 * edit. Throws on a failed fetch so the caller keeps its pull marker where it was.
 */
export async function pullUserState(
  userId: string,
  since: string,
  sync: Pick<SupabaseUserStateSync, 'fetchChangesSince'> = new SupabaseUserStateSync(userId),
): Promise<void> {
  const changes = await sync.fetchChangesSince(userStatePullSince(since));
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
