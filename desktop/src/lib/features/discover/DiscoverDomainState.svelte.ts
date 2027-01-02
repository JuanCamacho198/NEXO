import {
  BUILTIN_DOAB_OAPEN,
  BUILTIN_GUTENBERG_OPDS,
  BUILTIN_INTERNET_ARCHIVE,
  BUILTIN_INTERNET_ARCHIVE_EBOOKS,
  BUILTIN_LIBRIVOX,
  BUILTIN_STANDARD_EBOOKS,
  BUILTIN_WIKISOURCE,
  isBookDownloadable,
  liveCatalogProvider,
  matchesBookFormat,
  matchesBookLanguage,
  mergeResults,
  resolveDownloadOptions,
  type CatalogBook,
  type CatalogErrorCode,
  type CatalogFilterOptions,
  type CatalogLanguageCode,
  type CatalogProvider,
  type CatalogSortOrder,
  type CatalogSource,
  type CatalogSourceInfo,
  type DiscoverFormatFilter,
  type DiscoverLanguageFilter,
  type DownloadFormatOption,
  type PagedResult,
} from '$lib/shared/services/catalog';
import { importDiscoverFile, type DiscoverDownloadPorts } from './discoverDownloadImport';
import {
  createTauriAudiobookDownload,
  importDiscoverAudiobook,
  importDiscoverAudiobookStreaming,
  isAudiobookDownloadCancelled,
  resolveAudiobookLocalId,
  type AudiobookDownloadPort,
} from './discoverAudiobookDownload';
import { ALL_MEDIA, matchesMediaType, type DiscoverMediaFilter } from './discoverMediaFilter';
import {
  createTauriDownloadTransfer,
  isDownloadCancelled,
  type DownloadTransferPort,
} from './downloadTransfer';
import { discardRemoteDownload } from '$lib/shared/api/downloadApi';
import { TRENDING_CHIPS } from './discoverChips';
import { deduplicateCatalogBooksByTitle } from './discoverRailRanking';
import {
  ALL_SOURCES,
  canonicalSourceFilterId,
  filterBooksBySource,
  isInternetArchiveSource,
  reconcileSourceFilter,
  type DiscoverSourceFilter,
} from './discoverSourceFilter';
import {
  catalogCodeOf,
  DiscoverRailsDomainState,
  isOfflineCatalogCode,
  type DiscoverBrowseScope,
  type DiscoverRailState,
  type DiscoverRailsDeps,
} from './DiscoverRailsDomainState.svelte';
import type { DiscoverRailSource } from './railPlan';
import { get } from 'svelte/store';
import { i18n } from '$lib/shared/i18n';
import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
import { logger } from '$lib/shared/logger/Logger';
import { playUiSound } from '$lib/shared/audio/uiSounds';
import { describeError } from '$lib/shared/utils/describeError';

export type DiscoverStatus =
  'idle' | 'loading' | 'loadingMore' | 'loaded' | 'empty' | 'error' | 'offline';

export type DiscoverDetailStatus =
  'closed' | 'loading' | 'loaded' | 'notFound' | 'error' | 'offline';

/** In-app download-to-import lifecycle for the open detail book. */
export type DiscoverDownloadState =
  'idle' | 'downloading' | 'importing' | 'imported' | 'cancelled' | 'error';

/** Snapshot of an in-flight Discover download that survives closing the detail modal. */
export type ActiveDiscoverDownload = {
  bookId: string;
  title: string;
  kind: 'book' | 'audiobook';
  transferId: string;
  status: 'downloading' | 'importing';
  progressBytes: number;
  progressTotal: number | null;
  progressFraction: number;
  chaptersCompleted: number;
  chaptersTotal: number;
  percent: number | null;
};

type ActiveDownloadControl = {
  transferId: string;
  kind: 'book' | 'audiobook';
  cancelRequested: boolean;
};

function computeDownloadPercent(
  kind: 'book' | 'audiobook',
  bytes: number,
  total: number | null,
  fraction: number,
  chaptersCompleted: number,
  chaptersTotal: number,
): number | null {
  if (kind === 'audiobook') {
    if (Number.isFinite(fraction) && fraction > 0) {
      return Math.min(100, Math.round(fraction * 100));
    }
    if (chaptersTotal > 0) {
      return Math.min(100, Math.round((chaptersCompleted / chaptersTotal) * 100));
    }
  }
  if (total !== null && total > 0) {
    return Math.min(100, Math.round((bytes / total) * 100));
  }
  return null;
}

function notifyDownloadCompleted(title: string): void {
  try {
    const message = i18n.t(get(i18n.locale), 'downloads.completedToast', { title });
    pushToast('success', message);
  } catch {
    // Best-effort toast; never affect download settlement.
  }
}

/** Chip taxonomy + chip filtering live in `discoverChips.ts`; re-exported for consumers. */
export { CHIP_KEYWORDS, TRENDING_CHIPS, filterBooksByChip, matchesChip } from './discoverChips';
/** Source-filter predicate + narrowing helpers; re-exported for consumers. */
export {
  ALL_SOURCES,
  canonicalSourceFilterId,
  filterBooksBySource,
  isInternetArchiveSource,
  matchesSource,
  reconcileSourceFilter,
  unifyCatalogSources,
  type DiscoverSourceFilter,
} from './discoverSourceFilter';
/** Media-type filter predicate/state helpers; re-exported for consumers. */
export { ALL_MEDIA, matchesMediaType, type DiscoverMediaFilter } from './discoverMediaFilter';
/** The rail plan lives in `railPlan.ts`; re-exported so existing imports keep working. */
export {
  DISCOVER_AUDIOBOOK_RAIL_COUNT,
  DISCOVER_BOOK_RAIL_COUNT,
  DISCOVER_RAIL_COUNT,
  DISCOVER_RAIL_LIMIT,
  MAX_VISIBLE_BOOK_RAILS,
  type DiscoverRailSpec,
} from './railPlan';
export type { DiscoverBrowseScope, DiscoverRailState } from './DiscoverRailsDomainState.svelte';

