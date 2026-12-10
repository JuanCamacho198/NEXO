import { getSessionClient, hasLiveSession } from '$lib/services/supabase';
import { normalizeRating } from '$lib/shared/utils/rating';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import type { SupabaseClient } from '@supabase/supabase-js';
import {
  collectKeysetPages,
  compositeCursorId,
  compositeKeysetAfterFilter,
  keysetAfterFilter,
} from './keysetPaging';

export type BookStateField = 'rating' | 'readingStatus' | 'favorite';

export interface BookStatePush {
  bookId: string;
  field: BookStateField;
  value: number | string | boolean | null;
  updatedAt: string;
}

export interface CollectionPush {
  id: string;
  name: string;
  color: string | null;
  createdAt: string;
  updatedAt: string;
  deletedAt: string | null;
}

export interface CollectionBookPush {
  collectionId: string;
  bookId: string;
  updatedAt: string;
  deletedAt: string | null;
}

export interface RemoteBookUserState {
  bookId: string;
  rating: number | null;
  ratingUpdatedAt: string | null;
  readingStatus: string | null;
  readingStatusUpdatedAt: string | null;
  isFavorite: boolean | null;
  favoriteUpdatedAt: string | null;
}

export interface RemoteBookMetadata {
  bookId: string;
  description: string | null;
  publisher: string | null;
  tags: string | null;
}

export interface BookMetadataPush {
  bookId: string;
  description: string | null;
  publisher: string | null;
  tags: string[];
  updatedAt: string;
}

export interface RemoteCollection {
  remoteId: string;
  name: string;
  color: string | null;
  createdAt: string | null;
  updatedAt: string;
  deletedAt: string | null;
}

export interface RemoteCollectionBook {
  collectionRemoteId: string;
  bookId: string;
  updatedAt: string;
  deletedAt: string | null;
}

export interface UserStateChanges {
  /** Highest server `synced_at` among the rows returned; null when nothing came back. */
  syncedUntil: string | null;
  books: RemoteBookUserState[];
  bookMetadata: RemoteBookMetadata[];
  collections: RemoteCollection[];
  memberships: RemoteCollectionBook[];
}

const PAGE_SIZE = 500;

export function maxSyncedAt(rows: Record<string, unknown>[]): string | null {
  let best: string | null = null;
  let bestMs = -Infinity;
  for (const row of rows) {
    if (typeof row.synced_at !== 'string') continue;
    const ms = Date.parse(row.synced_at);
    if (!Number.isNaN(ms) && ms >= bestMs) {
      best = row.synced_at;
      bestMs = ms;
    }
  }
  return best;
}

const FIELD_COLUMNS: Record<BookStateField, { value: string; stamp: string }> = {
  rating: { value: 'rating', stamp: 'rating_updated_at' },
  readingStatus: { value: 'reading_status', stamp: 'reading_status_updated_at' },
  favorite: { value: 'is_favorite', stamp: 'favorite_updated_at' },
};

const str = (v: unknown): string | null => (v != null ? String(v) : null);

export class SupabaseUserStateSync {
  private supabase: SupabaseClient;

  constructor(private readonly userId: string) {
    this.supabase = getSessionClient();
  }

  private isGated(): boolean {
    return !hasLiveSession() || this.userId !== authState.userId;
  }

  /**
   * One field of one book, last-write-wins on its own stamp: the update only matches a row whose
   * stamp is null or older, so a stale push can never replace a newer value from another device.
   */
  async pushBookState(push: BookStatePush): Promise<void> {
    if (this.isGated()) return;
    const { value, stamp } = FIELD_COLUMNS[push.field];
    const { data, error } = await this.supabase
      .from('user_books')
      .update({
        [value]: push.value,
        [stamp]: push.updatedAt,
        updated_at: new Date().toISOString(),
      })
      .eq('user_id', this.userId)
      .eq('id', push.bookId)
      .or(`${stamp}.is.null,${stamp}.lt."${push.updatedAt}"`)
      .select('id');
    if (error) throw error;
    if ((data ?? []).length > 0) return;

    const { data: existing, error: lookupError } = await this.supabase
      .from('user_books')
      .select('id')
      .eq('user_id', this.userId)
      .eq('id', push.bookId)
      .maybeSingle();
    if (lookupError) throw lookupError;
    if (!existing) throw new Error(`Book ${push.bookId} is not in the catalog yet`);
  }

