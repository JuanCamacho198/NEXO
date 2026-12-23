import { untrack } from 'svelte';
import { formatTrackDuration } from '$lib/shared/books/audiobookFormat';
import { audioBookmarkLocation, audiobookProgressOf } from '$lib/shared/sync/audiobookProgress';
import type { MessageKey } from '$lib/shared/i18n/messages.en';
import {
  createBookmarksState,
  type BookmarkItem,
} from '$lib/features/reader/chrome/bookmarksState.svelte';
import type { AudiobookPlayerStore } from './audiobookPlayerStore.svelte';

type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;
export type AudiobookBookmarksState = ReturnType<typeof createBookmarksState>;

export function useAudiobookBookmarks(params: {
  getBookId: () => string | null;
  getPlayer: () => AudiobookPlayerStore;
  getBookmarks: () => AudiobookBookmarksState;
  getT: () => Translate;
}): {
  readonly audioBookmarks: BookmarkItem[];
  readonly bookmarkToast: string | null;
  addBookmark(): Promise<void>;
  removeBookmark(id: string): void;
} {
  let bookmarkToast = $state<string | null>(null);
  let bookmarkBusy = $state(false);

  const audioBookmarks = $derived.by((): BookmarkItem[] => params.getBookmarks().bookmarksList);

  $effect(() => {
    const id = params.getBookId();
    if (!id) return;
    untrack(() => {
      void params.getBookmarks().loadBookmarks(id);
    });
  });

  $effect(() => {
    if (bookmarkToast === null) return;
    const timer = setTimeout(() => {
      bookmarkToast = null;
    }, 2800);
    return () => clearTimeout(timer);
  });

  async function addBookmark(): Promise<void> {
    const bookId = params.getBookId();
    const player = params.getPlayer();
    const bookmarks = params.getBookmarks();
    const t = params.getT();
    if (!bookId || !player.bookId || player.tracks.length === 0 || bookmarkBusy) return;
    bookmarkBusy = true;
    try {
      const trackIndex = Math.max(0, player.currentTrackIndex);
      const positionMs = Math.max(0, Math.round(player.positionMs));
      const progress = audiobookProgressOf(trackIndex, positionMs, player.tracks);
      const position =
        player.totalDurationMs > 0
          ? Math.min(1, Math.max(0, player.totalElapsedMs / player.totalDurationMs))
          : undefined;
      await bookmarks.addBookmark(bookId, trackIndex, {
        cfiLocation: audioBookmarkLocation(trackIndex, positionMs),
        locatorJson: progress?.locatorJson ?? null,
        title: player.currentTrack?.title,
        position,
      });
      bookmarkToast = t('audiobook.player.bookmarkSaved', {
        time: formatTrackDuration(positionMs),
      });
    } finally {
      bookmarkBusy = false;
    }
  }

  function removeBookmark(id: string): void {
    const bookId = params.getBookId();
    if (!bookId) return;
    void params.getBookmarks().removeBookmark(id, bookId);
  }

  return {
    get audioBookmarks() {
      return audioBookmarks;
    },
    get bookmarkToast() {
      return bookmarkToast;
    },
    addBookmark,
    removeBookmark,
  };
}