/** Single production transfer port; the Rust command owns the actual transfer. */
const defaultDownloadTransfer: DownloadTransferPort = createTauriDownloadTransfer();
const defaultAudiobookDownload: AudiobookDownloadPort = createTauriAudiobookDownload();

/**
 * Cap on concurrent detail prefetches. A rail shows ~6-7 cards and a pointer
 * sweep crosses them in quick succession, so an uncapped prefetch would issue
 * one request per card. Three bounds the burst to the near-term intent window
 * (a user pausing on a card or two) while extra intent is dropped, never queued.
 */
export const DISCOVER_PREFETCH_CONCURRENCY = 3;

export const DISCOVER_LANGUAGE_STORAGE_KEY = 'nexo.discover.language';

const VALID_LANGUAGE_FILTERS: ReadonlySet<string> = new Set<DiscoverLanguageFilter>([
  'all',
  'es',
  'en',
  'fr',
  'de',
  'pt',
  'it',
]);

function readPersistedLanguageFilter(): DiscoverLanguageFilter {
  try {
    const raw = globalThis.localStorage?.getItem(DISCOVER_LANGUAGE_STORAGE_KEY);
    if (typeof raw === 'string' && VALID_LANGUAGE_FILTERS.has(raw)) {
      return raw as DiscoverLanguageFilter;
    }
  } catch {
    // Storage unavailable or blocked; default cleanly to 'all'.
  }
  return 'all';
}

function writePersistedLanguageFilter(language: DiscoverLanguageFilter): void {
  try {
    globalThis.localStorage?.setItem(DISCOVER_LANGUAGE_STORAGE_KEY, language);
  } catch {
    // Best-effort persistence: never fail UI state updates.
  }
}

class DiscoverDomainState {
  query = $state('');
  status = $state<DiscoverStatus>('idle');
  books = $state<CatalogBook[]>([]);
  totalCount = $state(0);
  nextPage = $state<number | null>(null);
  activePage = $state(0);
  errorCode = $state<CatalogErrorCode | null>(null);
  detail = $state<CatalogBook | null>(null);
  detailStatus = $state<DiscoverDetailStatus>('closed');
  /** True while background `getDetails()` enrichment is running for a seeded detail. */
  detailEnriching = $state(false);
  /** Download-to-import lifecycle for the open detail book. */
  downloadState = $state<DiscoverDownloadState>('idle');
  /** Code-only failure message for the retry UI (redacted at the boundary). */
  downloadError = $state<string | null>(null);
  /** Bytes received so far in the current download. */
  progressBytes = $state(0);
  /** Total bytes from `content-length`, or null when the host omits it. */
  progressTotal = $state<number | null>(null);
  /** Audiobook chapter progress reported by the native multi-track download. */
  progressChaptersCompleted = $state(0);
  progressChaptersTotal = $state(0);
  /** Overall progress fraction (0..1) for either transfer kind. */
  progressFraction = $state(0);
  /** Active background downloads across ebooks and audiobooks (survive detail close/navigation). */
  activeDownloads = $state<ActiveDiscoverDownload[]>([]);
  /** Listen-now (save streamed tracks) lifecycle for the open audiobook detail. */
  listenNowInFlight = $state(false);
  listenNowError = $state<string | null>(null);
  /** Selected media-type filter (`all` | `book` | `audiobook`). */
  mediaFilter = $state<DiscoverMediaFilter>(ALL_MEDIA);
  /** Static chip labels for client-side filtering over loaded rails. */
  trending = $state<string[]>([...TRENDING_CHIPS]);
  /** Selected source filter; `null` = all sources. Derived client-side only. */
  selectedSource = $state<DiscoverSourceFilter>(ALL_SOURCES);
  /** Selected language filter; persisted in localStorage (`'all'` by default). */
  languageFilter = $state<DiscoverLanguageFilter>('all');
  /** When true, only books with a verified in-app download option are shown. */
  downloadableOnly = $state(false);
  /** Selected downloadable format filter (`'all'` = any format). */
  formatFilter = $state<DiscoverFormatFilter>('all');
  /** Sort order for search results and opened rail sections. */
  sortOrder = $state<CatalogSortOrder>('relevance');

  /**
   * Post-import refresh seam, mirroring `BulkImportDomainState`: the Discover
   * download imports through the same pipeline as a file import, so the library
   * mirror must reload or the shelf keeps serving its boot-time snapshot. Null
   * until the composition root wires it; best-effort by contract.
   */
  onLibraryRefreshNeeded: (() => Promise<void>) | null = null;

  /** Rail orchestration (3-rail plan, per-rail machine, scoped browse). */
  readonly railsState: DiscoverRailsDomainState;

  private lastAttemptedPage = 0;
  /** Id of the last requested detail, so a failed load can be retried. */
  private lastDetailId: string | null = null;
  /** Card payload of the last open, re-seeded by `retryDetail` when present. */
  private lastDetailSeed: CatalogBook | null = null;
  /** Bumped per open/close so a superseded enrichment cannot touch the sheet. */
  private detailGeneration = 0;
  /** In-flight background detail enrichment promise, awaited before download if needed. */
  private detailEnrichPromise: Promise<void> | null = null;
  /** Book ids with a prefetch in flight, so repeated intent issues one request. */
  private readonly prefetchInFlight = new Set<string>();
  /** Active background transfers keyed by book id so closing detail never cancels them. */
  private readonly activeDownloadControl = new Map<string, ActiveDownloadControl>();
  /** Selected format option for the last/current download so retry preserves it. */
  private lastDownloadOption: DownloadFormatOption | null = null;

  constructor(
    private readonly provider: CatalogProvider = liveCatalogProvider,
    private readonly downloadPorts: DiscoverDownloadPorts = {},
    rails: Pick<DiscoverRailsDeps, 'now' | 'appLanguage'> = {},
  ) {
    this.languageFilter = readPersistedLanguageFilter();
    this.railsState = new DiscoverRailsDomainState({
      provider: this.provider,
      now: rails.now,
      appLanguage: rails.appLanguage,
    });
    this.railsState.setFilters(this.railCatalogFilters());
  }