  async pushBookMetadata(push: BookMetadataPush): Promise<void> {
    if (this.isGated()) return;
    const { data, error } = await this.supabase
      .from('user_books')
      .update({
        description: push.description,
        publisher: push.publisher,
        tags: push.tags.length > 0 ? push.tags.join(', ') : null,
        updated_at: new Date().toISOString(),
      })
      .eq('user_id', this.userId)
      .eq('id', push.bookId)
      .select('id');
    if (error) throw error;
    if ((data ?? []).length === 0) throw new Error(`Book ${push.bookId} is not in the catalog yet`);
  }

  async fillBookMetadata(push: BookMetadataPush): Promise<void> {
    if (this.isGated()) return;
    const { data, error } = await this.supabase
      .from('user_books')
      .select('description, publisher, tags')
      .eq('user_id', this.userId)
      .eq('id', push.bookId)
      .maybeSingle();
    if (error) throw error;
    if (!data) throw new Error(`Book ${push.bookId} is not in the catalog yet`);
    const empty = (value: unknown): boolean => typeof value !== 'string' || value.trim() === '';
    const fill: Record<string, string> = {};
    if (empty(data.description) && push.description?.trim()) fill.description = push.description;
    if (empty(data.publisher) && push.publisher?.trim()) fill.publisher = push.publisher;
    if (empty(data.tags) && push.tags.length > 0) fill.tags = push.tags.join(', ');
    if (Object.keys(fill).length === 0) return;
    const { error: updateError } = await this.supabase
      .from('user_books')
      .update({ ...fill, updated_at: new Date().toISOString() })
      .eq('user_id', this.userId)
      .eq('id', push.bookId);
    if (updateError) throw updateError;
  }

  private async remoteStamp(
    table: 'collections' | 'collection_books',
    match: Record<string, string>,
  ): Promise<number | null> {
    let query = this.supabase.from(table).select('updated_at').eq('user_id', this.userId);
    for (const [column, value] of Object.entries(match)) query = query.eq(column, value);
    const { data, error } = await query.maybeSingle();
    if (error) throw error;
    return data?.updated_at ? Date.parse(String(data.updated_at)) : null;
  }

  async pushCollection(push: CollectionPush): Promise<void> {
    if (this.isGated()) return;
    const remote = await this.remoteStamp('collections', { id: push.id });
    if (remote !== null && remote >= Date.parse(push.updatedAt)) return;
    const { error } = await this.supabase.from('collections').upsert(
      {
        id: push.id,
        user_id: this.userId,
        name: push.name,
        color: push.color,
        created_at: push.createdAt,
        updated_at: push.updatedAt,
        deleted_at: push.deletedAt,
      },
      { onConflict: 'id' },
    );
    if (error) throw error;
  }

  async pushCollectionBook(push: CollectionBookPush): Promise<void> {
    if (this.isGated()) return;
    const remote = await this.remoteStamp('collection_books', {
      collection_id: push.collectionId,
      user_book_id: push.bookId,
    });
    if (remote !== null && remote >= Date.parse(push.updatedAt)) return;
    const { error } = await this.supabase.from('collection_books').upsert(
      {
        collection_id: push.collectionId,
        user_book_id: push.bookId,
        user_id: this.userId,
        updated_at: push.updatedAt,
        deleted_at: push.deletedAt,
      },
      { onConflict: 'collection_id,user_book_id' },
    );
    if (error) throw error;
  }

