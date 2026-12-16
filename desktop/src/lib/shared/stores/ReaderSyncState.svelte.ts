/**
 * ReaderSyncState — Realtime sync extraction (P2-5).
 * Owns 4 Supabase Realtime channels (progress/bookmarks/highlights/sessions),
 * 500-row pull reconciliation, appliedRemote dedupe map, highlightPullInFlight
 * guard, and highlightsVersion bump that drives local highlight reload.
 *
 * Injected into ReaderDomainState; AppState's authenticated sync now delegates
 * to this state. Byte-identical to the pre-extraction ReaderDomainState sync
 * block — no behaviour change.
 */
import type { ViewerPort } from '$lib/shared/ports/ViewerPort';
import { TauriViewerAdapter } from '$lib/shared/ports/adapters/tauri/TauriViewerAdapter';
import type {
  ReadingProgressDto,
  RemoteHighlightRow,
  RemoteReadingSessionRow,
} from '$lib/shared/types';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import { hasLiveSession } from '$lib/services/supabase';
import { SupabaseProgressSync } from '$lib/shared/sync/SupabaseProgressSync';
import { backfillUserState, pullUserState } from '$lib/shared/sync/userStatePull';
import { backfillAddons, pullAddons } from '$lib/shared/sync/addonPull';
import type {
  SupabaseBookmarkRow,
  SupabaseProgressRow,
} from '$lib/shared/sync/SupabaseProgressSync';
import { logger } from '$lib/shared/logger/Logger';
import { localBookmarkFromRemote } from '$lib/shared/sync/bookmarkLocation';
import { LastWriteWinsResolver } from '$lib/shared/sync/LastWriteWinsResolver';
import type { VersionedSyncRecord } from '$lib/shared/services/storage/StorageProvider';

const progressResolver = new LastWriteWinsResolver<VersionedSyncRecord>();

function progressRecord(bookId: string, updatedAtEpochMillis: number): VersionedSyncRecord {
  return { recordId: bookId, updatedAtEpochMillis, deletedAtEpochMillis: null };
}

/** Covers commit-order skew between concurrent server transactions; `synced_at` is server time. */
export const CATCH_UP_OVERLAP_MS = 5000;
const PULL_CHUNK_SIZE = 500;

export function lastPullKey(userId: string): string {
  return `sync.lastPull.${userId}`;
}

export function readLastPull(userId: string): string | null {
  try {
    return localStorage.getItem(lastPullKey(userId));
  } catch {
    return null;
  }
}

export function readingDataCursorKey(userId: string): string {
  return `sync.readingDataCursor.${userId}`;
}

function readCursor(userId: string): string | null {
  try {
    return localStorage.getItem(readingDataCursorKey(userId));
  } catch {
    return null;
  }
}

function writeCursor(userId: string, value: string): void {
  try {
    localStorage.setItem(readingDataCursorKey(userId), value);
  } catch {
    // best-effort: the next catch-up simply pulls a wider window
  }
}

function writeLastPull(userId: string, iso: string): void {
  try {
    localStorage.setItem(lastPullKey(userId), iso);
  } catch {
    // best-effort: the next catch-up simply pulls a wider window
  }
}

function errorMessage(e: unknown): string {
  return e instanceof Error ? e.message : String(e);
}

function isScopeEnabled(scope: string): boolean {
  try {
    const raw = localStorage.getItem('sync.scopes');
    if (!raw) return true;
    const map = JSON.parse(raw) as Record<string, boolean>;
    return map[scope] !== false;
  } catch {
    return true;
  }
}

export class ReaderSyncState {
  private readonly viewerPort: ViewerPort;

  constructor(deps: { viewerPort?: ViewerPort } = {}) {
    this.viewerPort = deps.viewerPort ?? new TauriViewerAdapter();
  }

  // ─── Dedupe + version ───
  appliedRemote = new Map<string, string>();
  highlightsVersion = $state(0);
  highlightPullInFlight = false;

  // ─── Supabase sync ───
  private supabaseSync: SupabaseProgressSync | null = null;
  private unsubscribeRemote: (() => void) | null = null;
  private unsubscribeRemoteBookmarks: (() => void) | null = null;
  private unsubscribeRemoteHighlights: (() => void) | null = null;
  private unsubscribeRemoteSessions: (() => void) | null = null;

