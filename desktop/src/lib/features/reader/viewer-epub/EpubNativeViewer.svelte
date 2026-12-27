<script lang="ts">
  import { onDestroy, untrack } from 'svelte';
  import { invoke } from '@tauri-apps/api/core';
  import { openUrl } from '@tauri-apps/plugin-opener';
  import type { MessageKey } from '$lib/shared/i18n';
  import type {
    ReaderSettings,
    ReaderThemeMode,
    ReaderTextAlign,
    ReaderDirection,
    ReaderColumns,
  } from '$lib/shared/types';
  import { logger } from '$lib/shared/logger/Logger';
  import { debugState } from '$lib/shared/debug/debugState.svelte';
  import type { HighlightActionKind, HighlightActionOpts } from '$lib/shared/types/book';
  import { createEpubSpine } from '$lib/features/reader/viewer-epub/useEpubSpine.svelte';
  import { createEpubNavigation } from '$lib/features/reader/viewer-epub/useEpubNavigation.svelte';
  import {
    createEpubRender,
    expandSelfClosingNonVoidTags,
    type EpubChapterContent,
  } from '$lib/features/reader/viewer-epub/useEpubRender.svelte';
  import { createEpubHighlights } from '$lib/features/reader/viewer-epub/useEpubHighlights.svelte';
  import { createEpubDictionaryMarks } from '$lib/features/reader/viewer-epub/useEpubDictionaryMarks.svelte';
  import { createEpubZoomTheme } from '$lib/features/reader/viewer-epub/useEpubZoomTheme.svelte';
  import { createEpubBridge } from '$lib/features/reader/viewer-epub/useEpubBridge.svelte';
  import { createEpubPagination } from '$lib/features/reader/viewer-epub/useEpubPagination.svelte';
  import { createEpubBookmarkProbe } from '$lib/features/reader/viewer-epub/epubVisiblePosition';
  import {
    findFragmentElement,
    resolveFootnoteNote,
    sanitizeEpubHtml,
    stripFragment,
  } from '$lib/features/reader/viewer-epub/epubViewerHelpers';
  import {
    isFootnoteReference,
    resolveEpubLink,
  } from '$lib/features/reader/viewer-epub/epubLinkResolver';
  import { pageBoxKey, type PageBox } from '$lib/features/reader/viewer-epub/readerPagination';
  import {
    chapterPagePosition,
    chapterPageTarget,
    chapterSpanAt,
  } from '$lib/features/reader/viewer-epub/epubChapterPages';
  import { createPageMeasurer } from '$lib/features/reader/viewer-epub/epubPageMeasurer';
  import { canTurn, type TurnBounds } from '$lib/features/reader/viewer-epub/epubPageTurn';
  import { resolveReaderArrowIntent } from '$lib/features/reader/viewer-epub/keyboardNav';
  import { attachFrameZoomWheel } from '$lib/features/reader/viewer-epub/epubZoomWheel';
  import {
    applyImagePlateZoomToDocument,
    contentImageFromEvent,
    isImageOnlyDocument,
    isSelectionClick,
  } from '$lib/features/reader/viewer-epub/epubImageFit';
  import EpubImageViewer from '$lib/features/reader/viewer-epub/EpubImageViewer.svelte';
  import { createEpubSearchHighlights } from '$lib/features/reader/viewer-epub/search/useEpubSearchHighlights.svelte';
  import { createEpubSearchSource } from '$lib/features/reader/viewer-epub/search/epubSearchSource';
  import type { EpubSearchSource } from '$lib/features/reader/viewer-epub/search/epubBookSearch';
  import type { EpubSearchHighlight } from '$lib/features/reader/viewer-epub/search/epubSearchHighlights';
  import {
    createPageTurnFeedback,
    type PageTurnDelta,
    type PageTurnMotion,
    type TurnPosition,
  } from '$lib/features/reader/viewer-epub/epubPageTurnFeedback';
  import { createPageTurnSound } from '$lib/features/reader/viewer-epub/epubPageTurnSound';
  import {
    createEpubJumpHistory,
    type EpubJumpPoint,
    type EpubJumpReason,
  } from '$lib/features/reader/viewer-epub/useEpubJumpHistory.svelte';
  import ReaderJumpBackPill from '$lib/features/reader/chrome/ReaderJumpBackPill.svelte';
  import {
    clearTtsHighlightInIframe,
    extractChapterSentences,
    highlightTtsSentenceInIframe,
  } from '$lib/features/reader/viewer-epub/epubTtsHighlight';
  import type { SpokenSentence } from '$lib/features/reader/tts/types';

  /**
   * How long a turn is queued for while a chapter's layout settles and any
   * position restore lands. A press made the instant a book opens arrives before
   * both; measured, the restore plus column layout completes within a few
   * hundred milliseconds of the frame existing. Bounded so a genuinely one-page
   * chapter still falls through to chapter navigation instead of waiting forever.
   */
  const DEFER_TURN_MAX_MS = 4000;

  interface EpubChapterMeta {
    index: number;
    id: string;
    label: string;
    href: string;
    depth?: number;
  }
  interface EpubMetadataExtract {
    title: string;
    author: string;
    language: string | null;
    publisher: string | null;
    toc: EpubChapterMeta[];
    spineHrefs: string[];
    chapters?: EpubChapterMeta[];
    spine_hrefs?: string[];
    totalChapters: number;
    total_chapters?: number;
    resourcesPath: string;
    resources_path?: string;
  }
  type Props = {
    filePath: string;
    bookId: string;
    initialLocation?: string;
    initialPercentage?: number;
    searchTargetLocator?: string | null;
    /** In-book search hits to paint on the chapter on screen; temporary, never saved. */
    searchHighlight?: EpubSearchHighlight | null;
    onLocationChange?: (cfiLocation: string, percentage: number) => void;
    onLocationContext?: (ctx: { locator: string; percentage: number }) => void;
    readerSettings?: ReaderSettings;
    onselection?: (event: {
      text: string;
      bounds: { left: number; top: number; right: number; bottom: number };
      container: { left: number; top: number; width: number; height: number };
      placement: string;
      rects: Array<{ left: number; top: number; width: number; height: number }>;
      pageNumber: number;
      cfi: string | null;
      // EPUB evidence forwarded by the bridge guard (REQ-DRE-005). Declared
      // structurally instead of importing `ViewerSelection`, because
      // `viewer-shared/Viewer.ts` already type-imports this component and the
      // duplicate declaration would create a type-only import cycle.
      quote?: string | null;
      chapterTitle?: string | null;
    }) => void;
    persistedHighlights?: Array<{
      id: string;
      color: string;
      pageNumber: number;
      cfi?: string | null;
      text?: string | null;
    }>;
    onHighlightAction?: (
      action: HighlightActionKind,
      id: string,
      opts?: HighlightActionOpts,
    ) => void;
    onselectionclear?: (reason?: string) => void;
    isFullscreen?: boolean;
    chromeVisible?: boolean;
    onIframeMouseMove?: (x: number, y: number) => void;
    onIframeMouseLeave?: () => void;
    onIframeClick?: (x: number, isLink: boolean) => void;
    cursorHidden?: boolean;
    hasSelectionMenu?: boolean;
    onTocReady?: (
      entries: Array<{ id: string; title: string; depth: number; index?: number }>,
    ) => void;
    externalTocNavigate?: { id: string } | null;
    onSettingsChange?: (settings: ReaderSettings) => void;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };
  let {
    filePath,
    bookId,
    initialLocation = '',
    initialPercentage = 0,
    searchTargetLocator = null,
    searchHighlight = null,
    onLocationChange,
    onLocationContext,
    readerSettings = {
      themeMode: 'paper' as ReaderThemeMode,
      brightness: 100,
      contrast: 100,
      epub: { fontSize: 100, fontFamily: 'serif' },
      selectionColor: '#33bbff',
      publisherStyles: true,
      lineHeight: 1.8,
      letterSpacing: 0,
      paragraphSpacing: 0.5,
      textAlign: 'left' as ReaderTextAlign,
      direction: 'ltr' as ReaderDirection,
      hyphenation: true,
      verticalScrolling: false,
      paginated: false,
      pageTurnAnimation: 'none',
      pageTurnSound: false,
      columns: 'one',
      margins: { top: 2.5, bottom: 2.5, left: 2, right: 2 },
      showHeader: true,
      showFooter: true,
      showPageNumbers: true,
      progressIndicator: 'percentage',
    },
    onselection,
    onselectionclear,
    persistedHighlights = [],
    onHighlightAction,
    isFullscreen = false,
    chromeVisible = true,
    onIframeMouseMove,
    onIframeMouseLeave,
    onIframeClick,
    cursorHidden = false,
    hasSelectionMenu = false,
    onTocReady,
    externalTocNavigate = null,
    onSettingsChange,
    t,
  }: Props = $props();

  let metadata = $state<EpubMetadataExtract | null>(null);
  let isLoading = $state(true);
  let error = $state<string | null>(null);
  let iframeEl = $state<HTMLIFrameElement | null>(null);
  let totalChapters = $state(0);
  /** The element that really scrolls the chapter (see `epubVisibleText.ts`). */
  let scrollContainerEl = $state<HTMLDivElement | null>(null);
  let iframeContentHeight = $state(0);
  let lastRenderedChapter = $state(-1);
  let lastContinueLocation = $state<string | null>(null);
  /**
   * The plain text of the chapter on screen, for the translation language
   * fallback. Set by a committed chapter render (`useEpubRender`), replaced —
   * never appended — and empty when no chapter with prose is on screen (a PDF
   * handled elsewhere, a cover, or before the first render).
   */
  let pageText = $state('');
  // U5: inline link & footnote popover. Viewport-space anchor + parent scroll to restore.
  type LinkPopoverState =
    | {
        kind: 'internal';
        x: number;
        y: number;
        text: string;
        isFootnote: boolean;
        loading: boolean;
        targetSpineIndex: number | null;
        fragment: string | null;
        returnScroll: number;
      }
    | {
        kind: 'external';
        x: number;
        y: number;
        url: string;
        returnScroll: number;
      };
  let linkPopover = $state<LinkPopoverState | null>(null);
  let linkPopoverRequestId = 0;
  // Image viewer state. The URL is resolved in the chapter frame (its `src` is
  // already an `asset:` URL by the time the click arrives), so the parent only
  // carries it and the alt text across.
  let imageViewer = $state<{ src: string; alt: string } | null>(null);

  const spine = createEpubSpine({ getMetadata: () => metadata });
  const navigation = createEpubNavigation({
    getToc: () => spine.getToc(),
    getSpineHrefs: () => spine.getSpineHrefs(),
    getTotalChapters: () => totalChapters,
  });
  const jumpHistory = createEpubJumpHistory();
  let lastEmittedCfi: string | null = null;
  let pendingJumpScrollTop: { chapterIndex: number; scrollTop: number } | null = null;

  let fontSize = $derived(readerSettings.epub.fontSize ?? 100);
  // `''` means the book's own face — never coerce it to 'serif', or the
  // "Predeterminada" option stops being able to restore the publisher font.
  let fontFamily = $derived(readerSettings.epub.fontFamily?.trim() ?? '');
  let themeMode: ReaderThemeMode = $derived(readerSettings.themeMode);
  let publisherStyles = $derived(readerSettings.publisherStyles ?? true);
  let lineHeight = $derived(readerSettings.lineHeight);
  let letterSpacing = $derived(readerSettings.letterSpacing);
  let paragraphSpacing = $derived(readerSettings.paragraphSpacing);
  let textAlign: ReaderTextAlign = $derived(readerSettings.textAlign);
  let direction: ReaderDirection = $derived(readerSettings.direction);
  let hyphenation = $derived(readerSettings.hyphenation);
  let margins = $derived(readerSettings.margins);
  // Paginated mode (phase 1). The flag is a persisted reader setting; the
  // geometry lives in `pagination` below.
  let paginated = $derived(readerSettings.paginated ?? false);
  let columns: ReaderColumns = $derived(readerSettings.columns ?? 'one');

  let currentSpineIndex = $derived(navigation.currentSpineIndex);
  // The page box the pagination CSS and the pinned iframe height must agree on.
  // Declared as `$state` because the viewer's template reads it to pin the
  // iframe; `pagination` writes it on every measured change.
  let pageBox = $state<PageBox | null>(null);

  /**
   * Render a document addressed by its spine index, which is the space the
   * restore paths and "open this chapter" callers speak. Rendering itself takes a
   * reading-order position, so convert here rather than teaching every caller
   * about the order.
   */
  function renderSpineChapter(spineIndex: number): Promise<void> {
    const position = navigation.orderForSpine(spineIndex);
    return position >= 0 ? render.renderChapter(position) : Promise.resolve();
  }

  function getToc(): EpubChapterMeta[] {
    return spine.getToc();
  }
  function getSpineHrefs(): string[] {
    return spine.getSpineHrefs();
  }
  void getToc;
  void getSpineHrefs;

  createEpubSearchHighlights({
    getIframeEl: () => iframeEl,
    getSearchHighlight: () => searchHighlight,
    getRenderedSpineIndex: () =>
      lastRenderedChapter >= 0 ? navigation.resolve(lastRenderedChapter).spine : -1,
    getSpineHrefs: () => spine.getSpineHrefs(),
    getIsLoading: () => isLoading,
  });

  const highlights = createEpubHighlights({
    getMetadata: () => metadata,
    getIframeEl: () => iframeEl,
    getSpineHrefs: () => spine.getSpineHrefs(),
    getToc: () => spine.getToc(),
    getCurrentChapterIndex: () => navigation.currentChapterIndex,
    getCurrentSpineIndex: () => currentSpineIndex,
    getPersistedHighlights: () => persistedHighlights,
    setPersistedHighlights: (v) => (persistedHighlights = v),
    getIsLoading: () => isLoading,
    getLastRenderedChapter: () => lastRenderedChapter,
    onHighlightAction: (action, id, opts) => onHighlightAction?.(action, id, opts),
  });

  createEpubDictionaryMarks({
    getIframeEl: () => iframeEl,
    getIsLoading: () => isLoading,
    getLastRenderedChapter: () => lastRenderedChapter,
  });

  const zoomTheme = createEpubZoomTheme({
    getReaderSettings: () => readerSettings,
    onSettingsChange: (s) => onSettingsChange?.(s),
    getFontSize: () => fontSize,
    setFontSize: (v) => {
      const updated: ReaderSettings = {
        ...readerSettings,
        epub: { ...readerSettings.epub, fontSize: v },
      };
      onSettingsChange?.(updated);
    },
    getThemeMode: () => themeMode,
  });

  const render = createEpubRender({
    getIframeEl: () => iframeEl,
    getZoomContainerEl: () => scrollContainerEl,
    getMetadata: () => metadata,
    getSpineHrefs: () => spine.getSpineHrefs(),
    getToc: () => spine.getToc(),
    spineIndexForOrder: (i: number) => navigation.resolve(i).spine,
    getBookId: () => bookId,
    getResourcesPath: () => metadata?.resourcesPath ?? '',
    getZoomLevel: () => zoomTheme.zoomLevel,
    getFontSize: () => fontSize,
    getFontFamily: () => fontFamily,
    getThemeMode: () => themeMode,
    getPublisherStyles: () => publisherStyles,
    getLineHeight: () => lineHeight,
    getLetterSpacing: () => letterSpacing,
    getParagraphSpacing: () => paragraphSpacing,
    getTextAlign: () => textAlign,
    getDirection: () => direction,
    getHyphenation: () => hyphenation,
    getMargins: () => margins,
    getPageBox: () => (paginated ? pageBox : null),
    getColumns: () => columns,
    getCurrentChapterIndex: () => navigation.currentChapterIndex,
    setCurrentChapterIndex: (v: number) => (navigation.currentChapterIndex = v),
    getCurrentSpineIndex: () => currentSpineIndex,
    getPendingFragment: () => navigation.pendingFragment,
    setPendingFragment: (v) => (navigation.pendingFragment = v),
    getPendingCfiScroll: () => navigation.pendingCfiScroll,
    setPendingCfiScroll: (v) => (navigation.pendingCfiScroll = v),
    getLastRenderedChapter: () => lastRenderedChapter,
    setLastRenderedChapter: (v) => (lastRenderedChapter = v),
    getTotalChapters: () => totalChapters,
    getIframeContentHeight: () => iframeContentHeight,
    setIframeContentHeight: (v) => (iframeContentHeight = v),
    getPageText: () => pageText,
    setPageText: (v) => (pageText = v),
    scrollToCfi: (cfi: string) => bridge.scrollToCfi(cfi),
    // A document entered on a chosen page (its last, or one a chapter page
    // number named) must not be moved to the chapter's start by the fragment
    // the render queues for it.
    scrollToFragment: (f: string | null) => {
      if (paginated && pagination.isAnchored()) {
        navigation.clearPendingFragment();
        bridge.emitPreciseLocation();
        return;
      }
      return bridge.scrollToFragment(f);
    },
    emitPreciseLocation: () => bridge.emitPreciseLocation(),
    setError: (msg: string) => (error = msg),
  });

  const bridge = createEpubBridge({
    getMetadata: () => metadata,
    setMetadata: (v) => (metadata = v),
    getIsLoading: () => isLoading,
    setIsLoading: (v) => (isLoading = v),
    getError: () => error,
    setError: (v) => (error = v),
    getIframeEl: () => iframeEl,
    getZoomContainerEl: () => scrollContainerEl,
    getScrollContainerEl: () => scrollContainerEl,
    getSpineHrefs: () => spine.getSpineHrefs(),
    getToc: () => spine.getToc(),
    getBookId: () => bookId,
    getFilePath: () => filePath,
    getInitialLocation: () => initialLocation,
    getInitialPercentage: () => initialPercentage,
    getSearchTargetLocator: () => searchTargetLocator,
    getExternalTocNavigate: () => externalTocNavigate,
    getTotalChapters: () => totalChapters,
    setTotalChapters: (v) => (totalChapters = v),
    getCurrentChapterIndex: () => navigation.currentChapterIndex,
    setCurrentChapterIndex: (v) => (navigation.currentChapterIndex = v),
    getCurrentSpineIndex: () => currentSpineIndex,
    getPendingFragment: () => navigation.pendingFragment,
    setPendingFragment: (v) => (navigation.pendingFragment = v),
    getPendingCfiScroll: () => navigation.pendingCfiScroll,
    setPendingCfiScroll: (v) => (navigation.pendingCfiScroll = v),
    getLastRenderedChapter: () => lastRenderedChapter,
    setLastRenderedChapter: (v) => (lastRenderedChapter = v),
    getLastContinueLocation: () => lastContinueLocation,
    setLastContinueLocation: (v) => (lastContinueLocation = v),
    getOnTocReady: () => onTocReady,
    onLocationChange: (cfi, pct) => {
      lastEmittedCfi = cfi;
      onLocationChange?.(cfi, pct);
    },
    onLocationContext: (ctx) => onLocationContext?.(ctx),
    onselection: (event) => onselection?.(event),
    onselectionclear: (reason) => onselectionclear?.(reason),
    handleEpubHighlightClick: (m) => highlights.handleEpubHighlightClick(m),
    handleEpubHighlightFailed: (m) => highlights.handleEpubHighlightFailed(m),
    handleEpubHighlightPlaced: (m) => highlights.handleEpubHighlightPlaced(m),
    syncIframeHeight: () => render.syncIframeHeight(),
    syncPaginationFromScroll: () => pagination.syncPageFromScroll(),
    handlePaginationKey: (direction) => {
      if (direction === 'next') goToNext();
      else goToPrev();
    },
    handleJumpBackKey: () => {
      if (!imageViewer) void jumpBack();
    },
    onBeforeJump: (reason) => {
      pushCurrentJumpPoint(reason);
    },
    handleExternalTocNavigate: (id) => navigation.handleExternalTocNavigate(id),
    orderForSpine: (spineIdx) => navigation.orderForSpine(spineIdx),
    handleSearchTargetLocator: (t, o) => navigation.handleSearchTargetLocator(t, o),
  });

  function getStylesKey(): string {
    return [
      fontSize,
      zoomTheme.zoomLevel,
      fontFamily,
      themeMode,
      publisherStyles,
      lineHeight,
      letterSpacing,
      paragraphSpacing,
      textAlign,
      direction,
      hyphenation,
      columns,
      margins.top,
      margins.right,
      margins.bottom,
      margins.left,
    ].join('|');
  }

  // Paginated mode. Created after `render`/`bridge` because its deps reach into
  // both; it writes `pageBox`, which `render.getPageBox` reads, so the
  // stylesheet and the pinned iframe height can never disagree.
  const pagination = createEpubPagination({
    getContainerEl: () => scrollContainerEl,
    getChapterRoot: () => iframeEl?.contentDocument?.documentElement ?? null,
    isPaginated: () => paginated,
    refreshReaderStyles: () => render.refreshReaderStyles(),
    getPageBox: () => (paginated ? pageBox : null),
    getStylesKey,
    // The composable is the only writer of the box; the viewer holds the only
    // reactive copy. A pull (`pageBox = pagination.pageBox` in an $effect) would
    // read and write the same state graph and Svelte aborts with
    // `effect_update_depth_exceeded` — verified live. Pushing through a callback
    // keeps the data flow one-directional.
    setPageBox: (box) => {
      pageBox = box;
    },
    onHeightModeChange: (pinned) => {
      // Leaving paginated mode restores the content-measured height; entering
      // clears it so the box (not a stale chapter height) drives the iframe.
      // The box itself is measured by `pagination.enter()`/`refresh()`.
      if (!pinned) {
        pageBox = null;
        iframeContentHeight = 0;
      }
    },
    emitPreciseLocation: () => bridge.emitPreciseLocation(),
    onPageTurn: () => onselectionclear?.('page-turn'),
    // The CFI/fragment restore is what places the reader at their stored
    // position on open; while it is in flight the offset is still the fresh
    // document's 0, so a turn taken there would step from a position about to be
    // overwritten. See `turn()` in the composable.
    isRestoring: () => navigation.pendingCfiScroll !== null || navigation.pendingFragment !== null,
  });

  // The reading order holds every spine document exactly once, so its length is
  // the DOCUMENT total — the unit scrolling mode counts, where a turn moves one
  // document. Paginated mode counts something else entirely: the columns the
  // chapter was sliced into. Both are correct and they are not interchangeable,
  // which is why the two are held separately and chosen by one condition.
  const documentTotal = $derived(navigation.totalPages);

  // "The layout has been measured" — the single condition the page field's two
  // numbers hang off. `derivePageCount` returns 0 (never 1) for an unmeasured
  // chapter on purpose, so 0 must fall back to the document count rather than
  // print "of 0" — and until the layout exists a column number has nothing to
  // address, so the document path answers instead.
  const paginatedMeasured = $derived(paginated && pagination.pageCount > 0);

  // Paginated mode replaces the total outright. Leaving the document count here
  // is what let the field claim "of 43" while the chapter on screen had 37
  // columns.
  // -- Whole-chapter page numbers --------------------------------------------
  // A chapter is often several documents (title page, plate, body) and only the
  // one on screen has columns; the field counts the CHAPTER, so the others are
  // measured off-screen (see `epubChapterPages.ts` and `epubPageMeasurer.ts`).
  const chapterStartSpines = $derived(
    new Set(
      spine
        .getToc()
        .map((entry) => entry.index)
        .filter((index): index is number => typeof index === 'number' && index >= 0),
    ),
  );
  function isChapterStart(position: number): boolean {
    return chapterStartSpines.has(navigation.resolve(position).spine);
  }
  const chapterSpan = $derived(
    paginatedMeasured && lastRenderedChapter >= 0
      ? chapterSpanAt(lastRenderedChapter, documentTotal, isChapterStart)
      : null,
  );
  // Everything a column count depends on. A count measured under another box or
  // another type setting is a different number, so it is keyed apart.
  const layoutKey = $derived(
    pageBox
      ? [
          pageBoxKey(pageBox),
          fontSize,
          zoomTheme.zoomLevel,
          fontFamily,
          publisherStyles,
          lineHeight,
          letterSpacing,
          paragraphSpacing,
          textAlign,
          direction,
          hyphenation,
          columns,
          margins.top,
          margins.right,
          margins.bottom,
          margins.left,
        ].join('|')
      : '',
  );
  const measuredCounts = new Map<string, number>();
  let measuredVersion = $state(0);
  function countFor(position: number): number | null {
    if (position === lastRenderedChapter) {
      return pagination.pageCount > 0 ? pagination.pageCount : null;
    }
    void measuredVersion;
    return measuredCounts.get(`${layoutKey}|${position}`) ?? null;
  }
  const chapterPages = $derived(
    chapterSpan
      ? chapterPagePosition(chapterSpan, lastRenderedChapter, pagination.currentPage, countFor)
      : null,
  );

  let displayTotal = $derived(
    chapterPages ? chapterPages.total : paginatedMeasured ? pagination.pageCount : documentTotal,
  );

  // The header reports the chapter that is ON SCREEN, not the one navigation has
  // requested. A Next at a chapter's last page bumps `currentChapterIndex`
  // synchronously and falls through to chapter navigation, but the new chapter
  // only reaches the screen when its `srcdoc` has loaded (`markReady` ->
  // `setLastRenderedChapter`). Reading the requested index made the number
  // advance through 9, 10, 11… while `scrollLeft` stayed pinned to the old
  // chapter's maximum and the visible text never changed — the measured
  // "header advances, screen does not" desync. `lastRenderedChapter` is
  // committed-render state (the pagination lifecycle and the highlights overlay
  // already key on it), so it is the number that matches what the reader sees.
  // Before the first render commits (`< 0`) the requested index is the only
  // answer available, so it is the fallback. Both are reading-order positions.
  //
  // Paginated mode replaces this number too: the reader is not on a document
  // there, it is on a COLUMN of one, and `pagination.currentPage` is the only
  // thing that knows which. Measured before this was wired up — chapter at
  // reading order 16, 25 columns, viewport 1200x779 — `scrollLeft` walked
  // 0 -> 6660 -> 3330 across five forward and three backward turns while this
  // field sat on 16 for all eight. The count existed and nobody asked for it.
  let displayCurrentPage = $derived.by(() => {
    if (chapterPages) return chapterPages.page;
    if (paginatedMeasured) return pagination.currentPage;
    const committed =
      lastRenderedChapter >= 0 ? lastRenderedChapter : navigation.currentChapterIndex;
    return navigation.resolve(committed).order + 1;
  });

  const SCROLL_LOCATION_DEBOUNCE_MS = 160;
  let scrollLocationTimer: ReturnType<typeof setTimeout> | null = null;

  function emitPreciseLocation(): void {
    bridge.emitPreciseLocation();
  }

  function scheduleScrollLocationEmit(): void {
    if (scrollLocationTimer) clearTimeout(scrollLocationTimer);
    scrollLocationTimer = setTimeout(() => {
      scrollLocationTimer = null;
      emitPreciseLocation();
    }, SCROLL_LOCATION_DEBOUNCE_MS);
  }

  function cancelScrollLocationEmit(): void {
    if (scrollLocationTimer) {
      clearTimeout(scrollLocationTimer);
      scrollLocationTimer = null;
    }
  }

  function hasActiveIframeSelection(): boolean {
    try {
      const sel = iframeEl?.contentDocument?.getSelection();
      return !!sel && !sel.isCollapsed && sel.rangeCount > 0;
    } catch {
      return false;
    }
  }

  function handleContainerScroll(): void {
    // Both axes matter. In scrolling mode the container moves vertically; in
    // paginated mode it moves in the inline direction, and the location
    // emission has to follow either one so the footer percentage and the
    // highlight anchors do not freeze on a page turn.
    pagination.syncPageFromScroll();
    scheduleScrollLocationEmit();
    // U2: scrolling invalidates the selection anchor bounds the menu is
    // pinned to — the menu must not float over the new viewport.
    // Guarded so scroll events without an active selection don't thrash DOM/callbacks.
    if (hasSelectionMenu || hasActiveIframeSelection()) {
      clearIframeSelection();
      onselectionclear?.('container-scroll');
    }
  }
  function refreshReaderStyles(): void {
    render.refreshReaderStyles();
  }
  /**
   * "The layout changed." The one signal every trigger shares: a text setting,
   * the zoom, a window resize, a fullscreen toggle, mode entry.
   *
   * It hands off to `pagination.refresh()` rather than measuring anything
   * itself, so the count keeps exactly one derivation path and one ordering
   * (restyle, THEN read `scrollWidth`). In scrolling mode there is no page box,
   * `refresh()` returns at its own `isPaginated()` guard, and the stylesheet is
   * still rebuilt for the new text settings — the same restyle scrolling mode
   * always did.
   */
  function emitLayoutChanged(): void {
    pagination.refresh();
  }
  // Fullscreen toggles change the chrome around the reader, moving the box a
  // page is measured against. Window resizes are already observed by
  // `ResizeObserver` in `createPaginationObservers` (rAF-coalesced), so raw
  // `window.resize` listeners are not duplicated here.
  $effect(() => {
    void isFullscreen;
    if (!metadata || isLoading || !iframeEl) return;
    untrack(emitLayoutChanged);
  });
  // The parent's restore path still calls `renderChapter(id)`, and a chapter id
  // names a spine document — so it goes through the order like every other jump.
  // `void` keeps it visibly reachable despite having no in-file caller today.
  async function renderChapter(spineIndex: number): Promise<void> {
    return renderSpineChapter(spineIndex);
  }
  void renderChapter;

  let turnAnimation: Animation | null = null;
  const pageTurnSound = createPageTurnSound();
  const turnFeedback = createPageTurnFeedback({
    isPaginated: () => paginated,
    getAnimation: () => readerSettings.pageTurnAnimation,
    prefersReducedMotion: () =>
      typeof window !== 'undefined' &&
      typeof window.matchMedia === 'function' &&
      window.matchMedia('(prefers-reduced-motion: reduce)').matches,
    animate: (motion: PageTurnMotion) => {
      const el = scrollContainerEl;
      if (!el || typeof el.animate !== 'function') return;
      turnAnimation?.cancel();
      turnAnimation = el.animate(motion.keyframes, motion.options);
    },
    isSoundOn: () => readerSettings.pageTurnSound,
    playSound: () => pageTurnSound.play(),
  });

  function turnPosition(): TurnPosition {
    return { document: navigation.currentChapterIndex, page: pagination.currentPage };
  }

  /** Every turn the reader asks for (keys, clicks, wheel, Next/Prev) runs through here. */
  function readerTurn(delta: PageTurnDelta, run: () => void): void {
    const before = turnPosition();
    run();
    turnFeedback.afterTurn(delta, before, turnPosition());
  }

  export function goToPrev(): void {
    // A restore in flight owns the offset. The press is QUEUED rather than
    // applied (from a position the restore is about to overwrite) or dropped
    // (which loses the reader's input): it runs once the restore has landed, so
    // an immediate press advances exactly one page from the restored position.
    if (paginated && (pagination.isRestoring() || pagination.isLayoutSettling())) {
      deferTurn(-1);
      return;
    }
    // Paginated mode turns a screen at a time. At the chapter's first page the
    // turn falls through to the chapter itself, so the reader can keep going
    // backwards across a boundary instead of hitting a dead stop.
    readerTurn(-1, () => {
      if (paginated && pagination.goToPrevPage()) return;
      stepBackOneDocument();
    });
  }

  /**
   * The reading-order position whose next render must open on its LAST page,
   * or null. Set by a backward step out of a chapter's first page: the reader
   * is reading backwards, so they continue from the end of the previous
   * chapter — not from its start, which skipped the whole chapter (measured on
   * the real app: Prev at page 1 of a 35-page chapter landed on page 1 of the
   * previous 3-page one).
   */
  let entryPage: { position: number; page: 'end' | number } | null = null;

  function stepBackOneDocument(): void {
    if (paginated && navigation.currentChapterIndex > 0) {
      navigation.goToPrev();
      entryPage = { position: navigation.currentChapterIndex, page: 'end' };
      // The fragment names where the chapter STARTS; scrolling to it is exactly
      // the jump to the front this step must not make.
      navigation.clearPendingFragment();
      return;
    }
    navigation.goToPrev();
  }
  export function goToNext(): void {
    if (paginated && (pagination.isRestoring() || pagination.isLayoutSettling())) {
      deferTurn(1);
      return;
    }
    readerTurn(1, () => {
      if (paginated && pagination.goToNextPage()) return;
      navigation.goToNext();
    });
  }

  /**
   * True while a press is already queued behind the layout/restore.
   *
   * A reader who presses Next twice during load should end up one page on, not
   * two chapters on. Without this every press spawns its own retry chain and the
   * whole burst fires the moment the layout lands. One press while queued is
   * already a request to advance; the rest are the same gesture repeated.
   */
  let turnQueued = false;

  /**
   * Run a turn once the chapter's layout has settled and any position restore
   * has landed.
   *
   * A press made the instant a book opens arrives while the columns are still a
   * single box and the CFI restore is still in flight. Applying it there steps
   * from an offset the restore is about to overwrite — measured live as
   * `scrollLeft` 0 -> 23310 (21 pages), the restore's own target. Queueing the
   * press until both settle turns it into exactly one page from the position the
   * reader is actually restored to. Bounded so a genuinely one-page chapter
   * still falls through to chapter navigation instead of retrying forever.
   */
  function deferTurn(delta: 1 | -1): void {
    if (turnQueued) return;
    turnQueued = true;
    const deadline = Date.now() + DEFER_TURN_MAX_MS;
    const retry = (): void => {
      if (!paginated) {
        turnQueued = false;
        return;
      }
      // A restore that starts (a new chapter's CFI) keeps the wait alive until
      // the deadline, so a slow restore is still honoured rather than skipped.
      if (pagination.isRestoring() || pagination.isLayoutSettling()) {
        if (Date.now() < deadline) {
          requestAnimationFrame(retry);
        } else {
          turnQueued = false;
          readerTurn(delta, () => {
            if (delta === 1) navigation.goToNext();
            else stepBackOneDocument();
          });
        }
        return;
      }
      turnQueued = false;
      readerTurn(delta, () => {
        if (delta === 1 ? pagination.goToNextPage() : pagination.goToPrevPage()) return;
        if (delta === 1) navigation.goToNext();
        else stepBackOneDocument();
      });
    };
    requestAnimationFrame(retry);
  }
  export function goToChapter(index: number): void {
    navigation.goToChapter(index);
  }
  /**
   * The page field's "go to": in paginated mode the number typed is a column of
   * the chapter on screen, so it must move the chapter's own offset. Handing it
   * to `navigation.handleGoToPage` would read the same number as a reading-order
   * position and jump the reader to a different document — the same unit
   * confusion the field itself had, one layer down.
   *
   * The document path is kept for scroll mode and for a chapter whose layout is
   * not measured yet, where a column number has nothing to address.
   */
  export async function handleGoToPage(page: number): Promise<boolean> {
    // Measured paginated mode answers in columns, ALWAYS. `goToPage` reports
    // whether the offset moved, and a page the reader is already on does not
    // move it; falling through then handed the same number to the document
    // path, which read "1" as reading-order position 0 and threw the reader to
    // the cover.
    if (chapterSpan && chapterPages) {
      const target = chapterPageTarget(chapterSpan, page, countFor);
      if (!target) return false;
      if (target.position === lastRenderedChapter) {
        pagination.goToPage(target.page);
        return true;
      }
      // Another document of the chapter: render it, entering on that page.
      entryPage = { position: target.position, page: target.page };
      navigation.goToChapter(target.position);
      navigation.clearPendingFragment();
      return true;
    }
    if (paginatedMeasured) {
      pagination.goToPage(page);
      return true;
    }
    return navigation.handleGoToPage(page);
  }
  export function setZoom(percent: number): void {
    zoomTheme.setZoom(percent);
  }
  export function getZoomPercent(): number {
    return fontSize;
  }
  /**
   * The plain text of the chapter on screen, for the translation language
   * fallback. Empty string means "no page text" — a cover, an image-only plate,
   * or no chapter rendered yet. Kept in viewer `$state`, so it is written once
   * per committed chapter render and read back without recomputation.
   */
  const bookmarkProbe = createEpubBookmarkProbe({
    getIframeEl: () => iframeEl ?? null,
    getScrollContainerEl: () => scrollContainerEl ?? null,
    getSpineHrefs: () => spine.getSpineHrefs(),
    getChapterHref: () =>
      spine.getSpineHrefs()[currentSpineIndex] ??
      stripFragment(spine.getToc()[navigation.currentChapterIndex]?.href ?? ''),
  });
  /** What the in-book search reads; null until the book's spine is known. */
  export function getSearchSource(): EpubSearchSource | null {
    const spineHrefs = spine.getSpineHrefs();
    if (!metadata || spineHrefs.length === 0) return null;
    return createEpubSearchSource({
      bookId,
      resourcesPath: metadata.resourcesPath,
      spineHrefs,
      toc: spine.getToc(),
      readingOrder: navigation.readingOrder,
    });
  }
  /** CFI of the first character on screen: what "bookmark this page" saves. */
  export function getBookmarkCfi(): string | null {
    return bookmarkProbe.cfiAtPageTop();
  }
  /** Whether a bookmark's CFI is on the page being read. */
  export function isCfiOnScreen(cfi: string | null | undefined): boolean {
    return bookmarkProbe.isCfiOnScreen(cfi);
  }
  export function getPageText(): string {
    return pageText;
  }
  export function getCurrentPage(): number {
    return displayCurrentPage;
  }
  export function getTotalForHeader(): number {
    return displayTotal;
  }
  export function getTotalPages(): number {
    return displayTotal;
  }
  /**
   * Whether Next / Prev can still move, for the reader bar's arrows. Asked of the
   * same state the turn itself steps through — the columns of the document on
   * screen and the position `navigation` steps from — so an arrow is disabled
   * only where a press would do nothing: the book's first and last page.
   */
  function turnBounds(): TurnBounds {
    return {
      page: pagination.currentPage,
      columnPages: paginatedMeasured ? pagination.pageCount : 0,
      order: navigation.currentChapterIndex,
      documentTotal,
    };
  }
  export function getCanGoNext(): boolean {
    return canTurn(turnBounds(), 1);
  }
  export function getCanGoPrev(): boolean {
    return canTurn(turnBounds(), -1);
  }
  /**
   * Pages left in the chapter on screen, or null outside measured paginated
   * mode. Counted against `chapterTotal` — the same total that disables Next —
   * so "last page of the chapter" and a dead Next can never disagree.
   *
   * `exact` is false while documents of this chapter that are not on screen are
   * still ahead: each counts as one page until it is laid out, so the number is
   * only a floor (measured: a 3-page title document said "1 page left" ahead of
   * the chapter's 53-page body).
   */
  export function getChapterPagesLeft(): { count: number; exact: boolean } | null {
    if (chapterPages) {
      return {
        count: Math.max(0, chapterPages.total - chapterPages.page),
        exact: chapterPages.exact,
      };
    }
    if (!paginatedMeasured) return null;
    return {
      count: Math.max(0, pagination.chapterTotal - pagination.currentPage),
      exact: pagination.laterDocuments === 0,
    };
  }
  /**
   * Read-only snapshot for the opt-in diagnostic panel (`ReaderDiagnosticPanel`).
   *
   * The two hard numbers are `pageBox`/`pageCount` (owned by `pagination`) and
   * `pendingCfiScroll`/`pendingFragment` (owned by `navigation`): the reader
   * cannot see either today, and the conflict between the restore and the turn
   * is exactly the pair. Nothing here writes.
   *
   * `page`/`totalPages` read the SAME values the page field shows
   * (`displayCurrentPage`/`displayTotal`), rather than deriving a second answer.
   * That is deliberate: the panel exists to explain what the reader sees, and a
   * panel that computed its own count would be free to disagree with the field —
   * which is exactly how the count came to be correct in this panel and wrong in
   * the header.
   *
   * `layoutSettled` reuses `pagination.isLayoutSettling()` — the turn gate's own
   * definition of "the columns are laid out" — so the panel cannot disagree with
   * the code that decides whether a turn is safe to honour.
   */
  export function getDiagnostics(): {
    mode: 'PAGINATED' | 'SCROLL';
    page: number;
    totalPages: number;
    scrollLeft: number;
    layoutSettled: boolean;
    restoring: boolean;
  } {
    const root = iframeEl?.contentDocument?.documentElement ?? null;
    return {
      mode: paginatedMeasured ? 'PAGINATED' : 'SCROLL',
      page: displayCurrentPage,
      totalPages: displayTotal,
      scrollLeft: root?.scrollLeft ?? scrollContainerEl?.scrollLeft ?? 0,
      layoutSettled: paginated ? !pagination.isLayoutSettling() : true,
      restoring: navigation.pendingCfiScroll !== null || navigation.pendingFragment !== null,
    };
  }
  /**
   * U3: collapse the chapter selection from the parent. Clicks inside the
   * iframe document never reach the parent, so parent-chrome clicks would
   * otherwise leave the menu stranded with no event to clear it.
   */
  export function clearIframeSelection(): void {
    try {
      iframeEl?.contentDocument?.getSelection()?.removeAllRanges();
    } catch {
      // Torn-down or unreadable frame: the parent dismiss covers it.
    }
  }

  export function extractTtsChapterSentences(): {
    sentences: SpokenSentence[];
    firstVisibleIndex: number;
  } {
    return extractChapterSentences(iframeEl, scrollContainerEl);
  }

  export function highlightTtsSentence(sentence: SpokenSentence | null): void {
    highlightTtsSentenceInIframe(iframeEl, scrollContainerEl, sentence, themeMode, () => {
      pagination.syncPageFromScroll();
    });
  }

  export function clearTtsHighlight(): void {
    clearTtsHighlightInIframe(iframeEl);
  }

  function waitForChapterRender(targetOrder: number, timeoutMs = 4000): Promise<boolean> {
    return new Promise((resolve) => {
      const start = Date.now();
      const poll = (): void => {
        if (lastRenderedChapter === targetOrder && iframeEl?.contentDocument?.body) {
          resolve(true);
          return;
        }
        if (Date.now() - start >= timeoutMs) {
          resolve(false);
          return;
        }
        setTimeout(poll, 60);
      };
      poll();
    });
  }

  export async function advanceTtsChapter(): Promise<boolean> {
    const nextOrder = navigation.currentChapterIndex + 1;
    if (nextOrder >= documentTotal) return false;
    navigation.goToChapter(nextOrder);
    navigation.clearPendingFragment();
    return waitForChapterRender(nextOrder);
  }

  export async function retreatTtsChapter(): Promise<boolean> {
    const prevOrder = navigation.currentChapterIndex - 1;
    if (prevOrder < 0) return false;
    navigation.goToChapter(prevOrder);
    navigation.clearPendingFragment();
    return waitForChapterRender(prevOrder);
  }
  function getThemeBgColor(): string {
    return zoomTheme.getThemeBgColor();
  }

  $effect(() => {
    debugState.epub.currentChapterIndex = navigation.currentChapterIndex;
    (debugState.epub as unknown as Record<string, unknown>).currentSpineIndex = currentSpineIndex;
  });
  onDestroy(() => {
    logger.debug(
      'epub-hl: onDestroy',
      {
        bookId: bookId.slice(0, 8),
        chapter: untrack(() => navigation.currentChapterIndex),
        lastRendered: untrack(() => lastRenderedChapter),
      },
      'reader',
    );
    cancelScrollLocationEmit();
    render.cleanup();
    zoomTheme.cleanup();
    pagination.cleanup();
    pageMeasurer.dispose();
  });

  // Cancel any pending debounced scroll-location emission when the rendered chapter changes.
  $effect(() => {
    void lastRenderedChapter;
    cancelScrollLocationEmit();
  });

  // Keep `measuredCounts` bounded to the active `layoutKey` so resizes/font edits
  // do not accumulate stale entries across the session.
  let lastMeasuredLayoutKey = '';
  function ensureMeasuredLayoutKey(key: string): void {
    if (key === lastMeasuredLayoutKey) return;
    if (lastMeasuredLayoutKey !== '') {
      measuredCounts.clear();
    }
    lastMeasuredLayoutKey = key;
  }

  // The live count of the document on screen is the authority for it: it is
  // what the reader actually sees, after every image and font settled. It is
  // kept so walking back into this document needs no new measure.
  $effect(() => {
    const count = pagination.pageCount;
    const position = lastRenderedChapter;
    const key = layoutKey;
    if (!paginated || position < 0 || count <= 0 || !key) return;
    untrack(() => {
      ensureMeasuredLayoutKey(key);
      const id = `${key}|${position}`;
      if (measuredCounts.get(id) === count) return;
      measuredCounts.set(id, count);
      measuredVersion += 1;
    });
  });

  // Measure the chapter's other documents off-screen, one at a time. A chapter
  // has a handful; a book whose outline names almost nothing can have dozens, so
  // the run is capped and the rest stay "at least".
  // Debounced after `layoutKey` settles and yielded via `requestIdleCallback`
  // between chapters so background measurement never competes with reading/resizing.
  const pageMeasurer = createPageMeasurer();
  const MAX_MEASURED_DOCUMENTS = 12;
  const MEASURE_DEBOUNCE_MS = 350;
  function yieldToIdle(): Promise<void> {
    return new Promise((resolve) => {
      if (typeof window !== 'undefined' && typeof window.requestIdleCallback === 'function') {
        window.requestIdleCallback(() => resolve(), { timeout: 200 });
      } else {
        setTimeout(resolve, 16);
      }
    });
  }
  $effect(() => {
    const span = chapterSpan;
    const box = pageBox;
    const key = layoutKey;
    const onScreen = lastRenderedChapter;
    if (!span || !box || !key) return;
    untrack(() => ensureMeasuredLayoutKey(key));
    const wanted: number[] = [];
    for (let at = span.start; at <= span.end && wanted.length < MAX_MEASURED_DOCUMENTS; at++) {
      if (at !== onScreen) wanted.push(at);
    }
    if (wanted.length === 0) return;
    let cancelled = false;
    let startTimer: ReturnType<typeof setTimeout> | null = setTimeout(() => {
      startTimer = null;
      if (cancelled) return;
      void (async () => {
        for (const position of wanted) {
          const id = `${key}|${position}`;
          if (cancelled) return;
          if (measuredCounts.has(id)) continue;
          await yieldToIdle();
          if (cancelled) return;
          let srcdoc: string | null = null;
          try {
            srcdoc = await render.buildMeasureSrcdoc(position);
          } catch {
            srcdoc = null;
          }
          if (cancelled) return;
          if (!srcdoc) continue;
          const count = await pageMeasurer.measure(srcdoc, box);
          if (cancelled) return;
          if (count > 0 && !measuredCounts.has(id)) {
            measuredCounts.set(id, count);
            measuredVersion += 1;
          }
        }
      })();
    }, MEASURE_DEBOUNCE_MS);
    return () => {
      cancelled = true;
      if (startTimer) {
        clearTimeout(startTimer);
        startTimer = null;
      }
    };
  });

  $effect(() => {
    if (!metadata || isLoading || !iframeEl) return;
    void fontSize;
    void fontFamily;
    void themeMode;
    void publisherStyles;
    void lineHeight;
    void letterSpacing;
    void paragraphSpacing;
    void textAlign;
    void direction;
    void hyphenation;
    void columns;
    void margins.top;
    void margins.right;
    void margins.bottom;
    void margins.left;
    void zoomTheme.zoomLevel;
    if (lastRenderedChapter !== navigation.currentChapterIndex) {
      if (
        render.getCurrentRenderIndex() === navigation.currentChapterIndex &&
        render.getEpoch() > 0
      )
        return;
      linkPopoverRequestId += 1;
      linkPopover = null;
      render.renderChapter(navigation.currentChapterIndex);
      return;
    }
    // ── The layout-changed signal ──────────────────────────────────────────
    // Every settings value this effect voids above (zoom/size/family, spacing,
    // alignment, hyphens, margins, theme) changes how the chapter reflows, and
    // none of them changes the root's BORDER BOX — so the two `ResizeObserver`s
    // in the scheduler never fire for them, and the box key `refresh()` compares
    // is unchanged too. That is the whole reason the page count used to go
    // stale: measured on *Don Quijote*, in paginated mode on column 16 of 37,
    // the field kept its previous total across every such edit — font size +20
    // read "of 32" over 33 columns, paragraph spacing "of 47" over 52 170/1110
    // columns, and a ctrl+wheel burst read "of 45" over 47. Nothing re-measured
    // because nothing fired.
    //
    // So this is a published signal, not a second measurement: `refresh()`
    // restyles and then reads `scrollWidth`, and it is kept as the ONE path that
    // derives the count. A recount that bypassed it would re-derive the page
    // from the offset and reintroduce "thrown back to page 1" — `recount()` only
    // CLAMPS, on purpose. `refresh()` with an unchanged box falls through to
    // `recount()`, which is exactly the clamp-only behaviour wanted here.
    //
    // Called synchronously, before the effect returns: the restyle and the read
    // must stay in the same task, or a zoom burst would measure a layout the
    // next step has already replaced.
    emitLayoutChanged();
  });

  // Paginated-mode lifecycle. One effect, two edges:
  //  - a mode change enters or leaves pagination (measure, pin, restyle);
  //  - a chapter render re-measures, because the new chapter is a new layout
  //    with its own page count, and the reader restarts at its first page.
  //
  // Deliberately NOT in scope here: zoom, font-size and orientation changes as
  // their own triggers. Those belong to phase 3, and the composable's guarded
  // box observer already covers a window resize on an already-laid-out chapter.
  let paginationMode = $state(false);
  // The chapter index the pagination state currently describes. A render of a
  // *different* chapter resets paging; a re-render of the same one does not.
  let paginationChapter = -1;
  $effect(() => {
    const active = paginated;
    if (active === paginationMode) return;
    paginationMode = active;
    // The container has to exist before a box can be measured; the render
    // effect runs after mount, and this one re-runs on the mode flip.
    // `untrack`: entering/leaving publishes a measured box, and letting that
    // write feed back into this effect's dependencies would loop.
    untrack(() => {
      if (active) {
        paginationChapter = lastRenderedChapter;
        pagination.enter();
      } else {
        pagination.exit();
      }
    });
  });

  $effect(() => {
    if (!paginated) return;
    // Re-measure whenever a chapter has just been laid out. `lastRenderedChapter`
    // is the render pipeline's own "this chapter is committed" signal, so
    // measuring on it avoids racing the srcdoc swap. The measure itself is
    // untracked for the same reason as the mode effect above.
    void lastRenderedChapter;
    if (lastRenderedChapter < 0) return;
    // Only a chapter CHANGE resets the reader to page 1. The pipeline also
    // re-renders the SAME chapter as its assets settle — measured on the real
    // app: three `srcdoc` swaps for one opening, with the column set growing
    // 9 -> 15 -> 25 pages between them. Resetting on each of those threw a
    // reader paging through the chapter back to page 1. A re-render of the
    // current chapter keeps the page index and only re-derives the count.
    const changedChapter = untrack(() => paginationChapter) !== lastRenderedChapter;
    untrack(() => {
      if (changedChapter) {
        paginationChapter = lastRenderedChapter;
        const entry = entryPage?.position === lastRenderedChapter ? entryPage.page : null;
        entryPage = null;
        pagination.resetForChapter(
          entry === 'end' ? { atEnd: true } : typeof entry === 'number' ? { atPage: entry } : {},
        );
        turnFeedback.onDocumentRendered(lastRenderedChapter);
      } else {
        pagination.restoreAfterRerender();
      }
    });
  });

  function handleKeydown(e: KeyboardEvent): void {
    // The image viewer owns the keyboard while it is open; its own handler runs
    // first and stops propagation, so this is a belt against a missed stop.
    if (imageViewer) return;
    if (e.key === 'Escape' && linkPopover) {
      // First Esc closes the link/footnote popover; immersive chrome exits on the next one.
      e.stopImmediatePropagation();
      closeLinkPopover();
      return;
    }
    // U4 (selection-menu): one Esc, one layer. Selection menu before the
    // immersive chrome, which exits on the next Esc via its own handler.
    if (e.key === 'Escape' && hasSelectionMenu) {
      e.stopImmediatePropagation();
      // Escape closes the menu AND the frame's selection. Leaving the range
      // selected kept the text highlighted with nothing to act on it (measured;
      // documented in `readerSelection.spec.ts` as a known defect).
      clearIframeSelection();
      onselectionclear?.('escape');
      return;
    }
    // The arrow contract lives in `keyboardNav.resolveReaderArrowIntent`: it
    // owns which keys page, when an editable context wins, and the auto-repeat
    // filter. Reading `e.key` directly here would bypass all three — most
    // importantly the repeat filter, which is what made a held arrow issue one
    // backend chapter extraction per key repeat.
    const intent = resolveReaderArrowIntent(e);
    if (intent === 'prevPage') goToPrev();
    else if (intent === 'nextPage') goToNext();
  }

  // U1 (fullscreen): the chapter iframe swallows mouse events, so the
  // workspace-level mousemove never fires over book text. Forward
  // viewport-space coords. U5 (reading-quality): EVERY `<a href>` click is
  // intercepted so the `about:srcdoc` iframe never navigates natively to
  // `asset.localhost` (cross-origin crash). One effect, one click pipeline:
  // highlights win, then links/footnotes, then tercile paging.
  function closeLinkPopover(restoreScroll = true): void {
    linkPopoverRequestId += 1;
    const returnScroll = linkPopover?.returnScroll;
    linkPopover = null;
    if (restoreScroll && returnScroll !== undefined && scrollContainerEl) {
      scrollContainerEl.scrollTop = returnScroll;
    }
  }

  async function openExternalLink(url: string): Promise<void> {
    closeLinkPopover(false);
    try {
      await openUrl(url);
    } catch {
      if (typeof window !== 'undefined' && typeof window.open === 'function') {
        window.open(url, '_blank', 'noopener,noreferrer');
      }
    }
  }

  function navigateToLinkTarget(
    targetSpineIndex: number | null,
    fragment: string | null,
    reason: EpubJumpReason = 'link',
  ): void {
    const savedScroll = linkPopover?.returnScroll;
    closeLinkPopover(false);
    if (targetSpineIndex === null || targetSpineIndex === currentSpineIndex) {
      if (!fragment) return;
      pushCurrentJumpPoint(reason, savedScroll);
      bridge.scrollToFragment(fragment);
      return;
    }
    const orderPos = navigation.orderForSpine(targetSpineIndex);
    if (orderPos < 0) return;
    if (orderPos === navigation.currentChapterIndex) {
      if (!fragment) return;
      pushCurrentJumpPoint(reason, savedScroll);
      bridge.scrollToFragment(fragment);
      return;
    }
    pushCurrentJumpPoint(reason, savedScroll);
    navigation.goToChapter(orderPos, fragment);
  }

  function resolveJumpLabel(chapterIndex: number): string {
    const toc = spine.getToc();
    const targetSpine = navigation.resolve(chapterIndex).spine;
    const direct = toc.find(
      (entry) => entry.index === targetSpine && entry.label.trim().length > 0,
    );
    if (direct) return direct.label.trim();
    for (let pos = chapterIndex - 1; pos >= 0; pos -= 1) {
      const sp = navigation.resolve(pos).spine;
      const ancestor = toc.find((entry) => entry.index === sp && entry.label.trim().length > 0);
      if (ancestor) return ancestor.label.trim();
    }
    return t('reader.jumpBackPageFallback', { page: displayCurrentPage });
  }

  function captureCurrentJumpPoint(
    reason: EpubJumpReason,
    scrollTopOverride?: number,
  ): EpubJumpPoint | null {
    if (lastRenderedChapter < 0) return null;
    const chapterIndex = lastRenderedChapter;
    const cfi = bookmarkProbe.cfiAtPageTop() ?? lastEmittedCfi;
    const page = paginatedMeasured ? pagination.currentPage : displayCurrentPage;
    const scrollTop = scrollTopOverride ?? scrollContainerEl?.scrollTop ?? 0;
    const label = resolveJumpLabel(chapterIndex);
    return { chapterIndex, cfi, page, scrollTop, label, reason };
  }

  function pushCurrentJumpPoint(reason: EpubJumpReason, scrollTopOverride?: number): void {
    const point = captureCurrentJumpPoint(reason, scrollTopOverride);
    if (point) jumpHistory.push(point);
  }

  /** Pop the jump-back stack and restore the saved reading position without pushing. */
  export function jumpBack(): boolean {
    const target = jumpHistory.pop();
    if (!target) return false;
    closeLinkPopover(false);
    clearIframeSelection();
    onselectionclear?.('jump-back');

    const sameChapter =
      target.chapterIndex === lastRenderedChapter &&
      target.chapterIndex === navigation.currentChapterIndex;
    if (sameChapter) {
      if (paginated) {
        if (target.cfi) {
          bridge.scrollToCfi(target.cfi, { align: 'top' });
          pagination.syncPageFromScroll();
        } else if (target.page >= 1) {
          pagination.goToPage(target.page);
        }
      } else if (target.cfi) {
        bridge.scrollToCfi(target.cfi, { align: 'top' });
      } else if (scrollContainerEl) {
        scrollContainerEl.scrollTop = target.scrollTop;
      }
      bridge.emitPreciseLocation();
      return true;
    }

    if (target.cfi) {
      bridge.markTopAlignCfi(target.cfi);
      navigation.pendingCfiScroll = target.cfi;
      pendingJumpScrollTop = null;
    } else if (paginated) {
      entryPage = { position: target.chapterIndex, page: Math.max(1, target.page) };
      pendingJumpScrollTop = null;
    } else {
      pendingJumpScrollTop = { chapterIndex: target.chapterIndex, scrollTop: target.scrollTop };
    }
    navigation.goToChapter(target.chapterIndex);
    navigation.clearPendingFragment();
    return true;
  }

  $effect(() => {
    const rendered = lastRenderedChapter;
    const pending = pendingJumpScrollTop;
    if (!pending || rendered !== pending.chapterIndex) return;
    pendingJumpScrollTop = null;
    requestAnimationFrame(() => {
      if (scrollContainerEl && !paginated) {
        scrollContainerEl.scrollTop = pending.scrollTop;
        bridge.emitPreciseLocation();
      }
    });
  });

  // The parent swaps the book object (same id) on every progress save; a derived
  // only notifies on a changed id, so jump history survives those saves.
  const currentBookId = $derived(bookId);
  $effect(() => {
    void currentBookId;
    untrack(() => {
      jumpHistory.clear();
      lastEmittedCfi = null;
      pendingJumpScrollTop = null;
    });
  });

  function handleIframeLinkClick(
    anchor: HTMLAnchorElement,
    e: MouseEvent,
    frame: HTMLIFrameElement,
  ): void {
    const rawHref = anchor.getAttribute('href');
    const isNoteRef = isFootnoteReference(anchor);
    const spineHrefs = spine.getSpineHrefs();
    const currentHref =
      spineHrefs[currentSpineIndex] ??
      stripFragment(spine.getToc()[navigation.currentChapterIndex]?.href ?? '');
    const resolved = resolveEpubLink(rawHref, currentHref, spineHrefs, currentSpineIndex);
    const rect = frame.getBoundingClientRect();
    const x = rect.left + e.clientX;
    const y = rect.top + e.clientY;
    const returnScroll = scrollContainerEl?.scrollTop ?? 0;

    if (resolved.kind === 'external') {
      linkPopoverRequestId += 1;
      linkPopover = { kind: 'external', x, y, url: resolved.url, returnScroll };
      return;
    }

    if (resolved.kind === 'same-chapter') {
      linkPopoverRequestId += 1;
      const doc = frame.contentDocument;
      if (!doc) return;
      const note = resolveFootnoteNote(`#${resolved.fragment}`, doc);
      if (note) {
        linkPopover = {
          kind: 'internal',
          x,
          y,
          text: note.text,
          isFootnote: true,
          loading: false,
          targetSpineIndex: null,
          fragment: resolved.fragment,
          returnScroll,
        };
        return;
      }
      if (findFragmentElement(resolved.fragment, doc)) {
        linkPopover = {
          kind: 'internal',
          x,
          y,
          text: t('reader.linkInternalFallback'),
          isFootnote: isNoteRef,
          loading: false,
          targetSpineIndex: null,
          fragment: resolved.fragment,
          returnScroll,
        };
      }
      return;
    }

    if (resolved.kind === 'cross-chapter') {
      const reqId = ++linkPopoverRequestId;
      const targetTocEntry = spine
        .getToc()
        .find((entry) => entry.index === resolved.targetSpineIndex);
      const fallbackText = targetTocEntry?.label?.trim() || t('reader.linkInternalFallback');
      const hasFragment = resolved.fragment !== null;

      linkPopover = {
        kind: 'internal',
        x,
        y,
        text: hasFragment ? t('reader.linkLoading') : fallbackText,
        isFootnote: isNoteRef || hasFragment,
        loading: hasFragment,
        targetSpineIndex: resolved.targetSpineIndex,
        fragment: resolved.fragment,
        returnScroll,
      };

      if (!hasFragment || !resolved.fragment) return;
      const fragmentToResolve = resolved.fragment;
      const targetSpineIdx = resolved.targetSpineIndex;

      void invoke<EpubChapterContent>('get_epub_chapter', {
        bookId,
        chapterIndex: targetSpineIdx,
      })
        .then((chapterData) => {
          if (reqId !== linkPopoverRequestId) return;
          const parser = new DOMParser();
          const targetDoc = parser.parseFromString(
            expandSelfClosingNonVoidTags(sanitizeEpubHtml(chapterData.html)),
            'text/html',
          );
          const note = resolveFootnoteNote(`#${fragmentToResolve}`, targetDoc);
          if (reqId !== linkPopoverRequestId || !linkPopover || linkPopover.kind !== 'internal') {
            return;
          }
          linkPopover = {
            ...linkPopover,
            text: note?.text ?? fallbackText,
            loading: false,
          };
        })
        .catch((err) => {
          logger.warn(
            'epub-link: failed to fetch cross-chapter footnote target',
            {
              targetSpineIdx,
              error: err instanceof Error ? err.message : String(err),
            },
            'reader',
          );
          if (reqId !== linkPopoverRequestId || !linkPopover || linkPopover.kind !== 'internal') {
            return;
          }
          linkPopover = {
            ...linkPopover,
            text: fallbackText,
            loading: false,
          };
        });
    }
  }

  $effect(() => {
    const frame = iframeEl;
    // Track chapter + loading so listeners re-attach after each srcdoc swap.
    void lastRenderedChapter;
    void isLoading;
    if (!frame) return;
    const onMove = (e: MouseEvent): void => {
      if (!onIframeMouseMove) return;
      const rect = frame.getBoundingClientRect();
      onIframeMouseMove(rect.left + e.clientX, rect.top + e.clientY);
    };
    const onLeave = (): void => {
      onIframeMouseLeave?.();
    };
    /**
     * Tears down the in-frame ctrl+wheel forwarder. One slot per effect run, so
     * a `srcdoc` swap cannot leave a second listener counting the same notch.
     */
    let detachFrameWheel: (() => void) | null = null;
    const onFrameScroll = (): void => {
      // Only meaningful in paginated mode; scrolling mode already reports
      // through the parent container's own listener.
      if (!paginated) return;
      pagination.syncPageFromScroll();
      scheduleScrollLocationEmit();
      if (hasSelectionMenu || hasActiveIframeSelection()) {
        onselectionclear?.('frame-scroll');
      }
    };
    const onClick = (e: MouseEvent): void => {
      const target = e.target as Element | null;
      const win = frame.contentWindow as
        | (Window & { __epubHighlightOverlay?: { hitTest?: (x: number, y: number) => unknown } })
        | null;
      try {
        if (win?.__epubHighlightOverlay?.hitTest?.(e.clientX, e.clientY)) return;
      } catch {
        return;
      }
      const anchor = target?.closest?.('a[href]') as HTMLAnchorElement | null;
      if (anchor) {
        e.preventDefault();
        e.stopPropagation();
        handleIframeLinkClick(anchor, e, frame);
        return;
      }
      if (linkPopover) {
        closeLinkPopover(false);
        return;
      }
      if (!onIframeClick) return;
      const isLink = !!target?.closest?.('a');
      // Enlarge a content-sized image BEFORE the tercile/reader click dispatch:
      // that dispatch pages forward on a left-third click, so enlarging after it
      // would turn the page under the picture. The guards (link, selection,
      // ornament) live in `epubImageFit` so they are testable without a frame.
      const image = isLink || isSelectionClick(e) ? null : contentImageFromEvent(e);
      if (image) {
        e.preventDefault();
        imageViewer = { src: image.currentSrc || image.src, alt: image.alt || '' };
        return;
      }
      const rect = frame.getBoundingClientRect();
      onIframeClick(rect.left + e.clientX, isLink);
    };
    const attach = (): void => {
      const doc = frame.contentDocument;
      if (!doc) return;
      // A `load` fires on every `srcdoc` swap while this effect is still the
      // current run, so the listeners below can be added again to the SAME
      // document. They are guarded by removing first rather than by a flag: a
      // duplicate wheel listener would count one notch twice, and a duplicate
      // mouse/click listener was already a latent hazard here.
      doc.removeEventListener('mousemove', onMove as EventListener);
      doc.removeEventListener('mouseleave', onLeave);
      doc.removeEventListener('click', onClick as EventListener);
      doc.removeEventListener('scroll', onFrameScroll, true);
      detachFrameWheel?.();
      doc.addEventListener('mousemove', onMove as EventListener);
      doc.addEventListener('mouseleave', onLeave);
      doc.addEventListener('click', onClick as EventListener);
      // Paginated mode scrolls the chapter document itself, so a page turn
      // fires `scroll` here and never on the (pinned) parent container. Without
      // this listener the footer percentage and the highlight anchors would not
      // follow a page turn. A capture listener catches the scroll on whichever
      // element the browser bubbles it from.
      doc.addEventListener('scroll', onFrameScroll, true);
      // Ctrl+wheel over the chapter. The window listener in `ReaderWorkspace`
      // never sees a gesture dispatched inside this document, so it has to be
      // forwarded from here; a plain wheel is left alone and keeps scrolling.
      // The current zoom is read through the viewer, not through a captured
      // prop, so a step taken by the keys or the menu is honoured.
      detachFrameWheel = attachFrameZoomWheel(doc, () => getZoomPercent());
      // Styles are already injected by `buildChapterSrcdoc`; avoid rewriting
      // `#nexo-reader-overrides` on every chapter load. Only fall back to a
      // full refresh if the style tag is missing, and apply plate zoom +
      // image load listeners only for image-only documents.
      if (!doc.getElementById('nexo-reader-overrides')) {
        refreshReaderStyles();
      }
      if (isImageOnlyDocument(doc)) {
        applyImagePlateZoomToDocument(doc, (fontSize * zoomTheme.zoomLevel) / 100);
        // A plate's size is a multiple of its own `naturalWidth`, which is 0 until
        // the image decodes — and `load` on the FRAME fires before its images do.
        for (const img of Array.from(doc.querySelectorAll('img'))) {
          if (img.complete && img.naturalWidth > 0) continue;
          img.addEventListener('load', onPlateLoad);
        }
      }
    };
    const onPlateLoad = (): void => {
      const doc = frame.contentDocument;
      if (!doc) return;
      applyImagePlateZoomToDocument(doc, (fontSize * zoomTheme.zoomLevel) / 100);
      render.syncIframeHeight();
    };
    const detach = (): void => {
      detachFrameWheel?.();
      detachFrameWheel = null;
      const doc = frame.contentDocument;
      if (!doc) return;
      doc.removeEventListener('mousemove', onMove as EventListener);
      doc.removeEventListener('mouseleave', onLeave);
      doc.removeEventListener('click', onClick as EventListener);
      doc.removeEventListener('scroll', onFrameScroll, true);
      for (const img of Array.from(doc.querySelectorAll('img'))) {
        img.removeEventListener('load', onPlateLoad);
      }
    };
    frame.addEventListener('load', attach);
    attach();
    return () => {
      detach();
      frame.removeEventListener('load', attach);
    };
  });

  // U3 trick (iframe half): parent CSS never crosses the document boundary,
  // so mirror cursorHidden onto the frame + its body. Interactive chrome lives
  // outside the iframe and keeps cursor:pointer/auto.
  $effect(() => {
    const frame = iframeEl;
    void lastRenderedChapter;
    if (!frame) return;
    frame.style.cursor = cursorHidden ? 'none' : '';
    const body = frame.contentDocument?.body;
    if (body) body.style.cursor = cursorHidden ? 'none' : '';
  });