  async fetchChangesSince(since: string): Promise<UserStateChanges | null> {
    if (this.isGated()) return null;
    const [books, collections, memberships] = await Promise.all([
      this.fetchPaged('user_books', since, 'id', 'id'),
      this.fetchPaged('collections', since, 'id', 'id'),
      this.fetchMemberships(since),
    ]);
    return {
      syncedUntil: maxSyncedAt([...books, ...collections, ...memberships]),
      books: books.map((row) => {
        const rating = normalizeRating(row.rating);
        const unusableRating = row.rating != null && rating === null;
        return {
          bookId: String(row.id),
          rating,
          ratingUpdatedAt: unusableRating ? null : str(row.rating_updated_at),
          readingStatus: str(row.reading_status),
          readingStatusUpdatedAt: str(row.reading_status_updated_at),
          isFavorite: row.is_favorite != null ? Boolean(row.is_favorite) : null,
          favoriteUpdatedAt: str(row.favorite_updated_at),
        };
      }),
      bookMetadata: books
        .filter((row) => row.description != null || row.publisher != null || row.tags != null)
        .map((row) => ({
          bookId: String(row.id),
          description: str(row.description),
          publisher: str(row.publisher),
          tags: str(row.tags),
        })),
      collections: collections.map((row) => ({
        remoteId: String(row.id),
        name: String(row.name ?? ''),
        color: str(row.color),
        createdAt: str(row.created_at),
        updatedAt: String(row.updated_at),
        deletedAt: str(row.deleted_at),
      })),
      memberships: memberships.map((row) => ({
        collectionRemoteId: String(row.collection_id),
        bookId: String(row.user_book_id),
        updatedAt: String(row.updated_at),
        deletedAt: str(row.deleted_at),
      })),
    };
  }

  private fetchPaged(
    table: 'user_books' | 'collections',
    since: string,
    columns: string,
    idColumn: string,
  ): Promise<Record<string, unknown>[]> {
    const select =
      table === 'user_books'
        ? `${columns}, updated_at, synced_at, rating, rating_updated_at, reading_status, reading_status_updated_at, is_favorite, favorite_updated_at, description, publisher, tags`
        : '*';
    return collectKeysetPages(
      PAGE_SIZE,
      (row: Record<string, unknown>) => ({
        updatedAt: String(row.synced_at ?? ''),
        id: String(row[idColumn] ?? ''),
      }),
      async (cursor) => {
        let query = this.supabase
          .from(table)
          .select(select)
          .eq('user_id', this.userId)
          .gt('synced_at', since);
        if (cursor) query = query.or(keysetAfterFilter(cursor, 'synced_at'));
        const { data, error } = await query
          .order('synced_at', { ascending: true })
          .order('id', { ascending: true })
          .limit(PAGE_SIZE);
        if (error) throw error;
        return (data ?? []) as unknown as Record<string, unknown>[];
      },
    );
  }

  private fetchMemberships(since: string): Promise<Record<string, unknown>[]> {
    return collectKeysetPages(
      PAGE_SIZE,
      (row: Record<string, unknown>) => ({
        updatedAt: String(row.synced_at ?? ''),
        id: compositeCursorId(String(row.collection_id), String(row.user_book_id)),
      }),
      async (cursor) => {
        let query = this.supabase
          .from('collection_books')
          .select('*')
          .eq('user_id', this.userId)
          .gt('synced_at', since);
        if (cursor) {
          query = query.or(
            compositeKeysetAfterFilter(cursor, 'collection_id', 'user_book_id', 'synced_at'),
          );
        }
        const { data, error } = await query
          .order('synced_at', { ascending: true })
          .order('collection_id', { ascending: true })
          .order('user_book_id', { ascending: true })
          .limit(PAGE_SIZE);
        if (error) throw error;
        return (data ?? []) as Record<string, unknown>[];
      },
    );
  }
}