  // Callback injected from ReaderDomainState (stats refresh)
  onStatsRefreshNeeded: ((bookId: string) => Promise<void>) | null = null;

  // Optional hooks for remote progress apply (injected to avoid circular import)
  private applyRemoteProgressHook: ((progress: SupabaseProgressRow) => void) | null = null;
  private getActiveReadingBookId: (() => string | null) | null = null;

  injectDomainHooks(hooks: {
    applyRemoteProgress: (progress: SupabaseProgressRow) => void;
    getActiveReadingBookId: () => string | null;
    onStatsRefreshNeeded?: () => ((bookId: string) => Promise<void>) | null;
  }): void {
    this.applyRemoteProgressHook = hooks.applyRemoteProgress;
    this.getActiveReadingBookId = hooks.getActiveReadingBookId;
    if (hooks.onStatsRefreshNeeded) {
      // keep getter lazy — domain may reassign
      Object.defineProperty(this, 'onStatsRefreshNeeded', {
        get: () => hooks.onStatsRefreshNeeded!(),
        set: (_v) => {
          // no-op: domain owns the value, sync just reads it
        },
        configurable: true,
      });
    }
  }

  // ─── Pull: fetchAndApplyBookState (called from ReaderDomainState.startReading) ───
  async fetchAndApplyBookState(
    sync: SupabaseProgressSync,
    bookId: string,
    epoch: number,
    localUpdatedAt: string | null,
    isStale: () => boolean,
  ): Promise<void> {
    try {
      const remote = await sync.fetchBookState(bookId);
      if (isStale()) {
        logger.debug(
          '[continue] remote progress stale epoch',
          {
            epoch,
            activeBook: this.getActiveReadingBookId?.() ?? null,
            bookId,
          },
          'sync',
        );
        return;
      }
      logger.debug(
        '[continue] remote progress fetched book',
        {
          bookId,
          remote: remote.progress?.cfiLocation?.slice(0, 60) ?? '(null)',
          percentage: remote.progress?.percentage ?? '(null)',
          updatedAt: remote.progress?.updatedAt ?? '(null)',
          localUpdatedAt,
          epoch,
        },
        'sync',
      );
      if (
        remote.progress &&
        (!localUpdatedAt || Date.parse(remote.progress.updatedAt) > Date.parse(localUpdatedAt))
      ) {
        logger.debug(
          '[continue] remote progress applied book',
          {
            bookId,
            cfi: remote.progress.cfiLocation.slice(0, 60),
            pct: remote.progress.percentage,
            epoch,
          },
          'sync',
        );
        this.applyRemoteProgressInternal(remote.progress);
      } else if (remote.progress) {
        logger.debug(
          '[continue] remote progress ignored (older than local)',
          { bookId, epoch },
          'sync',
        );
      }
      for (const bookmark of remote.bookmarks) {
        this.appliedRemote.set(
          `bookmark:${bookmark.id ?? bookmark.cfiLocation}`,
          bookmark.updatedAt,
        );
        if (bookmark.deletedAt && bookmark.id) {
          void this.viewerPort.deleteBookmark(bookmark.id);
        } else {
          void this.viewerPort.saveBookmark(localBookmarkFromRemote(bookmark));
        }
      }
      for (const highlight of remote.highlights) {
        this.appliedRemote.set(
          `highlight:${highlight.id ?? highlight.cfiRange}`,
          highlight.updatedAt,
        );
        try {
          if (highlight.deletedAt && highlight.id) {
            await this.viewerPort.deleteHighlight(highlight.id);
          } else {
            const rawPage = highlight.page ?? 0;
            const pageNumber =
              Number.isInteger(rawPage) && rawPage > 0 ? rawPage : highlight.cfiRange ? 1 : 1;
            await this.viewerPort.saveHighlight({
              id: highlight.id ?? crypto.randomUUID(),
              bookId: highlight.bookId,
              text: highlight.textContent,
              color: highlight.color,
              pageNumber,
              rectLeft: 0,
              rectRight: 0,
              rectTop: 0,
              rectBottom: 0,
              cfi: highlight.cfiRange || null,
              note: highlight.note,
            });
          }
        } catch (err) {
          logger.warn(
            'Failed to apply remote highlight locally:',
            { error: err instanceof Error ? err.message : String(err) },
            'sync',
          );
        }
      }
      if (remote.highlights.length > 0) {
        logger.debug(
          '[highlights] fetchAndApplyBookState applied',
          {
            count: remote.highlights.length,
            bookId: bookId.slice(0, 4),
          },
          'sync',
        );
        this.highlightsVersion++;
        if (typeof window !== 'undefined') {
          window.dispatchEvent(new CustomEvent('highlights:changed', { detail: { bookId } }));
        }
      }
    } catch {
      // Offline-first: local state and the existing outbox remain usable.
    }
  }

