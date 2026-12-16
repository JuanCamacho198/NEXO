import { describe, expect, it, vi } from 'vitest';

vi.mock('$lib/shared/stores/AuthState.svelte', () => ({ authState: { userId: 'u1' } }));

import { enqueueBookMetadataPush } from '$lib/shared/sync/bookMetadataPush';
import {
  draftFromBook,
  buildUpdatedBook,
  parseTags,
} from '$lib/features/library/components/editMetadataForm';
import type { LibraryBookDto } from '$lib/shared/types';

const deps = (userId: string | null) => {
  const addCoalesced = vi.fn().mockResolvedValue('row');
  return {
    addCoalesced,
    deps: { dao: { addCoalesced }, userId: () => userId, now: () => '2026-12-10T10:00:00.000Z' },
  };
};

describe('enqueueBookMetadataPush', () => {
  it('queues one coalesced upsert with the owner and values', async () => {
    const { addCoalesced, deps: d } = deps('u1');
    await enqueueBookMetadataPush('b1', { description: 'x', publisher: null, tags: ['a'] }, {}, d);
    const [type, id, op, json] = addCoalesced.mock.calls[0] as string[];
    expect([type, id, op]).toEqual(['BOOK_METADATA', 'b1', 'UPSERT']);
    expect(JSON.parse(json)).toEqual({
      userId: 'u1',
      description: 'x',
      publisher: null,
      tags: ['a'],
      fillOnly: false,
      updatedAt: '2026-12-10T10:00:00.000Z',
    });
  });

  it('marks a backfill push as fill-only', async () => {
    const { addCoalesced, deps: d } = deps('u1');
    await enqueueBookMetadataPush(
      'b1',
      { description: 'x', publisher: null, tags: [] },
      { fillOnly: true },
      d,
    );
    expect(JSON.parse((addCoalesced.mock.calls[0] as string[])[3]).fillOnly).toBe(true);
  });

  it('queues nothing when signed out', async () => {
    const { addCoalesced, deps: d } = deps(null);
    await enqueueBookMetadataPush('b1', { description: null, publisher: null, tags: [] }, {}, d);
    expect(addCoalesced).not.toHaveBeenCalled();
  });
});

describe('edit draft for synopsis, publisher and tags', () => {
  const book = {
    id: 'b1',
    title: 'T',
    author: 'A',
    format: 'epub',
    currentPage: 0,
    totalPages: 0,
    progressPercentage: 0,
    coverPath: null,
    minutesRead: 0,
    updatedAt: '',
    createdAt: '',
    description: 'Sinopsis',
    publisher: 'Ed',
    tags: ['uno', 'dos'],
  } as LibraryBookDto;

  it('round-trips the three fields and clears blanks', () => {
    const initial = draftFromBook(book);
    expect(initial.tags).toBe('uno, dos');
    const draft = { ...initial, description: '  ', publisher: 'Nueva', tags: 'dos; tres, DOS' };
    const updated = buildUpdatedBook(book, draft, initial);
    expect(updated.description).toBeNull();
    expect(updated.publisher).toBe('Nueva');
    expect(updated.tags).toEqual(['dos', 'tres']);
    expect(parseTags('')).toEqual([]);
  });
});
