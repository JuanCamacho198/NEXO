import { invoke } from '$lib/shared/api/invokeWrapper';
import { correctedNowIso } from '$lib/shared/stores/clockOffset.svelte';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';
import { normalizeRating } from '$lib/shared/utils/rating';
import type { CollectionDto } from '$lib/shared/types';
import type { BookStateField } from '$lib/shared/sync/SupabaseUserStateSync';

export type ReadingStatus = 'to_read' | 'reading' | 'completed';

export interface BookUserState {
  bookId: string;
  rating: number | null;
  ratingUpdatedAt: string | null;
  readingStatus: ReadingStatus | null;
  readingStatusUpdatedAt: string | null;
  isFavorite: boolean;
  favoriteUpdatedAt: string | null;
}

const FAVORITES_COLLECTION_ID = 1;
export const OUTBOX_BOOK_STATE = 'BOOK_USER_STATE';
export const OUTBOX_COLLECTION = 'COLLECTION';
export const OUTBOX_COLLECTION_BOOK = 'COLLECTION_BOOK';

export interface UserStateDeps {
  dao: Pick<SyncOutboxDao, 'addCoalesced'>;
  userId: () => string | null;
  now: () => string;
  flush?: () => Promise<void>;
}

/**
 * Local-first writes for rating, manual status, favorite and collections. Each call writes SQLite
 * (stamped) and queues the change in the sync outbox, so it works offline and counts as pending.
 * `states` and `collections` are reactive caches the UI can read directly.
 */
export class BookUserStateService {
  states = $state<Record<string, BookUserState>>({});
  collections = $state<CollectionDto[]>([]);
  membershipIds = $state<Record<string, number[]> | null>(null);
  flushHandler: (() => Promise<void>) | null = null;
  private flushQueued = false;

  constructor(
    private readonly deps: UserStateDeps = {
      dao: new SyncOutboxDao(),
      userId: () => authState.userId,
      now: correctedNowIso,
    },
  ) {}

  private async enqueue(
    entityType: string,
    entityId: string,
    payload: Record<string, unknown> & { updatedAt: string },
  ): Promise<void> {
    const userId = this.deps.userId();
    if (!userId) return;
    await this.deps.dao.addCoalesced(
      entityType,
      entityId,
      'UPSERT',
      JSON.stringify({ userId, ...payload }),
    );
    this.scheduleFlush();
  }

  private scheduleFlush(): void {
    if (this.flushQueued) return;
    this.flushQueued = true;
    queueMicrotask(() => {
      this.flushQueued = false;
      void (this.deps.flush ?? this.flushHandler)?.().catch(() => {});
    });
  }

  private enqueueBookField(
    bookId: string,
    field: BookStateField,
    value: number | string | boolean | null,
    updatedAt: string,
  ): Promise<void> {
    return this.enqueue(OUTBOX_BOOK_STATE, `${bookId}:${field}`, {
      bookId,
      field,
      value,
      updatedAt,
    });
  }

  async loadState(bookId: string): Promise<BookUserState | null> {
    const state = await invoke<BookUserState | null>('getBookUserState', { bookId });
    if (state) this.states[bookId] = state;
    return state;
  }

  async setRating(bookId: string, input: number | null): Promise<void> {
    const rating = input === null ? null : normalizeRating(input);
    if (input !== null && rating === null) return;
    const updatedAt = this.deps.now();
    await invoke('setBookRating', { bookId, rating, updatedAt });
    await this.enqueueBookField(bookId, 'rating', rating, updatedAt);
    await this.loadState(bookId);
  }

  async setStatus(bookId: string, status: ReadingStatus | null): Promise<void> {
    const updatedAt = this.deps.now();
    await invoke('setBookStatus', { bookId, status, updatedAt });
    await this.enqueueBookField(bookId, 'readingStatus', status, updatedAt);
    await this.loadState(bookId);
  }

  async setFavorite(bookId: string, favorite: boolean): Promise<void> {
    const updatedAt = this.deps.now();
    await invoke('setBookFavorite', { bookId, favorite, updatedAt });
    await this.enqueueBookField(bookId, 'favorite', favorite, updatedAt);
    await this.loadState(bookId);
  }