  private applyRemoteProgressInternal(progress: SupabaseProgressRow): void {
    logger.debug(
      '[continue] applyRemoteProgress book',
      {
        bookId: progress.bookId,
        cfi: progress.cfiLocation.slice(0, 60),
        pct: progress.percentage,
      },
      'sync',
    );
    if (this.applyRemoteProgressHook) {
      this.applyRemoteProgressHook(progress);
    }
    this.appliedRemote.set(`progress:${progress.bookId}`, progress.updatedAt);
    void this.viewerPort.upsertProgress({
      id: progress.id ?? crypto.randomUUID(),
      bookId: progress.bookId,
      cfiLocation: progress.cfiLocation,
      percentage: progress.percentage,
      updatedAt: progress.updatedAt,
    });
  }

  // Direct apply for Realtime progress channel (used by subscribeToRemoteProgress)
  private applyRemoteProgressRealtime(payload: SupabaseProgressRow): void {
    this.applyRemoteProgressInternal(payload);
  }

  // ─── Remote apply (shared by realtime and catch-up) ───

  private async applyRemoteProgressChange(payload: SupabaseProgressRow): Promise<void> {
    const { bookId, cfiLocation, percentage, updatedAt } = payload;
    const key = `progress:${bookId}`;
    const previous = this.appliedRemote.get(key);
    if (previous && Date.parse(updatedAt) <= Date.parse(previous)) return;
    this.appliedRemote.set(key, updatedAt);
    // A position read here but not pushed yet (offline, or a reconnect that
    // pulls before it flushes) must not be replaced by an older one.
    if (!(await this.remoteProgressWins(bookId, updatedAt))) {
      logger.debug('[sync] remote progress older than local; kept local', { bookId }, 'sync');
      return;
    }
    const progressInput: ReadingProgressDto = {
      id: payload.id ?? crypto.randomUUID(),
      bookId: bookId,
      cfiLocation: cfiLocation,
      percentage,
      updatedAt: updatedAt,
    };
    const write = this.viewerPort.upsertProgress(progressInput);
    if (this.getActiveReadingBookId?.() === bookId) {
      this.applyRemoteProgressRealtime(payload);
    }
    return write;
  }

  /**
   * Last-write-wins on `updated_at` against this device's stored copy. Both
   * sides carry the book id as record id, so an equal timestamp keeps local.
   * With no readable local copy the remote one applies, as it always did.
   */
  private async remoteProgressWins(bookId: string, remoteUpdatedAt: string): Promise<boolean> {
    let local: ReadingProgressDto | null = null;
    try {
      local = await this.viewerPort.getProgress(bookId);
    } catch (e) {
      logger.warn('[sync] local progress unreadable', { error: errorMessage(e) }, 'sync');
    }
    const localMillis = local ? Date.parse(local.updatedAt) : Number.NaN;
    const localRecord = Number.isFinite(localMillis) ? progressRecord(bookId, localMillis) : null;
    const remoteRecord = progressRecord(bookId, Date.parse(remoteUpdatedAt));
    return progressResolver.resolve(localRecord, remoteRecord) === remoteRecord;
  }

  private applyRemoteBookmarkChange(payload: SupabaseBookmarkRow): Promise<void> {
    const { id, deletedAt, updatedAt } = payload;
    const key = `bookmark:${id ?? payload.cfiLocation}`;
    const previous = this.appliedRemote.get(key);
    if (previous && Date.parse(updatedAt) <= Date.parse(previous)) return Promise.resolve();
    this.appliedRemote.set(key, updatedAt);
    if (deletedAt) return this.viewerPort.deleteBookmark(id ?? '');
    return this.viewerPort.saveBookmark(localBookmarkFromRemote(payload));
  }

