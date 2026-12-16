import { describe, expect, it, vi } from 'vitest';

vi.mock('$lib/services/supabase', () => ({ getSessionClient: vi.fn() }));
vi.mock('$lib/shared/logger/Logger', () => ({ logger: { warn: vi.fn() } }));

import { TourState, unionTourIds, type TourRemote } from '$lib/features/tours/tourState.svelte';

function memoryStorage(): Storage & { data: Map<string, string> } {
  const data = new Map<string, string>();
  return {
    data,
    get length() {
      return data.size;
    },
    clear: () => data.clear(),
    key: (i: number) => [...data.keys()][i] ?? null,
    getItem: (k: string) => data.get(k) ?? null,
    setItem: (k: string, v: string) => void data.set(k, v),
    removeItem: (k: string) => void data.delete(k),
  };
}

function fakeRemote(server: string[] = []): TourRemote & { calls: string[]; down: boolean } {
  const remote = {
    calls: [] as string[],
    down: false,
    async fetch(): Promise<string[]> {
      remote.calls.push('fetch');
      if (remote.down) throw new Error('column completed_tours does not exist');
      return [...server];
    },
    async mark(id: string): Promise<string[]> {
      remote.calls.push(`mark:${id}`);
      if (remote.down) throw new Error('function mark_tour_completed does not exist');
      if (!server.includes(id)) server.push(id);
      return [...server];
    },
    async reset(): Promise<void> {
      remote.calls.push('reset');
      if (remote.down) throw new Error('offline');
      server.length = 0;
    },
  };
  return remote;
}

function make(
  remote: TourRemote,
  storage = memoryStorage(),
): { tours: TourState; storage: ReturnType<typeof memoryStorage>; warn: ReturnType<typeof vi.fn> } {
  const warn = vi.fn();
  return { tours: new TourState({ remote, storage, warn }), storage, warn };
}

describe('tourState', () => {
  it('unions without duplicates', () => {
    expect(unionTourIds(['a', 'b'], ['b', 'c'])).toEqual(['a', 'b', 'c']);
  });

  it('on sign-in merges server and local, and uploads local-only ids', async () => {
    const remote = fakeRemote(['reader_v1']);
    const storage = memoryStorage();
    storage.setItem('nexo.tours.completed.u1', JSON.stringify(['library_v1']));
    const { tours } = make(remote, storage);

    await tours.activate('u1', true);

    expect(tours.completed.sort()).toEqual(['library_v1', 'reader_v1']);
    expect(JSON.parse(storage.getItem('nexo.tours.completed.u1') ?? '[]').sort()).toEqual([
      'library_v1',
      'reader_v1',
    ]);
    expect(remote.calls).toEqual(['fetch', 'mark:library_v1']);
  });

  it('anonymous session uses the local cache and never calls the server', async () => {
    const remote = fakeRemote();
    const { tours, storage } = make(remote);

    await tours.activate('anon-id', false);
    await tours.complete('library_v1');

    expect(tours.userKey).toBe('local');
    expect(storage.getItem('nexo.tours.completed.local')).toBe('["library_v1"]');
    expect(remote.calls).toEqual([]);
  });

  it('fails soft when the server is down: keeps local, queues, never throws', async () => {
    const remote = fakeRemote();
    remote.down = true;
    const { tours, storage, warn } = make(remote);

    await expect(tours.activate('u1', true)).resolves.toBeUndefined();
    await expect(tours.complete('library_v1')).resolves.toBeUndefined();

    expect(tours.isCompleted('library_v1')).toBe(true);
    expect(storage.getItem('nexo.tours.completed.u1')).toBe('["library_v1"]');
    expect(tours.pendingOps()).toEqual([{ kind: 'mark', tourId: 'library_v1' }]);
    expect(warn).toHaveBeenCalled();
  });

  it('retries pending ops on the next launch before reading', async () => {
    const remote = fakeRemote();
    remote.down = true;
    const storage = memoryStorage();
    await make(remote, storage).tours.activate('u1', true);
    const first = make(remote, storage).tours;
    await first.activate('u1', true);
    await first.complete('library_v1');

    remote.down = false;
    remote.calls.length = 0;
    const next = make(remote, storage).tours;
    await next.activate('u1', true);

    expect(remote.calls).toEqual(['mark:library_v1', 'fetch']);
    expect(next.pendingOps()).toEqual([]);
  });

  it('reset clears local and server; a failed reset is sent before any later read', async () => {
    const remote = fakeRemote(['library_v1']);
    const { tours, storage } = make(remote);
    await tours.activate('u1', true);

    remote.down = true;
    await tours.reset();
    expect(tours.completed).toEqual([]);
    expect(tours.pendingOps()).toEqual([{ kind: 'reset' }]);

    remote.down = false;
    remote.calls.length = 0;
    const next = make(remote, storage).tours;
    await next.activate('u1', true);
    expect(remote.calls).toEqual(['reset', 'fetch']);
    expect(next.completed).toEqual([]);
  });

  it('skips the read while a pending reset cannot be sent', async () => {
    const remote = fakeRemote(['library_v1']);
    const storage = memoryStorage();
    storage.setItem('nexo.tours.pending.u1', JSON.stringify([{ kind: 'reset' }]));
    remote.down = true;
    const { tours } = make(remote, storage);

    await tours.activate('u1', true);

    expect(remote.calls).toEqual(['reset']);
    expect(tours.completed).toEqual([]);
  });
});