  /** Number of active non-default filters (controls the Clear button and empty-state hint). */
  get activeFilterCount(): number {
    let count = 0;
    if (this.mediaFilter !== ALL_MEDIA) count += 1;
    if (this.languageFilter !== 'all') count += 1;
    if (this.selectedSource !== ALL_SOURCES) count += 1;
    if (this.downloadableOnly) count += 1;
    if (this.formatFilter !== 'all') count += 1;
    if (this.sortOrder !== 'relevance') count += 1;
    return count;
  }

  /** Browse rails in stable index order; `Hidden` rails render nothing. */
  get rails(): DiscoverRailState[] {
    return this.railsState.rails;
  }

  /** False once any rail observed a connectivity failure. */
  get isOnline(): boolean {
    return this.railsState.isOnline;
  }

  setQuery(query: string): void {
    this.query = query;
    if (query.trim() === '') {
      this.resetToIdle();
    }
  }

  /**
   * One page of the active media-type & source branch.
   * - Unified `"Internet Archive"` queries `builtin:internet-archive-ebooks`
   *   (books), `builtin:internet-archive` (audiobooks), or both merged (`all`).
   * - Dedicated per-source catalogs (LibriVox, Standard Ebooks, Gutenberg OPDS,
   *   Wikisource, DOAB/OAPEN) route through `searchSource` when selected.
   * - Otherwise: Audiobooks query LibriVox + Internet Archive Audio; Books keeps
   *   the composite keyword search; All merges text + audiobooks.
   */
  private async fetchSearchPage(page: number): Promise<PagedResult> {
    const filters = this.activeCatalogFilters();
    const empty: PagedResult = { results: [], nexoPage: null, totalCount: 0 };
    const searchText = (): Promise<PagedResult> =>
      filters !== undefined
        ? this.provider.search(this.query, page, filters)
        : this.provider.search(this.query, page);
    const searchSingleSource = (
      sourceId: CatalogSource,
      sourceFilters: CatalogFilterOptions | undefined,
    ): Promise<PagedResult> => {
      if (typeof this.provider.searchSource !== 'function') return Promise.resolve(empty);
      return sourceFilters !== undefined
        ? this.provider.searchSource(sourceId, this.query, page, sourceFilters)
        : this.provider.searchSource(sourceId, this.query, page);
    };
    const searchAudiobooks = async (): Promise<PagedResult> => {
      const [libriVoxPage, archivePage] = await Promise.all([
        searchSingleSource(BUILTIN_LIBRIVOX, filters),
        searchSingleSource(BUILTIN_INTERNET_ARCHIVE, filters).catch(() => empty),
      ]);
      return {
        results: mergeResults(libriVoxPage.results, archivePage.results),
        totalCount: libriVoxPage.totalCount + archivePage.totalCount,
        nexoPage: libriVoxPage.nexoPage ?? archivePage.nexoPage,
      };
    };

    if (isInternetArchiveSource(this.selectedSource)) {
      if (this.mediaFilter === 'book') {
        return searchSingleSource(BUILTIN_INTERNET_ARCHIVE_EBOOKS, filters);
      }
      if (this.mediaFilter === 'audiobook') {
        return searchSingleSource(BUILTIN_INTERNET_ARCHIVE, filters);
      }
      const [ebooksRes, audioRes] = await Promise.allSettled([
        searchSingleSource(BUILTIN_INTERNET_ARCHIVE_EBOOKS, filters),
        searchSingleSource(BUILTIN_INTERNET_ARCHIVE, filters),
      ]);
      if (ebooksRes.status === 'rejected' && audioRes.status === 'rejected') {
        throw ebooksRes.reason;
      }
      const ebooksPage = ebooksRes.status === 'fulfilled' ? ebooksRes.value : empty;
      const audioPage = audioRes.status === 'fulfilled' ? audioRes.value : empty;
      return {
        results: [...ebooksPage.results, ...audioPage.results],
        totalCount: ebooksPage.totalCount + audioPage.totalCount,
        nexoPage: ebooksPage.nexoPage ?? audioPage.nexoPage,
      };
    }

    if (this.selectedSource === BUILTIN_LIBRIVOX) {
      if (this.mediaFilter === 'book') return empty;
      return searchSingleSource(BUILTIN_LIBRIVOX, filters);
    }

    if (
      this.selectedSource === BUILTIN_STANDARD_EBOOKS ||
      this.selectedSource === BUILTIN_GUTENBERG_OPDS ||
      this.selectedSource === BUILTIN_WIKISOURCE ||
      this.selectedSource === BUILTIN_DOAB_OAPEN
    ) {
      if (this.mediaFilter === 'audiobook') return empty;
      return searchSingleSource(this.selectedSource as CatalogSource, filters);
    }

    if (this.mediaFilter === 'audiobook') {
      return searchAudiobooks();
    }
    if (this.mediaFilter === 'book') {
      return searchText();
    }
    const [textPage, audioPage] = await Promise.all([searchText(), searchAudiobooks()]);
    return {
      results: [...textPage.results, ...audioPage.results],
      totalCount: textPage.totalCount + audioPage.totalCount,
      nexoPage: textPage.nexoPage ?? audioPage.nexoPage,
    };
  }

  async searchFirstPage(): Promise<void> {
    if (this.query.trim() === '') {
      this.resetToIdle();
      return;
    }
    this.status = 'loading';
    this.errorCode = null;
    this.lastAttemptedPage = 1;
    try {
      const page = await this.fetchSearchPage(1);
      const deduped = deduplicateCatalogBooksByTitle(page.results);
      this.books = deduped;
      this.totalCount = page.totalCount;
      this.nextPage = page.nexoPage;
      this.activePage = 1;
      this.status = deduped.length === 0 ? 'empty' : 'loaded';
    } catch (err) {
      const code = catalogCodeOf(err);
      this.errorCode = code;
      this.status = statusForCode(code);
    }
  }

