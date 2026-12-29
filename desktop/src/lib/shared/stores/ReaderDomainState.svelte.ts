import { spineChapterFromLocator } from '$lib/features/reader/chrome/spineToToc';
import { correctedNowIso, correctedNowMs } from '$lib/shared/stores/clockOffset.svelte';
import type { ReaderBook, ReadingSessionInput, SaveProgressInput } from '$lib/shared/types';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';
import { SupabaseProgressSync } from '$lib/shared/sync/SupabaseProgressSync';
import type { SupabaseProgressRow } from '$lib/shared/sync/SupabaseProgressSync';
import { readerSyncState } from './ReaderSyncState.svelte';
import {
  isValidSessionProgressEvent,
  MIN_SESSION_DURATION_SECONDS,
} from './readingSessionValidator';
import type { ViewerPort } from '$lib/shared/ports/ViewerPort';
import type { LibraryPort } from '$lib/shared/ports/LibraryPort';
import { TauriViewerAdapter } from '$lib/shared/ports/adapters/tauri/TauriViewerAdapter';
import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
import { createPdfDocument } from '$lib/features/reader/viewer-pdf/pdfStreaming';
import { logger } from '$lib/shared/logger/Logger';
import { parseBookFormat } from '$lib/shared/books/bookFormat';
import { bookUserState } from '$lib/shared/services/BookUserStateService.svelte';
import { finishPrompt } from '$lib/shared/stores/FinishPromptState.svelte';
import { fileNameOf } from '$lib/shared/sync/pdfProgress';
import {
  fixedPageLocalProgress,
  fixedPageOpenPage,
  fixedPageProgressOf,
  type FixedPageFormat,
} from '$lib/shared/sync/fixedPageProgress';

const outboxDao = new SyncOutboxDao();

class ReaderDomainState {
  private readonly viewerPort: ViewerPort;
  private readonly libraryPort: LibraryPort;

  // ─── State (lifecycle only) ───
  activeReadingBookId = $state<string | null>(null);
  cfiLocation = $state('');
  percentage = $state(0);
  locatorJson = $state<string | null>(null);
  readerError = $state<string | null>(null);
  isFullscreen = $state(false);

  // Delegated version — sync owns the reactive bump
  get highlightsVersion(): number {
    return readerSyncState.highlightsVersion;
  }
  set highlightsVersion(v: number) {
    readerSyncState.highlightsVersion = v;
  }

  onStatsRefreshNeeded: ((bookId: string) => Promise<void>) | null = null;
  onPageChangeCallback: ((bookId: string, page: number, total: number) => void) | null = null;
  /** A PDF or CBZ opened at a page other than the one its book row held. */
  onPdfPageRestored: ((bookId: string, page: number) => void) | null = null;
  private readonly pdfFileNames = new Map<string, string>();
  private readonly fixedPageFormats = new Map<string, FixedPageFormat>();

  // Expose sync appliedRemote for dedupe checks (read-only proxy)
  get appliedRemote(): Map<string, string> {
    return readerSyncState.appliedRemote;
  }

  // openEpoch stays in domain (lifecycle)
  private openEpoch = 0;

  // ─── Validation — delegated to validator ───
  isValidSessionProgressEvent(event: {
    startedAt: string;
    endedAt?: string;
    durationSeconds: number;
    startPercentage?: number;
    endPercentage?: number;
  }): boolean {
    return isValidSessionProgressEvent(event as never);
  }

  // ─── Sync hooks wiring ───
  constructor(deps: { viewerPort?: ViewerPort; libraryPort?: LibraryPort } = {}) {
    this.viewerPort = deps.viewerPort ?? new TauriViewerAdapter();
    this.libraryPort = deps.libraryPort ?? new TauriLibraryAdapter();
    readerSyncState.injectDomainHooks({
      applyRemoteProgress: (p) => this.applyRemoteProgress(p),
      getActiveReadingBookId: () => this.activeReadingBookId,
      onStatsRefreshNeeded: () => this.onStatsRefreshNeeded,
    });
  }

