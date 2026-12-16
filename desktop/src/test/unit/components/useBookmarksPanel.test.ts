import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest';

vi.mock('$lib/shared/api/tauriClient', () => ({
  listBookmarks: vi.fn().mockResolvedValue([]),
  saveBookmark: vi.fn().mockResolvedValue(undefined),
  deleteBookmark: vi.fn().mockResolvedValue(undefined),
}));

vi.mock('$lib/shared/stores/AuthState.svelte', () => ({
  authState: { userId: 'user-1' },
}));

vi.mock('$lib/shared/outbox/SyncOutboxDao', () => ({
  SyncOutboxDao: class {
    add = vi.fn().mockResolvedValue('id');
  },
}));

import { createBookmarksPanel } from '$lib/features/reader/chrome/useBookmarksPanel.svelte';
import { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';

describe('useBookmarksPanel', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.clearAllMocks();
  });

  it('toggleBookmarks flips open; close and open set it', () => {
    const p = createBookmarksPanel({});
    expect(p.showBookmarks).toBe(false);
    p.toggleBookmarks();
    expect(p.showBookmarks).toBe(true);
    p.toggleBookmarks();
    expect(p.showBookmarks).toBe(false);
    p.openBookmarks();
    expect(p.showBookmarks).toBe(true);
    p.closeBookmarks();
    expect(p.showBookmarks).toBe(false);
  });

  it('bookmarksState delegates loadBookmarks via outboxDao single instance', async () => {
    const outbox = new SyncOutboxDao();
    const p = createBookmarksPanel({ outboxDao: outbox });
    expect(p.bookmarksState).toBeDefined();
    expect(p.bookmarksState.bookmarksList).toEqual([]);
    // loadBookmarks should be callable (mocked listBookmarks returns [])
    await p.bookmarksState.loadBookmarks('book-1');
    expect(p.bookmarksState.bookmarksLoading).toBe(false);
    p.cleanup();
  });
});
