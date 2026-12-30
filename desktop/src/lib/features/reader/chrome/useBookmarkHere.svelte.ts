/**
 * "This page" for bookmarks, as on Android: which bookmark (if any) is on the
 * page being read, marking or unmarking it, and jumping to a bookmark.
 *
 * Marking and unmarking close the drawer FIRST and act once it has slid away,
 * so the ribbon dropping onto (or lifting off) the page is what confirms it.
 */
import { untrack } from 'svelte';
import { playUiSound } from '$lib/shared/audio/uiSounds';
import type { BookmarksPanel } from './useBookmarksPanel.svelte';
import type { BookmarkItem } from './bookmarksState.svelte';
import {
  bookmarkLocator,
  bookmarkOnCbzPage,
  bookmarkOnPdfPage,
  inBookOrder,
  type ReaderFormat,
} from './bookmarkSpots';
import {
  decodeBookmarkPlace,
  encodeBookmarkPlace,
  unreachable,
  type PositionOf,
  type ReadingPosition,
} from '../viewer-shared/readingPosition';

/** The drawer's fly-out (`ReaderTocPanel`/`BookmarkSidebar`, 250 ms) plus a frame. */
export const DRAWER_CLOSE_MS = 270;
/** Past the pagination's offset re-assertion, which lands up to three frames late. */
const SETTLE_MS = 150;

export type EpubBookmarkTarget = {
  getBookmarkCfi(): string | null;
  isCfiOnScreen(cfi: string | null | undefined): boolean;
};

/** "Here" as each format captures it, with the locator saved beside it. */
type CaptureHere = {
  [F in ReaderFormat]: (percent: number) => {
    position: PositionOf<F>;
    locatorJson?: string | null;
  };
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
  navigateCbz?: (page: number) => void;
  navigateEpub: (cfi: string) => void;
  navigateChapter: (index: number) => void;
  /** Where the audiobook player is, once it exists (WU4A); absent otherwise. */
  getAudioPosition?: () => { trackIndex: number; positionMs: number };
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

  const findHere: Record<ReaderFormat, (list: BookmarkItem[]) => BookmarkItem | null> = {
    pdf: (list) => bookmarkOnPdfPage(list, deps.getPdfPage()),
    cbz: (list) => bookmarkOnCbzPage(list, deps.getPdfPage()),
    epub: (list) => list.find((b) => b.id === epubHitId) ?? null,
    // Audiobooks open in their own player (WU4A), which owns "here" for them.
    audiobook: () => null,
  };

  const pageBookmark = $derived.by((): BookmarkItem | null => {
    const list = deps.panel.bookmarksState.bookmarksList;
    if (list.length === 0) return null;
    const format = deps.getFormat();
    return format ? findHere[format](list) : null;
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

  const captureHere: CaptureHere = {
    pdf: () => ({ position: { format: 'pdf', page: deps.getPdfPage() } }),
    cbz: () => ({ position: { format: 'cbz', page: deps.getPdfPage() } }),
    epub: (percent) => {
      const cfi = deps.getEpub()?.getBookmarkCfi() ?? deps.getEpubFallbackCfi();
      return {
        position: { format: 'epub', cfi: cfi || null, chapter: deps.getEpubChapterNumber() },
        locatorJson: cfi ? bookmarkLocator(deps.getReaderLocatorJson(), cfi, percent) : null,
      };
    },
    // The player reports its own place once it exists (WU4A); the reader never
    // marks an audiobook, so the fallback is never written today.
    audiobook: () => ({
      position: {
        format: 'audiobook',
        ...(deps.getAudioPosition?.() ?? { trackIndex: 0, positionMs: 0 }),
      },
    }),
  };

  function addHere(bookId: string, format: ReaderFormat): void {
    const percent = deps.getBookPercent();
    const { position, locatorJson } = captureHere[format](percent);
    const { pageNumber, cfiLocation } = encodeBookmarkPlace(position);
    playUiSound('bookmark');
    void deps.panel.bookmarksState.addBookmark(bookId, pageNumber, {
      cfiLocation,
      locatorJson,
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
      if (existing) {
        playUiSound('toggleOff');
        void deps.panel.bookmarksState.removeBookmark(existing.id, bookId);
      } else {
        addHere(bookId, format);
      }
    });
  }

  function navigateTo(position: ReadingPosition): void {
    switch (position.format) {
      case 'pdf':
        deps.navigatePdf(position.page);
        return;
      case 'cbz':
        if (deps.navigateCbz) deps.navigateCbz(position.page);
        else deps.navigatePdf(position.page);
        return;
      case 'epub':
        if (position.cfi?.startsWith('epubcfi(')) deps.navigateEpub(position.cfi);
        else deps.navigateChapter(Math.max(0, position.chapter - 1));
        return;
      case 'audiobook':
        // The player owns navigation once it exists (WU4A).
        return;
      default:
        unreachable(position);
    }
  }

  function goTo(bookmark: BookmarkItem): void {
    deps.panel.closeBookmarks();
    const format = deps.getFormat();
    if (format) navigateTo(decodeBookmarkPlace(format, bookmark));
  }

  function remove(bookmark: BookmarkItem): void {
    const bookId = deps.getBookId();
    if (bookId) {
      playUiSound('toggleOff');
      void deps.panel.bookmarksState.removeBookmark(bookmark.id, bookId);
    }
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
