import { createBookmarksState } from './bookmarksState.svelte';
import { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';
import type { ViewerPort } from '$lib/shared/ports/ViewerPort';

export type BookmarksPanelDeps = {
  outboxDao?: SyncOutboxDao;
  viewerPort?: ViewerPort;
};

export function createBookmarksPanel(deps: BookmarksPanelDeps = {}): {
  readonly bookmarksState: ReturnType<typeof createBookmarksState>;
  showBookmarks: boolean;
  bookmarksPanelEl: HTMLElement | undefined;
  toggleBookmarks(): void;
  closeBookmarks(): void;
  openBookmarks(): void;
  cleanup(): void;
} {
  const outboxDao = deps.outboxDao ?? new SyncOutboxDao();
  const bookmarksState = createBookmarksState({ outboxDao, viewerPort: deps.viewerPort });

  let showBookmarks = $state(false);
  let bookmarksPanelEl = $state<HTMLElement | undefined>(undefined);

  return {
    get bookmarksState() {
      return bookmarksState;
    },
    get showBookmarks() {
      return showBookmarks;
    },
    set showBookmarks(v: boolean) {
      showBookmarks = v;
    },
    get bookmarksPanelEl() {
      return bookmarksPanelEl;
    },
    set bookmarksPanelEl(v: HTMLElement | undefined) {
      bookmarksPanelEl = v;
    },
    toggleBookmarks: () => (showBookmarks = !showBookmarks),
    closeBookmarks: () => (showBookmarks = false),
    openBookmarks: () => (showBookmarks = true),
    // The page ribbon replaced the timed "added" toast; nothing is left to tear down.
    cleanup: () => {},
  };
}

export type BookmarksPanel = ReturnType<typeof createBookmarksPanel>;