  async loadNextPage(): Promise<void> {
    const page = this.nextPage;
    if (page == null || this.status === 'loading' || this.status === 'loadingMore') {
      return;
    }
    this.status = 'loadingMore';
    this.lastAttemptedPage = page;
    try {
      const result = await this.fetchSearchPage(page);
      this.books = deduplicateCatalogBooksByTitle([...this.books, ...result.results]);
      this.totalCount = result.totalCount;
      this.nextPage = result.nexoPage;
      this.activePage = page;
      this.errorCode = null;
      this.status = 'loaded';
    } catch (err) {
      const code = catalogCodeOf(err);
      this.errorCode = code;
      this.status = statusForCode(code);
    }
  }

  /**
   * Open a detail sheet. A `CatalogBook` seeds the sheet synchronously from the
   * card's full payload and paints `loaded` with no round-trip; the provider
   * call then runs as background enrichment whose success replaces the seed and
   * whose failure leaves it in place. A bare id (direct callers, retries) keeps
   * the original loading → fetch path.
   */
  async openDetail(bookOrId: CatalogBook | string): Promise<void> {
    this.listenNowError = null;
    const seed = typeof bookOrId === 'string' ? null : bookOrId;
    const id = typeof bookOrId === 'string' ? bookOrId : bookOrId.id;
    // Preserve any in-flight background download; mirror its live progress if reopening the same book.
    this.syncDetailDownloadFromActive(id);
    this.lastDetailId = id;
    this.lastDetailSeed = seed;
    // Supersede any enrichment still in flight for a previously opened book.
    const generation = (this.detailGeneration += 1);
    if (seed) {
      this.detail = seed;
      this.detailStatus = 'loaded';
      this.detailEnriching = true;
    } else {
      this.detail = null;
      this.detailStatus = 'loading';
      this.detailEnriching = false;
    }
    const enrichTask = (async () => {
      let enriched: CatalogBook;
      try {
        enriched = await this.provider.getDetails(id);
      } catch (err) {
        // A superseded open must never touch the current sheet.
        if (this.detailGeneration !== generation) return;
        // With a seed, enrichment is best-effort: the card's payload stays on
        // screen instead of blanking the sheet the user is already reading.
        if (seed) return;
        const code = catalogCodeOf(err);
        // Offline is its own state: the detail sheet shows connectivity copy plus
        // a retry, not the generic "catalog unavailable" message.
        this.detailStatus =
          code === 'NOT_FOUND' ? 'notFound' : isOfflineCatalogCode(code) ? 'offline' : 'error';
        return;
      }
      if (this.detailGeneration !== generation) return;
      this.detail = enriched;
      this.detailStatus = 'loaded';
      // DISC-04c: additionally resolve the book's Gutendex download/PD and Open
      // Library work/IA authorities, once per book. This runs after the seed and
      // the enrichment are already painted, so it never delays or replaces them;
      // a failure or a superseded generation leaves the sheet exactly as it is.
      await this.resolveAuthorities(enriched, generation);
    })().finally(() => {
      if (this.detailGeneration === generation) {
        this.detailEnriching = false;
        this.detailEnrichPromise = null;
      }
    });
    this.detailEnrichPromise = enrichTask;
    await enrichTask;
  }

  /**
   * Warm the detail cache from card intent (hover/focus). Fire-and-forget: it
   * never touches visible state — `detail`, `detailStatus` and `errorCode` are
   * left alone and every failure is swallowed. It skips an id whose detail is
   * already open or loading, dedupes ids already in flight, and drops new
   * intent once `DISCOVER_PREFETCH_CONCURRENCY` requests are running so a rail
   * sweep cannot issue one request per card. A late result is inert: nothing is
   * written, so a superseded prefetch cannot mutate the sheet.
   */
  prefetchDetail(book: CatalogBook): void {
    const id = book.id;
    // A real open is already fetching this id; never race it.
    if (this.detailStatus !== 'closed' && (this.detail?.id === id || this.lastDetailId === id)) {
      return;
    }
    if (this.prefetchInFlight.has(id)) return;
    if (this.prefetchInFlight.size >= DISCOVER_PREFETCH_CONCURRENCY) return;
    this.prefetchInFlight.add(id);
    void this.provider
      .getDetails(id, { background: true })
      .catch(() => undefined)
      .finally(() => {
        this.prefetchInFlight.delete(id);
      });
  }

  /** Re-open the last requested detail (the offline/error retry affordance). */
  async retryDetail(): Promise<void> {
    if (this.lastDetailId === null) return;
    await this.openDetail(this.lastDetailSeed ?? this.lastDetailId);
  }

  dismissDetail(): void {
    // Supersede an in-flight enrichment so a closed sheet cannot reopen itself.
    // Active downloads keep running in the background until completion.
    this.detailGeneration += 1;
    this.detail = null;
    this.detailStatus = 'closed';
    this.detailEnriching = false;
    this.detailEnrichPromise = null;
    this.lastDetailSeed = null;
    this.syncDetailDownloadFromActive(null);
  }

  /**
   * Ensure seeded detail enrichment finished (and for an audiobook still missing
   * tracks after a transient failure, try one fresh `getDetails` fetch) before
   * starting a download or stream.
   */
  private async ensureDetailReadyForTransfer(): Promise<CatalogBook | null> {
    const generation = this.detailGeneration;
    if (this.detailEnrichPromise !== null) {
      await this.detailEnrichPromise.catch(() => undefined);
      if (this.detailGeneration !== generation) return null;
    }
    let book = this.detail;
    if (book && book.mediaType === 'audiobook' && (book.tracks ?? []).length === 0) {
      this.detailEnriching = true;
      try {
        const refreshed = await this.provider.getDetails(book.id);
        if (this.detailGeneration !== generation) return null;
        this.detail = refreshed;
        book = refreshed;
      } catch {
        // Keep current detail; the caller will surface UNAVAILABLE_DOWNLOAD.
      } finally {
        if (this.detailGeneration === generation) this.detailEnriching = false;
      }
    }
    return book;
  }

