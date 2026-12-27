import type { TocEntry } from './ReaderTocPanel.svelte';
import { chapterFromLocator, spineChapterFromLocator } from './spineToToc';
import type PdfViewer from '../viewer-pdf/PdfViewer.svelte';
import type EpubNativeViewer from '../viewer-epub/EpubNativeViewer.svelte';
import type { LibraryBookDto } from '$lib/shared/types/library';
import { getFormatCapabilities, type FormatCapabilities } from '$lib/shared/books/bookFormat';
import { resolveViewerKind, type ViewerHandle } from '../viewer-shared/Viewer';
import { captureBreadcrumb } from '$lib/shared/logger/BreadcrumbsStore';
import { BREADCRUMB_LABELS } from '$lib/shared/logger/breadcrumbTypes';

const positionSchemeOf = (v: ViewerHandle): FormatCapabilities['positionScheme'] | null =>
  getFormatCapabilities(v.kind)?.positionScheme ?? null;

type ActiveBook = LibraryBookDto & { filePath: string };

export type ReaderNavigationDeps = {
  getViewer?: () => ViewerHandle;
  getRefs?: () => { pdf: PdfViewer | null; epub: EpubNativeViewer | null };
  getActiveBook?: () => ActiveBook | null;
  onPdfPageChange?: (page: number, total: number) => void;
  onEpubLocationChange?: (cfi: string, pct: number) => void;
  getDebugState?: () => { readerInfo: unknown; enabled: boolean } | null;
};

