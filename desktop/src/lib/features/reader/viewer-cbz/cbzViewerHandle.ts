import type { FormatViewerHandle } from '../viewer-shared/Viewer';

/**
 * Contract exposed by `CbzViewer.svelte`. All members are optional so a partly
 * mounted viewer or test stub answers with safe defaults.
 */
export type CbzViewerApi = {
  navigateToPage?: (page: number) => Promise<boolean>;
  navigatePrev?: () => Promise<boolean>;
  navigateNext?: () => Promise<boolean>;
  getCurrentPage?: () => number;
  getTotalPages?: () => number;
  setScale?: (scale: number) => void;
  getScale?: () => number;
};

export function createCbzViewerHandle(getRef: () => CbzViewerApi | null): FormatViewerHandle {
  return {
    kind: 'cbz',
    navigatePrev(): boolean | Promise<boolean> {
      const cbz = getRef();
      if (!cbz) return false;
      if (cbz.navigatePrev) return cbz.navigatePrev();
      if (!cbz.navigateToPage) return false;
      const cur = cbz.getCurrentPage?.() ?? 1;
      if (cur <= 1) return false;
      return cbz.navigateToPage(cur - 1);
    },
    navigateNext(): boolean | Promise<boolean> {
      const cbz = getRef();
      if (!cbz) return false;
      if (cbz.navigateNext) return cbz.navigateNext();
      if (!cbz.navigateToPage) return false;
      const cur = cbz.getCurrentPage?.() ?? 1;
      const total = cbz.getTotalPages?.() ?? 0;
      if (total > 0 && cur >= total) return false;
      return cbz.navigateToPage(cur + 1);
    },
    goToPage(n: number): Promise<boolean> {
      const cbz = getRef();
      if (!cbz?.navigateToPage) return Promise.resolve(false);
      return cbz.navigateToPage(n);
    },
    setScaleOrZoom(pct: number): void {
      getRef()?.setScale?.(pct / 100);
    },
    getScaleOrZoom(): number {
      return Math.round((getRef()?.getScale?.() ?? 1) * 100);
    },
    getCurrentPage(): number {
      return getRef()?.getCurrentPage?.() ?? 1;
    },
    getTotalForHeader(): number {
      return getRef()?.getTotalPages?.() ?? 0;
    },
    getCanGoNext(): boolean {
      const cbz = getRef();
      const cur = cbz?.getCurrentPage?.() ?? 1;
      const total = cbz?.getTotalPages?.() ?? 0;
      return !(total > 0 && cur >= total);
    },
    getCanGoPrev(): boolean {
      return (getRef()?.getCurrentPage?.() ?? 1) > 1;
    },
    getChapterPagesLeft(): null {
      return null;
    },
  };
}