  private async applyPulledHighlights(rows: RemoteHighlightRow[]): Promise<void> {
    for (let i = 0; i < rows.length; i += PULL_CHUNK_SIZE) {
      const chunk = rows.slice(i, i + PULL_CHUNK_SIZE);
      await this.viewerPort.upsertRemoteHighlights(chunk);
      for (const h of chunk) {
        const iso = new Date(h.updatedAtEpochMillis).toISOString();
        this.appliedRemote.set(`highlight:${h.id}`, iso);
      }
      if (chunk.length > 0) {
        this.highlightsVersion++;
        if (typeof window !== 'undefined') {
          window.dispatchEvent(
            new CustomEvent('highlights:changed', { detail: { source: 'pull' } }),
          );
        }
      }
    }
  }

  private async applyPulledSessions(rows: RemoteReadingSessionRow[]): Promise<void> {
    for (let i = 0; i < rows.length; i += PULL_CHUNK_SIZE) {
      await this.viewerPort.upsertRemoteReadingSessions(rows.slice(i, i + PULL_CHUNK_SIZE));
    }
  }

  private refreshStatsFor(bookId: string): void {
    const cb = this.onStatsRefreshNeeded as unknown as ((bookId: string) => Promise<void>) | null;
    void cb?.(bookId);
  }

  // ─── Catch-up pull ───

  private catchUpInFlight: Promise<void> | null = null;

  /**
   * Pulls every row changed on another device since the last successful pull
   * and applies it through the realtime apply path. Realtime alone misses what
   * changed while this app was closed, asleep or offline.
   */
  catchUp(): Promise<void> {
    if (this.catchUpInFlight) return this.catchUpInFlight;
    const userId = authState.userId;
    if (!userId || !hasLiveSession()) return Promise.resolve();
    if (typeof navigator !== 'undefined' && navigator.onLine === false) return Promise.resolve();
    this.catchUpInFlight = this.runCatchUp(userId).finally(() => {
      this.catchUpInFlight = null;
    });
    return this.catchUpInFlight;
  }

  private async runCatchUp(userId: string): Promise<void> {
    const startedAt = new Date().toISOString();
    const cursor = readCursor(userId);
    const cursorMs = cursor ? Date.parse(cursor) : NaN;
    const since = Number.isNaN(cursorMs)
      ? new Date(0).toISOString()
      : new Date(Math.max(0, cursorMs - CATCH_UP_OVERLAP_MS)).toISOString();
    try {
      const changes = await new SupabaseProgressSync(userId).fetchChangesSince(since);
      if (!changes) return;

      // A row for a book that is not on this device fails its local write; it
      // is logged and left to the per-book pull that runs when the book opens,
      // so it cannot pin the marker and force a full pull on every trigger.
      if (isScopeEnabled('progress')) {
        for (const row of changes.progress) {
          await this.applyRemoteProgressChange(row).catch((e) => {
            logger.warn('[catch-up] progress row not applied', { error: errorMessage(e) }, 'sync');
          });
        }
      }
      if (isScopeEnabled('bookmarks')) {
        for (const row of changes.bookmarks) {
          await this.applyRemoteBookmarkChange(row).catch((e) => {
            logger.warn('[catch-up] bookmark row not applied', { error: errorMessage(e) }, 'sync');
          });
        }
      }
      if (isScopeEnabled('highlights')) await this.applyPulledHighlights(changes.highlights);
      if (isScopeEnabled('sessions')) {
        await this.applyPulledSessions(changes.sessions);
        for (const bookId of new Set(changes.sessions.map((s) => s.bookId))) {
          this.refreshStatsFor(bookId);
        }
      }

      await pullUserState(userId);
      await backfillUserState(userId);
      try {
        await pullAddons(userId);
        await backfillAddons(userId);
      } catch (e) {
        logger.warn('[catch-up] addon pull failed', { error: errorMessage(e) }, 'sync');
      }

      if (changes.syncedUntil) writeCursor(userId, changes.syncedUntil);
      writeLastPull(userId, startedAt);
      logger.debug(
        '[catch-up] pulled',
        {
          since,
          progress: changes.progress.length,
          bookmarks: changes.bookmarks.length,
          highlights: changes.highlights.length,
          sessions: changes.sessions.length,
        },
        'sync',
      );
    } catch (e) {
      logger.warn(
        '[catch-up] pull failed; will retry on next trigger',
        { error: errorMessage(e) },
        'sync',
      );
    }
  }

