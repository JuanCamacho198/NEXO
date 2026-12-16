import { describe, expect, it, vi } from 'vitest';

vi.mock('$lib/shared/api/invokeWrapper', () => ({ invoke: vi.fn() }));
vi.mock('$lib/shared/stores/AuthState.svelte', () => ({ authState: { userId: 'u1' } }));

import { runDescriptiveBackfill } from '$lib/shared/books/descriptiveBackfill';

const changedBook = (bookId: string) => ({
  bookId,
  description: 'Sinopsis',
  publisher: null,
  tags: ['Novela'],
});

describe('runDescriptiveBackfill push', () => {
  it('enqueues one push per changed book', async () => {
    const enqueuePush = vi.fn().mockResolvedValue(undefined);
    const invokeBatch = vi
      .fn()
      .mockResolvedValueOnce({
        scanned: 10,
        filled: 3,
        lastId: 'b',
        changed: [changedBook('a'), changedBook('b')],
      })
      .mockResolvedValueOnce({ scanned: 1, filled: 1, lastId: 'c', changed: [changedBook('c')] });
    await runDescriptiveBackfill({ invokeBatch, pause: async () => {}, enqueuePush });
    expect(enqueuePush.mock.calls.map((c) => c[0])).toEqual(['a', 'b', 'c']);
    expect(enqueuePush).toHaveBeenCalledWith('a', {
      description: 'Sinopsis',
      publisher: null,
      tags: ['Novela'],
    });
  });

  it('enqueues nothing when no book changed', async () => {
    const enqueuePush = vi.fn();
    const invokeBatch = vi
      .fn()
      .mockResolvedValue({ scanned: 2, filled: 2, lastId: 'b', changed: [] });
    await runDescriptiveBackfill({ invokeBatch, pause: async () => {}, enqueuePush });
    expect(enqueuePush).not.toHaveBeenCalled();
  });
});