  /**
   * Save the open audiobook into the library with empty local paths and remote
   * URLs only, then refresh the library so the caller can open the player and
   * stream immediately. Returns the local library book id on success.
   */
  async listenNow(): Promise<string | null> {
    if (this.listenNowInFlight) return null;
    const initial = this.detail;
    if (!initial || initial.mediaType !== 'audiobook') return null;
    this.listenNowInFlight = true;
    this.listenNowError = null;
    this.resetDownload();
    try {
      const book = await this.ensureDetailReadyForTransfer();
      if (!book || book.mediaType !== 'audiobook') return null;
      if ((book.tracks ?? []).length === 0) {
        this.listenNowError = 'UNAVAILABLE_DOWNLOAD';
        return null;
      }
      const result = await importDiscoverAudiobookStreaming(
        book,
        this.downloadPorts.audiobookImport,
      );
      if (!result.ok || !result.bookId) {
        this.listenNowError = result.error;
        return null;
      }
      await this.refreshLibraryAfterImport();
      return result.bookId;
    } finally {
      this.listenNowInFlight = false;
    }
  }

  /**
   * Transfer the open detail book through the backend port, then import the
   * resulting local file into the library. When `option` is supplied, downloads
   * that selected format/URL; otherwise uses the book's default `downloadUrl`.
   * Progress reports received bytes; cancel aborts the backend transfer so a
   * halted transfer never reaches persistence.
   */
  async startDownload(option?: DownloadFormatOption): Promise<void> {
    if (this.downloadState === 'downloading' || this.downloadState === 'importing') return;
    const book = await this.ensureDetailReadyForTransfer();
    if (book?.mediaType === 'audiobook') {
      await this.startAudiobookDownload(book);
      return;
    }
    // If enrichment replaced guessed URLs (e.g. Internet Archive eBooks metadata),
    // prefer the enriched URL matching the requested format.
    const enrichedOptions = book?.formats ? resolveDownloadOptions(book.formats) : [];
    const resolvedOption = option
      ? (enrichedOptions.find((candidate) => candidate.format === option.format) ?? option)
      : null;
    const url = resolvedOption ? resolvedOption.url : (book?.downloadUrl ?? null);
    if (!book || !url || url.trim() === '') {
      this.downloadState = 'error';
      this.downloadError = 'UNAVAILABLE_DOWNLOAD';
      return;
    }
    const format =
      resolvedOption?.format ??
      enrichedOptions.find((candidate) => candidate.url === url)?.format ??
      'epub';
    this.lastDownloadOption = resolvedOption ?? null;
    await this.startDownloadUrl(book, url, format);
  }

  /**
   * Start a transfer of `url` for `book` on the single download machine.
   * `downloading` → `importing` → `imported`, plus `error` and `cancelled`;
   * the backend byte source replaces the previous webview fetch. The backend's
   * temp file is discarded best-effort on success and on a failed import, so
   * retries never accumulate leftovers.
   */
  async startDownloadUrl(book: CatalogBook, url: string, format: string = 'epub'): Promise<void> {
    if (!book || this.activeDownloadControl.has(book.id)) return;
    const trimmed = typeof url === 'string' ? url.trim() : '';
    if (trimmed === '') {
      if (this.detail?.id === book.id) {
        this.downloadState = 'error';
        this.downloadError = 'UNAVAILABLE_DOWNLOAD';
      }
      return;
    }
    const transferId = crypto.randomUUID();
    const transfer = this.downloadPorts.transfer ?? defaultDownloadTransfer;
    const control: ActiveDownloadControl = {
      transferId,
      kind: 'book',
      cancelRequested: false,
    };
    this.activeDownloadControl.set(book.id, control);
    this.upsertActiveDownload({
      bookId: book.id,
      title: book.title,
      kind: 'book',
      transferId,
      status: 'downloading',
      progressBytes: 0,
      progressTotal: null,
      progressFraction: 0,
      chaptersCompleted: 0,
      chaptersTotal: 0,
      percent: null,
    });
    if (this.detail?.id === book.id) {
      this.downloadState = 'downloading';
      this.downloadError = null;
      this.progressBytes = 0;
      this.progressTotal = null;
      this.progressFraction = 0;
      this.progressChaptersCompleted = 0;
      this.progressChaptersTotal = 0;
    }
    try {
      const { filePath } = await transfer.download(
        { transferId, url: trimmed, format },
        (done, total) => {
          const percent = computeDownloadPercent('book', done, total, 0, 0, 0);
          this.updateActiveDownload(book.id, {
            progressBytes: done,
            progressTotal: total,
            percent,
          });
          if (this.detail?.id === book.id) {
            this.progressBytes = done;
            this.progressTotal = total;
          }
        },
      );
      if (control.cancelRequested) {
        this.settleCancelled(book.id, filePath);
        return;
      }
      this.updateActiveDownload(book.id, { status: 'importing' });
      if (this.detail?.id === book.id) {
        this.downloadState = 'importing';
      }
      const result = await importDiscoverFile(book, filePath, this.downloadPorts, format);
      if (result.ok) {
        if (this.detail?.id === book.id) {
          this.downloadState = 'imported';
          this.downloadError = null;
        }
        playUiSound('milestone');
        notifyDownloadCompleted(book.title);
        this.discardDownloadedFile(filePath);
        // The import landed a library row, but the module singleton was seeded
        // at boot. Refresh best-effort so the shelf reflects it immediately;
        // a refresh failure must never turn a successful download into one.
        await this.refreshLibraryAfterImport();
      } else {
        if (this.detail?.id === book.id) {
          this.downloadState = 'error';
          this.downloadError = result.error;
        }
        // A failed import must not strand the transfer file: each retry mints a
        // fresh id, so keeping it would accumulate one download per attempt.
        this.discardDownloadedFile(filePath);
      }
    } catch (err) {
      if (control.cancelRequested || isDownloadCancelled(err)) {
        if (this.detail?.id === book.id) {
          this.downloadState = 'cancelled';
          this.downloadError = null;
        }
      } else if (this.detail?.id === book.id) {
        this.downloadState = 'error';
        this.downloadError = describeError(err);
      }
    } finally {
      this.removeActiveDownload(book.id, transferId);
    }
  }

