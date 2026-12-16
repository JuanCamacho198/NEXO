/**
 * Catch-up pull: the desktop pulls every row changed since its last successful
 * pull (minus a clock-skew overlap) and applies it through the realtime apply
 * path, so changes made on the phone while the desktop was closed show up.
 */
import { describe, it, expect, vi, beforeAll, beforeEach, afterEach } from 'vitest';
import type { ViewerPort } from '$lib/shared/ports/ViewerPort';

const mockHasLiveSession = vi.fn<() => boolean>();
const mockAuthUserId = vi.fn<() => string | null>();

let tables: Record<string, { data: unknown[] | null; error: unknown }>;
let client: ReturnType<typeof makeClient>;

vi.mock('$lib/services/supabase', () => ({
  getSessionClient: () => client.client,
  hasLiveSession: () => mockHasLiveSession(),
}));

vi.mock('$lib/shared/stores/AuthState.svelte', () => ({
  authState: {
    get userId(): string | null {
      return mockAuthUserId();
    },
  },
}));

vi.mock('$lib/shared/ports/adapters/tauri/TauriViewerAdapter', () => ({
  TauriViewerAdapter: class {},
}));

vi.mock('$lib/shared/sync/userStatePull', () => ({
  pullUserState: vi.fn().mockResolvedValue(undefined),
  backfillUserState: vi.fn().mockResolvedValue(0),
}));

vi.mock('$lib/shared/sync/addonPull', () => ({
  pullAddons: vi.fn().mockResolvedValue(0),
  backfillAddons: vi.fn().mockResolvedValue(0),
}));

vi.mock('$lib/shared/logger/Logger', () => ({
  logger: { debug: vi.fn(), info: vi.fn(), warn: vi.fn(), error: vi.fn() },
}));

function makeClient() {
  const gt = vi.fn();
  const statusCallbacks: Array<(status: string) => void> = [];
  const from = vi.fn((table: string) => {
    const chain = {
      select: () => chain,
      eq: () => chain,
      gt: (column: string, value: string) => {
        gt(table, column, value);
        return chain;
      },
      or: () => chain,
      order: () => chain,
      limit: () => Promise.resolve(tables[table] ?? { data: [], error: null }),
    };
    return chain;
  });
  const channel = {
    on: vi.fn().mockReturnThis(),
    subscribe: vi.fn((cb?: (status: string) => void) => {
      if (cb) statusCallbacks.push(cb);
      return channel;
    }),
    unsubscribe: vi.fn(),
  };
  return {
    client: { from, channel: vi.fn(() => channel), removeChannel: vi.fn() },
    from,
    gt,
    statusCallbacks,
    channel,
  };
}

function makeViewerPort() {
  return {
    getProgress: vi.fn().mockResolvedValue(null),
    upsertProgress: vi.fn().mockResolvedValue(undefined),
    saveBookmark: vi.fn().mockResolvedValue(undefined),
    deleteBookmark: vi.fn().mockResolvedValue(undefined),
    upsertRemoteHighlights: vi.fn().mockResolvedValue({}),
    upsertRemoteReadingSessions: vi.fn().mockResolvedValue(0),
    saveHighlight: vi.fn().mockResolvedValue(undefined),
    deleteHighlight: vi.fn().mockResolvedValue(undefined),
  };
}

const storage = new Map<string, string>();
const NOW = Date.parse('2026-12-04T10:00:00.000Z');

let mod: typeof import('$lib/shared/stores/ReaderSyncState.svelte');

// Compiling the .svelte.ts store is slow under a loaded runner; load it once,
// outside the per-test timeout, so a slow import cannot leak into the next test.
beforeAll(async () => {
  mod = await import('$lib/shared/stores/ReaderSyncState.svelte');
}, 60_000);

function makeState(viewerPort = makeViewerPort()) {
  const state = new mod.ReaderSyncState({ viewerPort: viewerPort as unknown as ViewerPort });
  return { state, viewerPort };
}