  async refreshCollections(): Promise<CollectionDto[]> {
    this.collections = (await invoke<CollectionDto[]>('listCollections')) ?? [];
    return this.collections;
  }

  async refreshMemberships(): Promise<void> {
    const rows =
      (await invoke<{ collectionRemoteId: string; bookId: string }[]>(
        'listCollectionMemberships',
      )) ?? [];
    const idByRemote = new Map(
      this.collections.filter((c) => c.remoteId).map((c) => [c.remoteId as string, c.id]),
    );
    const next: Record<string, number[]> = {};
    for (const row of rows) {
      const id = idByRemote.get(row.collectionRemoteId);
      if (id !== undefined) (next[row.bookId] ??= []).push(id);
    }
    this.membershipIds = next;
  }

  private async enqueueCollection(
    collection: CollectionDto,
    updatedAt: string,
    deletedAt: string | null,
  ): Promise<void> {
    if (collection.isSystem || !collection.remoteId) return;
    await this.enqueue(OUTBOX_COLLECTION, collection.remoteId, {
      name: collection.name,
      color: collection.color,
      createdAt: collection.createdAt,
      deletedAt,
      updatedAt,
    });
  }

  async createCollection(name: string, color?: string): Promise<CollectionDto> {
    const created = await invoke<CollectionDto>('createCollection', { payload: { name, color } });
    await this.enqueueCollection(created, created.updatedAt ?? this.deps.now(), null);
    await this.refreshCollections();
    return created;
  }

  async renameCollection(id: number, name: string, color?: string | null): Promise<CollectionDto> {
    const updatedAt = this.deps.now();
    const updated = await invoke<CollectionDto>('updateCollection', {
      id,
      name,
      color: color ?? null,
      updatedAt,
    });
    await this.enqueueCollection(updated, updatedAt, null);
    await this.refreshCollections();
    return updated;
  }

  async deleteCollection(id: number): Promise<void> {
    const known = this.collections.find((c) => c.id === id);
    const target = known ?? (await this.refreshCollections()).find((c) => c.id === id);
    const updatedAt = this.deps.now();
    await invoke('deleteCollection', { id, updatedAt });
    if (target) await this.enqueueCollection(target, updatedAt, updatedAt);
    await this.refreshCollections();
  }

  async addBookToCollection(bookId: string, collectionId: number): Promise<void> {
    await this.changeMembership(bookId, collectionId, true);
  }

  async removeBookFromCollection(bookId: string, collectionId: number): Promise<void> {
    await this.changeMembership(bookId, collectionId, false);
  }

  private async changeMembership(
    bookId: string,
    collectionId: number,
    present: boolean,
  ): Promise<void> {
    const updatedAt = this.deps.now();
    const payload = { bookId, collectionId, updatedAt };
    await invoke(present ? 'addBookToCollection' : 'removeBookFromCollection', { payload });
    if (this.membershipIds) {
      const current = this.membershipIds[bookId] ?? [];
      const without = current.filter((id) => id !== collectionId);
      this.membershipIds = {
        ...this.membershipIds,
        [bookId]: present ? [...without, collectionId] : without,
      };
    }
    if (collectionId === FAVORITES_COLLECTION_ID) {
      await this.enqueueBookField(bookId, 'favorite', present, updatedAt);
      return;
    }
    const collection =
      this.collections.find((c) => c.id === collectionId) ??
      (await this.refreshCollections()).find((c) => c.id === collectionId);
    if (!collection?.remoteId || collection.isSystem) return;
    await this.enqueue(OUTBOX_COLLECTION_BOOK, `${collection.remoteId}:${bookId}`, {
      collectionId: collection.remoteId,
      bookId,
      deletedAt: present ? null : updatedAt,
      updatedAt,
    });
  }

  /** Re-reads everything cached after a pull changed local rows. */
  async refreshAll(): Promise<void> {
    await this.refreshCollections();
    await this.refreshMemberships();
    await Promise.all(Object.keys(this.states).map((id) => this.loadState(id)));
  }
}

export const bookUserState = new BookUserStateService();
