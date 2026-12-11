import { describe, it, expect, vi, beforeEach } from 'vitest';

const invokeMock = vi.fn();
vi.mock('$lib/shared/api/invokeWrapper', () => ({
  invoke: (...args: unknown[]) => invokeMock(...args),
}));
vi.mock('$lib/shared/stores/AuthState.svelte', () => ({ authState: { userId: 'u1' } }));

import {
  BookUserStateService,
  bookUserState,
} from '$lib/shared/services/BookUserStateService.svelte';
import {
  USER_STATE_PULL_OVERLAP_MS,
  backfillUserState,
  pullUserState,
  userStateCursorKey,
  userStatePullSince,
} from '$lib/shared/sync/userStatePull';
import { compositeKeysetAfterFilter } from '$lib/shared/sync/keysetPaging';
import type { CollectionDto } from '$lib/shared/types';

const T = '2026-12-10T10:00:00.000Z';
const UUID = '11111111-1111-4111-8111-111111111111';

const userCollection: CollectionDto = {
  id: 7,
  name: 'Lista',
  color: null,
  isSystem: false,
  createdAt: T,
  remoteId: UUID,
  updatedAt: T,
};
const favorites: CollectionDto = {
  id: 1,
  name: 'Favoritos',
  color: null,
  isSystem: true,
  createdAt: T,
  remoteId: null,
  updatedAt: T,
};

function setup(userId: string | null = 'u1') {
  const addCoalesced = vi.fn().mockResolvedValue('row');
  const service = new BookUserStateService({
    dao: { addCoalesced },
    userId: () => userId,
    now: () => T,
  });
  const enqueued = () =>
    addCoalesced.mock.calls.map(([type, id, op, json]) => ({
      type,
      id,
      op,
      payload: JSON.parse(json as string) as Record<string, unknown>,
    }));
  return { service, addCoalesced, enqueued };
}

beforeEach(() => {
  invokeMock.mockReset();
  invokeMock.mockImplementation(async (cmd: string) => {
    if (cmd === 'listCollections') return [favorites, userCollection];
    if (cmd === 'createCollection') return userCollection;
    if (cmd === 'updateCollection') return { ...userCollection, name: 'Nueva' };
    return null;
  });
});

describe('BookUserStateService outbox enqueue', () => {
  it('setRating writes locally with the stamp and enqueues only the rating field', async () => {
    const { service, enqueued } = setup();
    await service.setRating('b1', 4);
    expect(invokeMock).toHaveBeenCalledWith('setBookRating', {
      bookId: 'b1',
      rating: 4,
      updatedAt: T,
    });
    expect(enqueued()).toEqual([
      {
        type: 'BOOK_USER_STATE',
        id: 'b1:rating',
        op: 'UPSERT',
        payload: { userId: 'u1', bookId: 'b1', field: 'rating', value: 4, updatedAt: T },
      },
    ]);
  });

  it('setRating rounds to the nearest half star and pushes the number', async () => {
    const { service } = setup();
    await service.setRating('b1', 4.4);
    expect(invokeMock).toHaveBeenCalledWith(
      'setBookRating',
      expect.objectContaining({ rating: 4.5 }),
    );
  });

  it('setRating ignores values outside 0.5-5', async () => {
    const { service } = setup();
    await service.setRating('b1', 5.5);
    await service.setRating('b1', 0);
    expect(invokeMock).not.toHaveBeenCalledWith('setBookRating', expect.anything());
  });

  it('setRating(null) enqueues a clear', async () => {
    const { service, enqueued } = setup();
    await service.setRating('b1', null);
    expect(enqueued()[0].payload.value).toBeNull();
  });

  it('setStatus enqueues readingStatus, null meaning automatic', async () => {
    const { service, enqueued } = setup();
    await service.setStatus('b1', 'completed');
    await service.setStatus('b1', null);
    expect(enqueued().map((e) => [e.id, e.payload.value])).toEqual([
      ['b1:readingStatus', 'completed'],
      ['b1:readingStatus', null],
    ]);
  });

  it('setFavorite enqueues the favorite field', async () => {
    const { service, enqueued } = setup();
    await service.setFavorite('b1', true);
    expect(enqueued()[0]).toMatchObject({ id: 'b1:favorite', payload: { value: true } });
  });

  it('saves locally but queues nothing when signed out', async () => {
    const { service, addCoalesced } = setup(null);
    await service.setRating('b1', 5);
    expect(invokeMock).toHaveBeenCalledWith('setBookRating', expect.anything());
    expect(addCoalesced).not.toHaveBeenCalled();
  });

  it('create, rename and delete collection enqueue by remote uuid; delete is a soft delete', async () => {
    const { service, enqueued } = setup();
    await service.createCollection('Lista');
    await service.renameCollection(7, 'Nueva');
    await service.deleteCollection(7);
    const rows = enqueued();
    expect(rows.map((r) => r.id)).toEqual([UUID, UUID, UUID]);
    expect(rows.every((r) => r.type === 'COLLECTION' && r.op === 'UPSERT')).toBe(true);
    expect(rows[0].payload.deletedAt).toBeNull();
    expect(rows[1].payload.name).toBe('Nueva');
    expect(rows[2].payload.deletedAt).toBe(T);
  });

  it('add and remove a book enqueue a membership with a soft-delete stamp on removal', async () => {
    const { service, enqueued } = setup();
    await service.addBookToCollection('b1', 7);
    await service.removeBookFromCollection('b1', 7);
    expect(invokeMock).toHaveBeenCalledWith('addBookToCollection', {
      payload: { bookId: 'b1', collectionId: 7, updatedAt: T },
    });
    const [added, removed] = enqueued();
    expect(added).toMatchObject({
      type: 'COLLECTION_BOOK',
      id: `${UUID}:b1`,
      payload: { collectionId: UUID, bookId: 'b1', deletedAt: null },
    });
    expect(removed.payload.deletedAt).toBe(T);
  });

  it('membership of the Favoritos collection syncs as the favorite field, not as a collection', async () => {
    const { service, enqueued } = setup();
    await service.addBookToCollection('b1', 1);
    await service.removeBookFromCollection('b1', 1);
    expect(enqueued().map((e) => [e.type, e.id, e.payload.value])).toEqual([
      ['BOOK_USER_STATE', 'b1:favorite', true],
      ['BOOK_USER_STATE', 'b1:favorite', false],
    ]);
  });
});