  // ─── Reading lifecycle ───
  async startReading(book: ReaderBook): Promise<void> {
    const epoch = ++this.openEpoch;
    this.activeReadingBookId = book.id;
    const format = parseBookFormat(book.format);
    if (format === 'pdf' || format === 'cbz') {
      if (format === 'pdf') {
        void createPdfDocument(book.filePath).catch(() => {});
      }
      this.pdfFileNames.set(book.id, fileNameOf(book.filePath));
      this.fixedPageFormats.set(book.id, format);
      void this.restoreFixedPage(book, format, epoch);
    }
    if (format === 'epub') {
      try {
        const progress = await this.viewerPort.getProgress(book.id);
        if (epoch !== this.openEpoch) {
          return;
        }
        this.cfiLocation = progress?.cfiLocation ?? '';
        this.percentage = progress?.percentage ?? 0;
      } catch {
        if (epoch !== this.openEpoch) {
          return;
        }
        this.cfiLocation = '';
        this.percentage = 0;
      }
      if (authState.userId) {
        const sync =
          readerSyncState.getSupabaseSync() ?? new SupabaseProgressSync(authState.userId);
        if (!readerSyncState.getSupabaseSync()) readerSyncState.setSupabaseSync(sync);
        const localUpdatedAt = await this.viewerPort
          .getProgress(book.id)
          .then((value) => value?.updatedAt ?? null)
          .catch(() => null);
        void readerSyncState.fetchAndApplyBookState(
          sync,
          book.id,
          epoch,
          localUpdatedAt,
          () => epoch !== this.openEpoch || this.activeReadingBookId !== book.id,
        );
      }
    }
  }

  /**
   * Opens a PDF or CBZ at the newer of the local and remote page. Only at open:
   * a remote page that arrives later is stored for the next open, never jumped to.
   */
  private async restoreFixedPage(
    book: ReaderBook,
    format: FixedPageFormat,
    epoch: number,
  ): Promise<void> {
    const isStale = (): boolean => epoch !== this.openEpoch || this.activeReadingBookId !== book.id;
    const local = await this.viewerPort.getProgress(book.id).catch(() => null);
    let remote: SupabaseProgressRow | null = null;
    if (authState.userId) {
      const sync = readerSyncState.getSupabaseSync() ?? new SupabaseProgressSync(authState.userId);
      if (!readerSyncState.getSupabaseSync()) readerSyncState.setSupabaseSync(sync);
      try {
        remote = await sync.fetchProgressForBook(book.id);
      } catch {
        remote = null;
      }
    }
    if (isStale()) return;
    const open = fixedPageOpenPage(format, fixedPageLocalProgress(format, local, book), remote);
    if (!open) return;
    if (open.from === 'remote' && remote) this.storeRemoteProgress(remote);
    if (open.page === book.currentPage) return;
    try {
      await this.libraryPort.updateBookProgress(book.id, open.page);
    } catch {}
    if (isStale()) return;
    this.onPdfPageRestored?.(book.id, open.page);
  }

  private applyRemoteProgress(progress: SupabaseProgressRow): void {
    this.cfiLocation = progress.cfiLocation;
    this.percentage = progress.percentage;
    this.locatorJson = progress.locatorJson ?? null;
    this.storeRemoteProgress(progress);
  }

  private storeRemoteProgress(progress: SupabaseProgressRow): void {
    readerSyncState.appliedRemote.set(`progress:${progress.bookId}`, progress.updatedAt);
    void this.viewerPort.upsertProgress({
      id: progress.id ?? crypto.randomUUID(),
      bookId: progress.bookId,
      cfiLocation: progress.cfiLocation,
      percentage: progress.percentage,
      updatedAt: progress.updatedAt,
    });
  }