</script>

<svelte:window onkeydown={handleKeydown} />

<div
  class="flex flex-col h-full w-full min-h-0 outline-none relative overflow-hidden"
  tabindex="-1"
  role="presentation"
  class:w-full={isFullscreen}
  class:h-full={isFullscreen}
>
  {#if isLoading}
    <div class="flex flex-col items-center justify-center h-full gap-4">
      <div class="h-1 w-full max-w-48 bg-(--color-border)/20 overflow-hidden rounded-full">
        <div class="h-full w-1/3 bg-(--color-accent) animate-pulse rounded-full"></div>
      </div>
      <span class="text-sm opacity-60">{t('epub.loading')}</span>
    </div>
  {:else if error}
    <div class="flex items-center justify-center h-full text-sm text-red-600 px-4 text-center">
      {t('epub.error')}: {error}
    </div>
  {:else}
    <div
      data-testid="epub-scroll-container"
      bind:this={scrollContainerEl}
      class="flex-1 w-full min-h-0"
      class:overflow-y-auto={!paginated}
      class:pb-16={!paginated}
      class:overflow-x-auto={paginated}
      class:overflow-y-hidden={paginated}
      style="background: {getThemeBgColor()};"
      onscroll={handleContainerScroll}
    >
      <iframe
        bind:this={iframeEl}
        class="w-full border-none block"
        class:outline-2={debugState.enabled}
        class:outline-dashed={debugState.enabled}
        class:outline-red-500={debugState.enabled}
        style:height={paginated && pageBox
          ? `${pageBox.height}px`
          : iframeContentHeight > 0
            ? `${iframeContentHeight}px`
            : 'auto'}
        title="chapter"
      ></iframe>
    </div>
    {#if linkPopover}
      {@const popover = linkPopover}
      {@const vw = typeof window !== 'undefined' ? window.innerWidth : 1024}
      {@const vh = typeof window !== 'undefined' ? window.innerHeight : 768}
      <div
        role="dialog"
        data-testid="epub-link-popover"
        aria-label={popover.kind === 'external'
          ? t('reader.linkOpenExternal')
          : t('reader.footnoteBack')}
        class="fixed z-50 w-80 max-w-[calc(100vw-2rem)] rounded-xl border border-(--color-border) bg-(--color-surface) p-4 shadow-xl"
        style="left: {Math.max(16, Math.min(popover.x, vw - 336))}px; top: {Math.max(
          16,
          Math.min(popover.y + 12, vh - 220),
        )}px;"
      >
        {#if popover.kind === 'internal'}
          <p
            class="max-h-48 overflow-y-auto text-sm leading-relaxed text-(--color-text)"
            class:opacity-60={popover.loading}
          >
            {popover.text}
          </p>
          <div class="mt-3 flex flex-wrap items-center gap-2">
            <button
              type="button"
              class="cursor-pointer rounded-full bg-(--color-accent-blue) px-3 py-1.5 text-xs font-medium text-(--color-accent-on) hover:opacity-90"
              onclick={() =>
                navigateToLinkTarget(
                  popover.targetSpineIndex,
                  popover.fragment,
                  popover.isFootnote ? 'footnote' : 'link',
                )}
            >
              {popover.isFootnote ? t('reader.footnoteGoTo') : t('reader.linkGoToSection')}
            </button>
            <button
              type="button"
              class="cursor-pointer rounded-full border border-(--color-border) bg-transparent px-3 py-1.5 text-xs font-medium text-(--color-text) hover:bg-(--color-border)/20"
              onclick={() => closeLinkPopover(true)}
            >
              {popover.isFootnote ? t('reader.footnoteBack') : t('reader.linkClose')}
            </button>
          </div>
        {:else}
          <p class="break-all text-xs leading-relaxed text-(--color-text-muted)">
            {popover.url}
          </p>
          <div class="mt-3 flex flex-wrap items-center gap-2">
            <button
              type="button"
              class="cursor-pointer rounded-full bg-(--color-accent-blue) px-3 py-1.5 text-xs font-medium text-(--color-accent-on) hover:opacity-90"
              onclick={() => void openExternalLink(popover.url)}
            >
              {t('reader.linkOpenExternal')}
            </button>
            <button
              type="button"
              class="cursor-pointer rounded-full border border-(--color-border) bg-transparent px-3 py-1.5 text-xs font-medium text-(--color-text) hover:bg-(--color-border)/20"
              onclick={() => closeLinkPopover(false)}
            >
              {t('reader.linkClose')}
            </button>
          </div>
        {/if}
      </div>
    {/if}
    {#if imageViewer}
      <EpubImageViewer
        src={imageViewer.src}
        alt={imageViewer.alt}
        onClose={() => (imageViewer = null)}
        {t}
      />
    {/if}
    <ReaderJumpBackPill
      target={jumpHistory.current}
      {isFullscreen}
      {chromeVisible}
      onJumpBack={() => void jumpBack()}
      onDismiss={() => jumpHistory.clear()}
      {t}
    />
  {/if}
</div>