describe('pullUserState', () => {
  beforeEach(() => {
    vi.stubGlobal('localStorage', memoryStorage());
  });

  it('hands remote rows to the local merge and refreshes', async () => {
    const books = [
      {
        bookId: 'b1',
        rating: 3,
        ratingUpdatedAt: T,
        readingStatus: null,
        readingStatusUpdatedAt: null,
        isFavorite: null,
        favoriteUpdatedAt: null,
      },
    ];
    const collections = [
      { remoteId: UUID, name: 'Lista', color: null, createdAt: T, updatedAt: T, deletedAt: T },
    ];
    await pullUserState('u1', {
      fetchChangesSince: async () => ({
        ...emptyChanges(null),
        books,
        collections,
      }),
    });
    expect(invokeMock).toHaveBeenCalledWith('applyRemoteBookUserStates', { rows: books });
    expect(invokeMock).toHaveBeenCalledWith('applyRemoteCollections', {
      collections,
      memberships: [],
    });
  });

  it('hands remote synopsis, publisher and tags to the fill-if-empty merge', async () => {
    const bookMetadata = [{ bookId: 'b1', description: 'd', publisher: 'p', tags: 'a, b' }];
    await pullUserState('u1', {
      fetchChangesSince: async () => ({
        syncedUntil: null,
        books: [],
        bookMetadata,
        collections: [],
        memberships: [],
      }),
    });
    expect(invokeMock).toHaveBeenCalledWith('applyRemoteBookMetadata', { rows: bookMetadata });
    expect(invokeMock).not.toHaveBeenCalledWith('applyRemoteBookUserStates', expect.anything());
  });

  it('a pulled change reaches the reactive store without reopening anything', async () => {
    const state = (rating: number | null) => ({ bookId: 'b1', rating, isFavorite: false });
    let current = state(null);
    invokeMock.mockImplementation(async (cmd: string) => {
      if (cmd === 'getBookUserState') return current;
      if (cmd === 'listCollections') return [favorites, userCollection];
      return null;
    });
    await bookUserState.loadState('b1');
    expect(bookUserState.states['b1']?.rating).toBeNull();

    current = state(4);
    const books = [
      {
        bookId: 'b1',
        rating: 4,
        ratingUpdatedAt: T,
        readingStatus: null,
        readingStatusUpdatedAt: null,
        isFavorite: null,
        favoriteUpdatedAt: null,
      },
    ];
    await pullUserState('u1', {
      fetchChangesSince: async () => ({ ...emptyChanges(null), books }),
    });
    expect(bookUserState.states['b1']?.rating).toBe(4);
    expect(bookUserState.collections).toEqual([favorites, userCollection]);
  });

  const memoryStorage = () => {
    const map = new Map<string, string>();
    return {
      map,
      getItem: (k: string) => map.get(k) ?? null,
      setItem: (k: string, v: string) => void map.set(k, v),
    };
  };
  const emptyChanges = (syncedUntil: string | null) => ({
    syncedUntil,
    books: [],
    bookMetadata: [],
    collections: [],
    memberships: [],
  });

  it('first run with no marker pulls everything', async () => {
    const asks: string[] = [];
    await pullUserState(
      'u1',
      {
        fetchChangesSince: async (since: string) => {
          asks.push(since);
          return null;
        },
      },
      memoryStorage(),
    );
    expect(asks).toEqual([new Date(0).toISOString()]);
    expect(userStatePullSince('not a date')).toBe(new Date(0).toISOString());
  });

  it('stores the server marker from the returned rows, not the local clock', async () => {
    const storage = memoryStorage();
    const serverTime = '2031-01-01T00:00:00.123456+00:00';
    await pullUserState('u1', { fetchChangesSince: async () => emptyChanges(serverTime) }, storage);
    expect(storage.map.get(userStateCursorKey('u1'))).toBe(serverTime);
  });

  it('keeps the marker when nothing came back or the fetch fails', async () => {
    const storage = memoryStorage();
    storage.setItem(userStateCursorKey('u1'), T);
    await pullUserState('u1', { fetchChangesSince: async () => emptyChanges(null) }, storage);
    await pullUserState('u1', { fetchChangesSince: async () => null }, storage);
    await expect(
      pullUserState(
        'u1',
        {
          fetchChangesSince: async () => {
            throw new Error('offline');
          },
        },
        storage,
      ),
    ).rejects.toThrow('offline');
    expect(storage.map.get(userStateCursorKey('u1'))).toBe(T);
  });

  it('asks from the marker minus a small overlap', async () => {
    const storage = memoryStorage();
    storage.setItem(userStateCursorKey('u1'), '2026-12-10T12:00:10.000Z');
    const asks: string[] = [];
    await pullUserState(
      'u1',
      {
        fetchChangesSince: async (since: string) => {
          asks.push(since);
          return null;
        },
      },
      storage,
    );
    expect(USER_STATE_PULL_OVERLAP_MS).toBe(5000);
    expect(asks).toEqual(['2026-12-10T12:00:05.000Z']);
  });

  it('re-applying the overlap window is idempotent', async () => {
    const storage = memoryStorage();
    const books = [
      {
        bookId: 'b1',
        rating: 3,
        ratingUpdatedAt: T,
        readingStatus: null,
        readingStatusUpdatedAt: null,
        isFavorite: null,
        favoriteUpdatedAt: null,
      },
    ];
    const sync = {
      fetchChangesSince: async () => ({ ...emptyChanges(T), books }),
    };
    await pullUserState('u1', sync, storage);
    await pullUserState('u1', sync, storage);
    const applies = invokeMock.mock.calls.filter((c) => c[0] === 'applyRemoteBookUserStates');
    expect(applies).toHaveLength(2);
    expect(applies[0]).toEqual(applies[1]);
    expect(storage.map.get(userStateCursorKey('u1'))).toBe(T);
  });

  it('does nothing when gated or when nothing changed', async () => {
    await pullUserState('u1', { fetchChangesSince: async () => null });
    await pullUserState('u1', {
      fetchChangesSince: async () => emptyChanges(null),
    });
    expect(invokeMock).not.toHaveBeenCalled();
  });
});