  // ─── Realtime subscriptions ───

  private createSync(userId: string): SupabaseProgressSync {
    const sync = new SupabaseProgressSync(userId);
    sync.onChannelRecovered(() => void this.catchUp());
    return sync;
  }

  subscribeToRemoteProgress(): void {
    if (this.unsubscribeRemote) return;
    if (!authState.userId) return;
    try {
      this.supabaseSync = this.createSync(authState.userId);
      this.unsubscribeRemote = this.supabaseSync.subscribeToProgress((payload) => {
        this.applyRemoteProgressChange(payload).catch((e) => {
          logger.error(
            'Failed to apply remote progress locally:',
            { error: errorMessage(e) },
            'sync',
          );
        });
      });
    } catch (e) {
      logger.error('Failed to subscribe to remote progress:', { error: errorMessage(e) }, 'sync');
    }
  }

  subscribeToRemoteBookmarks(): void {
    if (this.unsubscribeRemoteBookmarks) return;
    if (!authState.userId) return;
    try {
      if (!this.supabaseSync) {
        this.supabaseSync = this.createSync(authState.userId);
      }
      this.unsubscribeRemoteBookmarks = this.supabaseSync.subscribeToBookmarks((payload) => {
        this.applyRemoteBookmarkChange(payload).catch((e) => {
          logger.error(
            payload.deletedAt
              ? 'Failed to apply remote bookmark delete locally:'
              : 'Failed to apply remote bookmark locally:',
            { error: errorMessage(e) },
            'sync',
          );
        });
      });
    } catch (e) {
      logger.error('Failed to subscribe to remote bookmarks:', { error: errorMessage(e) }, 'sync');
    }
  }

  subscribeToRemoteHighlights(): void {
    if (this.unsubscribeRemoteHighlights) return;
    if (!authState.userId) return;
    try {
      if (!this.supabaseSync) {
        this.supabaseSync = this.createSync(authState.userId);
      }
      if (!this.highlightPullInFlight) {
        this.highlightPullInFlight = true;
        void this.supabaseSync
          .fetchAllHighlightsForPull()
          .then((rows) => {
            if (rows.length > 0) {
              logger.debug('[highlights] initial pull fetched', { count: rows.length }, 'sync');
            }
            return this.applyPulledHighlights(rows).catch((e) => {
              logger.error(
                'Failed to apply remote highlights locally:',
                { error: errorMessage(e) },
                'sync',
              );
            });
          })
          .catch((e) => {
            logger.error('Failed to fetch remote highlights:', { error: errorMessage(e) }, 'sync');
          });
      }
      this.unsubscribeRemoteHighlights = this.supabaseSync.subscribeToHighlights((payload) => {
        const { id, bookId, cfiRange, textContent, note, color, deletedAt, page } = payload;
        const key = `highlight:${id ?? cfiRange}`;
        const previous = this.appliedRemote.get(key);
        if (previous && Date.parse(payload.updatedAt) <= Date.parse(previous)) return;
        this.appliedRemote.set(key, payload.updatedAt);
        const bump = (): void => {
          this.highlightsVersion++;
          if (typeof window !== 'undefined') {
            window.dispatchEvent(new CustomEvent('highlights:changed', { detail: { bookId } }));
          }
        };
        if (deletedAt) {
          this.viewerPort
            .deleteHighlight(id ?? '')
            .then(bump)
            .catch((e) => {
              logger.error(
                'Failed to apply remote highlight delete locally:',
                { error: errorMessage(e) },
                'sync',
              );
            });
        } else {
          const pageNumber =
            typeof page === 'number' && Number.isInteger(page) && page > 0 ? page : 1;
          this.viewerPort
            .saveHighlight({
              id: id ?? crypto.randomUUID(),
              bookId: bookId,
              text: textContent,
              color: color,
              pageNumber,
              rectLeft: 0,
              rectRight: 0,
              rectTop: 0,
              rectBottom: 0,
              cfi: cfiRange || null,
              note: note,
            })
            .then(bump)
            .catch((e) => {
              logger.error(
                'Failed to apply remote highlight locally:',
                { error: errorMessage(e) },
                'sync',
              );
            });
        }
      });
    } catch (e) {
      logger.error('Failed to subscribe to remote highlights:', { error: errorMessage(e) }, 'sync');
    }
  }