  /**
   * Download every chapter of an audiobook through the native multi-track
   * pipeline, then persist the row, tracks, cover and cloud mirror.
   */
  private async startAudiobookDownload(book: CatalogBook): Promise<void> {
    if (this.activeDownloadControl.has(book.id)) return;
    const tracks = book.tracks ?? [];
    if (tracks.length === 0) {
      if (this.detail?.id === book.id) {
        this.downloadState = 'error';
        this.downloadError = 'UNAVAILABLE_DOWNLOAD';
      }
      return;
    }
    const transferId = crypto.randomUUID();
    const transfer = this.downloadPorts.audiobookTransfer ?? defaultAudiobookDownload;
    const control: ActiveDownloadControl = {
      transferId,
      kind: 'audiobook',
      cancelRequested: false,
    };
    this.activeDownloadControl.set(book.id, control);
    this.upsertActiveDownload({
      bookId: book.id,
      title: book.title,
      kind: 'audiobook',
      transferId,
      status: 'downloading',
      progressBytes: 0,
      progressTotal: null,
      progressFraction: 0,
      chaptersCompleted: 0,
      chaptersTotal: tracks.length,
      percent: 0,
    });
    if (this.detail?.id === book.id) {
      this.downloadState = 'downloading';
      this.downloadError = null;
      this.progressBytes = 0;
      this.progressTotal = null;
      this.progressFraction = 0;
      this.progressChaptersCompleted = 0;
      this.progressChaptersTotal = tracks.length;
    }
    try {
      const localId = await resolveAudiobookLocalId(book);
      const outcome = await transfer.download(
        {
          transferId,
          bookId: localId,
          coverUrl: book.coverUrl,
          tracks: tracks.map((track) => ({
            index: track.index,
            remoteUrl: track.remoteUrl,
            byteSize: track.byteSize,
          })),
        },
        (progress) => {
          const totalBytes = progress.totalBytes > 0 ? progress.totalBytes : null;
          const percent = computeDownloadPercent(
            'audiobook',
            progress.bytesDownloaded,
            totalBytes,
            progress.fraction,
            progress.chaptersCompleted,
            progress.totalChapters,
          );
          this.updateActiveDownload(book.id, {
            chaptersCompleted: progress.chaptersCompleted,
            chaptersTotal: progress.totalChapters,
            progressBytes: progress.bytesDownloaded,
            progressTotal: totalBytes,
            progressFraction: progress.fraction,
            percent,
          });
          if (this.detail?.id === book.id) {
            this.progressChaptersCompleted = progress.chaptersCompleted;
            this.progressChaptersTotal = progress.totalChapters;
            this.progressBytes = progress.bytesDownloaded;
            this.progressTotal = totalBytes;
            this.progressFraction = progress.fraction;
          }
        },
      );
      if (control.cancelRequested) {
        this.settleCancelled(book.id);
        return;
      }
      this.updateActiveDownload(book.id, { status: 'importing' });
      if (this.detail?.id === book.id) {
        this.downloadState = 'importing';
      }
      const result = await importDiscoverAudiobook(
        book,
        outcome,
        this.downloadPorts.audiobookImport,
        localId,
      );
      if (result.ok) {
        if (this.detail?.id === book.id) {
          this.downloadState = 'imported';
          this.downloadError = null;
        }
        playUiSound('milestone');
        notifyDownloadCompleted(book.title);
        await this.refreshLibraryAfterImport();
      } else if (this.detail?.id === book.id) {
        this.downloadState = 'error';
        this.downloadError = result.error;
      }
    } catch (err) {
      if (control.cancelRequested || isAudiobookDownloadCancelled(err)) {
        if (this.detail?.id === book.id) {
          this.downloadState = 'cancelled';
          this.downloadError = null;
        }
      } else if (this.detail?.id === book.id) {
        this.downloadState = 'error';
        this.downloadError = describeError(err);
      }
    } finally {
      this.removeActiveDownload(book.id, transferId);
    }
  }

  /**
   * Cancel an in-flight backend transfer (the single cancel path). The halted
   * transfer settles as `cancelled` and is never imported.
   */
  cancelDownload(bookId?: string): void {
    const targetId = bookId ?? this.detail?.id ?? null;
    if (!targetId) return;
    const control = this.activeDownloadControl.get(targetId);
    const entry = this.activeDownloads.find((item) => item.bookId === targetId);
    if (!control || !entry || entry.status !== 'downloading') return;
    control.cancelRequested = true;
    const transfer =
      control.kind === 'audiobook'
        ? (this.downloadPorts.audiobookTransfer ?? defaultAudiobookDownload)
        : (this.downloadPorts.transfer ?? defaultDownloadTransfer);
    void transfer.cancel(control.transferId).catch(() => undefined);
  }

  /** Re-run the last failed or halted transfer for the same open book. */
  async retryDownload(): Promise<void> {
    if (this.downloadState !== 'error' && this.downloadState !== 'cancelled') return;
    await this.startDownload(this.lastDownloadOption ?? undefined);
  }

  async retry(): Promise<void> {
    if (this.lastAttemptedPage <= 1) {
      await this.searchFirstPage();
      return;
    }
    this.nextPage = this.lastAttemptedPage;
    await this.loadNextPage();
  }

  /**
   * Live source list for the hero pill (`En línea · N fuentes` where
   * N = the returned length). Pure read-through, no I/O.
   *
   * The same list also feeds the source filter row, so the selection is
   * reconciled here: a selected source that vanished from the build (a
   * key-gated Google Books, an unregistered registry source) degrades to "all"
   * rather than leaving the row stuck on a chip nobody can see.
   */
  refreshSources(): CatalogSourceInfo[] {
    const sources = this.provider.listSources();
    this.selectedSource = reconcileSourceFilter(this.selectedSource, sources);
    return sources;
  }

