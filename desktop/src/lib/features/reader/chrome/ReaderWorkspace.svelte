<script lang="ts">
  import { connectionStatus } from '$lib/stores/connectionStatus.svelte';
  import { tick, untrack } from 'svelte';
  import type PdfViewerType from '../viewer-pdf/PdfViewer.svelte';
  import type EpubNativeViewerType from '../viewer-epub/EpubNativeViewer.svelte';
  import type CbzViewerType from '../viewer-cbz/CbzViewer.svelte';
  import type { CbzComicInfo } from '$lib/shared/api/cbzApi';
  import {
    DEFAULT_CBZ_PREFS,
    loadCbzPrefs,
    saveCbzPrefs,
    type CbzBookPrefs,
  } from '../viewer-cbz/cbzPrefs';
  import { findNextVolumeInSeries } from '../viewer-cbz/cbzSeries';
  import SearchPanel from '../panels/SearchPanel.svelte';
  import { createEpubLiveSearch } from '../viewer-epub/search/useEpubLiveSearch.svelte';
  import type { BookSearchHit } from '../viewer-epub/search/epubBookSearch';
  import SelectionToolbar from '../highlight/SelectionToolbar.svelte';
  import ReaderTextSettings from './ReaderTextSettings.svelte';
  import ReaderTocPanel from './ReaderTocPanel.svelte';
  import type { TocEntry } from './ReaderTocPanel.svelte';
  import ReaderTopBar from './ReaderTopBar.svelte';
  import ReaderBottomBar from './ReaderBottomBar.svelte';
  import ReaderFullscreenAffordances from './ReaderFullscreenAffordances.svelte';
  import ReaderSelectionDebugOverlay from './ReaderSelectionDebugOverlay.svelte';
  import ReaderDiagnosticPanel from './ReaderDiagnosticPanel.svelte';
  import { emptyReaderDiagnostics, type ReaderDiagnostics } from './readerDiagnostics';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { ReaderSettings, SearchBookTextResponse } from '$lib/shared/types';
  import type { LibraryBookDto } from '$lib/shared/types/library';
  import type { TranslationPreferencesDto } from '$lib/shared/types/settings';
  import type { HighlightActionKind, HighlightActionOpts } from '$lib/shared/types/book';
  import { debugState as defaultDebugState } from '$lib/shared/debug/debugState.svelte';
  import type { ViewerPort } from '$lib/shared/ports/ViewerPort';
  import type { LibraryPort } from '$lib/shared/ports/LibraryPort';
  import type { TranslationPort, TranslationOutcome } from '$lib/shared/ports/TranslationPort';
  import type {
    DefinitionResult,
    DictionaryLookupPort,
  } from '$lib/shared/ports/DictionaryLookupPort';
  import { TauriViewerAdapter } from '$lib/shared/ports/adapters/tauri/TauriViewerAdapter';
  import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
  import { TauriTranslationAdapter } from '$lib/shared/ports/adapters/tauri/TauriTranslationAdapter';
  import { TauriDictionaryLookupAdapter } from '$lib/shared/ports/adapters/tauri/TauriDictionaryLookupAdapter';
  import { resolveTranslationSourceWithDetection } from '$lib/shared/services/translation/translationLanguageResolution';
  import { resolveDefinitionLanguage } from '$lib/shared/services/translation/definitionLanguage';
  import { translationFailureOutcome } from '$lib/shared/services/translation/translationOutcome';
  import { settleDefinition, settleTranslation } from '../highlight/lookupOffline';
  import { normalizeLanguageTag } from '$lib/shared/services/translation/translationLanguages';
  import { settingsState } from '$lib/shared/stores/SettingsDomainState.svelte';
  import HighlightContextMenu from '../highlight/HighlightContextMenu.svelte';
  import TagPopover from '../highlight/TagPopover.svelte';
  import NoteEditorModal from '../highlight/NoteEditorModal.svelte';
  import QuoteCardModal from '../quote/QuoteCardModal.svelte';
  import HighlightExportModal from '$lib/features/highlights/components/HighlightExportModal.svelte';
  import {
    localizedColorLabel,
    type ExportableBookHighlights,
  } from '$lib/features/highlights/exportHighlights';
  import { isQuoteTooLong, normalizeQuote } from '../quote/quoteCardLayout';
  import { getReaderError as defaultGetReaderError } from '$lib/stores/readerErrorState.svelte';
  import { readerState } from '$lib/shared/stores/ReaderDomainState.svelte';
  import { authState } from '$lib/shared/stores/AuthState.svelte';
  import { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';
  import { createSpineResolver } from './useSpineResolver.svelte';
  import { createHighlights } from './useHighlights.svelte';
  import { readerTourSignals } from '$lib/features/tours/readerTourSignals.svelte';
  import { createImmersiveChrome } from './useImmersiveChrome.svelte';
  import { createReaderShortcuts } from './useReaderShortcuts.svelte';
  import { createReaderZoom } from './useReaderZoom.svelte';
  import { registerZoomStepResolver } from '../viewer-epub/epubZoomWheel';
  import { createHighlightMenu } from '../highlight/useHighlightMenu.svelte';
  import { createBookmarksPanel } from './useBookmarksPanel.svelte';
  import { createReaderNavigation } from './useReaderNavigation.svelte';
  import BookmarkSidebar from './BookmarkSidebar.svelte';
  import PageBookmarkRibbon from './PageBookmarkRibbon.svelte';
  import { getReaderStageTheme } from './readerStageTheme';
  import { createBookmarkHere } from './useBookmarkHere.svelte';
  import { createViewerSelection, type ViewerSelection } from '../viewer-shared/Viewer';
  import { getFormatCapabilities } from '$lib/shared/books/bookFormat';
  import { isAudiobookBook } from '$lib/shared/books/audiobookFormat';
  import {
    getWebArticleSourceDomain,
    getWebArticleSourceUrl,
    openOriginalSourceUrl,
  } from '$lib/shared/books/webArticleMeta';
  import type { SelectionData } from '../highlight/SelectionToolbar.svelte';
  import {
    closeMenu,
    openMenu as nextOpenMenu,
    type OpenMenu,
    type OpenMenuReason,
  } from './openMenu';
  import { FLOATING_MENU_SELECTOR } from './floatingMenu';
  import { dictionaryState } from '$lib/shared/stores/DictionaryState.svelte';
  import { logger } from '$lib/shared/logger/Logger';
  import { saveLastChapter } from '$lib/shared/stores/lastChapterStore';
  import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
  import {
    buildEvidence,
    captureFromSelection,
    type DictionaryActions,
    type DictionaryCaptureFeedback,
  } from '$lib/shared/dictionary/captureFromSelection';
  import { hasEditableContext } from '../viewer-epub/keyboardNav';
  import { createReadAloud } from '../tts/useReadAloud.svelte';
  import ReadAloudBar from '../tts/ReadAloudBar.svelte';
  import VoicePickerModal from '../tts/VoicePickerModal.svelte';

  type ActiveBook = LibraryBookDto & { filePath: string };
  type Props = {
    activeReadingBook?: ActiveBook | null;
    readerSettings?: ReaderSettings;
    onReaderSettingsChange?: (settings: ReaderSettings) => void;
    percentage?: number;
    searchResponse?: SearchBookTextResponse | null;
    searchTargetLocator?: string | null;
    isSearching?: boolean;
    searchUnavailableReason?: string | null;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    onBackToHome: () => void;
    onPdfPageChange?: (page: number, total: number) => void;
    onPdfSessionProgress?: (event: {
      startedAt: string;
      endedAt?: string;
      durationSeconds: number;
      startPercentage?: number;
      endPercentage?: number;
    }) => void;
    onEpubLocationChange?: (cfi: string, pct: number) => void;
    onReaderLocationContext?: (ctx: unknown) => void;
    onSearch?: (query: string, page: number) => void;
    onSearchJump?: (target: unknown) => void;
    debugState?: typeof defaultDebugState;
    /**
     * Opt-in live diagnostic readout. Off by default and read-only; see
     * `ReaderDiagnosticPanel`. Passed as a prop so the surface has exactly one
     * entry point and cannot be switched on by anything the reader renders.
     */
    showDiagnostics?: boolean;
    getReaderError?: typeof defaultGetReaderError;
    getUserId?: () => string | null;
    outboxDao?: SyncOutboxDao;
    viewerPort?: ViewerPort;
    dictionaryActions?: DictionaryActions;
    libraryPort?: LibraryPort;
    translationPort?: TranslationPort;
    dictionaryLookupPort?: DictionaryLookupPort;
    linkedAudiobook?: { id: string; title: string } | null;
    onSwitchToAudiobook?: (audiobookId: string) => void;
    onRedirectToAudiobook?: (audiobookId: string) => void;
    libraryBooks?: LibraryBookDto[];
    onOpenBook?: (book: LibraryBookDto) => void;
  };

  let {
    activeReadingBook = null,
    readerSettings = undefined,
    onReaderSettingsChange = undefined,
    percentage = 0,
    searchResponse = null,
    searchTargetLocator = null,
    isSearching = false,
    searchUnavailableReason = null,
    t,
    onBackToHome,
    onPdfPageChange,
    onPdfSessionProgress,
    onEpubLocationChange,
    onReaderLocationContext,
    onSearch,
    onSearchJump,
    debugState: debugStateProp = undefined,
    showDiagnostics = false,
    getReaderError: getReaderErrorProp = undefined,
    getUserId: getUserIdProp = undefined,
    outboxDao: outboxDaoProp = undefined,
    viewerPort: viewerPortProp = undefined,
    dictionaryActions: dictionaryActionsProp = undefined,
    libraryPort: libraryPortProp = undefined,
    translationPort: translationPortProp = undefined,
    dictionaryLookupPort: dictionaryLookupPortProp = undefined,
    linkedAudiobook = null,
    onSwitchToAudiobook = undefined,
    onRedirectToAudiobook = undefined,
    libraryBooks = [],
    onOpenBook = undefined,
  }: Props = $props();

  const isActiveBookAudiobook = $derived(isAudiobookBook(activeReadingBook));
  $effect(() => {
    if (activeReadingBook && isActiveBookAudiobook && onRedirectToAudiobook) {
      onRedirectToAudiobook(activeReadingBook.id);
    }
  });

  // svelte-ignore state_referenced_locally
  const dbg = debugStateProp ?? defaultDebugState;
  // svelte-ignore state_referenced_locally
  const getReaderErrorFn = getReaderErrorProp ?? defaultGetReaderError;
  // svelte-ignore state_referenced_locally
  const getUserIdFn = getUserIdProp ?? (() => authState.userId);
  // svelte-ignore state_referenced_locally
  const outboxDao = outboxDaoProp ?? new SyncOutboxDao();
  // svelte-ignore state_referenced_locally
  const viewerPort = viewerPortProp ?? new TauriViewerAdapter();
  // The store is the reader's write surface (Decision 5): it is the only path
  // that enqueues the outbox row, so capture never routes through `ViewerPort`.
  // svelte-ignore state_referenced_locally
  const dictionaryActions = dictionaryActionsProp ?? dictionaryState;
  // svelte-ignore state_referenced_locally
  const libraryPort = libraryPortProp ?? new TauriLibraryAdapter();
  // Translation is transport-only: no cache, no history (see TranslationPort).
  // svelte-ignore state_referenced_locally
  const translationPort = translationPortProp ?? new TauriTranslationAdapter();
  // The definition cascade and its per-account cache live in Rust; this port is
  // transport-only and holds no state (see DictionaryLookupPort).
  // svelte-ignore state_referenced_locally
  const dictionaryLookupPort = dictionaryLookupPortProp ?? new TauriDictionaryLookupAdapter();

  let pdfRef: PdfViewerType | null = $state(null);
  let epubRef: EpubNativeViewerType | null = $state(null);
  let cbzRef: CbzViewerType | null = $state(null);

  let cbzPrefs = $state<CbzBookPrefs>({ ...DEFAULT_CBZ_PREFS });
  let cbzComicInfo = $state<CbzComicInfo | null>(null);
  $effect(() => {
    const bookId = activeReadingBook?.id;
    cbzComicInfo = null;
    if (bookId && viewer.kind === 'cbz') {
      cbzPrefs = loadCbzPrefs(bookId);
    }
  });

  function handleCbzPrefsChange(next: CbzBookPrefs): void {
    cbzPrefs = next;
    const bookId = activeReadingBook?.id;
    if (bookId) saveCbzPrefs(bookId, next);
  }

  function handleCbzPrefsAutoDetected(partial: Partial<CbzBookPrefs>): void {
    cbzPrefs = { ...cbzPrefs, ...partial };
  }

  type PdfViewerModule = typeof import('../viewer-pdf/PdfViewer.svelte');
  type EpubViewerModule = typeof import('../viewer-epub/EpubNativeViewer.svelte');
  type CbzViewerModule = typeof import('../viewer-cbz/CbzViewer.svelte');
  let pdfViewerPromise: Promise<PdfViewerModule> | null = null;
  let epubViewerPromise: Promise<EpubViewerModule> | null = null;
  let cbzViewerPromise: Promise<CbzViewerModule> | null = null;
  const loadPdfViewer = (): Promise<PdfViewerModule> =>
    (pdfViewerPromise ??= import('../viewer-pdf/PdfViewer.svelte'));
  const loadEpubViewer = (): Promise<EpubViewerModule> =>
    (epubViewerPromise ??= import('../viewer-epub/EpubNativeViewer.svelte'));
  const loadCbzViewer = (): Promise<CbzViewerModule> =>
    (cbzViewerPromise ??= import('../viewer-cbz/CbzViewer.svelte'));

  const viewer = $derived(
    createViewerSelection(
      () => ({ pdf: pdfRef, epub: epubRef, cbz: cbzRef }),
      () => activeReadingBook,
    ),
  );

  const nextComicVolume = $derived(
    viewer.kind === 'cbz' && activeReadingBook
      ? findNextVolumeInSeries(activeReadingBook, libraryBooks, cbzComicInfo)
      : null,
  );

  const spineResolver = createSpineResolver();
  const highlightsState = createHighlights({
    getBook: () => activeReadingBook,
    spine: spineResolver,
    outbox: outboxDao,
    viewerPort,
    getUserId: getUserIdFn,
    getDebugState: () => dbg,
  });
  const highlightMenuState = createHighlightMenu({
    highlights: highlightsState,
    viewerPort,
    // The workspace owns the single "which menu is open" state. The highlight
    // menu only REPORTS intent; this is where that intent becomes the state
    // change that closes the selection toolbar in the same step. Both callbacks
    // are set below, because `showToolbar`/`openMenuState` are declared after
    // this composable.
    onIntentOpen: () => raiseMenu('highlight'),
    onIntentClose: () => dismissToolbar('highlight-menu-closed'),
    onDeleted: (undo) =>
      pushToast('info', t('highlight.deleted'), { label: t('highlight.undo'), run: undo }),
  });
  const bookmarksPanel = createBookmarksPanel({ outboxDao, viewerPort });

  const zoom = createReaderZoom({
    getViewer: () => viewer,
    onSettingsChange: (updated) => onReaderSettingsChange?.(updated),
  });
  // libraryPort used for file I/O via viewerPort/pdfStreaming — keep reference to satisfy 2nd dep requirement
  void libraryPort;
  let localReaderSettings = $derived(zoom.localReaderSettings);
  let epubStageTheme = $derived(getReaderStageTheme(localReaderSettings?.themeMode));
  $effect(() => {
    return () => {
      zoom.cleanup();
    };
  });
  $effect(() => {
    if (readerSettings) zoom.syncFromProps(readerSettings);
  });
  function handleTextSettingsChange(updated: ReaderSettings): void {
    zoom.handleTextSettingsChange(updated);
  }

  const nav = createReaderNavigation({
    getViewer: () => viewer,
    onPdfPageChange: (page, total) => onPdfPageChange?.(page, total),
    onEpubLocationChange: (cfi, pct) => onEpubLocationChange?.(cfi, pct),
  });

  const readAloud = createReadAloud({
    getBookId: () => activeReadingBook?.id ?? null,
    getBookLanguage: () => activeReadingBook?.language ?? null,
    getUiLocale: () => settingsState.locale ?? 'es',
    isSupportedFormat: () => viewer.kind === 'epub' || viewer.kind === 'pdf',
    getFormat: () => viewer.kind,
    extractChapterSentences: () => {
      if (viewer.kind === 'pdf') {
        return pdfRef?.extractTtsPageSentences?.() ?? { sentences: [], firstVisibleIndex: 0 };
      }
      return epubRef?.extractTtsChapterSentences?.() ?? { sentences: [], firstVisibleIndex: 0 };
    },
    highlightSentence: (sentence) => {
      if (viewer.kind === 'pdf') {
        pdfRef?.highlightTtsSentence?.(sentence);
      } else {
        epubRef?.highlightTtsSentence?.(sentence);
      }
    },
    clearHighlight: () => {
      pdfRef?.clearTtsHighlight?.();
      epubRef?.clearTtsHighlight?.();
    },
    advanceToNextChapter: async () => {
      if (viewer.kind === 'pdf') {
        return (await pdfRef?.advanceTtsPage?.()) ?? false;
      }
      return (await epubRef?.advanceTtsChapter?.()) ?? false;
    },
    goToPreviousChapter: async () => {
      if (viewer.kind === 'pdf') {
        return (await pdfRef?.retreatTtsPage?.()) ?? false;
      }
      return (await epubRef?.retreatTtsChapter?.()) ?? false;
    },
    onNotify: (kind, message) => pushToast(kind, message),
  });

  // Search results and bookmarks both send the viewer to a locator; the latest
  // request wins.
  let jumpTarget = $state<string | null>(null);
  $effect(() => {
    jumpTarget = searchTargetLocator;
  });
  const bookmarkHere = createBookmarkHere({
    panel: bookmarksPanel,
    getBookId: () => activeReadingBook?.id ?? null,
    getFormat: () => (activeReadingBook ? viewer.kind : null),
    // A page turn inside an EPUB chapter does not always change the emitted
    // CFI, but it always changes the page number.
    getLocationKey: () =>
      getFormatCapabilities(viewer.kind)?.positionScheme === 'page'
        ? nav.currentPdfPage
        : `${readerState.cfiLocation}|${nav.currentEpubChapter}|${nav.headerCurrentPage}`,
    getPdfPage: () => nav.currentPdfPage,
    getEpub: () => epubRef,
    getEpubChapterNumber: () => nav.currentEpubChapter + 1,
    getChapterTitle: () => nav.currentChapterTitle,
    getBookPercent: () =>
      getFormatCapabilities(viewer.kind)?.positionScheme === 'page'
        ? nav.totalPdfPages > 0
          ? (nav.currentPdfPage / nav.totalPdfPages) * 100
          : 0
        : readerState.percentage,
    getEpubFallbackCfi: () => readerState.cfiLocation,
    getReaderLocatorJson: () => readerState.locatorJson,
    navigatePdf: (page) => void pdfRef?.navigateToPage(page),
    navigateCbz: (page) => void cbzRef?.navigateToPage(page),
    navigateEpub: (cfi) => {
      jumpTarget = null;
      void tick().then(() => (jumpTarget = cfi));
    },
    navigateChapter: (index) => epubRef?.goToChapter(index),
  });

  let selectedText = $state('');
  let selectionBounds = $state<{ left: number; top: number; right: number; bottom: number } | null>(
    null,
  );
  let selectionContainer = $state<{
    left: number;
    top: number;
    width: number;
    height: number;
  } | null>(null);
  /**
   * THE single source of truth for "which floating menu is open".
   *
   * The reader has exactly two menu surfaces — `SelectionToolbar` and
   * `HighlightContextMenu` — and they must never be on screen together. They used
   * to be owned separately (this component's `showToolbar` and
   * `highlightMenuState.highlightMenu.open`), and the reported defect was that
   * separation failing: a selection that CONTAINS a highlight raised both, and
   * then each closed the other. Now `openMenuState` names the one menu that is
   * shown; `showToolbar` is derived from it, so a second open menu is not a
   * representable state. The transitions live in `./openMenu` (pure, unit
   * tested); this component is the only writer.
   */
  let openMenuState = $state<OpenMenu>('none');
  let showToolbar = $derived(openMenuState === 'selection');
  let lastSelectionData = $state<SelectionData | null>(null);

  /**
   * Raise a menu, closing the other in the SAME step (ADR: one menu at a time).
   *
   * `nextOpenMenu` is total: whichever menu was open is not open in the result,
   * so the invariant does not depend on the other component reacting in time.
   * The highlight menu's own visibility is pushed from `openMenuState` (see the
   * `$effect` below), so setting the state here is all that is needed.
   */
  function raiseMenu(kind: 'selection' | 'highlight'): void {
    openMenuState = nextOpenMenu(openMenuState, kind);
  }

  // The highlight menu is a pure function of the single state: when the state
  // stops being 'highlight' the menu hides, including its sub-popovers. This is
  // what makes the two menus mutually exclusive rather than merely cooperative.
  $effect(() => {
    highlightMenuState.setOpen(openMenuState === 'highlight');
  });

  // highlights triggers
  $effect(() => {
    return () => {
      highlightsState.cleanup();
      highlightMenuState.cleanup();
      bookmarksPanel.cleanup();
      nav.cleanup();
      readAloud.cleanup();
    };
  });
  $effect(() => {
    void activeReadingBook?.id;
    untrack(() => {
      if (readAloud.active) readAloud.stopAndClose();
    });
  });
  $effect(() => {
    if (activeReadingBook) highlightsState.reloadHighlights();
    else {
      highlightsState.cleanup();
      highlightsState.persistedHighlights = [];
    }
  });
  $effect(() => {
    const v = readerState.highlightsVersion;
    if (v > 0 && activeReadingBook) highlightsState.reloadHighlights();
  });
  // Bookmarks follow the BOOK, not the panel (ADR-005): the count is in the
  // bottom bar and must be right before the panel is ever opened. The
  // supersede guard for concurrent loads lives in `bookmarksState`.
  $effect(() => {
    const bookId = activeReadingBook?.id ?? null;
    if (!bookId) return;
    void bookmarksPanel.bookmarksState.loadBookmarks(bookId);
  });
  $effect(() => {
    const handler = (e: Event): void => {
      const detail = (e as CustomEvent).detail as { bookId?: string } | undefined;
      const evBookId = detail?.bookId;
      if (!activeReadingBook) return;
      if (evBookId && evBookId !== activeReadingBook.id) return;
      highlightsState.reloadHighlights();
    };
    window.addEventListener('highlights:changed', handler as EventListener);
    return () => window.removeEventListener('highlights:changed', handler as EventListener);
  });

  // debug initialLocation (gate by dbg.enabled)
  let lastRWInitialLocationLog = $state<string | null>(null);
  let lastRWInitialChapterIdx: number | null = $state(null);
  let lastRWInitialBookId: string | null = $state(null);
  $effect(() => {
    const loc = readerState.cfiLocation;
    const bookId = activeReadingBook?.id ?? null;
    if (!loc || !loc.startsWith('epubcfi(')) {
      if (bookId && loc !== untrack(() => lastRWInitialLocationLog)) {
        lastRWInitialLocationLog = loc;
        lastRWInitialBookId = bookId;
      }
      return;
    }
    if (loc === untrack(() => lastRWInitialLocationLog)) return;
    const spineMatch = /epubcfi\(\/6\/(\d+)!/.exec(loc);
    const chapterIdx = spineMatch ? Number.parseInt(spineMatch[1], 10) - 1 : null;
    const prevChapter = untrack(() => lastRWInitialChapterIdx);
    const prevBook = untrack(() => lastRWInitialBookId);
    if (chapterIdx !== null && chapterIdx === prevChapter && bookId === prevBook) {
      lastRWInitialLocationLog = loc;
      return;
    }
    lastRWInitialLocationLog = loc;
    lastRWInitialChapterIdx = chapterIdx;
    lastRWInitialBookId = bookId;
  });

  // Home's Continue Reading hero names the chapter a book was left on; this is
  // the only place that knows it, so it is recorded as it changes.
  $effect(() => {
    const bookId = activeReadingBook?.id;
    const chapter = nav.currentChapterTitle;
    if (bookId && chapter) saveLastChapter(bookId, chapter);
  });

  let searchPanelOpen = $state(false);
  // EPUB search runs here, over the chapters, not through the text index the
  // PDF flow fills: nothing ever indexes an EPUB's text.
  const epubSearch = createEpubLiveSearch({
    getSource: () => epubRef?.getSearchSource?.() ?? null,
    onActivate: (hit: BookSearchHit) => {
      const cfi = hit.cfi ?? `epubcfi(/6/${hit.spineIndex + 1}!)`;
      jumpTarget = null;
      void tick().then(() => (jumpTarget = cfi));
    },
  });
  const epubSearchHighlight = $derived(
    searchPanelOpen && viewer.kind === 'epub' && epubSearch.results.length > 0
      ? { query: epubSearch.searchedQuery, active: epubSearch.activeHit }
      : null,
  );
  $effect(() => {
    void activeReadingBook?.id;
    untrack(() => epubSearch.reset());
  });
  let showTextSettings = $state(false);
  let workspaceRoot: HTMLElement | null = $state(null);
  let panelOpen = $derived(
    showTextSettings || nav.showTocPanel || bookmarksPanel.showBookmarks || searchPanelOpen,
  );

  const chrome = createImmersiveChrome({ getPanelOpen: () => panelOpen });
  // Ctrl+F / ⌘F opens the in-book search. Kept separate from the chrome hook
  // because it is reader-scoped and reads its binding from the shared registry.
  const readerShortcuts = createReaderShortcuts({ onToggleSearch: () => toggleSearch() });
  let isFullscreen = $derived(chrome.isFullscreen);
  let edgeNavVisible = $derived(chrome.edgeNavVisible);
  function handleWorkspaceMouseLeave(): void {
    chrome.handleWorkspaceMouseLeave();
  }
  // U3: parent-chrome clicks never reach the iframe document, so its
  // selection (and menu) would survive them. Collapse from the parent; the
  // toolbar owns its own clicks and the iframe its own flow.
  //
  // U2: the ORDER matters. Collapsing the frame's selection fires its
  // `selectionchange`, which posts a delayed clear — but delivered
  // asynchronously, so it can land after a *later* selection has raised the
  // toolbar again and close a menu that should be open. `clearIframeSelection`
  // is what produces that post; dismissing first and clearing after means the
  // clear belongs to a selection that no longer has a menu. Verified against
  // the live app: clicking away with the selection collapsed and the selection
  // still present both end with the toolbar gone and the frame's selection
  // empty.
  function handleWorkspacePointerDown(e: PointerEvent): void {
    if (viewer.kind !== 'epub') return;
    const target = e.target as Element | null;
    // A press INSIDE a floating menu is not a press OUTSIDE it: the click that is
    // already on its way has to reach the button it was aimed at. Measured with
    // the highlight menu left out of this guard — the `pointerdown` dismissed it,
    // the menu was gone by the `pointerup`, and the `click` landed on the
    // backdrop behind it, so every one of its actions did nothing. See
    // `./floatingMenu` for the trace and for which surfaces carry the marker.
    if (target?.closest?.(FLOATING_MENU_SELECTOR)) return;
    dismissToolbar('workspace-pointerdown');
    // typeof-guard: bind:this may hold a viewer without this export (mocks,
    // torn-down chapters).
    if (typeof epubRef?.clearIframeSelection === 'function') {
      epubRef.clearIframeSelection();
    }
  }
  function toggleFullscreen(): void {
    chrome.toggleFullscreen();
    syncDebugReaderInfo();
  }
  // No dependencies, so this runs only when the reader unmounts: going back
  // to the library from fullscreen used to leave the title bar hidden and,
  // now that the window follows, would leave the whole app fullscreen.
  $effect(() => () => chrome.exitFullscreen());
  $effect(() => {
    void chrome.isFullscreen;
    void panelOpen;
    void chrome.hoverTop;
    void chrome.hoverBottom;
    chrome.resetIdleTimer();
    chrome.updateEdgeNav(chrome.mouseX);
  });
  $effect(() => {
    const root = workspaceRoot;
    if (!root) return;
    root.addEventListener('mousemove', chrome.handleWorkspaceMouseMove);
    window.addEventListener('pointerdown', handleWorkspacePointerDown, { capture: true });
    window.addEventListener('wheel', zoom.handleGlobalWheel as EventListener, {
      capture: true,
      passive: false,
    });
    // The chapter is an iframe, and a wheel gesture dispatched inside it never
    // reaches the window listener above — which is why Ctrl+wheel over the book
    // did nothing while Ctrl+`+`/`-` worked. Publish the step for the frame to
    // call. It is `adjustZoom` itself, the same function the keys and the menu
    // use, so the step size, the clamp and the persistence stay in ONE place.
    const unregisterZoomStep = registerZoomStepResolver(() => zoom.adjustZoom);
    window.addEventListener('keydown', chrome.handleGlobalKeydown as EventListener);
    window.addEventListener('keydown', zoom.handleGlobalKeydown as EventListener);
    window.addEventListener('keydown', readerShortcuts.handleGlobalKeydown as EventListener);
    const handleReadAloudKeydown = (ev: KeyboardEvent): void => {
      if (hasEditableContext(ev.target as Element | null)) return;
      if (ev.altKey && !ev.ctrlKey && !ev.metaKey && !ev.shiftKey && ev.key.toLowerCase() === 'r') {
        ev.preventDefault();
        readAloud.toggleReadAloud();
        return;
      }
      if (!readAloud.active || readAloud.showVoicePicker) return;
      if (ev.key === ' ' && !ev.ctrlKey && !ev.metaKey && !ev.altKey) {
        ev.preventDefault();
        readAloud.togglePlayPause();
        return;
      }
      if (ev.altKey && !ev.ctrlKey && !ev.metaKey && ev.key === 'ArrowLeft') {
        ev.preventDefault();
        void readAloud.prevSentence();
        return;
      }
      if (ev.altKey && !ev.ctrlKey && !ev.metaKey && ev.key === 'ArrowRight') {
        ev.preventDefault();
        void readAloud.nextSentence();
        return;
      }
      if (ev.key === 'Escape' && !ev.ctrlKey && !ev.metaKey && !ev.altKey) {
        ev.preventDefault();
        readAloud.stopAndClose();
      }
    };
    window.addEventListener('keydown', handleReadAloudKeydown as EventListener);
    return () => {
      root.removeEventListener('mousemove', chrome.handleWorkspaceMouseMove);
      unregisterZoomStep();
      window.removeEventListener('pointerdown', handleWorkspacePointerDown, {
        capture: true,
      } as AddEventListenerOptions);
      window.removeEventListener(
        'wheel',
        zoom.handleGlobalWheel as EventListener,
        { capture: true } as AddEventListenerOptions,
      );
      window.removeEventListener('keydown', chrome.handleGlobalKeydown as EventListener);
      window.removeEventListener('keydown', zoom.handleGlobalKeydown as EventListener);
      window.removeEventListener('keydown', readerShortcuts.handleGlobalKeydown as EventListener);
      window.removeEventListener('keydown', handleReadAloudKeydown as EventListener);
      chrome.cleanup();
      zoom.cleanup();
    };
  });

  function syncDebugReaderInfo(): void {
    if (dbg.enabled) {
      dbg.readerInfo = {
        format: viewer.kind ?? null,
        isTocOpen: nav.showTocPanel,
        isSearchOpen: searchPanelOpen,
        isFullscreen,
        pageInfo: `${bookProgress}%`,
        scale: 0,
      };
    }
  }
  function toggleTocPanel(): void {
    nav.toggleTocPanel();
    syncDebugReaderInfo();
  }
  function toggleTextSettings(): void {
    showTextSettings = !showTextSettings;
    syncDebugReaderInfo();
  }
  function toggleBookmarks(): void {
    bookmarksPanel.toggleBookmarks();
    syncDebugReaderInfo();
  }

  const bookProgress = $derived(nav.hasEpubProgress ? nav.bookProgress : Math.round(percentage));
  // The TOC marks where the reader IS, not the entry last clicked: an EPUB
  // knows its chapter from the location. A PDF outline has no reliable page
  // mapping (see `currentChapterTitle`), so it keeps the last jump.
  const currentTocId = $derived(
    getFormatCapabilities(viewer.kind)?.knowsCurrentChapter
      ? (nav.tocEntries[nav.currentEpubChapter]?.id ?? nav.tocNavigate?.id)
      : nav.tocNavigate?.id,
  );
  // ── Opt-in diagnostics ──────────────────────────────────────────────────
  // The panel is fed by polling the viewer's own read-only snapshot rather
  // than by mirroring the numbers into `$state` here. Two reasons:
  //   1. `pageBox`/`pageCount` and the pending-restore flags are plain layout
  //      state inside the viewer's composables — they are not reactive and
  //      cannot be subscribed to from here. Polling is the only honest read.
  //   2. A mirror would be a second copy that can disagree with the reader.
  // The poll only runs while the panel is on, so the cost is zero by default
  // — which is what "invisible, not a product surface" has to mean in practice.
  let liveDiagnostics = $state<ReaderDiagnostics>(emptyReaderDiagnostics());
  const diagnosticsEnabled = $derived(showDiagnostics && viewer.kind === 'epub');
  $effect(() => {
    if (!diagnosticsEnabled) return;
    const read = (): void => {
      const snapshot = epubRef?.getDiagnostics?.();
      if (snapshot) liveDiagnostics = snapshot;
    };
    read();
    const timer = setInterval(read, 250);
    return () => clearInterval(timer);
  });
  const headerCurrentPage = $derived(nav.headerCurrentPage);
  const headerTotalPages = $derived(nav.headerTotalPages);

  $effect(() => {
    readerTourSignals.contentReady = headerTotalPages > 0 && !getReaderErrorFn();
  });
  $effect(() => () => readerTourSignals.reset());
  // The fullscreen `%` reads the viewer scale (PDF) or viewer zoom (EPUB),
  // never `epub.fontSize` for a PDF. `getScaleOrZoom` subscribes to the
  // viewer's own state, so wheel/keys/dropdown all flow into this readout.
  const headerZoomPercent = $derived(viewer.getScaleOrZoom());

  async function handleHeaderGoToPage(page: number): Promise<boolean> {
    // U2: navigation invalidates the selection anchor — never carry the menu
    // into the next chapter.
    dismissToolbar('header-goto-page');
    readAloud.onManualNavigation();
    return nav.handleHeaderGoToPage(page);
  }
  function goPrevPage(): void {
    dismissToolbar('prev-page');
    readAloud.onManualNavigation();
    nav.goPrev();
  }
  function goNextPage(): void {
    dismissToolbar('next-page');
    readAloud.onManualNavigation();
    nav.goNext();
  }
  // U4: lateral tercile paging as fallback when chevrons rest faded.
  // Selection and links win; plain margin clicks turn pages.
  function handleIframeTercileClick(x: number, isLink: boolean): void {
    if (!isFullscreen) return;
    if (isLink) return;
    if (showToolbar || selectedText) return;
    const w = typeof window !== 'undefined' ? window.innerWidth : 9999;
    if (x < w / 3) goPrevPage();
    else if (x > (2 * w) / 3) goNextPage();
  }
  function handleTocNavigate(entry: TocEntry): void {
    dismissToolbar('toc-navigate');
    readAloud.onManualNavigation();
    nav.handleTocNavigate(entry);
  }

  async function handleShareText(explicitText?: string): Promise<void> {
    const text = explicitText ?? selectedText;
    if (!text) return;
    if (navigator.share) {
      try {
        await navigator.share({ text });
        return;
      } catch {}
    }
    try {
      await navigator.clipboard.writeText(text);
      pushToast('success', t('reader.copiedToClipboard'));
    } catch {}
  }

  function handleViewerSelection(event: ViewerSelection): void {
    selectedText = event.text;
    selectionBounds = {
      left: event.bounds.left,
      top: event.bounds.top,
      right: event.bounds.right,
      bottom: event.bounds.bottom,
    };
    selectionContainer = {
      left: event.container.left,
      top: event.container.top,
      width: event.container.width,
      height: event.container.height,
    };
    lastSelectionData = {
      text: event.text,
      bounds: event.bounds,
      rects: event.rects,
      pageNumber: event.pageNumber,
      cfi: event.cfi ?? null,
      // EPUB evidence crosses the iframe -> bridge -> workspace boundary here
      // (REQ-DRE-005); both stay null for PDF and for a selection with no block
      // ancestor.
      quote: event.quote ?? null,
      chapterTitle: event.chapterTitle ?? null,
    };
    // A selection is a request for the selection toolbar, and the single state
    // closes the highlight menu in the same step. A highlight whose own click
    // raised the highlight menu is on the other branch (the frame suppresses the
    // selection post for a run that overlaps a highlight), so the two cannot
    // race.
    raiseMenu('selection');
  }

  const DEBUG_TOOLBAR_WIDTH_ESTIMATE = 320;
  const DEBUG_TOOLBAR_HEIGHT_ESTIMATE = 56;
  const DEBUG_TOOLBAR_EDGE_PADDING = 16;
  const DEBUG_TOOLBAR_OFFSET = 16;
  const computedToolbarX = $derived.by(() => {
    if (!selectionBounds || !selectionContainer) return null;
    const center = (selectionBounds.left + selectionBounds.right) / 2;
    const min = DEBUG_TOOLBAR_EDGE_PADDING + DEBUG_TOOLBAR_WIDTH_ESTIMATE / 2;
    const max =
      selectionContainer.width - DEBUG_TOOLBAR_EDGE_PADDING - DEBUG_TOOLBAR_WIDTH_ESTIMATE / 2;
    const anchor = Math.max(min, Math.min(center, max));
    return selectionContainer.left + Math.max(0, anchor - DEBUG_TOOLBAR_WIDTH_ESTIMATE / 2);
  });
  const computedToolbarY = $derived.by(() => {
    if (!selectionBounds) return null;
    return selectionBounds.top > DEBUG_TOOLBAR_HEIGHT_ESTIMATE + DEBUG_TOOLBAR_OFFSET
      ? selectionBounds.top - DEBUG_TOOLBAR_HEIGHT_ESTIMATE - DEBUG_TOOLBAR_OFFSET
      : selectionBounds.bottom + DEBUG_TOOLBAR_OFFSET;
  });
  $effect(() => {
    dbg.epub.parentState = {
      showToolbar,
      selectedText: selectedText.slice(0, 80),
      selectionBounds,
      selectionContainer,
    };
    dbg.epub.computedToolbarX = computedToolbarX;
    dbg.epub.computedToolbarY = computedToolbarY;
    dbg.epub.persistedHighlightsCount = highlightsState.persistedHighlights.length;
  });
  let quoteCardText = $state<string | null>(null);
  function openQuoteCard(raw: string): void {
    if (!normalizeQuote(raw)) return;
    if (isQuoteTooLong(raw)) {
      pushToast('info', t('quote.tooLong'));
      return;
    }
    quoteCardText = raw;
  }
  function handleCopy(): void {
    if (selectedText) navigator.clipboard.writeText(selectedText).catch(() => {});
  }
  /**
   * The reader is glue: it assembles the evidence at click time and hands the
   * selection to `captureFromSelection`, which decides create / attach /
   * feedback-only and performs at most one write through the store.
   *
   * `buildEvidence` returns null for PDF and for an EPUB selection with no
   * block ancestor (REQ-DRE-006), and `entries` is the store's own `words`
   * (trap: the resolver takes entries, not the actions object). The store's
   * `add`/`capture` are the only write paths — the deleted
   * `ViewerPort.addDictionaryWord` wrote to SQLite and skipped the outbox, so
   * anything captured there could never sync (REQ-DSI-003).
   */
  async function handleAddToDictionary(data: SelectionData): Promise<DictionaryCaptureFeedback> {
    return captureFromSelection(data.text, {
      actions: dictionaryActions,
      entries: dictionaryActions.words,
      evidence: buildEvidence(data, activeReadingBook, viewer.kind),
    });
  }
  /**
   * Translate a selection.
   *
   * The pair comes from the reader's saved preferences through
   * `resolveTranslationSourceWithDetection`, which REFUSES to form a degenerate
   * pair instead of guessing one. The old resolver fell back to the target when
   * the book carried no language, producing `en -> en`, which the service
   * answers with a 403 — the reader saw a bland "no translation" and no way to
   * fix it. Now a refusal is a typed reason rendered as its own message, and the
   * translate command is never called for it (`no-result` would be a lie: the
   * request was never made).
   *
   * The source cascade is: the BOOK's own choice -> explicit account preference
   * -> `Book.language` -> LOCAL detection over the selected text ->
   * `unknown-source`. The BOOK WINS over the account: the reader choosing a
   * source while reading a particular title is a statement about that title, and
   * the account preference is only the default for books they never spoke about.
   * The two are read SEPARATELY (the book's own choice and the account pair)
   * because they carry different provenance — the resolver reports
   * `bookPreference` vs `preference`, and the panel has to tell them apart to
   * know whether there is a per-book choice to offer to clear.
   *
   * The detection step is what makes prediction work for an unlabelled book (the
   * common case: `books.language` is nullable and in practice missing). MyMemory
   * rejects `auto` as a source with a 403, so the guess has to be ours and
   * offline. `data.text` is passed verbatim: the detector refuses to guess on
   * thin evidence (under four words, a tie, no marker hits) and then the panel
   * asks.
   *
   * The destination is never taken from the book: it is the account's explicit
   * target preference, then the app locale — the same answer in every book. The
   * preference is passed through explicitly; omitting it was the defect where a
   * target chosen in Settings (or in the bar) was stored and then discarded,
   * leaving every translation on the app locale and the bar's target a dead
   * control.
   *
   * The port is transport-only: nothing is cached here, because translated
   * selections are reading history scoped to the account in Rust.
   *
   * The PAGE text is read here, at translate time, rather than carried in
   * `SelectionData`. The selection event is the port the viewer speaks, and the
   * page is not part of that selection — baking it in would make every consumer
   * of `SelectionData` carry a chapter-sized string it never asked for. The
   * viewer already holds it in `$state`, so `getPageText()` is a synchronous,
   * cheap read of a stored string (the same pull pattern `getDiagnostics` uses
   * above). `''` for a PDF, a text-free chapter, or no chapter yet, and the
   * resolution below treats it as an optional FALLBACK: the selection is detected
   * first and the page is only consulted when the selection yields nothing, so
   * today's answers do not change.
   */
  async function handleTranslate(data: SelectionData): Promise<TranslationOutcome> {
    const bookId = activeReadingBook?.id ?? null;
    const pageText = epubRef?.getPageText?.() ?? '';
    const [preferences, bookSourceLanguage] = await Promise.all([
      translationPort.getPreferences().catch(() => null),
      bookId === null
        ? Promise.resolve(null)
        : translationPort.getBookSourceLanguage(bookId).catch(() => null),
    ]);
    const resolution = resolveTranslationSourceWithDetection(
      preferences?.sourceLanguage ?? null,
      activeReadingBook?.language,
      data.text,
      settingsState.locale,
      bookSourceLanguage,
      preferences?.targetLanguage ?? null,
      pageText,
    );

    if (resolution.kind === 'no-translation') {
      return {
        status: 'refused',
        reason: resolution.reason,
        source: resolution.source,
        target: resolution.target,
        sourceOrigin: resolution.sourceOrigin,
      };
    }

    try {
      const text = await translationPort.translate({
        text: data.text,
        sourceLang: resolution.source,
        targetLang: resolution.target,
        cacheOnly: connectionStatus.offline,
      });
      return settleTranslation(
        {
          status: 'ok',
          text,
          source: resolution.source,
          target: resolution.target,
          sourceOrigin: resolution.sourceOrigin,
        },
        connectionStatus,
      );
    } catch (error) {
      return settleTranslation(translationFailureOutcome(error), connectionStatus);
    }
  }

  /**
   * Persist the language side chosen inside the selection menu (T6/T15).
   *
   * ## The reader writes to the BOOK, not to the account
   *
   * When the reader moves a side while reading, the SOURCE is saved for the book
   * they are reading (`saveBookSourceLanguage`); Settings is a different surface
   * and keeps owning the account's general preference. Writing the account from
   * here is what would silently re-point every other book at a language chosen
   * for one title — the account preference is the DEFAULT for books the reader
   * never spoke about, and a per-book choice must not overwrite it.
   *
   * The TARGET has no per-book level at all: which language the reader wants
   * translations in is the same answer in every book, so it stays on the account
   * and is written through `savePreferences` as before.
   *
   * ## Only the TOUCHED side is written
   *
   * Both writes are full-row upserts, not patches: a `null` on a side is written
   * as SQL `NULL` and CLEARS it, and there is no "leave this side unchanged"
   * value in the protocol. So the untouched side is not sent as `null`, and it is
   * not taken from `next` either — `next.source`/`next.target` are the RESOLVED
   * pair, and a resolved code is not a preference. Taking both from `next` is how
   * touching one side once silently wrote the other: the bar reported `es -> es`
   * and BOTH sides became an explicit `es`, permanently pinning the source origin
   * to a choice, disabling the `book`/detection fallback, and making every
   * Spanish selection refuse as `same-language` with no way out from the UI.
   *
   * The untouched side is therefore read back from storage and echoed verbatim,
   * which is the only way to keep it: whatever was persisted stays persisted. A
   * failed read degrades to `null` — the old behaviour — rather than aborting
   * the write, because the reader's own pick must still land.
   *
   * `null` on the source is a real value, not an error: it CLEARS the book's
   * choice and lets the cascade fall through to the account preference, the
   * metadata language and detection. That is what the menu's `Automatic (detect)`
   * entry sends.
   */
  async function handleChangeLanguages(next: {
    source: string | null;
    target: string | null;
    changed: 'source' | 'target';
  }): Promise<void> {
    try {
      if (next.changed === 'source') {
        const bookId = activeReadingBook?.id ?? null;
        if (bookId === null) return;
        await translationPort.saveBookSourceLanguage({
          bookId,
          sourceLanguage: next.source,
        });
        return;
      }
      const stored = await translationPort.getPreferences().catch(() => null);
      await translationPort.savePreferences({
        sourceLanguage: stored?.sourceLanguage ?? null,
        targetLanguage: next.target,
      });
    } catch {
      // Best effort: a failed write must not stop the reader from reading the
      // retranslation with the pair they just picked.
    }
  }

  /**
   * Define a selection.
   *
   * Two languages travel, and they are DIFFERENT things:
   *
   * - `readerLang` is the language the definition must be WRITTEN in. It comes
   *   from the account's `definitionLanguage` preference (D6), falling back to
   *   the UI locale when that preference is `null` — which is the behaviour this
   *   had before the preference existed, so an account that never chose one is
   *   unaffected. It is never inferred from the book.
   * - `wordLang` is the language the SELECTED WORD is in. It comes from
   *   `Book.language`, because the backend uses it to pick the
   *   `{{lengua|XX}}` section of the Wiktionary page — the wrong section yields
   *   the wrong gloss, or none.
   *
   * When the book carries no language, `normalizeLanguageTag` returns `null` and
   * `null` is sent. That is not a silent failure: `SourceLanguage::from_optional`
   * in `commands/define.rs` documents the behaviour — the native step is SKIPPED
   * and the cascade assumes `en`, which is the measured worst case and the
   * fallback that keeps the answer non-empty. A reader with an unlabelled book
   * still gets a definition; they just lose the best step. The port's doc
   * comment carries the same note so a future caller cannot "fix" it by
   * guessing a language.
   *
   * The preference is read per request, not cached in the component: the reader
   * may change it in Settings and come straight back, and a definition that
   * ignored a just-chosen language would read as the setting being broken.
   *
   * The backend trims and can answer with an empty result; a rejection here is a
   * genuine transport or storage failure, which the toolbar renders as
   * "unreachable", distinct from "no definition".
   */
  async function handleDefine(data: SelectionData): Promise<DefinitionResult> {
    // Wrapped, not chained: an adapter whose `getPreferences` is missing or
    // throws synchronously would otherwise take the whole definition down with
    // it, and a preference lookup is never a reason to refuse to define a word.
    const preferences = await readDefinitionPreferences();
    const result = await dictionaryLookupPort.define({
      text: data.text,
      readerLang: resolveDefinitionLanguage(preferences?.definitionLanguage, settingsState.locale),
      wordLang: normalizeLanguageTag(activeReadingBook?.language),
      cacheOnly: connectionStatus.offline,
    });
    return settleDefinition(result, connectionStatus);
  }
  async function readDefinitionPreferences(): Promise<TranslationPreferencesDto | null> {
    try {
      return await translationPort.getPreferences();
    } catch {
      return null;
    }
  }
  async function handleColorSelect(color: string, data: SelectionData): Promise<void> {
    await highlightsState.handleColorSelect(color, data);
    readerTourSignals.highlightSaved = true;
    // Case 5 (menu must not reopen): the write appends to `persistedHighlights`
    // and re-renders the overlay. The collapse of the frame's selection has to
    // land FIRST, so nothing can re-read it as a live selection while the
    // overlay is being rebuilt.
    if (typeof epubRef?.clearIframeSelection === 'function') {
      epubRef.clearIframeSelection();
    }
    highlightMenuState.scheduleToolbarDismiss(() => dismissToolbar('color-applied'));
  }
  function closeHighlightMenu(): void {
    highlightMenuState.closeHighlightMenu();
  }
  function handleHighlightAction(
    action: HighlightActionKind,
    id: string,
    opts?: HighlightActionOpts,
  ): void {
    highlightMenuState.handleHighlightAction(action, id, opts);
  }
  function handleMenuCopy(): void {
    const hadText = Boolean(highlightMenuState.highlightMenu.text);
    highlightMenuState.handleMenuCopy();
    if (hadText) pushToast('success', t('reader.copiedToClipboard'));
  }

  /**
   * The highlight menu looks up the highlight's own text with the SAME
   * handlers the selection toolbar uses; they only read `text`, so the rest of
   * the selection shape is filled with neutral values.
   */
  function highlightLookupData(): SelectionData {
    const menu = highlightMenuState.highlightMenu;
    const highlight = highlightsState.persistedHighlights.find((h) => h.id === menu.highlightId);
    return {
      text: menu.text,
      bounds: menu.anchor ?? { left: 0, top: 0, right: 0, bottom: 0 },
      rects: [],
      pageNumber: highlight?.pageNumber ?? 0,
      cfi: highlight?.cfi ?? null,
    };
  }
  function handleMenuTag(): void {
    highlightMenuState.handleMenuTag();
  }
  function handleMenuNote(): void {
    highlightMenuState.handleMenuNote();
  }
  function handleMenuDelete(): void {
    highlightMenuState.handleMenuDelete();
  }
  function handleNoteSave(note: string | null): void {
    highlightMenuState.handleNoteSave(note);
  }
  async function handleTagCreate(name: string, color?: string): Promise<void> {
    await highlightMenuState.handleTagCreate(name, color);
  }
  async function handleTagToggle(tagId: string): Promise<void> {
    await highlightMenuState.handleTagToggle(tagId);
  }
  function handleColorPickerSelect(color: string): void {
    highlightMenuState.handleColorPickerSelect(color);
  }
  /**
   * Close the selection toolbar and record why.
   *
   * The contract's governing rule is that a failure is findable; the same
   * applies to a dismissal. When the toolbar fails to disappear, the question
   * is always "which clear ran, and did one run at all" — neither was
   * observable before, because this function's only trace was a debug counter
   * the reader cannot see. Every path that closes the menu funnels through here
   * with a `reason`, and the reason reaches the log.
   *
   * The reason is ALSO pushed onto `window.__toolbarDismissals`, a bounded
   * ring the CDP specs read. It is not decoration: "the toolbar went away" is
   * satisfied both by a colour being applied and by a stray blur killing the
   * menu first, and the two are identical in the DOM. A spec that only asserts
   * the toolbar is gone passes against the bug — `readerSelectionFirstPress`
   * reads this list to tell the two apart.
   */
  function dismissToolbar(reason: string = 'unknown'): void {
    const wasOpen = showToolbar;
    const wasHighlight = openMenuState === 'highlight';
    const ring = ((window as unknown as { __toolbarDismissals?: string[] }).__toolbarDismissals ??=
      []);
    ring.push(reason);
    // Bounded so a long reading session cannot grow it without limit.
    if (ring.length > 200) ring.splice(0, ring.length - 200);
    dbg.epub.dismissToolbarCallCount++;
    dbg.epub.lastDismissTrigger = reason;
    // ONE state, so a dismissal of either menu closes BOTH surfaces. The
    // highlight menu follows through its `$effect`, which is what makes "the
    // selection toolbar closed" and "the highlight menu closed" the same fact.
    openMenuState = closeMenu(openMenuState, reason as OpenMenuReason);
    selectedText = '';
    selectionBounds = null;
    selectionContainer = null;
    logger.debug(
      'RW: dismissToolbar',
      { reason, wasOpen, wasHighlight, count: dbg.epub.dismissToolbarCallCount },
      'reader',
    );
  }
  /**
   * The viewer's `onselectionclear`: the selection ended inside the chapter and
   * the toolbar must follow it. `reason` is forwarded from the frame's own
   * handler (which knows why the selection ended); it is absent for the parent
   * paths that call the handler indirectly, which is itself the useful signal.
   *
   * A clear arriving for a book, or a chapter, whose toolbar was never raised
   * is normal — `scroll` fires continuously — so this logs at debug, not warn.
   * What it must not do is stay silent.
   */
  function handleSelectionClear(reason?: string): void {
    logger.debug('RW: selection cleared in frame', { reason: reason ?? '(none)' }, 'reader');
    dismissToolbar(`onselectionclear:${reason ?? 'none'}`);
  }
  function toggleSearch(): void {
    searchPanelOpen = !searchPanelOpen;
    if (!searchPanelOpen) epubSearch.reset();
    syncDebugReaderInfo();
  }
  // The drawer closes through a named path (not an inline assignment) so the
  // debug snapshot stays in sync: `readerInfo.isSearchOpen` reads
  // `searchPanelOpen`, and a bare assignment would leave it stale.
  function closeSearch(): void {
    searchPanelOpen = false;
    epubSearch.reset();
    syncDebugReaderInfo();
  }

  let showExportHighlightsModal = $state(false);
  let exportTagsByHighlight = $state<Map<string, string[]>>(new Map());
  let loadingExportTags = $state(false);

  const exportableReaderItems = $derived(
    highlightsState.persistedHighlights.filter((h) => Boolean(h.text && h.text.trim().length > 0)),
  );

  const activeSourceUrl = $derived(getWebArticleSourceUrl(activeReadingBook));
  const activeSourceDomain = $derived(getWebArticleSourceDomain(activeSourceUrl));

  async function handleOpenOriginalSource(): Promise<void> {
    if (!activeSourceUrl) return;
    try {
      const opened = await openOriginalSourceUrl(activeSourceUrl);
      if (!opened) {
        pushToast('error', t('reader.openOriginalSourceFailed'));
      }
    } catch {
      pushToast('error', t('reader.openOriginalSourceFailed'));
    }
  }

  const exportableReaderBooks = $derived.by<ExportableBookHighlights[]>(() => {
    if (!activeReadingBook || exportableReaderItems.length === 0) return [];
    return [
      {
        bookId: activeReadingBook.id,
        bookTitle: activeReadingBook.title,
        author: activeReadingBook.author || null,
        ...(activeSourceUrl ? { sourceUrl: activeSourceUrl } : {}),
        highlights: exportableReaderItems.map((h) => ({
          text: h.text ?? '',
          note: h.note ?? null,
          colorLabel: localizedColorLabel(h.color, t),
          tags: exportTagsByHighlight.get(h.id) ?? [],
          pageNumber: h.pageNumber > 0 ? h.pageNumber : null,
        })),
      },
    ];
  });

  async function handleOpenExportHighlights(): Promise<void> {
    showExportHighlightsModal = true;
    const items = exportableReaderItems;
    if (items.length === 0) {
      exportTagsByHighlight = new Map();
      return;
    }
    loadingExportTags = true;
    try {
      const next = new Map<string, string[]>();
      await Promise.all(
        items.map(async (h) => {
          try {
            const tags = await viewerPort.listTagsForHighlight(h.id);
            next.set(
              h.id,
              tags.map((tag) => tag.name),
            );
          } catch {
            next.set(h.id, []);
          }
        }),
      );
      exportTagsByHighlight = next;
    } finally {
      loadingExportTags = false;
    }
  }
</script>

<!-- svelte-ignore a11y_no_static_element_interactions -->
<section
  class="flex flex-col {isFullscreen
    ? 'fixed inset-0 z-40 h-screen w-screen overflow-hidden'
    : 'h-full min-h-0 bg-(--color-bg-deep)'} {isFullscreen && viewer.kind !== 'epub'
    ? 'bg-(--color-bg-deep)'
    : ''} {chrome.cursorHidden ? 'cursor-none' : ''}"
  style:background-color={isFullscreen && viewer.kind === 'epub'
    ? epubStageTheme.cardBg
    : undefined}
  bind:this={workspaceRoot}
  onmouseleave={handleWorkspaceMouseLeave}
>
  <ReaderTopBar
    title={activeReadingBook?.title ?? ''}
    chapterTitle={nav.currentChapterTitle}
    showTocPanel={nav.showTocPanel}
    {searchPanelOpen}
    {showTextSettings}
    {isFullscreen}
    visible={isFullscreen ? chrome.topBarVisible : true}
    isOffline={connectionStatus.offline}
    highlightCount={exportableReaderItems.length}
    readAloudActive={readAloud.active}
    sourceUrl={activeSourceUrl}
    sourceDomain={activeSourceDomain}
    {t}
    {onBackToHome}
    onToggleToc={toggleTocPanel}
    onToggleSearch={toggleSearch}
    onToggleTextSettings={toggleTextSettings}
    onToggleFullscreen={toggleFullscreen}
    onExportHighlights={() => void handleOpenExportHighlights()}
    onToggleReadAloud={() => readAloud.toggleReadAloud()}
    onOpenSourceUrl={activeSourceUrl ? () => void handleOpenOriginalSource() : undefined}
  />
  {#if linkedAudiobook}
    <div class="flex shrink-0 justify-center px-4 pt-2" data-testid="reader-linked-audiobook-badge">
      <button
        type="button"
        onclick={() => onSwitchToAudiobook?.(linkedAudiobook.id)}
        class="cursor-pointer rounded-full border border-(--color-border) bg-(--color-surface) px-3 py-1.5 text-xs font-medium text-(--color-text) transition-colors hover:bg-(--color-surface-hover) focus-visible:outline-none"
      >
        {t('audiobook.player.linkedAudiobookBadge', { title: linkedAudiobook.title })}
        {#if onSwitchToAudiobook}
          · {t('audiobook.player.switchToListening')}
        {/if}
      </button>
    </div>
  {/if}
  <div class="flex flex-1 min-h-0 items-stretch justify-center" class:p-0={isFullscreen}>
    {#if getReaderErrorFn()}
      <p class="font-inter text-sm text-(--color-text-inverse)">{getReaderErrorFn()}</p>
    {:else if !activeReadingBook}
      <p class="font-inter text-sm text-(--color-text-inverse)">{t('reader.no_book_loaded')}</p>
    {:else if viewer.kind === 'pdf'}
      <div
        class="flex min-h-0 min-w-0 flex-1"
        class:px-10={!isFullscreen}
        class:py-6={!isFullscreen}
      >
        <div
          class="relative bg-white flex flex-col min-h-0 h-full w-full"
          data-tour="reader-page"
          class:rounded-xl={!isFullscreen}
          class:shadow-lg={!isFullscreen}
        >
          {#await loadPdfViewer() then { default: PdfViewer }}
            <PdfViewer
              bind:this={pdfRef}
              filePath={activeReadingBook.filePath}
              bookId={activeReadingBook.id}
              initialPage={Math.max(1, activeReadingBook.currentPage || 1)}
              searchTargetLocator={jumpTarget}
              readerSettings={localReaderSettings}
              onPageChange={nav.handlePdfPageChange}
              onSessionProgress={onPdfSessionProgress}
              onselection={handleViewerSelection}
              onselectionclear={() => dismissToolbar('pdf-onselectionclear')}
              onHighlightAction={handleHighlightAction}
              onTocReady={nav.handleTocReady}
              externalTocNavigate={nav.tocNavigate}
              onManualPageTurn={() => readAloud.onManualNavigation()}
              {isFullscreen}
              tocOpen={nav.showTocPanel}
              persistedHighlights={highlightsState.persistedHighlights}
              pageBookmarked={bookmarkHere.pageBookmark !== null}
              bookmarkLabel={t('reader.bookmarkOnPage')}
              {t}
            />
          {/await}
        </div>
      </div>
    {:else if viewer.kind === 'cbz'}
      <div
        class="flex min-h-0 min-w-0 flex-1"
        class:px-6={!isFullscreen}
        class:py-4={!isFullscreen}
      >
        <div
          class="relative flex h-full min-h-0 w-full flex-col overflow-hidden"
          data-tour="reader-page"
          class:rounded-xl={!isFullscreen}
          class:shadow-lg={!isFullscreen}
        >
          {#await loadCbzViewer() then { default: CbzViewer }}
            <CbzViewer
              bind:this={cbzRef}
              filePath={activeReadingBook.filePath}
              bookId={activeReadingBook.id}
              initialPage={Math.max(1, activeReadingBook.currentPage || 1)}
              prefs={cbzPrefs}
              onPrefsAutoDetected={handleCbzPrefsAutoDetected}
              onComicInfoLoaded={(info) => (cbzComicInfo = info)}
              nextVolume={nextComicVolume
                ? { id: nextComicVolume.id, title: nextComicVolume.title }
                : null}
              onOpenNextVolume={nextComicVolume && onOpenBook
                ? () => onOpenBook(nextComicVolume)
                : undefined}
              readerSettings={localReaderSettings}
              onPageChange={nav.handlePdfPageChange}
              onSessionProgress={onPdfSessionProgress}
              {isFullscreen}
              pageBookmarked={bookmarkHere.pageBookmark !== null}
              bookmarkLabel={t('reader.bookmarkOnPage')}
              {t}
            />
          {/await}
        </div>
      </div>
    {:else if viewer.kind === 'epub'}
      <div
        class="relative flex min-h-0 min-w-0 flex-1 transition-colors duration-200"
        class:px-10={!isFullscreen}
        class:py-6={!isFullscreen}
        data-testid="reader-epub-stage"
        data-reader-theme={localReaderSettings?.themeMode ?? 'paper'}
        style:background-color={epubStageTheme.stageBg}
      >
        <!-- On the card's top edge, outside its rounded clip so the fold shows. -->
        <PageBookmarkRibbon
          visible={bookmarkHere.pageBookmark !== null}
          label={t('reader.bookmarkOnPage')}
          placement={isFullscreen ? 'top-0 right-8' : 'top-6 right-18'}
        />
        <div
          class="relative overflow-hidden flex flex-col h-full min-h-0 w-full transition-colors duration-200"
          data-tour="reader-page"
          data-testid="reader-epub-card"
          class:rounded-xl={!isFullscreen}
          style:background-color={epubStageTheme.cardBg}
          style:border={!isFullscreen ? `1px solid ${epubStageTheme.cardBorder}` : 'none'}
          style:box-shadow={!isFullscreen ? epubStageTheme.cardShadow : 'none'}
        >
          {#await loadEpubViewer() then { default: EpubNativeViewer }}
            <EpubNativeViewer
              bind:this={epubRef}
              filePath={activeReadingBook.filePath}
              bookId={activeReadingBook.id}
              initialLocation={readerState.cfiLocation}
              initialPercentage={percentage}
              searchTargetLocator={jumpTarget}
              searchHighlight={epubSearchHighlight}
              readerSettings={localReaderSettings}
              onLocationContext={onReaderLocationContext}
              onLocationChange={nav.handleEpubLocationChange}
              onTocReady={nav.handleTocReady}
              externalTocNavigate={nav.tocNavigate}
              onselection={handleViewerSelection}
              onselectionclear={handleSelectionClear}
              {isFullscreen}
              chromeVisible={isFullscreen ? chrome.bottomBarVisible : true}
              hasSelectionMenu={showToolbar}
              onSettingsChange={handleTextSettingsChange}
              persistedHighlights={highlightsState.persistedHighlights}
              onHighlightAction={handleHighlightAction}
              onIframeMouseMove={(x, y) => chrome.handleForwardedMouse(x, y)}
              onIframeMouseLeave={() => chrome.handleWorkspaceMouseLeave()}
              onIframeClick={(x, isLink) => handleIframeTercileClick(x, isLink)}
              cursorHidden={chrome.cursorHidden}
              {t}
            />
          {/await}
        </div>
      </div>
    {:else if isActiveBookAudiobook}
      <span class="sr-only" role="status">{t('audiobook.player.loading')}</span>
    {:else}
      <p class="font-inter text-sm text-(--color-text-inverse)">
        {t('reader.formato_no_soportado')}
      </p>
    {/if}
    {#if showToolbar && selectionBounds && selectionContainer && selectedText}
      <SelectionToolbar
        {selectedText}
        {selectionBounds}
        containerRect={selectionContainer}
        selectionData={lastSelectionData}
        onCopy={handleCopy}
        onShare={() => void handleShareText()}
        onShareQuote={() => {
          openQuoteCard(selectedText);
          dismissToolbar('quote-share');
        }}
        onAddToDictionary={handleAddToDictionary}
        onTranslate={handleTranslate}
        onChangeLanguages={handleChangeLanguages}
        onDefine={handleDefine}
        onColorSelect={handleColorSelect}
        {t}
      />
    {/if}
    <ReaderSelectionDebugOverlay
      enabled={dbg.enabled}
      {computedToolbarX}
      {computedToolbarY}
      {selectionBounds}
      {selectionContainer}
    />
    <ReaderDiagnosticPanel diagnostics={{ ...liveDiagnostics, enabled: diagnosticsEnabled }} />
    {#if highlightMenuState.highlightMenu.open && highlightMenuState.highlightMenu.highlightId && highlightMenuState.highlightMenu.position}
      <div
        class="fixed inset-0 z-[99]"
        role="presentation"
        onclick={closeHighlightMenu}
        onwheel={closeHighlightMenu}
        onkeydown={(e) => {
          if (e.key === 'Escape') closeHighlightMenu();
        }}
      >
        <HighlightContextMenu
          highlightId={highlightMenuState.highlightMenu.highlightId}
          position={highlightMenuState.highlightMenu.position}
          anchor={highlightMenuState.highlightMenu.anchor}
          currentColor={highlightMenuState.highlightMenu.color}
          text={highlightMenuState.highlightMenu.text}
          assignedTags={highlightMenuState.highlightMenu.assignedTags}
          onSelectColor={handleColorPickerSelect}
          onTranslate={() => handleTranslate(highlightLookupData())}
          onDefine={() => handleDefine(highlightLookupData())}
          onChangeLanguages={handleChangeLanguages}
          onCopy={handleMenuCopy}
          onShare={() => void handleShareText(highlightMenuState.highlightMenu.text)}
          onShareQuote={() => openQuoteCard(highlightMenuState.highlightMenu.text)}
          onTag={handleMenuTag}
          onNote={handleMenuNote}
          onDelete={handleMenuDelete}
          onClose={closeHighlightMenu}
          setTagPopoverAnchor={(el) => (highlightMenuState.tagPopoverAnchor = el)}
          {t}
        />
      </div>
    {/if}
    <TagPopover
      open={highlightMenuState.showTagPopover}
      anchor={highlightMenuState.tagPopoverAnchor}
      assignedTagIds={highlightMenuState.highlightMenu.assignedTags.map((tag) => tag.id)}
      allTags={highlightMenuState.allTags}
      onCreate={handleTagCreate}
      onToggle={handleTagToggle}
      onClose={() => (highlightMenuState.showTagPopover = false)}
      {t}
    />
    <QuoteCardModal
      open={quoteCardText !== null}
      text={quoteCardText ?? ''}
      title={activeReadingBook?.title ?? ''}
      author={activeReadingBook?.author ?? ''}
      coverPath={activeReadingBook?.coverPath ?? null}
      onClose={() => (quoteCardText = null)}
      {t}
    />
    <HighlightExportModal
      open={showExportHighlightsModal}
      books={exportableReaderBooks}
      loading={loadingExportTags}
      layer="reader"
      {t}
      onClose={() => (showExportHighlightsModal = false)}
    />
    <NoteEditorModal
      open={highlightMenuState.showNoteModal}
      note={highlightMenuState.highlightMenu.highlightId
        ? (highlightsState.persistedHighlights.find(
            (h) => h.id === highlightMenuState.highlightMenu.highlightId,
          )?.note ?? null)
        : null}
      highlightText={highlightMenuState.highlightMenu.text}
      highlightColor={highlightMenuState.highlightMenu.color}
      onSave={handleNoteSave}
      onClose={() => (highlightMenuState.showNoteModal = false)}
      {t}
    />
  </div>
  <ReaderBottomBar
    title={activeReadingBook?.title ?? ''}
    chapterTitle={nav.currentChapterTitle}
    chapterPagesLeft={viewer.getChapterPagesLeft?.() ?? null}
    {bookProgress}
    currentPdfPage={nav.currentPdfPage}
    totalPdfPages={nav.totalPdfPages}
    viewerKind={viewer.kind}
    {isFullscreen}
    visible={isFullscreen ? chrome.bottomBarVisible : true}
    currentPage={headerCurrentPage}
    totalPages={headerTotalPages}
    zoomPercent={headerZoomPercent}
    bookmarkCount={bookmarksPanel.bookmarksState.bookmarksList.length}
    bookmarksLoading={bookmarksPanel.bookmarksState.bookmarksLoading}
    showBookmarks={bookmarksPanel.showBookmarks}
    pageBookmarked={bookmarkHere.pageBookmark !== null}
    {t}
    onPrev={goPrevPage}
    onNext={goNextPage}
    onGoToPage={handleHeaderGoToPage}
    canGoNext={!nav.nextDisabled}
    canGoPrev={!nav.prevDisabled}
    onFit={(mode) => {
      if (viewer.kind === 'cbz') cbzRef?.applyFit(mode);
      else void pdfRef?.applyFit(mode);
    }}
    onZoomSelect={zoom.handleHeaderFontSizeChange}
    onToggleBookmarks={toggleBookmarks}
  />
  <ReaderFullscreenAffordances
    {isFullscreen}
    hasBook={activeReadingBook !== null}
    {edgeNavVisible}
    prevDisabled={nav.prevDisabled}
    nextDisabled={nav.nextDisabled}
    chromeVisible={chrome.chromeVisible}
    {t}
    onPrev={goPrevPage}
    onNext={goNextPage}
    onMouseMove={(e) => chrome.handleWorkspaceMouseMove(e)}
  />
  {#if searchPanelOpen && activeReadingBook}
    <SearchPanel
      open={searchPanelOpen}
      onClose={closeSearch}
      bookId={activeReadingBook.id}
      disabledReason={viewer.kind === 'epub' ? null : searchUnavailableReason}
      live={viewer.kind === 'epub' ? epubSearch : null}
      {isSearching}
      response={searchResponse}
      onSearch={(query, page) => onSearch?.(query, page)}
      onJump={(target) => onSearchJump?.(target)}
      {t}
    />
  {/if}
</section>
<ReaderTextSettings
  open={showTextSettings}
  format={viewer.kind}
  readerSettings={localReaderSettings}
  onSettingsChange={handleTextSettingsChange}
  {cbzPrefs}
  onCbzPrefsChange={handleCbzPrefsChange}
  onClose={() => (showTextSettings = false)}
  {t}
/>
<ReaderTocPanel
  open={nav.showTocPanel}
  entries={nav.tocEntries}
  activeId={currentTocId}
  onNavigate={handleTocNavigate}
  onClose={() => (nav.showTocPanel = false)}
  {t}
/>
<BookmarkSidebar
  {bookmarksPanel}
  here={bookmarkHere}
  format={activeReadingBook ? viewer.kind : null}
  open={bookmarksPanel.showBookmarks && activeReadingBook !== null}
  {t}
/>
<ReadAloudBar controller={readAloud} locale={settingsState.locale} {isFullscreen} />
<VoicePickerModal controller={readAloud} locale={settingsState.locale} />