describe('backfillUserState', () => {
  it('queues stamped local state once per user', async () => {
    invokeMock.mockImplementation(async (cmd: string) => {
      if (cmd === 'listStampedBookUserStates')
        return [
          {
            bookId: 'b1',
            rating: null,
            ratingUpdatedAt: null,
            readingStatus: null,
            readingStatusUpdatedAt: null,
            isFavorite: true,
            favoriteUpdatedAt: T,
          },
        ];
      if (cmd === 'listCollections') return [favorites, userCollection];
      if (cmd === 'listCollectionMemberships')
        return [{ collectionRemoteId: UUID, bookId: 'b1', updatedAt: T }];
      return undefined;
    });
    const addCoalesced = vi.fn().mockResolvedValue('r');
    const store = new Map<string, string>();
    const storage = {
      getItem: (k: string) => store.get(k) ?? null,
      setItem: (k: string, v: string) => void store.set(k, v),
    };
    expect(await backfillUserState('u1', { addCoalesced }, storage)).toBe(3);
    expect(addCoalesced.mock.calls.map((c) => c[0])).toEqual([
      'BOOK_USER_STATE',
      'COLLECTION',
      'COLLECTION_BOOK',
    ]);
    expect(await backfillUserState('u1', { addCoalesced }, storage)).toBe(0);
  });
});