  /**
   * Select a source (or `ALL_SOURCES`). Unifies `builtin:internet-archive` and
   * `builtin:internet-archive-ebooks` under the single canonical id. Re-runs an
   * active search so per-source catalogs (like Internet Archive) answer
   * directly; idle rail browsing remains pure client-side narrowing.
   */
  selectSource(source: DiscoverSourceFilter): void {
    const next = source === null ? ALL_SOURCES : canonicalSourceFilterId(source);
    if (this.selectedSource === next) return;
    this.selectedSource = next;
    if (this.query.trim() !== '' && this.status !== 'idle') {
      void this.searchFirstPage();
    }
  }

  /**
   * Select a language filter, persist to localStorage, and reload BOTH idle
   * rails and any active search or open rail scope so upstream catalogs return
   * books in the selected language.
   */
  setLanguageFilter(language: DiscoverLanguageFilter): void {
    if (this.languageFilter === language) return;
    this.languageFilter = language;
    writePersistedLanguageFilter(language);
    this.railsState.setFilters(this.railCatalogFilters());
    void this.railsState.reloadForFilterChange();
    if (this.query.trim() !== '' && this.status !== 'idle') {
      void this.searchFirstPage();
    }
    if (this.railsState.scope !== null) {
      void this.railsState.reloadScope();
    }
  }

  /** Sync the app UI language to the rails state (for the app-language audiobook rail). */
  setAppLanguage(language: CatalogLanguageCode): void {
    this.railsState.setAppLanguage(language);
  }

  /** Toggle the client-side downloadable-only filter. */
  setDownloadableOnly(enabled: boolean): void {
    this.downloadableOnly = enabled;
  }

  /** Select a downloadable format filter (`'all'` | `'epub'` | `'pdf'` | `'html'` | `'txt'`). */
  setFormatFilter(format: DiscoverFormatFilter): void {
    this.formatFilter = format;
  }

  /**
   * Select the media-type filter (`all` | `book` | `audiobook`).
   * - When a search query is active, re-runs search for the selected media mode.
   * - When idle (blank query), all three modes render curated rails
   *   (interleaved in `all`, up to 5 book rails in `book`, 4 audiobook rails
   *   in `audiobook`).
   */
  setMediaFilter(media: DiscoverMediaFilter): void {
    if (this.mediaFilter === media) return;
    this.mediaFilter = media;
    if (this.query.trim() !== '') {
      void this.searchFirstPage();
      return;
    }
    if (this.status !== 'idle') {
      this.resetToIdle();
    }
  }

  /**
   * Select sort order for search results and opened sections, re-fetching the
   * active view when needed.
   */
  setSortOrder(sort: CatalogSortOrder): void {
    if (this.sortOrder === sort) return;
    this.sortOrder = sort;
    this.railsState.setScopeSort(sort);
    if (this.query.trim() !== '' && this.status !== 'idle') {
      void this.searchFirstPage();
    }
    if (this.railsState.scope !== null) {
      void this.railsState.reloadScope();
    }
  }

  /** Reset all Discover filters back to their defaults, reloading if server filters changed. */
  clearFilters(): void {
    const languageChanged = this.languageFilter !== 'all';
    const sortChanged = this.sortOrder !== 'relevance';
    const mediaChanged = this.mediaFilter !== ALL_MEDIA;
    this.languageFilter = 'all';
    this.mediaFilter = ALL_MEDIA;
    this.selectedSource = ALL_SOURCES;
    this.downloadableOnly = false;
    this.formatFilter = 'all';
    this.sortOrder = 'relevance';
    if (languageChanged) {
      writePersistedLanguageFilter('all');
      this.railsState.setFilters(undefined);
      void this.railsState.reloadForFilterChange();
    }
    if (sortChanged) {
      this.railsState.setScopeSort('relevance');
    }
    if (mediaChanged && this.query.trim() === '' && this.status !== 'idle') {
      this.resetToIdle();
    }
    if (languageChanged || sortChanged || mediaChanged) {
      if (this.query.trim() !== '' && this.status !== 'idle') {
        void this.searchFirstPage();
      }
      if (this.railsState.scope !== null) {
        void this.railsState.reloadScope();
      }
    }
  }

  /**
   * Apply active client-side filters (source, language safety check,
   * downloadable-only, and format) to a list of books.
   */
  applyClientFilters(books: CatalogBook[]): CatalogBook[] {
    let filtered = books.filter((book) => matchesMediaType(book, this.mediaFilter));
    filtered = filterBooksBySource(filtered, this.selectedSource);
    const lang: CatalogLanguageCode | null =
      this.languageFilter === 'all' ? null : this.languageFilter;
    if (lang !== null) {
      filtered = filtered.filter((book) => matchesBookLanguage(book, lang));
    }
    if (this.downloadableOnly) {
      filtered = filtered.filter(isBookDownloadable);
    }
    if (this.formatFilter !== 'all') {
      const fmt = this.formatFilter;
      filtered = filtered.filter((book) => matchesBookFormat(book, fmt));
    }
    return filtered;
  }

  private activeCatalogFilters(): CatalogFilterOptions | undefined {
    const language = this.languageFilter === 'all' ? null : this.languageFilter;
    const sort = this.sortOrder !== 'relevance' ? this.sortOrder : undefined;
    if (!language && !sort) return undefined;
    return {
      ...(language ? { language } : {}),
      ...(sort ? { sort } : {}),
    };
  }

  private railCatalogFilters(): CatalogFilterOptions | undefined {
    return this.languageFilter === 'all' ? undefined : { language: this.languageFilter };
  }

  /** Load the rail set once per session; a settled set is reused on remount. */
  async ensureRailsLoaded(): Promise<void> {
    await this.railsState.ensureLoaded();
  }

  /** Re-resolve every rail of the index-stable 3-rail plan. */
  async refreshRails(): Promise<void> {
    await this.railsState.refreshRails();
  }

