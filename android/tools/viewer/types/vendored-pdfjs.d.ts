// Narrow declarations for the two pdf.js bundles the viewer imports by relative
// path, at the version vendored in `app/src/main/assets/pdfjs/` (pdfjs-dist
// 6.2.108 — the same pin as `desktop/package.json`).
//
// Why a shim and not pdfjs-dist's own declarations: the viewer imports
// `./build/pdf.min.mjs` and `./web/pdf_viewer.mjs`, relative specifiers that `tsc`
// must resolve to the files in `assets/`. Those are a 512 KB minified bundle and a
// 458 KB source build; type-checking them reports 439 errors that are not ours to
// fix (pdf.js treats the `types/web/` import path as an open problem: issues
// #16307, discussion #18295). So `tsconfig.json` sets `noResolve`, and the two
// module declarations below stand in for them, naming only the members the viewer
// uses. A member that is used but not declared here is a `tsc` error, which is the
// point: this file is the surface, not a summary of the bundle.
//
// The wildcards match the relative specifiers (`./build/pdf.min.mjs`) and any bare
// one, so the import sites stay untouched and browser-shippable. The document
// types live at top level, not inside a module block, so `outline.mjs` can name
// them in JSDoc without importing pdf.js at runtime.

/** One text item of a page, as `getTextContent()` reports it. */
interface NexoPdfTextItem {
  str: string;
  hasEOL?: boolean;
  /** PDF user-space matrix `[a, b, c, d, e, f]`; `e, f` is the item's origin. */
  transform?: number[];
  /** Advance width in PDF user-space units. */
  width?: number;
}

/** A page at one scale and rotation. `convertToViewportPoint` maps user space to viewport space. */
interface NexoPdfViewport {
  width: number;
  height: number;
  convertToViewportPoint(x: number, y: number): number[];
}

interface NexoPdfPageProxy {
  getViewport(options: { scale: number }): NexoPdfViewport;
  getTextContent(options?: { disableNormalization?: boolean }): Promise<{ items: NexoPdfTextItem[] }>;
}

/**
 * What `getDocument(...).promise` resolves to — the injected `doc` of every pure
 * module. Only the members the viewer reaches for are declared.
 */
interface NexoPdfDocumentProxy {
  numPages: number;
  getPage(pageNumber: number): Promise<NexoPdfPageProxy>;
  getOutline(): Promise<NexoPdfRawOutlineItem[] | null>;
  getDestination(id: string): Promise<unknown>;
  getPageIndex(ref: object): Promise<number>;
}

/** A raw outline entry, straight out of `/Outlines`: a title, a destination and children. */
interface NexoPdfRawOutlineItem {
  title: string;
  dest: string | unknown[] | null;
  items?: NexoPdfRawOutlineItem[];
}

/** A destination array's first element: a 0-based page index or a page reference. */
type NexoPdfDestinationRef = number | { num: number; gen: number } | null;

declare module '*build/pdf.min.mjs' {
  export const GlobalWorkerOptions: { workerSrc: string; workerPort: Worker | null };

  export function getDocument(src: {
    url: string;
    isEvalSupported?: boolean;
    enableScripting?: boolean;
    cMapUrl?: string;
    cMapPacked?: boolean;
    standardFontDataUrl?: string;
    wasmUrl?: string;
    enableHWA?: boolean;
  }): { promise: Promise<NexoPdfDocumentProxy> };
}

declare module '*web/pdf_viewer.mjs' {
  export class EventBus {
    on(eventName: string, listener: (event: any) => void): void;
    off(eventName: string, listener: (event: any) => void): void;
    dispatch(eventName: string, data: object): void;
  }

  export const FindState: {
    FOUND: number;
    NOT_FOUND: number;
    WRAPPED: number;
    PENDING: number;
  };

  export class PDFFindController {
    constructor(options: { eventBus: EventBus; linkService: PDFLinkService });
    /** The selected hit, or null before the first one. `pageIdx` is 0-based. */
    selected: { pageIdx: number; matchIdx: number } | null;
    /** Offsets of each hit within its page's extracted text, per page. */
    pageMatches: number[][] | null[];
    /** Length of each hit, per page, parallel to `pageMatches`. */
    pageMatchesLength: number[][] | null[];
  }

  export class PDFLinkService {
    constructor(options: { eventBus: EventBus });
    setViewer(viewer: PDFViewer): void;
    setDocument(pdfDocument: NexoPdfDocumentProxy | null, baseUrl: string | null): void;
  }

  export class PDFPageView {
    /** The page's container element; the box `getBoundingClientRect()` measures. */
    div: HTMLElement | null;
  }

  export const ScrollMode: { UNKNOWN: number; VERTICAL: number; HORIZONTAL: number; WRAPPED: number; PAGE: number };

  export class PDFViewer {
    constructor(options: {
      container: HTMLElement;
      viewer: HTMLElement;
      eventBus: EventBus;
      linkService: PDFLinkService;
      findController?: PDFFindController;
      textLayerMode?: number;
      removePageBorders?: boolean;
      enableSelectionRendering?: boolean;
    });
    /** 1-based. */
    currentPageNumber: number;
    /**
     * Resolves once every page view holds its `pdfPage` — and therefore its box.
     * Null before `setDocument`. This, not a timer, is the signal that the
     * document's scroll offsets are real.
     */
    pagesPromise: Promise<void> | null;
    /** Resolved scale, or the raw request while the page box is still unmeasured. */
    currentScale: number;
    /** A `page-width`-style request that `currentScale` resolves from. */
    currentScaleValue: string;
    pagesCount: number;
    /** One of `ScrollMode`. */
    scrollMode: number;
    setDocument(pdfDocument: NexoPdfDocumentProxy): void;
    /** Multiplies the scale by `scaleFactor`; `origin` is a client point kept fixed on screen. */
    updateScale(options: { scaleFactor: number; origin?: number[]; drawingDelay?: number }): void;
    nextPage(): boolean;
    previousPage(): boolean;
    getPageView(index: number): PDFPageView | null;
  }
}
