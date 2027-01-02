import { untrack } from 'svelte';
import { formatTrackDuration } from '$lib/shared/books/audiobookFormat';
import {
  audioBookmarkLocation,
  audiobookProgressOf,
  parseAudioPosition,
} from '$lib/shared/sync/audiobookProgress';
import type { MessageKey } from '$lib/shared/i18n/messages.en';
import {
  createBookmarksState,
  type BookmarkItem,
} from '$lib/features/reader/chrome/bookmarksState.svelte';
import type { AudiobookPlayerStore } from './audiobookPlayerStore.svelte';

type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;
export type AudiobookBookmarksState = ReturnType<typeof createBookmarksState>;

export type SavedAudioBookmarkInfo = {
  id: string;
  trackIndex: number;
  positionMs: number;
  cfiLocation: string;
  locatorJson: string | null;
  position?: number;
};

export function useAudiobookBookmarks(params: {
  getBookId: () => string | null;
  getPlayer: () => AudiobookPlayerStore;
  getBookmarks: () => AudiobookBookmarksState;
  getT: () => Translate;
}): {
  readonly audioBookmarks: BookmarkItem[];
  readonly chapterBookmarkCount: number;
  readonly bookmarkToast: string | null;
  readonly bookmarkJustSaved: boolean;
  readonly lastSavedBookmark: SavedAudioBookmarkInfo | null;
  readonly noteEditorOpen: boolean;
  addBookmark(): Promise<void>;
  removeBookmark(id: string): void;
  undoLastBookmark(): void;
  openNoteEditor(): void;
  closeNoteEditor(): void;
  saveBookmarkNote(note: string): Promise<void>;
} {
  let bookmarkToast = $state<string | null>(null);
  let bookmarkJustSaved = $state(false);
  let lastSavedBookmark = $state<SavedAudioBookmarkInfo | null>(null);
  let noteEditorOpen = $state(false);
  let bookmarkBusy = $state(false);

  const audioBookmarks = $derived.by((): BookmarkItem[] => params.getBookmarks().bookmarksList);

  const chapterBookmarkCount = $derived.by((): number => {
    const trackIndex = params.getPlayer().currentTrackIndex;
    return audioBookmarks.filter((bookmark) => {
      const pos = parseAudioPosition(bookmark.cfiLocation);
      return pos !== null && pos.trackIndex === trackIndex;
    }).length;
  });

  $effect(() => {
    const id = params.getBookId();
    if (!id) return;
    untrack(() => {
      void params.getBookmarks().loadBookmarks(id);
    });
  });

  $effect(() => {
    if (bookmarkToast === null || noteEditorOpen) return;
    const timer = setTimeout(() => {
      bookmarkToast = null;
      lastSavedBookmark = null;
    }, 4500);
    return () => clearTimeout(timer);
  });

  $effect(() => {
    if (!bookmarkJustSaved) return;
    const timer = setTimeout(() => {
      bookmarkJustSaved = false;
    }, 700);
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
      const cfiLocation = audioBookmarkLocation(trackIndex, positionMs);
      const locatorJson = progress?.locatorJson ?? null;
      const existingIds = new Set(bookmarks.bookmarksList.map((item) => item.id));
      await bookmarks.addBookmark(bookId, trackIndex, {
        cfiLocation,
        locatorJson,
        title: player.currentTrack?.title,
        position,
      });
      const added =
        bookmarks.bookmarksList.find((item) => !existingIds.has(item.id)) ??
        bookmarks.bookmarksList.find((item) => item.cfiLocation === cfiLocation) ??
        null;
      lastSavedBookmark = added
        ? { id: added.id, trackIndex, positionMs, cfiLocation, locatorJson, position }
        : null;
      noteEditorOpen = false;
      bookmarkJustSaved = true;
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

  function undoLastBookmark(): void {
    const saved = lastSavedBookmark;
    const bookId = params.getBookId();
    noteEditorOpen = false;
    bookmarkToast = null;
    lastSavedBookmark = null;
    if (!saved || !bookId) return;
    void params.getBookmarks().removeBookmark(saved.id, bookId);
  }

  function openNoteEditor(): void {
    if (!lastSavedBookmark) return;
    noteEditorOpen = true;
  }

  function closeNoteEditor(): void {
    noteEditorOpen = false;
  }

  async function saveBookmarkNote(note: string): Promise<void> {
    const saved = lastSavedBookmark;
    const bookId = params.getBookId();
    const bookmarks = params.getBookmarks();
    const trimmed = note.trim();
    noteEditorOpen = false;
    if (!saved || !bookId || trimmed === '') return;
    await bookmarks.removeBookmark(saved.id, bookId);
    await bookmarks.addBookmark(bookId, saved.trackIndex, {
      cfiLocation: saved.cfiLocation,
      locatorJson: saved.locatorJson,
      title: trimmed,
      position: saved.position,
    });
    bookmarkToast = null;
    lastSavedBookmark = null;
  }

  return {
    get audioBookmarks() {
      return audioBookmarks;
    },
    get chapterBookmarkCount() {
      return chapterBookmarkCount;
    },
    get bookmarkToast() {
      return bookmarkToast;
    },
    get bookmarkJustSaved() {
      return bookmarkJustSaved;
    },
    get lastSavedBookmark() {
      return lastSavedBookmark;
    },
    get noteEditorOpen() {
      return noteEditorOpen;
    },
    addBookmark,
    removeBookmark,
    undoLastBookmark,
    openNoteEditor,
    closeNoteEditor,
    saveBookmarkNote,
  };
}
