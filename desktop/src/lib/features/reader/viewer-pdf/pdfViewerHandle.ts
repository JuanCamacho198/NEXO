import type { FormatViewerHandle } from '../viewer-shared/Viewer';

/**
 * What the PDF handle calls on the mounted `PdfViewer`. Every member is optional
 * so a partly mounted viewer (or a test double) answers with the defaults below
 * instead of throwing.
 */
export type PdfViewerApi = {
  navigateToPage?: (page: number) => Promise<boolean>;
  getCurrentPage?: () => number;
  getTotalPages?: () => number;
  setScale?: (scale: number) => unknown;
  getScale?: () => number;
};

export function createPdfViewerHandle(getRef: () => PdfViewerApi | null): FormatViewerHandle {
  return {
    kind: 'pdf',
    navigatePrev(): boolean | Promise<boolean> {
      const pdf = getRef();
      if (!pdf?.navigateToPage) return false;
      const cur = pdf.getCurrentPage?.() ?? 1;
      if (cur <= 1) return false;
      return pdf.navigateToPage(cur - 1);
    },
    navigateNext(): boolean | Promise<boolean> {
      const pdf = getRef();
      if (!pdf?.navigateToPage) return false;
      const cur = pdf.getCurrentPage?.() ?? 1;
      const total = pdf.getTotalPages?.() ?? 0;
      if (total > 0 && cur >= total) return false;
      return pdf.navigateToPage(cur + 1);
    },
    goToPage(n: number): Promise<boolean> {
      const pdf = getRef();
      if (!pdf?.navigateToPage) return Promise.resolve(false);
      return pdf.navigateToPage(n);
    },
    setScaleOrZoom(pct: number): void {
      void getRef()?.setScale?.(pct / 100);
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
      const pdf = getRef();
      const cur = pdf?.getCurrentPage?.() ?? 1;
      const total = pdf?.getTotalPages?.() ?? 0;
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
