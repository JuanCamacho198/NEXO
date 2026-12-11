/**
 * IPC shape of the bookmark commands.
 *
 * Rust declares `saveBookmark(payload: SaveBookmarkInput)` with
 * `{ id?, bookId, page, position, title?, cfiLocation?, locatorJson? }` and
 * answers bookmarks with `page`, not `pageNumber`. The client sent
 * `{ bookmark: { pageNumber, … } }`, which Rust rejected with "missing required
 * key payload" on every save — bookmarks never saved, on any book. The reader
 * tests mock the port, so only a test one layer lower can see the boundary.
 */
import { beforeEach, describe, expect, it, vi } from 'vitest';

const invoke = vi.hoisted(() => vi.fn());

vi.mock('$lib/shared/api/invokeWrapper', () => ({ invoke }));
vi.mock('$lib/services/supabase', () => ({ getSessionClient: vi.fn(() => ({})) }));
vi.mock('$lib/services/devices', () => ({
  renameDevice: vi.fn(),
  listDevices: vi.fn(),
  isDeviceStale: vi.fn(),
  removeDevice: vi.fn(),
}));

const { saveBookmark, listBookmarks } = await import('$lib/shared/api/tauriClient');

describe('bookmark IPC shape', () => {
  beforeEach(() => invoke.mockReset());

  it('sends saveBookmark as the `payload` Rust declares, with its field names', async () => {
    invoke.mockResolvedValue({});

    await saveBookmark({
      id: 'bm-1',
      bookId: 'book-1',
      pageNumber: 11,
      title: 'Capítulo 3',
      createdAt: '2026-11-30T12:00:00Z',
      cfiLocation: null,
      locatorJson: null,
    });

    expect(invoke).toHaveBeenCalledWith('saveBookmark', {
      payload: {
        id: 'bm-1',
        bookId: 'book-1',
        page: 11,
        position: 0,
        title: 'Capítulo 3',
        cfiLocation: null,
        locatorJson: null,
      },
      updatedAtMs: expect.any(Number),
    });
  });

  it('reads the `page` Rust answers with as `pageNumber`', async () => {
    invoke.mockResolvedValue([
      {
        id: 'bm-1',
        bookId: 'book-1',
        page: 11,
        position: 0,
        title: null,
        createdAt: '2026-11-30T12:00:00Z',
        cfiLocation: null,
        locatorJson: null,
        updatedAt: '2026-11-30T12:00:00Z',
      },
    ]);

    const [row] = await listBookmarks('book-1');

    expect(invoke).toHaveBeenCalledWith('listBookmarks', { bookId: 'book-1' });
    expect(row).toMatchObject({ id: 'bm-1', bookId: 'book-1', pageNumber: 11 });
    expect(row.title).toBeUndefined();
  });
});
