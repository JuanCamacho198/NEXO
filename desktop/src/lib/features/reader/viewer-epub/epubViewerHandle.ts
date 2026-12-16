import type { ChapterPagesLeft, FormatViewerHandle } from '../viewer-shared/Viewer';

/**
 * What the EPUB handle calls on the mounted `EpubNativeViewer`. Every member is
 * optional so a partly mounted viewer (or a test double) answers with the
 * defaults below instead of throwing.
 */
export type EpubViewerApi = {
  goToPrev?: () => void;
  goToNext?: () => void;
  handleGoToPage?: (page: number) => Promise<boolean>;
  setZoom?: (percent: number) => void;
  getZoomPercent?: () => number;
  getCurrentPage?: () => number;
  getTotalForHeader?: () => number;
  getTotalPages?: () => number;
  getCanGoNext?: () => boolean;
  getCanGoPrev?: () => boolean;
  getChapterPagesLeft?: () => ChapterPagesLeft | null;
};

export function createEpubViewerHandle(getRef: () => EpubViewerApi | null): FormatViewerHandle {
  return {
    kind: 'epub',
    navigatePrev(): boolean {
      const epub = getRef();
      if (!epub?.goToPrev) return false;
      // No page-number guard here, deliberately. In paginated mode
      // `getCurrentPage()` is the COLUMN of the chapter on screen, so "page 1"
      // describes the first column of EVERY chapter — refusing the turn there is
      // what made Prev dead at the start of every chapter (measured: a press at
      // page 1 of a 26-column chapter moved nothing in 9s). The viewer owns the
      // boundary: `goToPrev()` turns within the chapter and falls through to the
      // previous one, and `getCanGoPrev()` says whether that is possible at all.
      epub.goToPrev();
      return true;
    },
    navigateNext(): boolean {
      const epub = getRef();
      if (!epub?.goToNext) return false;
      epub.goToNext();
      return true;
    },
    goToPage(n: number): Promise<boolean> {
      const epub = getRef();
      if (!epub?.handleGoToPage) return Promise.resolve(false);
      return epub.handleGoToPage(n);
    },
    setScaleOrZoom(pct: number): void {
      getRef()?.setZoom?.(pct);
    },
    getScaleOrZoom(): number {
      return getRef()?.getZoomPercent?.() ?? 100;
    },
    getCurrentPage(): number {
      return getRef()?.getCurrentPage?.() ?? 1;
    },
    getTotalForHeader(): number {
      const epub = getRef();
      if (epub?.getTotalForHeader) return epub.getTotalForHeader();
      if (epub?.getTotalPages) return epub.getTotalPages();
      return 0;
    },
    getCanGoNext(): boolean {
      // No answer from the viewer means no reason to block the press: the turn
      // itself is the authority and it refuses when it cannot move.
      return getRef()?.getCanGoNext?.() ?? true;
    },
    getCanGoPrev(): boolean {
      return getRef()?.getCanGoPrev?.() ?? true;
    },
    getChapterPagesLeft(): ChapterPagesLeft | null {
      return getRef()?.getChapterPagesLeft?.() ?? null;
    },
  };
}