beforeEach(() => {
  vi.clearAllMocks();
  storage.clear();
  vi.stubGlobal('localStorage', {
    getItem: (k: string) => storage.get(k) ?? null,
    setItem: (k: string, v: string) => void storage.set(k, v),
    removeItem: (k: string) => void storage.delete(k),
  });
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(NOW);
  mockHasLiveSession.mockReturnValue(true);
  mockAuthUserId.mockReturnValue('u1');
  tables = {};
  client = makeClient();
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('catch-up pull', () => {
  it('asks every table for rows synced since the stored server cursor minus the overlap', async () => {
    const { readingDataCursorKey, CATCH_UP_OVERLAP_MS } = mod;
    storage.set(readingDataCursorKey('u1'), '2026-12-04T09:00:00.000Z');
    const { state } = makeState();

    await state.catchUp();

    const expectedSince = new Date(
      Date.parse('2026-12-04T09:00:00.000Z') - CATCH_UP_OVERLAP_MS,
    ).toISOString();
    expect(client.gt.mock.calls).toEqual(
      expect.arrayContaining([
        ['reading_progress', 'synced_at', expectedSince],
        ['bookmarks', 'synced_at', expectedSince],
        ['highlights', 'synced_at', expectedSince],
        ['reading_sessions', 'synced_at', expectedSince],
      ]),
    );
    expect(client.gt).toHaveBeenCalledTimes(4);
  });

  it('ignores the device-clock lastPull and pulls everything on the first run after upgrade', async () => {
    const { lastPullKey } = mod;
    storage.set(lastPullKey('u1'), '2026-12-04T09:00:00.000Z');
    const { state } = makeState();

    await state.catchUp();

    expect(client.gt).toHaveBeenCalledWith(
      'reading_progress',
      'synced_at',
      new Date(0).toISOString(),
    );
  });

  it('stores the highest server synced_at as the cursor, even when updated_at is older', async () => {
    const { readingDataCursorKey } = mod;
    tables.bookmarks = {
      data: [
        {
          id: 'bm1',
          user_id: 'u1',
          book_id: 'book-1',
          cfi_location: 'c',
          updated_at: '2020-01-01T00:00:00.000Z',
          synced_at: '2026-12-04T09:59:00.000Z',
        },
      ],
      error: null,
    };
    const { state, viewerPort } = makeState();

    await state.catchUp();

    expect(viewerPort.saveBookmark).toHaveBeenCalled();
    expect(storage.get(readingDataCursorKey('u1'))).toBe('2026-12-04T09:59:00.000Z');
  });

  it('keeps the cursor when a table fails to fetch', async () => {
    const { readingDataCursorKey } = mod;
    storage.set(readingDataCursorKey('u1'), '2026-12-04T09:00:00.000Z');
    tables.bookmarks = { data: null, error: new Error('boom') };
    const { state } = makeState();

    await state.catchUp();

    expect(storage.get(readingDataCursorKey('u1'))).toBe('2026-12-04T09:00:00.000Z');
  });

  it('applies pulled rows through the realtime apply path, soft deletes included', async () => {
    tables.reading_progress = {
      data: [
        {
          id: 'p1',
          user_id: 'u1',
          book_id: 'book-1',
          cfi_location: 'cfi',
          percentage: 0.42,
          updated_at: '2026-12-04T09:30:00.000Z',
        },
      ],
      error: null,
    };
    tables.bookmarks = {
      data: [
        {
          id: 'b1',
          user_id: 'u1',
          book_id: 'book-1',
          cfi_location: 'cfi-b',
          deleted_at: '2026-12-04T09:31:00.000Z',
          updated_at: '2026-12-04T09:31:00.000Z',
        },
      ],
      error: null,
    };
    tables.highlights = {
      data: [
        {
          id: 'h1',
          user_id: 'u1',
          book_id: 'book-1',
          text_content: 't',
          color: '#fff',
          updated_at: '2026-12-04T09:32:00.000Z',
        },
      ],
      error: null,
    };
    tables.reading_sessions = {
      data: [
        {
          id: 's1',
          user_id: 'u1',
          book_id: 'book-1',
          started_at: 'x',
          duration_minutes: 5,
          date: '2026-12-04',
          updated_at: '2026-12-04T09:33:00.000Z',
        },
      ],
      error: null,
    };
    const { state, viewerPort } = makeState();

    await state.catchUp();

    expect(viewerPort.upsertProgress).toHaveBeenCalledWith(
      expect.objectContaining({ id: 'p1', bookId: 'book-1', percentage: 0.42 }),
    );
    expect(viewerPort.deleteBookmark).toHaveBeenCalledWith('b1');
    expect(viewerPort.upsertRemoteHighlights).toHaveBeenCalledWith([
      expect.objectContaining({ id: 'h1', bookId: 'book-1' }),
    ]);
    expect(viewerPort.upsertRemoteReadingSessions).toHaveBeenCalledWith([
      expect.objectContaining({ id: 's1', bookId: 'book-1' }),
    ]);
    // Same dedupe map as realtime: a realtime echo of the same row is now a no-op.
    expect(state.appliedRemote.get('progress:book-1')).toBe('2026-12-04T09:30:00.000Z');
    expect(state.appliedRemote.get('bookmark:b1')).toBe('2026-12-04T09:31:00.000Z');
  });

  it('skips a pulled row that realtime already applied at the same or newer time', async () => {
    tables.reading_progress = {
      data: [
        {
          id: 'p1',
          user_id: 'u1',
          book_id: 'book-1',
          cfi_location: 'cfi',
          percentage: 0.1,
          updated_at: '2026-12-04T09:30:00.000Z',
        },
      ],
      error: null,
    };
    const { state, viewerPort } = makeState();
    state.appliedRemote.set('progress:book-1', '2026-12-04T09:40:00.000Z');

    await state.catchUp();

    expect(viewerPort.upsertProgress).not.toHaveBeenCalled();
  });

  it('advances lastPull to the pull start only when every table succeeded', async () => {
    const { lastPullKey } = mod;
    const { state } = makeState();

    await state.catchUp();

    expect(storage.get(lastPullKey('u1'))).toBe(new Date(NOW).toISOString());
  });

  it('keeps lastPull when a table fails to fetch', async () => {
    const { lastPullKey } = mod;
    storage.set(lastPullKey('u1'), '2026-12-04T09:00:00.000Z');
    tables.bookmarks = { data: null, error: new Error('boom') };
    const { state } = makeState();

    await state.catchUp();

    expect(storage.get(lastPullKey('u1'))).toBe('2026-12-04T09:00:00.000Z');
  });

  it('keeps lastPull when highlights fail to apply locally', async () => {
    const { lastPullKey } = mod;
    tables.highlights = {
      data: [
        {
          id: 'h1',
          user_id: 'u1',
          book_id: 'book-1',
          text_content: 't',
          color: '#fff',
          updated_at: '2026-12-04T09:32:00.000Z',
        },
      ],
      error: null,
    };
    const viewerPort = makeViewerPort();
    viewerPort.upsertRemoteHighlights.mockRejectedValue(new Error('ipc down'));
    const { state } = makeState(viewerPort);

    await state.catchUp();

    expect(storage.has(lastPullKey('u1'))).toBe(false);
  });

  it('does not pull without a live session', async () => {
    mockHasLiveSession.mockReturnValue(false);
    const { state } = makeState();

    await state.catchUp();

    expect(client.from).not.toHaveBeenCalled();
  });

  it('does not pull without a signed-in user', async () => {
    mockAuthUserId.mockReturnValue(null);
    const { state } = makeState();

    await state.catchUp();

    expect(client.from).not.toHaveBeenCalled();
  });

  it('runs one pull for concurrent triggers', async () => {
    const { state } = makeState();

    await Promise.all([state.catchUp(), state.catchUp(), state.catchUp()]);

    expect(client.from).toHaveBeenCalledTimes(4);
  });

  it('pulls when a realtime channel subscribes again after an error', async () => {
    const { state } = makeState();
    state.subscribeToRemoteProgress();
    const status = client.statusCallbacks[0]!;

    status('SUBSCRIBED');
    expect(client.from).not.toHaveBeenCalled();

    status('CHANNEL_ERROR');
    status('SUBSCRIBED');
    await vi.waitFor(() => expect(client.from).toHaveBeenCalledTimes(4));
  });
});

describe('remote progress against newer local progress', () => {
  const LOCAL_AT = '2026-12-04T09:30:00.000Z';

  function remoteRow(updatedAt: string) {
    return {
      id: 'p-remote',
      user_id: 'u1',
      book_id: 'book-1',
      cfi_location: 'cfi-remote',
      percentage: 0.2,
      updated_at: updatedAt,
    };
  }

  function stateWithLocalProgress() {
    const viewerPort = makeViewerPort();
    viewerPort.getProgress.mockResolvedValue({
      id: 'p-local',
      bookId: 'book-1',
      cfiLocation: 'cfi-local',
      percentage: 0.6,
      updatedAt: LOCAL_AT,
    });
    return makeState(viewerPort);
  }

  async function pull(updatedAt: string) {
    tables.reading_progress = { data: [remoteRow(updatedAt)], error: null };
    const { state, viewerPort } = stateWithLocalProgress();
    await state.catchUp();
    return viewerPort;
  }

  async function deliverRealtime(updatedAt: string) {
    const { state, viewerPort } = stateWithLocalProgress();
    state.subscribeToRemoteProgress();
    const onChange = client.channel.on.mock.calls[0]![2] as (payload: {
      new: Record<string, unknown>;
    }) => void;
    onChange({ new: remoteRow(updatedAt) });
    await vi.waitFor(() => expect(viewerPort.getProgress).toHaveBeenCalledWith('book-1'));
    await Promise.resolve();
    return viewerPort;
  }

  it.each([
    ['catch-up', pull],
    ['realtime', deliverRealtime],
  ])('%s: an older remote does not overwrite local', async (_path, deliver) => {
    const viewerPort = await deliver('2026-12-04T09:00:00.000Z');
    expect(viewerPort.upsertProgress).not.toHaveBeenCalled();
  });

  it.each([
    ['catch-up', pull],
    ['realtime', deliverRealtime],
  ])('%s: a newer remote overwrites local', async (_path, deliver) => {
    const viewerPort = await deliver('2026-12-04T09:45:00.000Z');
    expect(viewerPort.upsertProgress).toHaveBeenCalledWith(
      expect.objectContaining({ bookId: 'book-1', cfiLocation: 'cfi-remote' }),
    );
  });

  it.each([
    ['catch-up', pull],
    ['realtime', deliverRealtime],
  ])('%s: an equal timestamp keeps local', async (_path, deliver) => {
    const viewerPort = await deliver(LOCAL_AT);
    expect(viewerPort.upsertProgress).not.toHaveBeenCalled();
  });
});
