/**
 * "This page" for bookmarks, as on Android: which bookmark (if any) is on the
 * page being read, marking or unmarking it, and jumping to a bookmark.
 *
 * Marking and unmarking close the drawer FIRST and act once it has slid away,
 * so the ribbon dropping onto (or lifting off) the page is what confirms it.
 */
import { untrack } from 'svelte';
import type { BookmarksPanel } from './useBookmarksPanel.svelte';
import type { BookmarkItem } from './bookmarksState.svelte';
import {
  bookmarkLocator,
  bookmarkOnPdfPage,
  bookmarkPdfPage,
  inBookOrder,
  type ReaderFormat,
} from './bookmarkSpots';
import { pdfBookmarkLocation } from '$lib/shared/sync/bookmarkLocation';

/** The drawer's fly-out (`ReaderTocPanel`/`BookmarkSidebar`, 250 ms) plus a frame. */
export const DRAWER_CLOSE_MS = 270;
/** Past the pagination's offset re-assertion, which lands up to three frames late. */
const SETTLE_MS = 150;

export type EpubBookmarkTarget = {
  getBookmarkCfi(): string | null;
  isCfiOnScreen(cfi: string | null | undefined): boolean;
};

export type BookmarkHereDeps = {
  panel: BookmarksPanel;
  getBookId: () => string | null;
  getFormat: () => ReaderFormat | null;
  /** Read for its dependency only: changes whenever the reader moves. */
  getLocationKey: () => unknown;
  getPdfPage: () => number;
  getEpub: () => EpubBookmarkTarget | null;
  getEpubChapterNumber: () => number;
  getChapterTitle: () => string | null;
  getBookPercent: () => number;
  getEpubFallbackCfi: () => string;
  getReaderLocatorJson: () => string | null;
  navigatePdf: (page: number) => void;
  navigateEpub: (cfi: string) => void;
  navigateChapter: (index: number) => void;
  closeDelayMs?: number;
};

export function createBookmarkHere(deps: BookmarkHereDeps): {
  readonly pageBookmark: BookmarkItem | null;
  readonly ordered: BookmarkItem[];
  toggleHere(): void;
  goTo(bookmark: BookmarkItem): void;
  remove(bookmark: BookmarkItem): void;
} {
  // EPUB: whether a bookmark is on screen is a layout question. A page turn
  // sets its offset and the pagination re-asserts it on later frames, so the
  // check runs now and again once the layout has settled.
  let epubHitId = $state<string | null>(null);
  $effect(() => {
    deps.getLocationKey();
    const list = deps.panel.bookmarksState.bookmarksList;
    if (deps.getFormat() !== 'epub') return;
    const check = (): void => {
      const epub = deps.getEpub();
      epubHitId = (epub && list.find((b) => epub.isCfiOnScreen(b.cfiLocation))?.id) ?? null;
    };
    untrack(check);
    let frame = requestAnimationFrame(() => {
      check();
      frame = requestAnimationFrame(check);
    });
    const late = setTimeout(check, SETTLE_MS);
    return () => {
      cancelAnimationFrame(frame);
      clearTimeout(late);
    };
  });

  const pageBookmark = $derived.by((): BookmarkItem | null => {
    const list = deps.panel.bookmarksState.bookmarksList;
    if (list.length === 0) return null;
    const format = deps.getFormat();
    if (format === 'pdf') return bookmarkOnPdfPage(list, deps.getPdfPage());
    if (format === 'epub') return list.find((b) => b.id === epubHitId) ?? null;
    return null;
  });

  const ordered = $derived.by((): BookmarkItem[] => {
    const format = deps.getFormat();
    const list = deps.panel.bookmarksState.bookmarksList;
    return format ? inBookOrder(list, format) : list;
  });

  function afterDrawerCloses(action: () => void): void {
    deps.panel.closeBookmarks();
    setTimeout(action, deps.closeDelayMs ?? DRAWER_CLOSE_MS);
  }

  function addHere(bookId: string, format: ReaderFormat): void {
    const percent = deps.getBookPercent();
    if (format === 'pdf') {
      const page = deps.getPdfPage();
      void deps.panel.bookmarksState.addBookmark(bookId, page, {
        cfiLocation: pdfBookmarkLocation(page),
        title: deps.getChapterTitle(),
        position: percent / 100,
      });
      return;
    }
    const cfi = deps.getEpub()?.getBookmarkCfi() ?? deps.getEpubFallbackCfi();
    void deps.panel.bookmarksState.addBookmark(bookId, deps.getEpubChapterNumber(), {
      cfiLocation: cfi || null,
      locatorJson: cfi ? bookmarkLocator(deps.getReaderLocatorJson(), cfi, percent) : null,
      title: deps.getChapterTitle(),
      position: percent / 100,
    });
  }

  function toggleHere(): void {
    const bookId = deps.getBookId();
    const format = deps.getFormat();
    if (!bookId || !format) return;
    const existing = pageBookmark;
    afterDrawerCloses(() => {
      if (existing) void deps.panel.bookmarksState.removeBookmark(existing.id, bookId);
      else addHere(bookId, format);
    });
  }

  function goTo(bookmark: BookmarkItem): void {
    deps.panel.closeBookmarks();
    if (deps.getFormat() === 'pdf') {
      deps.navigatePdf(bookmarkPdfPage(bookmark));
    } else if (bookmark.cfiLocation?.startsWith('epubcfi(')) {
      deps.navigateEpub(bookmark.cfiLocation);
    } else {
      deps.navigateChapter(Math.max(0, bookmark.pageNumber - 1));
    }
  }

  function remove(bookmark: BookmarkItem): void {
    const bookId = deps.getBookId();
    if (bookId) void deps.panel.bookmarksState.removeBookmark(bookmark.id, bookId);
  }

  return {
    get pageBookmark() {
      return pageBookmark;
    },
    get ordered() {
      return ordered;
    },
    toggleHere,
    goTo,
    remove,
  };
}