  /** Advance the curated genre window and reload only the topic shelves. */
  async rotateTopics(): Promise<void> {
    await this.railsState.rotateTopics();
  }

  /** Re-resolve only the rail at `index`; other rails keep their content. */
  async retryRail(index: number): Promise<void> {
    await this.railsState.retryRail(index);
  }

  /** Re-resolve only the rails of one failed source; other rails are untouched. */
  async retryRailGroup(group: DiscoverRailSource): Promise<void> {
    await this.railsState.retryRailGroup(group);
  }

  /** Hide one grouped failure notice for the rest of the session. */
  dismissRailGroup(group: DiscoverRailSource): void {
    this.railsState.dismissRailGroup(group);
  }

  /** Open the rail-scoped browse view for a rail header ("Ver todo"). */
  async openRailScope(scope: DiscoverBrowseScope): Promise<void> {
    await this.railsState.openScope(scope);
  }

  /** Append the next page of the open rail scope. */
  async loadRailScopeNextPage(): Promise<void> {
    await this.railsState.loadScopeNextPage();
  }

  /** Leave the rail-scoped browse view. */
  closeRailScope(): void {
    this.railsState.closeScope();
  }

  /**
   * Release rail retry timers and the connectivity listener. The screen shares
   * one app-lifetime state, so production never disposes; teardown paths and
   * tests do, so a discarded instance leaves no orphan timer or listener.
   */
  dispose(): void {
    this.railsState.dispose();
  }

  /**
   * DISC-04c additional enrichment: resolve the open book's authorities on the
   * provider (best-effort, once per book — the provider caches under the detail
   * key). Never blocks the painted sheet: it runs after the seed and the
   * enrichment are already on screen, and a rejection or a superseded open
   * leaves `detail` and `detailStatus` alone.
   */
  private async resolveAuthorities(book: CatalogBook, generation: number): Promise<void> {
    const resolve = this.provider.resolveBookAuthorities;
    if (typeof resolve !== 'function') return;
    try {
      const resolved = await resolve.call(this.provider, book);
      if (this.detailGeneration !== generation) return;
      if (resolved !== book) this.detail = resolved;
    } catch {
      // Best-effort: the seeded/enriched detail stays exactly as painted.
    }
  }

  private resetToIdle(): void {
    this.books = [];
    this.totalCount = 0;
    this.nextPage = null;
    this.activePage = 0;
    this.errorCode = null;
    this.status = 'idle';
    this.lastAttemptedPage = 0;
  }

  /** Best-effort removal of the backend's temp file; never affects the UI state. */
  private discardDownloadedFile(filePath: string): void {
    void discardRemoteDownload(filePath).catch(() => undefined);
  }

  /**
   * Best-effort library refresh after a successful import. A rejecting hook is
   * logged only: the transfer already reached persistence, so the machine stays
   * `imported` and the UI keeps reporting success.
   */
  private async refreshLibraryAfterImport(): Promise<void> {
    if (!this.onLibraryRefreshNeeded) return;
    try {
      await this.onLibraryRefreshNeeded();
    } catch (err) {
      logger.error(
        '[Discover] library refresh after import failed (non-fatal):',
        { error: describeError(err) },
        'import',
      );
    }
  }

  /** Settle a transfer the user cancelled after the backend had finished it. */
  private settleCancelled(bookId: string, filePath?: string): void {
    if (this.detail?.id === bookId) {
      this.downloadState = 'cancelled';
      this.downloadError = null;
    }
    if (filePath) this.discardDownloadedFile(filePath);
  }

  private upsertActiveDownload(entry: ActiveDiscoverDownload): void {
    const index = this.activeDownloads.findIndex((item) => item.bookId === entry.bookId);
    if (index >= 0) {
      this.activeDownloads = [
        ...this.activeDownloads.slice(0, index),
        entry,
        ...this.activeDownloads.slice(index + 1),
      ];
    } else {
      this.activeDownloads = [...this.activeDownloads, entry];
    }
  }

  private updateActiveDownload(
    bookId: string,
    patch: Partial<Omit<ActiveDiscoverDownload, 'bookId' | 'transferId' | 'kind' | 'title'>>,
  ): void {
    const index = this.activeDownloads.findIndex((item) => item.bookId === bookId);
    if (index < 0) return;
    const current = this.activeDownloads[index]!;
    this.activeDownloads = [
      ...this.activeDownloads.slice(0, index),
      { ...current, ...patch },
      ...this.activeDownloads.slice(index + 1),
    ];
  }

  private removeActiveDownload(bookId: string, transferId: string): void {
    const control = this.activeDownloadControl.get(bookId);
    if (control?.transferId === transferId) {
      this.activeDownloadControl.delete(bookId);
    }
    this.activeDownloads = this.activeDownloads.filter(
      (item) => !(item.bookId === bookId && item.transferId === transferId),
    );
  }

  private syncDetailDownloadFromActive(bookId: string | null): void {
    const active = bookId ? this.activeDownloads.find((item) => item.bookId === bookId) : undefined;
    if (active) {
      this.downloadState = active.status;
      this.downloadError = null;
      this.progressBytes = active.progressBytes;
      this.progressTotal = active.progressTotal;
      this.progressFraction = active.progressFraction;
      this.progressChaptersCompleted = active.chaptersCompleted;
      this.progressChaptersTotal = active.chaptersTotal;
      return;
    }
    this.resetDownload();
  }

  private resetDownload(): void {
    this.lastDownloadOption = null;
    this.downloadState = 'idle';
    this.downloadError = null;
    this.progressBytes = 0;
    this.progressTotal = null;
    this.progressFraction = 0;
    this.progressChaptersCompleted = 0;
    this.progressChaptersTotal = 0;
  }
}

function statusForCode(code: CatalogErrorCode): DiscoverStatus {
  return isOfflineCatalogCode(code) ? 'offline' : 'error';
}

export const discoverState = new DiscoverDomainState();
export { DiscoverDomainState };