  subscribeToRemoteSessions(): void {
    if (this.unsubscribeRemoteSessions) return;
    if (!authState.userId) return;
    try {
      if (!this.supabaseSync) {
        this.supabaseSync = this.createSync(authState.userId);
      }
      void this.supabaseSync
        .fetchReadingSessions()
        .then((rows) =>
          this.applyPulledSessions(rows).catch((e) => {
            logger.error(
              'Failed to apply remote reading sessions locally:',
              { error: errorMessage(e) },
              'sync',
            );
          }),
        )
        .catch((e) => {
          logger.error(
            'Failed to fetch remote reading sessions:',
            { error: errorMessage(e) },
            'sync',
          );
        });
      this.unsubscribeRemoteSessions = this.supabaseSync.subscribeToReadingSessions((row) => {
        void this.viewerPort
          .upsertRemoteReadingSessions([row])
          .then(() => this.refreshStatsFor(row.bookId))
          .catch((e) => {
            logger.error(
              'Failed to apply remote reading session locally:',
              { error: errorMessage(e) },
              'sync',
            );
          });
      });
    } catch (e) {
      logger.error(
        'Failed to subscribe to remote reading sessions:',
        { error: errorMessage(e) },
        'sync',
      );
    }
  }

  private maybeClearSupabaseSync(): void {
    if (
      !this.unsubscribeRemote &&
      !this.unsubscribeRemoteBookmarks &&
      !this.unsubscribeRemoteHighlights &&
      !this.unsubscribeRemoteSessions
    ) {
      if (this.supabaseSync) {
        try {
          this.supabaseSync.destroy();
        } catch {}
        this.supabaseSync = null;
      }
    }
  }

  unsubscribeFromRemoteProgress(): void {
    try {
      this.unsubscribeRemote?.();
    } catch {}
    this.unsubscribeRemote = null;
    this.maybeClearSupabaseSync();
  }

  unsubscribeFromRemoteBookmarks(): void {
    try {
      this.unsubscribeRemoteBookmarks?.();
    } catch {}
    this.unsubscribeRemoteBookmarks = null;
    this.maybeClearSupabaseSync();
  }

  unsubscribeFromRemoteHighlights(): void {
    try {
      this.unsubscribeRemoteHighlights?.();
    } catch {}
    this.unsubscribeRemoteHighlights = null;
    this.highlightPullInFlight = false;
    this.maybeClearSupabaseSync();
  }

  unsubscribeFromRemoteSessions(): void {
    try {
      this.unsubscribeRemoteSessions?.();
    } catch {}
    this.unsubscribeRemoteSessions = null;
    this.maybeClearSupabaseSync();
  }

  refreshRemoteProgressSubscription(): void {
    this.unsubscribeFromRemoteProgress();
    this.subscribeToRemoteProgress();
  }

  subscribeToAllRemoteChanges(): void {
    if (isScopeEnabled('progress')) this.subscribeToRemoteProgress();
    if (isScopeEnabled('bookmarks')) this.subscribeToRemoteBookmarks();
    if (isScopeEnabled('highlights')) this.subscribeToRemoteHighlights();
    if (isScopeEnabled('sessions')) this.subscribeToRemoteSessions();
  }

  unsubscribeFromAllRemoteChanges(): void {
    try {
      this.unsubscribeRemote?.();
    } catch {}
    this.unsubscribeRemote = null;
    try {
      this.unsubscribeRemoteBookmarks?.();
    } catch {}
    this.unsubscribeRemoteBookmarks = null;
    try {
      this.unsubscribeRemoteHighlights?.();
    } catch {}
    this.unsubscribeRemoteHighlights = null;
    this.highlightPullInFlight = false;
    try {
      this.unsubscribeRemoteSessions?.();
    } catch {}
    this.unsubscribeRemoteSessions = null;
    if (this.supabaseSync) {
      try {
        this.supabaseSync.destroy();
      } catch {}
      this.supabaseSync = null;
    }
  }

  // For testing / direct access to sync instance
  getSupabaseSync(): SupabaseProgressSync | null {
    return this.supabaseSync;
  }

  setSupabaseSync(sync: SupabaseProgressSync | null): void {
    this.supabaseSync = sync;
  }
}

export const readerSyncState = new ReaderSyncState();