describe('compositeKeysetAfterFilter', () => {
  it('breaks ties on both key columns', () => {
    const filter = compositeKeysetAfterFilter(
      { updatedAt: T, id: `${UUID}|book|1` },
      'collection_id',
      'user_book_id',
    );
    expect(filter).toContain(`collection_id.eq."${UUID}",user_book_id.gt."book|1"`);
    expect(filter.startsWith(`updated_at.gt."${T}"`)).toBe(true);
  });
});

describe('remote collection with membership in one pull', () => {
  it('shows the membership for a collection created on another device', async () => {
    const localCollections: CollectionDto[] = [favorites];
    const members: { collectionRemoteId: string; bookId: string; updatedAt: string }[] = [];
    invokeMock.mockImplementation(async (cmd: string, args: Record<string, unknown>) => {
      if (cmd === 'applyRemoteCollections') {
        const { collections, memberships } = args as {
          collections: { remoteId: string; name: string }[];
          memberships: { collectionRemoteId: string; bookId: string; updatedAt: string }[];
        };
        for (const c of collections)
          localCollections.push({ ...userCollection, id: 9, name: c.name, remoteId: c.remoteId });
        for (const m of memberships)
          if (localCollections.some((c) => c.remoteId === m.collectionRemoteId)) members.push(m);
        return undefined;
      }
      if (cmd === 'listCollections') return localCollections;
      if (cmd === 'listCollectionMemberships') return members;
      return undefined;
    });
    const sync = {
      fetchChangesSince: vi.fn().mockResolvedValue({
        syncedUntil: T,
        books: [],
        bookMetadata: [],
        collections: [
          {
            remoteId: UUID,
            name: 'Prueba sync',
            color: null,
            createdAt: T,
            updatedAt: T,
            deletedAt: null,
          },
        ],
        memberships: [{ collectionRemoteId: UUID, bookId: 'b1', updatedAt: T, deletedAt: null }],
      }),
    };
    const storage = { getItem: () => null, setItem: vi.fn() };

    await pullUserState('u1', sync, storage);

    expect(bookUserState.collections.map((c) => c.name)).toContain('Prueba sync');
    expect(bookUserState.membershipIds?.['b1']).toEqual([9]);
  });
});

describe('immediate upload after user-state writes', () => {
  function build() {
    const flush = vi.fn().mockResolvedValue(undefined);
    const addCoalesced = vi.fn().mockResolvedValue('row');
    const service = new BookUserStateService({
      dao: { addCoalesced },
      userId: () => 'u1',
      now: () => T,
      flush,
    });
    return { flush, addCoalesced, service };
  }

  beforeEach(() => {
    invokeMock.mockReset();
    invokeMock.mockImplementation(async (cmd: string) => {
      if (cmd === 'createCollection' || cmd === 'updateCollection') return userCollection;
      if (cmd === 'listCollections') return [favorites, userCollection];
      return null;
    });
  });

  const cases: [string, (s: BookUserStateService) => Promise<unknown>][] = [
    ['setRating', (s) => s.setRating('b1', 4)],
    ['setStatus', (s) => s.setStatus('b1', 'reading')],
    ['setFavorite', (s) => s.setFavorite('b1', true)],
    ['createCollection', (s) => s.createCollection('Lista')],
    ['renameCollection', (s) => s.renameCollection(7, 'Nueva')],
    ['deleteCollection', (s) => s.deleteCollection(7)],
    ['addBookToCollection', (s) => s.addBookToCollection('b1', 7)],
    ['removeBookFromCollection', (s) => s.removeBookFromCollection('b1', 7)],
  ];

  it.each(cases)('%s flushes the outbox once, after queueing', async (_name, run) => {
    const { flush, addCoalesced, service } = build();
    await run(service);
    await Promise.resolve();
    expect(addCoalesced).toHaveBeenCalled();
    expect(flush).toHaveBeenCalledTimes(1);
  });

  it('coalesces several writes in the same tick into one flush', async () => {
    const { flush, service } = build();
    await Promise.all([service.setRating('b1', 3), service.setStatus('b1', 'reading')]);
    await Promise.resolve();
    expect(flush).toHaveBeenCalledTimes(1);
  });
});
