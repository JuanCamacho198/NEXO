import type PdfViewer from '../viewer-pdf/PdfViewer.svelte';
import type EpubNativeViewer from '../viewer-epub/EpubNativeViewer.svelte';
import type CbzViewer from '../viewer-cbz/CbzViewer.svelte';
import type { LibraryBookDto } from '$lib/shared/types/library';
import { parseBookFormat, type BookFormat } from '$lib/shared/books/bookFormat';
import { createPdfViewerHandle } from '../viewer-pdf/pdfViewerHandle';
import { createEpubViewerHandle } from '../viewer-epub/epubViewerHandle';
import { createCbzViewerHandle } from '../viewer-cbz/cbzViewerHandle';

type ActiveBook = LibraryBookDto & { filePath: string };

export type ViewerKind = BookFormat;

/** Pages left in the chapter; `exact` false when it is only a floor. */
export type ChapterPagesLeft = { count: number; exact: boolean };

export type ViewerSelection = {
  text: string;
  bounds: { left: number; top: number; right: number; bottom: number };
  container: { left: number; top: number; width: number; height: number };
  placement: string;
  rects: Array<{ left: number; top: number; width: number; height: number }>;
  pageNumber: number;
  cfi?: string | null;
  // EPUB evidence (REQ-DRE-005): the containing paragraph and chapter label the
  // iframe extracted. Both are absent for PDF and for a selection with no block
  // ancestor. No `selectionOffset`/`blockTag`: no column and no consumer exists.
  quote?: string | null;
  chapterTitle?: string | null;
};

export type ViewerHandle = {
  /** Null when the book's format is unknown and no viewer is mounted. */
  readonly kind: ViewerKind | null;
  navigatePrev(): boolean | Promise<boolean>;
  navigateNext(): boolean | Promise<boolean>;
  goToPage(n: number): Promise<boolean>;
  setScaleOrZoom(pct: number): void;
  getScaleOrZoom(): number;
  getCurrentPage(): number;
  getTotalForHeader(): number;
  /**
   * Whether a forward turn can still do something. Optional because the numbers
   * the bar already holds answer it for a fixed total; a total that GROWS while
   * the reader walks (the EPUB whole-book count) cannot be asked, so the viewer
   * answers instead.
   */
  getCanGoNext?(): boolean;
  /**
   * The mirror of `getCanGoNext`, for the same reason: in paginated mode the page
   * field's "page 1" is the first COLUMN of a chapter, which a reader can leave by
   * turning back into the previous chapter.
   */
  getCanGoPrev?(): boolean;
  /**
   * Pages left in the current chapter when the page field counts a chapter's
   * pages (EPUB paginated mode); null when it counts the whole document.
   */
  getChapterPagesLeft?(): ChapterPagesLeft | null;
};

/** One engine's viewer: it answers every optional question for its own format. */
export type FormatViewerHandle = Required<ViewerHandle>;

type ViewerRefs = {
  pdf: PdfViewer | null;
  epub: EpubNativeViewer | null;
  cbz?: CbzViewer | null;
};

/**
 * The answers when a format has no mounted engine. For an audiobook the kind
 * still names the format so the reader can say it is not supported yet.
 */
const AUDIOBOOK_VIEWER: FormatViewerHandle = {
  kind: 'audiobook',
  navigatePrev: () => false,
  navigateNext: () => false,
  goToPage: () => Promise.resolve(false),
  setScaleOrZoom: () => {},
  getScaleOrZoom: () => 100,
  getCurrentPage: () => 1,
  getTotalForHeader: () => 0,
  getCanGoNext: () => false,
  getCanGoPrev: () => false,
  getChapterPagesLeft: () => null,
};

/**
 * The viewer each format opens in. A `Record` over `BookFormat`, so a format
 * added there does not compile until it names its viewer here.
 */
export const VIEWER_FACTORIES: Readonly<
  Record<BookFormat, (getRefs: () => ViewerRefs) => FormatViewerHandle>
> = {
  pdf: (getRefs) => createPdfViewerHandle(() => getRefs().pdf),
  epub: (getRefs) => createEpubViewerHandle(() => getRefs().epub),
  cbz: (getRefs) => createCbzViewerHandle(() => getRefs().cbz ?? null),
  // Audiobooks play in their own player (WU4A), not the paged reader. Until
  // that player exists the reader's format branch already falls through to
  // "unsupported format", so this inert handle is never rendered.
  audiobook: () => AUDIOBOOK_VIEWER,
};

/** The answers when no viewer is mounted for a format that did not parse. */
const UNSUPPORTED_VIEWER: FormatViewerHandle = {
  kind: null,
  navigatePrev: () => false,
  navigateNext: () => false,
  goToPage: () => Promise.resolve(false),
  setScaleOrZoom: () => {},
  getScaleOrZoom: () => 100,
  getCurrentPage: () => 1,
  getTotalForHeader: () => 0,
  getCanGoNext: () => true,
  getCanGoPrev: () => true,
  getChapterPagesLeft: () => null,
};

/**
 * The viewer a book needs: its stored format when that parses, else whichever
 * viewer is mounted, else null so the reader can say the format is unsupported.
 */
export function resolveViewerKind(
  format: unknown,
  refs: { pdf: unknown; epub: unknown; cbz?: unknown },
): ViewerKind | null {
  const parsed = parseBookFormat(typeof format === 'string' ? format : null);
  if (parsed) return parsed;
  if (refs.pdf) return 'pdf';
  if (refs.epub) return 'epub';
  if (refs.cbz) return 'cbz';
  return null;
}

/**
 * The active book's viewer. Resolved on every call rather than once, because
 * the workspace builds this before a book is open and keeps it across books.
 */
export function createViewerSelection(
  getRefs: () => ViewerRefs,
  getBook: () => ActiveBook | null,
): ViewerHandle {
  const handles = new Map<BookFormat, FormatViewerHandle>();
  const active = (): FormatViewerHandle => {
    const kind = resolveViewerKind(getBook()?.format, getRefs());
    if (!kind) return UNSUPPORTED_VIEWER;
    let handle = handles.get(kind);
    if (!handle) {
      handle = VIEWER_FACTORIES[kind](getRefs);
      handles.set(kind, handle);
    }
    return handle;
  };

  return {
    get kind(): ViewerKind | null {
      return active().kind;
    },
    navigatePrev: (): boolean | Promise<boolean> => active().navigatePrev(),
    navigateNext: (): boolean | Promise<boolean> => active().navigateNext(),
    goToPage: (n: number): Promise<boolean> => active().goToPage(n),
    setScaleOrZoom: (pct: number): void => active().setScaleOrZoom(pct),
    getScaleOrZoom: (): number => active().getScaleOrZoom(),
    getCurrentPage: (): number => active().getCurrentPage(),
    getTotalForHeader: (): number => active().getTotalForHeader(),
    getCanGoNext: (): boolean => active().getCanGoNext(),
    getCanGoPrev: (): boolean => active().getCanGoPrev(),
    getChapterPagesLeft: (): ChapterPagesLeft | null => active().getChapterPagesLeft(),
  };
}