  // ─── Progress ───
  async handleEpubLocationChange(
    bookId: string,
    nextLocation: string,
    nextPercentage: number,
  ): Promise<void> {
    this.cfiLocation = nextLocation;
    this.percentage = Math.max(0, Math.min(100, nextPercentage));
    const payload: SaveProgressInput = {
      bookId,
      cfiLocation: nextLocation,
      percentage: this.percentage,
      chapterIndex: spineChapterFromLocator(nextLocation),
    };
    try {
      await this.viewerPort.saveProgress(payload);
      void this.onReadingProgress(bookId, this.percentage);
      if (authState.userId) {
        const outboxPayload = {
          userId: authState.userId,
          bookId,
          cfiLocation: nextLocation,
          percentage: this.percentage,
          locatorJson: this.locatorJson,
          updatedAt: correctedNowIso(),
        };
        void outboxDao.addCoalesced(
          'READING_PROGRESS',
          bookId,
          'UPSERT',
          JSON.stringify(outboxPayload),
        );
      }
    } catch {}
    void this.onStatsRefreshNeeded?.(bookId);
  }

  private baselineProgress = new Map<string, number>();
  private manualToReadChecked = new Set<string>();

  /** Status stays derived from progress; only a manual "to read" is released once progress grows. */
  private async onReadingProgress(bookId: string, percentage: number): Promise<void> {
    finishPrompt.onProgress(bookId, percentage);
    const baseline = this.baselineProgress.get(bookId);
    if (baseline === undefined) {
      this.baselineProgress.set(bookId, percentage);
      return;
    }
    if (percentage <= baseline || this.manualToReadChecked.has(bookId)) return;
    this.manualToReadChecked.add(bookId);
    try {
      const state = bookUserState.states[bookId] ?? (await bookUserState.loadState(bookId));
      if (state?.readingStatus === 'to_read') await bookUserState.setStatus(bookId, null);
    } catch {}
  }

  async handlePdfPageChange(bookId: string, page: number, total: number): Promise<void> {
    this.onPageChangeCallback?.(bookId, page, total);
    if (total > 0) void this.onReadingProgress(bookId, (page / total) * 100);
    try {
      await this.libraryPort.updateBookProgress(bookId, page);
    } catch {}
    await this.savePdfProgress(bookId, page, total);
    void this.onStatsRefreshNeeded?.(bookId);
  }

  /** Same path as EPUB: local row, then one coalesced outbox row per book. */
  private async savePdfProgress(bookId: string, page: number, total: number): Promise<void> {
    const format: FixedPageFormat = this.fixedPageFormats.get(bookId) ?? 'pdf';
    const fallbackExt = format === 'cbz' ? 'cbz' : 'pdf';
    const progress = fixedPageProgressOf(
      format,
      page,
      total,
      this.pdfFileNames.get(bookId) ?? `${bookId}.${fallbackExt}`,
    );
    if (!progress) return;
    try {
      await this.viewerPort.saveProgress({
        bookId,
        cfiLocation: progress.cfiLocation,
        percentage: progress.percentage,
      });
      if (authState.userId) {
        void outboxDao.addCoalesced(
          'READING_PROGRESS',
          bookId,
          'UPSERT',
          JSON.stringify({
            userId: authState.userId,
            bookId,
            cfiLocation: progress.cfiLocation,
            percentage: progress.percentage,
            locatorJson: progress.locatorJson,
            updatedAt: correctedNowIso(),
          }),
        );
      }
    } catch {}
  }

  async handlePdfSessionProgress(
    bookId: string,
    event: {
      startedAt: string;
      endedAt?: string;
      durationSeconds: number;
      startPercentage?: number;
      endPercentage?: number;
    },
  ): Promise<void> {
    await this.saveReadingSession(bookId, event);
  }