export function createReaderNavigation(deps: ReaderNavigationDeps): {
  currentPdfPage: number;
  totalPdfPages: number;
  currentEpubChapter: number;
  tocEntries: TocEntry[];
  tocNavigate: TocEntry | null;
  showTocPanel: boolean;
  readonly bookProgress: number;
  readonly hasEpubProgress: boolean;
  readonly currentChapterTitle: string | null;
  readonly headerCurrentPage: number;
  readonly headerTotalPages: number;
  readonly showHeaderReadingControls: boolean;
  readonly prevDisabled: boolean;
  readonly nextDisabled: boolean;
  handlePdfPageChange(page: number, total: number): void;
  handleEpubLocationChange(cfi: string, pct: number): void;
  handleTocReady(entries: TocEntry[]): void;
  handleTocNavigate(entry: TocEntry): void;
  toggleTocPanel(): void;
  goPrev(): boolean;
  goNext(): boolean;
  handleHeaderGoToPage(page: number): Promise<boolean>;
  cleanup(): void;
} {
  let currentPdfPage = $state(0);
  let totalPdfPages = $state(0);
  let currentEpubChapter = $state(0);
  let tocEntries = $state<TocEntry[]>([]);
  let tocNavigate = $state<TocEntry | null>(null);
  let activeTocId = $state<string | null>(null);
  let showTocPanel = $state(false);
  let epubProgress = $state(0);
  let hasEpubProgress = $state(false);

  // The reader's current chapter title, or null when none is known. EPUB maps
  // the spine index straight into the TOC. PDF has no such mapping: its
  // outline entries carry no page number until a destination resolves
  // asynchronously, and `tocEntries` here never receives that value, so the
  // page -> chapter correspondence is not reliable. PDF returns null and the
  // bar falls back to the book title (product decision in the feature doc).
  // Until the viewer reports a location the chapter index is still its initial
  // 0, which would name the TOC's first entry ("Portada") for a book reopened
  // mid-way, and the reader would record that over the right chapter.
  const currentChapterTitle = $derived.by((): string | null => {
    if (!getFormatCapabilities(resolveViewer().kind)?.knowsCurrentChapter) return null;
    if (!hasEpubProgress) return null;
    const direct = tocEntries[currentEpubChapter];
    const resolved = direct ?? tocEntries.find((entry) => entry.index === currentEpubChapter);
    const title = resolved?.title?.trim() ?? '';
    return title.length > 0 ? title : null;
  });
  const resolveViewer = (): ViewerHandle => {
    if (deps.getViewer) return deps.getViewer();
    // fallback for legacy tests: build minimal viewer from getRefs/getActiveBook without polluting chrome with format branches
    const refs = deps.getRefs?.() ?? { pdf: null, epub: null };
    const book = deps.getActiveBook?.() ?? null;
    const kind = resolveViewerKind((book as unknown as { format?: unknown })?.format, refs);
    const pdf = refs.pdf as unknown as {
      navigateToPage?: (n: number) => Promise<boolean>;
      getCurrentPage?: () => number;
      getTotalPages?: () => number;
    } | null;
    const epub = refs.epub as unknown as {
      goToPrev?: () => void;
      goToNext?: () => void;
      handleGoToPage?: (n: number) => Promise<boolean>;
      getCurrentPage?: () => number;
      getTotalForHeader?: () => number;
    } | null;
    return {
      get kind() {
        return kind;
      },
      navigatePrev() {
        if (kind === 'pdf') {
          if (!pdf?.navigateToPage) return false;
          if (currentPdfPage <= 1) return false;
          return (pdf.navigateToPage(currentPdfPage - 1) ?? false) as unknown as boolean;
        }
        if (!epub?.goToPrev) return false;
        if (currentEpubChapter <= 0) return false;
        epub.goToPrev();
        return true;
      },
      navigateNext() {
        if (kind === 'pdf') {
          if (!pdf?.navigateToPage) return false;
          if (totalPdfPages > 0 && currentPdfPage >= totalPdfPages) return false;
          return (pdf.navigateToPage(currentPdfPage + 1) ?? false) as unknown as boolean;
        }
        if (!epub?.goToNext) return false;
        epub.goToNext();
        return true;
      },
      goToPage(n: number) {
        if (kind === 'pdf') return pdf?.navigateToPage?.(n) ?? Promise.resolve(false);
        return epub?.handleGoToPage?.(n) ?? Promise.resolve(false);
      },
      setScaleOrZoom(_pct: number) {},
      getScaleOrZoom() {
        return 100;
      },
      getCurrentPage() {
        if (kind === 'pdf') return pdf?.getCurrentPage?.() ?? (currentPdfPage || 1);
        return epub?.getCurrentPage?.() ?? (currentEpubChapter + 1 || 1);
      },
      getTotalForHeader() {
        if (kind === 'pdf') return pdf?.getTotalPages?.() ?? (totalPdfPages || 0);
        return ((epub?.getTotalForHeader?.() ?? tocEntries.length) || 0) as number;
      },
    } as ViewerHandle;
  };

  const bookProgress = $derived.by(() => {
    const v = resolveViewer();
    if (positionSchemeOf(v) === 'page') {
      const cur = v.getCurrentPage();
      const total = v.getTotalForHeader();
      if (cur > 0 && total > 0) return Math.round((cur / total) * 100);
      return 0;
    }
    return Math.round(epubProgress);
  });

  const headerCurrentPage = $derived.by(() => {
    const v = resolveViewer();
    if (positionSchemeOf(v) === 'page') return currentPdfPage || v.getCurrentPage();
    // EPUB: prefer the viewer's live committed chapter over the CFI-derived
    // `currentEpubChapter`. The latter only updates when the iframe reports a
    // precise location, which happens *after* a render completes — so during a
    // burst of paging (or any render backlog) the header and the page field
    // froze, then jumped several chapters when the queue drained. The viewer's
    // index advances synchronously with the navigation, so the header reads the
    // destination the reader committed to. `v.getCurrentPage()` falls back to
    // `currentEpubChapter + 1` when no live viewer is attached (see
    // `resolveViewer`), so the CFI path still answers when the viewer cannot.
    if (positionSchemeOf(v) === 'cfi') return v.getCurrentPage();
    return 1;
  });
  const headerTotalPages = $derived.by(() => {
    const v = resolveViewer();
    if (positionSchemeOf(v) === 'page') return totalPdfPages || v.getTotalForHeader();
    // EPUB: the viewer counts spine documents, which is what the footer
    // percentages. Preferring `tocEntries.length` here printed 21 pages above a
    // footer that said 43 for a book whose NCX is a partial outline. The TOC is
    // only a fallback for when no viewer is attached yet.
    if (positionSchemeOf(v) === 'cfi') return v.getTotalForHeader() || tocEntries.length;
    return 0;
  });
  const showHeaderReadingControls = $derived(headerTotalPages > 0);

  const prevDisabled = $derived.by(() => {
    const v = resolveViewer();
    if (positionSchemeOf(v) === 'page') return currentPdfPage <= 1;
    // The viewer answers when it can: in paginated mode the page field's "page 1"
    // is the first column of a chapter, and a backward turn there renders the
    // previous chapter, so the field's number cannot decide (see `getCanGoPrev`).
    if (positionSchemeOf(v) === 'cfi')
      return v.getCanGoPrev ? !v.getCanGoPrev() : currentEpubChapter <= 0;
    return false;
  });

  const nextDisabled = $derived.by(() => {
    const v = resolveViewer();
    if (positionSchemeOf(v) === 'page') return totalPdfPages > 0 && currentPdfPage >= totalPdfPages;
    // A growing total cannot answer this: the position equals the total at the
    // edge of what has been measured, which is the last page of every chapter
    // on the way through a book. The viewer knows what is actually left.
    if (positionSchemeOf(v) === 'cfi') return v.getCanGoNext ? !v.getCanGoNext() : false;
    return false;
  });

  function handlePdfPageChange(page: number, total: number): void {
    currentPdfPage = page;
    totalPdfPages = total;
    // Journey crumb: ids/counters only.
    captureBreadcrumb('navigation', BREADCRUMB_LABELS.CHAPTER_CHANGE, {
      bookId: deps.getActiveBook?.()?.id ?? null,
      pageNumber: page,
    });
    deps.onPdfPageChange?.(page, total);
  }

  function handleEpubLocationChange(cfi: string, pct: number): void {
    const spineOneBased = spineChapterFromLocator(cfi);
    let chapter: number | null = null;
    if (activeTocId && spineOneBased !== null) {
      const activeIdx = tocEntries.findIndex((entry) => entry.id === activeTocId);
      if (activeIdx >= 0 && tocEntries[activeIdx]?.index === spineOneBased - 1) {
        chapter = activeIdx;
      } else {
        activeTocId = null;
      }
    }
    if (chapter === null) {
      chapter = chapterFromLocator(cfi, tocEntries, currentEpubChapter);
    }
    if (chapter !== null) currentEpubChapter = chapter;
    epubProgress = Number.isFinite(pct) ? Math.min(100, Math.max(0, pct)) : 0;
    hasEpubProgress = true;
    captureBreadcrumb('navigation', BREADCRUMB_LABELS.CHAPTER_CHANGE, {
      bookId: deps.getActiveBook?.()?.id ?? null,
      chapterIndex: currentEpubChapter,
    });
    deps.onEpubLocationChange?.(cfi, pct);
  }

  function handleTocReady(entries: TocEntry[]): void {
    tocEntries = entries;
  }

  function handleTocNavigate(entry: TocEntry): void {
    tocNavigate = entry;
    activeTocId = entry.id;
    const idx = tocEntries.findIndex((candidate) => candidate.id === entry.id);
    if (idx >= 0) currentEpubChapter = idx;
    showTocPanel = false;
  }

  function toggleTocPanel(): void {
    showTocPanel = !showTocPanel;
  }

  function goPrev(): boolean {
    const viewer = resolveViewer();
    const result = viewer.navigatePrev();
    if (result instanceof Promise) {
      void result;
      return true;
    }
    return result;
  }

  function goNext(): boolean {
    const viewer = resolveViewer();
    const result = viewer.navigateNext();
    if (result instanceof Promise) {
      void result;
      return true;
    }
    return result;
  }

  async function handleHeaderGoToPage(page: number): Promise<boolean> {
    return resolveViewer().goToPage(page);
  }

  return {
    get currentPdfPage() {
      return currentPdfPage;
    },
    set currentPdfPage(v: number) {
      currentPdfPage = v;
    },
    get totalPdfPages() {
      return totalPdfPages;
    },
    set totalPdfPages(v: number) {
      totalPdfPages = v;
    },
    get currentEpubChapter() {
      return currentEpubChapter;
    },
    set currentEpubChapter(v: number) {
      currentEpubChapter = v;
    },
    get tocEntries() {
      return tocEntries;
    },
    set tocEntries(v: TocEntry[]) {
      tocEntries = v;
    },
    get tocNavigate() {
      return tocNavigate;
    },
    set tocNavigate(v: TocEntry | null) {
      tocNavigate = v;
    },
    get showTocPanel() {
      return showTocPanel;
    },
    set showTocPanel(v: boolean) {
      showTocPanel = v;
    },
    get bookProgress() {
      return bookProgress;
    },
    get hasEpubProgress() {
      return hasEpubProgress;
    },
    get currentChapterTitle() {
      return currentChapterTitle;
    },
    get headerCurrentPage() {
      return headerCurrentPage;
    },
    get headerTotalPages() {
      return headerTotalPages;
    },
    get showHeaderReadingControls() {
      return showHeaderReadingControls;
    },
    get prevDisabled() {
      return prevDisabled;
    },
    get nextDisabled() {
      return nextDisabled;
    },
    handlePdfPageChange,
    handleEpubLocationChange,
    handleTocReady,
    handleTocNavigate,
    toggleTocPanel,
    goPrev,
    goNext,
    handleHeaderGoToPage,
    cleanup() {},
  };
}

export type ReaderNavigation = ReturnType<typeof createReaderNavigation>;