  /** Persists one reading session (any format) and queues it for sync. */
  async saveReadingSession(
    bookId: string,
    event: {
      startedAt: string;
      endedAt?: string;
      durationSeconds: number;
      startPercentage?: number;
      endPercentage?: number;
    },
  ): Promise<void> {
    if (event.durationSeconds < MIN_SESSION_DURATION_SECONDS) return;
    if (!this.isValidSessionProgressEvent(event)) return;
    const payload: ReadingSessionInput = {
      bookId,
      startedAt: event.startedAt,
      endedAt: event.endedAt,
      durationSeconds: event.durationSeconds,
      startPercentage: event.startPercentage,
      endPercentage: event.endPercentage,
      userId: authState.userId ?? '',
    };
    try {
      const saved = await this.viewerPort.saveReadingSession(payload);
      void this.onStatsRefreshNeeded?.(bookId);
      // The outbox refuses a change with no owner: a signed-out session stays local.
      if (!authState.userId) return;
      const outboxPayload = {
        id: saved.id,
        bookId,
        startedAt: event.startedAt,
        endedAt: event.endedAt,
        durationMinutes: saved.durationMinutes,
        date: saved.date,
        userId: authState.userId,
        updatedAtEpochMillis: correctedNowMs(),
        startPercentage: event.startPercentage,
        endPercentage: event.endPercentage,
      };
      try {
        await outboxDao.add('READING_SESSION', bookId, 'UPSERT', JSON.stringify(outboxPayload));
      } catch (enqueueError) {
        logger.error(
          'Failed to enqueue reading session for sync:',
          { error: enqueueError instanceof Error ? enqueueError.message : String(enqueueError) },
          'reader',
        );
      }
    } catch {}
  }

  handleReaderLocationContext(ctx?: unknown): void {
    if (!ctx || typeof ctx !== 'object' || !('locator' in ctx)) return;
    const locator = (ctx as { locator?: unknown }).locator;
    this.locatorJson = typeof locator === 'string' ? locator : null;
  }

  // ─── Sync delegation (thin) ───
  subscribeToRemoteProgress(): void {
    readerSyncState.subscribeToRemoteProgress();
  }
  subscribeToRemoteBookmarks(): void {
    readerSyncState.subscribeToRemoteBookmarks();
  }
  subscribeToRemoteHighlights(): void {
    readerSyncState.subscribeToRemoteHighlights();
  }
  subscribeToRemoteSessions(): void {
    readerSyncState.subscribeToRemoteSessions();
  }
  unsubscribeFromRemoteProgress(): void {
    readerSyncState.unsubscribeFromRemoteProgress();
  }
  unsubscribeFromRemoteBookmarks(): void {
    readerSyncState.unsubscribeFromRemoteBookmarks();
  }
  unsubscribeFromRemoteHighlights(): void {
    readerSyncState.unsubscribeFromRemoteHighlights();
  }
  unsubscribeFromRemoteSessions(): void {
    readerSyncState.unsubscribeFromRemoteSessions();
  }
  refreshRemoteProgressSubscription(): void {
    readerSyncState.refreshRemoteProgressSubscription();
  }
  subscribeToAllRemoteChanges(): void {
    readerSyncState.subscribeToAllRemoteChanges();
  }
  unsubscribeFromAllRemoteChanges(): void {
    readerSyncState.unsubscribeFromAllRemoteChanges();
  }

  // For tests / compat: expose sync internals
  get _sync(): typeof readerSyncState {
    return readerSyncState;
  }

  // highlightPullInFlight proxy
  get highlightPullInFlight(): boolean {
    return readerSyncState.highlightPullInFlight;
  }
  set highlightPullInFlight(v: boolean) {
    readerSyncState.highlightPullInFlight = v;
  }

  resetReader(): void {
    this.openEpoch += 1;
    this.activeReadingBookId = null;
    this.cfiLocation = '';
    this.percentage = 0;
    this.readerError = null;
  }
}

export const readerState = new ReaderDomainState();
export { ReaderDomainState };
