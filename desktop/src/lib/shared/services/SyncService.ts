/**
 * SyncService — Supabase SoT hot sync + Drive cold backup (PR2).
 * PR2 cutover: Supabase is sole hot SoT via PostgREST onConflict gated by hasLiveSession
 * + single Realtime supervisor (4 channels progress/highlights/bookmarks/sessions).
 * Drive is cold Export/Import only (DriveColdBackupService, PR3) — no hot push/pull.
 * LWW: remote.updatedAt > local → remote, tie → recordId lexicographic, version+1 for progress.
 */
import { bookUserState } from '$lib/shared/services/BookUserStateService.svelte';
import type { LibraryBookDto } from '$lib/shared/types';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import { getSessionClient, hasLiveSession, recheckLiveSession } from '$lib/services/supabase';
import { reportAuthError } from '$lib/shared/stores/syncAlert.svelte';
import { logger } from '$lib/shared/logger/Logger';
import { describeError } from '$lib/shared/utils/describeError';
import { isDriveAuthorized, isDriveReadyForSync } from './DriveConnectService';
import { GDriveProvider } from './storage/GDriveProvider';
import { SupabaseProgressSync } from '../sync/SupabaseProgressSync';
import { SupabaseDictionarySync } from '../sync/SupabaseDictionarySync';
import { startCatchUpTriggers } from '../sync/catchUpTriggers';
import { SupabaseUserStateSync, type BookStateField } from '../sync/SupabaseUserStateSync';
import { SupabaseAddonSync } from '../sync/SupabaseAddonSync';
import { OUTBOX_BOOK_METADATA } from '../sync/bookMetadataPush';
import { toHighlightRectJson, type HighlightRectJson } from '../sync/highlightRectPayload';
import {
  SupabaseBookCatalogSync,
  buildRemoteRefs,
  reportCoverFailure,
} from '../sync/SupabaseBookCatalogSync';
import { isAudiobookFormat } from '$lib/shared/books/audiobookFormat';
import {
  canonicalBookName,
  parseCanonicalBookName,
} from '$lib/shared/protocol/DriveCatalogContract';
import { canonicalName, readableDriveObjectName } from '$lib/shared/sync/driveFilename';
import { computeContentHash } from '$lib/shared/sync/contentHash';
import {
  guardedUploadWithRetry,
  recallBase,
  manifestObjectEntry,
  type VersionMarker,
} from '$lib/shared/sync/driveWriteGuard';
import { MANIFEST_FILE, createManifest, serializeManifest } from '$lib/shared/sync/driveManifest';
import { planReconciliation } from '../sync/driveReconciler';
import { toSyncError } from '$lib/shared/recovery/desktopRecoveryImport';
import { extractRestoredBookMeta } from './restoredBookMetadata';

/**
 * Returns true when an error indicates the OS temporarily denied/locked access
 * to a local file (e.g. Windows `os error 5` / `PermissionDenied` / `EBUSY`
 * while antivirus or another process holds the file). Recoverable on next sync
 * — never a fatal error for Sentry (NEXO-DESKTOP-1).
 */
export function isTransientFileLockError(error: unknown): boolean {
  const msg = describeError(error).toLowerCase();
  return (
    msg.includes('os error 5') ||
    msg.includes('permissiondenied') ||
    msg.includes('permission denied') ||
    msg.includes('access is denied') ||
    msg.includes('acceso denegado') ||
    msg.includes('eacces') ||
    msg.includes('ebusy') ||
    msg.includes('os error 32')
  );
}
import {
  recordCatalogSyncFailure,
  recordCatalogSyncSuccess,
} from '$lib/shared/stores/catalogSyncStatus.svelte';
import { notify } from '$lib/shared/stores/notificationCenter.svelte';
import { isNetworkFailure } from './networkFailure';
import { SyncOutboxService, defaultSyncOutboxSessionGate } from '../outbox/SyncOutboxService';
import { SyncOutboxDao } from '../outbox/SyncOutboxDao';
import { OutboxDeferError } from '../outbox/OutboxDeferError';
import { readerSyncState, readLastPull } from '$lib/shared/stores/ReaderSyncState.svelte';
import type { SyncHealth, RealtimeStatus } from '$lib/shared/types/book';
import type { TagDto } from '$lib/shared/types';
import type { LibraryPort } from '$lib/shared/ports/LibraryPort';
import type { ViewerPort } from '$lib/shared/ports/ViewerPort';
import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
import { TauriViewerAdapter } from '$lib/shared/ports/adapters/tauri/TauriViewerAdapter';

/** Sync mode for reading progress: 'supabase' only (PR2 cutover — Drive hot is cold-only). */
type ReadingProgressSyncMode = 'drive' | 'dual' | 'supabase';
type BookmarkSyncMode = 'drive' | 'dual' | 'supabase';
type HighlightSyncMode = 'drive' | 'dual' | 'supabase';

/**
 * Map a nullable outbox payload field onto its remote column without erasing an
 * explicit value (REQ-DSI-003): an absent key and a `null` value both land as
 * `null`, while a present value — including an empty string — is preserved.
 */
function nullableText(value: unknown): string | null {
  return value != null ? String(value) : null;
}

export class SyncService {
  private static gdrive = new GDriveProvider();
  private static libraryPort: LibraryPort = new TauriLibraryAdapter();
  private static viewerPort: ViewerPort = new TauriViewerAdapter();

  static setLibraryPort(port: LibraryPort): void {
    this.libraryPort = port;
  }
  static setViewerPort(port: ViewerPort): void {
    this.viewerPort = port;
  }

  /** Hot SoT is Supabase only (PR2). Drive hot push/pull removed; cold backup is separate. */
  private static readingProgressSync: ReadingProgressSyncMode = 'supabase';

  /** Bookmark hot sync — Supabase only. */
  private static bookmarkSync: BookmarkSyncMode = 'supabase';

  /** Highlight hot sync — Supabase only. */
  private static highlightSync: HighlightSyncMode = 'supabase';

  /** Flag to track whether Drive → Supabase import was done this session. */
  private static supabaseImportDone = false;

  /** Singleton outbox service for processing queued sync items. */
  private static outboxService: SyncOutboxService | null = null;

  /** Shared in-flight startup sync so repeated auth wiring cannot duplicate work. */
  private static metadataSyncPromise: Promise<void> | null = null;

  /** WU6: per-object manifest entries recorded by the write guard this cycle. */
  private static manifestObjects = new Map<
    string,
    { name: string; version: number; checksum: string }
  >();

  private static rememberManifestObject(name: string, marker: VersionMarker): void {
    this.manifestObjects.set(name, manifestObjectEntry(name, marker));
  }

  /** Persist the accumulated per-object entries at `Nexo/manifest.json`. */
  private static async flushManifest(): Promise<void> {
    if (this.manifestObjects.size === 0) return;
    const manifest = createManifest([...this.manifestObjects.values()]);
    const bytes = new TextEncoder().encode(serializeManifest(manifest));
    await this.gdrive.uploadToFolderPath([], MANIFEST_FILE, bytes);
  }

  /**
   * Override the sync mode at runtime.
   * - 'drive': legacy Drive-only (no Supabase writes)
   * - 'dual': write to both Drive and Supabase (transition)
   * - 'supabase': Supabase-only (cutover complete)
   */
  static setReadingProgressSyncMode(mode: ReadingProgressSyncMode): void {
    this.readingProgressSync = mode;
  }

  static setBookmarkSyncMode(mode: BookmarkSyncMode): void {
    this.bookmarkSync = mode;
  }

  static setHighlightSyncMode(mode: HighlightSyncMode): void {
    this.highlightSync = mode;
  }

  /**
   * Whether any import is still pending (import not done and at least one domain in dual/supabase mode).
   */
  static get hasPendingImport(): boolean {
    if (this.supabaseImportDone) return false;
    return (
      this.readingProgressSync !== 'drive' ||
      this.bookmarkSync !== 'drive' ||
      this.highlightSync !== 'drive'
    );
  }

  /**
   * Set up and start the outbox timer-based processor.
   * Registers a handler that dispatches by entity type:
   * - BOOK → SupabaseBookCatalogSync.upsertBook()
   * - READING_PROGRESS → (future, no-op for now)
   *
   * Idempotent — safe to call multiple times.
   */
  static setupOutboxProcessor(): void {
    if (this.outboxService) return;

    this.outboxService = new SyncOutboxService(
      new SyncOutboxDao(),
      defaultSyncOutboxSessionGate,
      () => authState.userId,
    );
    this.outboxService.setHandler(async (entityType, entityId, operation, payloadJson) => {
      // Gate (SR-1): never process a row without a live session, and never
      // return normally for one: that reads as "sent" and deletes the row. The
      // defer keeps the row untouched with no retry counted. The flush-level
      // gate in SyncOutboxService makes this reachable only in a mid-flush race.
      if (!hasLiveSession()) throw new OutboxDeferError('no live session');
      if (!entityId) throw new Error(`Outbox entity ${entityType} is missing entityId`);

      const userId = authState.userId;
      if (!userId) throw new OutboxDeferError('no signed-in user');

      const progressSync = new SupabaseProgressSync(userId);
      const payload = JSON.parse(payloadJson) as Record<string, unknown>;

      if (entityType === 'BOOK_USER_STATE') {
        await new SupabaseUserStateSync(userId).pushBookState({
          bookId: String(payload.bookId ?? ''),
          field: String(payload.field) as BookStateField,
          value: (payload.value ?? null) as number | string | boolean | null,
          updatedAt: String(payload.updatedAt),
        });
        return;
      }

      if (entityType === OUTBOX_BOOK_METADATA) {
        const metadataSync = new SupabaseUserStateSync(userId);
        const push = {
          bookId: entityId,
          description: nullableText(payload.description),
          publisher: nullableText(payload.publisher),
          tags: Array.isArray(payload.tags) ? payload.tags.map(String) : [],
          updatedAt: String(payload.updatedAt ?? new Date().toISOString()),
        };
        await (payload.fillOnly === true
          ? metadataSync.fillBookMetadata(push)
          : metadataSync.pushBookMetadata(push));
        return;
      }

      if (entityType === 'COLLECTION') {
        await new SupabaseUserStateSync(userId).pushCollection({
          id: entityId,
          name: String(payload.name ?? ''),
          color: nullableText(payload.color),
          createdAt: String(payload.createdAt ?? payload.updatedAt),
          updatedAt: String(payload.updatedAt),
          deletedAt: nullableText(payload.deletedAt),
        });
        return;
      }

      if (entityType === 'COLLECTION_BOOK') {
        await new SupabaseUserStateSync(userId).pushCollectionBook({
          collectionId: String(payload.collectionId ?? ''),
          bookId: String(payload.bookId ?? ''),
          updatedAt: String(payload.updatedAt),
          deletedAt: nullableText(payload.deletedAt),
        });
        return;
      }

      if (entityType === 'ADDON') {
        const manifestJson =
          typeof payload.manifestJson === 'string'
            ? payload.manifestJson
            : JSON.stringify(payload.manifestJson ?? {});
        await new SupabaseAddonSync(userId).pushAddon({
          addonId: String(payload.addonId ?? entityId),
          url: String(payload.url ?? ''),
          manifestJson,
          enabled: payload.enabled === true,
          position: Number(payload.position ?? 0),
          streamConsent: payload.streamConsent === true,
          libraryMetaConsent: payload.libraryMetaConsent === true,
          updatedAt: String(payload.updatedAt ?? new Date().toISOString()),
          deletedAt:
            operation === 'DELETE'
              ? String(payload.deletedAt ?? payload.updatedAt ?? new Date().toISOString())
              : nullableText(payload.deletedAt),
        });
        return;
      }

      if (entityType === 'READING_PROGRESS' && operation === 'UPSERT') {
        await progressSync.upsertProgress({
          userId: userId,
          bookId: entityId,
          cfiLocation: String(payload.cfiLocation ?? ''),
          percentage: Number(payload.percentage ?? 0),
          currentPage: payload.currentPage != null ? Number(payload.currentPage) : null,
          locatorJson: payload.locatorJson != null ? String(payload.locatorJson) : null,
          updatedAt: String(payload.updatedAt ?? new Date().toISOString()),
        });
        return;
      }

      // D10 (SCEN-push-2/3/4): READING_SESSION upsert — one outbox row per
      // session (never coalesced). Remote updated_at MUST come from the payload
      // clock, NOT now(): pull-back of an own push is then a tie → no-op
      // (SCEN-pull-3). Success → outbox delete; throw → existing backoff.
      if (entityType === 'READING_SESSION' && operation === 'UPSERT') {
        await progressSync.upsertReadingSession({
          id: String(payload.id ?? ''),
          userId: userId,
          bookId: entityId,
          startedAt: String(payload.startedAt ?? ''),
          durationMinutes: Number(payload.durationMinutes ?? 0),
          date: String(payload.date ?? ''),
          device: 'desktop',
          updatedAt: new Date(Number(payload.updatedAtEpochMillis)).toISOString(),
          startPercentage: payload.startPercentage != null ? Number(payload.startPercentage) : null,
          endPercentage: payload.endPercentage != null ? Number(payload.endPercentage) : null,
        });
        return;
      }

      if (entityType === 'HIGHLIGHT') {
        await progressSync.upsertHighlight({
          id: entityId,
          userId: userId,
          bookId: String(payload.bookId ?? entityId),
          cfiRange: String(payload.cfiRange ?? payload.cfi ?? ''),
          textContent: String(payload.textContent ?? payload.text ?? ''),
          note: payload.note != null ? String(payload.note) : null,
          color: String(payload.color ?? 'yellow'),
          page: payload.page != null ? Number(payload.page) : null,
          rectJson: toHighlightRectJson(payload.rectJson),
          locatorJson: payload.locatorJson != null ? String(payload.locatorJson) : null,
          deletedAt:
            operation === 'DELETE' ? String(payload.deletedAt ?? new Date().toISOString()) : null,
          updatedAt: String(payload.updatedAt ?? new Date().toISOString()),
        });
        return;
      }

      if (entityType === 'BOOKMARK') {
        await progressSync.upsertBookmark({
          id: entityId,
          userId: userId,
          bookId: String(payload.bookId ?? entityId),
          cfiLocation: String(payload.cfiLocation ?? ''),
          titleSnippet: payload.titleSnippet != null ? String(payload.titleSnippet) : null,
          locatorJson: payload.locatorJson != null ? String(payload.locatorJson) : null,
          deletedAt:
            operation === 'DELETE' ? String(payload.deletedAt ?? new Date().toISOString()) : null,
          updatedAt: String(payload.updatedAt ?? new Date().toISOString()),
        });
        return;
      }

      if (entityType === 'BOOK' && operation === 'UPSERT') {
        const metadata = payload;
        const bookSync = new SupabaseBookCatalogSync(userId);

        const contentHash = metadata.content_hash != null ? String(metadata.content_hash) : null;

        // Content-hash dedup: skip if this SHA-256 hash already exists
        // in the catalog for this user (book imported from other device).
        if (contentHash) {
          const existing = await bookSync.findByHash(contentHash);
          if (existing) {
            // Already in catalog — skip upsert to avoid duplicates
            return;
          }
        }

        // Cover upload: try to read the cover file and upload to Storage
        let coverUrl: string | null = null;
        let localDescriptive:
          Pick<LibraryBookDto, 'description' | 'publisher' | 'tags'> | undefined;
        try {
          const allBooks = await this.libraryPort.listLibraryBooks();
          const localBook = allBooks.find((b) => b.id === entityId);
          localDescriptive = localBook;
          if (localBook?.coverPath) {
            const coverBytes = await this.libraryPort.getFileBytes(localBook.coverPath);
            coverUrl = await bookSync.uploadCover(
              userId,
              entityId,
              new Uint8Array(coverBytes).buffer as ArrayBuffer,
            );
          }
        } catch (e) {
          reportCoverFailure(entityId, e);
          // Non-blocking — continue with null coverUrl
        }

        // Binary upload to Drive + remote-ref persistence (DRP-1). The upload
        // must succeed before refs are written; on failure the error propagates
        // so the outbox marks the row failed with backoff and no partial refs
        // are persisted (DRP-4). On retry, DRP-3 find-by-name updates the same
        // Drive file — no duplicates.
        // Without Drive the catalog row goes alone; `syncBooks` uploads the file
        // if the account connects Drive later.
        let remoteRefs: ReturnType<typeof buildRemoteRefs> | null = null;
        try {
          const sourceBooks = await this.libraryPort.listBooks();
          const localSource = sourceBooks.find((b) => b.id === entityId);
          const format = String(metadata.format ?? localSource?.format ?? 'epub');
          const expectedName = canonicalBookName(entityId, format);
          if (localSource?.filePath && !isAudiobookFormat(format) && (await isDriveAuthorized())) {
            const fileBytes = await this.libraryPort.getFileBytes(localSource.filePath);
            const guarded = await guardedUploadWithRetry(
              this.gdrive,
              canonicalName(entityId),
              format,
              new Uint8Array(fileBytes),
              () => recallBase(expectedName),
            );
            this.rememberManifestObject(guarded.objectName, guarded.marker);
            remoteRefs = buildRemoteRefs(entityId, format, guarded.fileId);
          }
        } catch (e) {
          if (isTransientFileLockError(e)) {
            logger.warn(
              'Skipped book file upload (temporarily locked by OS); will retry on next sync',
              { bookId: entityId, error: describeError(e) },
              'sync',
            );
          } else {
            throw e;
          }
        }

        await bookSync.upsertBook({
          id: entityId,
          userId: userId,
          title: String(metadata.title ?? ''),
          author: metadata.author != null ? String(metadata.author) : null,
          format: String(metadata.format ?? ''),
          contentHash: contentHash,
          filePath: null,
          coverUrl: coverUrl,
          description: localDescriptive?.description ?? null,
          publisher: localDescriptive?.publisher ?? null,
          tags: localDescriptive?.tags ?? [],
          totalPages: metadata.totalPages != null ? Number(metadata.totalPages) : null,
          sourceDevice: 'desktop',
          importedAt:
            metadata.importedAt != null ? String(metadata.importedAt) : new Date().toISOString(),
          updatedAt:
            metadata.updatedAt != null ? String(metadata.updatedAt) : new Date().toISOString(),
          ...(remoteRefs ?? {}),
        });
        try {
          await this.flushManifest();
        } catch (e) {
          logger.error('Failed to persist Drive manifest:', { error: describeError(e) }, 'sync');
        }
      } else if (entityType === 'BOOK' && operation === 'DELETE') {
        const bookSync = new SupabaseBookCatalogSync(userId);
        await bookSync.tombstoneBook(entityId);
      } else if (entityType === 'DICTIONARY_WORD') {
        const dictSync = new SupabaseDictionarySync(userId);
        if (operation === 'DELETE') {
          await dictSync.delete(String(payload.normalizedWord ?? ''));
        } else {
          const normalized = String(payload.normalizedWord ?? payload.normalized_word ?? '')
            .toLowerCase()
            .trim();
          await dictSync.upsert({
            id: entityId,
            userId,
            word: String(payload.word ?? ''),
            normalizedWord: normalized,
            tags: Array.isArray(payload.tags) ? (payload.tags as string[]) : [],
            srsStage: Number(payload.srsStage ?? payload.srs_stage ?? 0),
            updatedAt: String(payload.updatedAt ?? payload.updated_at ?? new Date().toISOString()),
            deletedAt:
              (payload.deletedAt as string | null) ?? (payload.deleted_at as string | null) ?? null,
            createdAt: String(payload.createdAt ?? payload.created_at ?? new Date().toISOString()),
            // REQ-DSI-003: the full snapshot travels field for field. Evidence is
            // never omitted and never coerced to '' — an absent key is an explicit null.
            definition: nullableText(payload.definition),
            partOfSpeech: nullableText(payload.partOfSpeech),
            phonetic: nullableText(payload.phonetic),
            example: nullableText(payload.example),
            quote: nullableText(payload.quote),
            sourceBookId: nullableText(payload.sourceBookId),
            sourceBookTitle: nullableText(payload.sourceBookTitle),
            sourceBookAuthor: nullableText(payload.sourceBookAuthor),
            sourceChapter: nullableText(payload.sourceChapter),
            sourceLocator: nullableText(payload.sourceLocator),
            translation: nullableText(payload.translation),
            nextReviewAt: nullableText(payload.nextReviewAt ?? payload.next_review_at),
            lastReviewedAt: nullableText(payload.lastReviewedAt ?? payload.last_reviewed_at),
            imageUrl: nullableText(payload.imageUrl ?? payload.image_url),
            imageAttribution: nullableText(payload.imageAttribution ?? payload.image_attribution),
          });
        }
      } else {
        throw new Error(`Unsupported outbox entity: ${entityType}/${operation}`);
      }
    });

    this.outboxService.start();
  }

  /**
   * Reset the outbox auth circuit breaker. Wired to SIGNED_IN / TOKEN_REFRESHED
   * (D4): fresh tokens mean an auth-class pause no longer applies, so the flush
   * may resume immediately instead of waiting out the backoff window.
   */
  static resetOutboxBreaker(): void {
    this.outboxService?.resetAuthBreaker();
  }

  // ─── Auto-sync observability (PR3) ──────────────────────────────────
  private static autoSyncInterval: ReturnType<typeof setInterval> | null = null;
  private static stopCatchUpTriggers: (() => void) | null = null;
  private static lastError: string | null = null;
  private static retryAttempt = 0;
  private static retryTimer: ReturnType<typeof setTimeout> | null = null;
  private static isAutoSyncSetup = false;
  private static healthDao = new SyncOutboxDao();

  private static isScopeEnabled(scope: string): boolean {
    try {
      const raw = localStorage.getItem('sync.scopes');
      if (!raw) return true;
      const map = JSON.parse(raw) as Record<string, boolean>;
      if (scope in map) return map[scope] !== false;
      return true;
    } catch {
      return true;
    }
  }

  static setupAutoSync(intervalMs = 30000): void {
    if (this.isAutoSyncSetup) return;
    this.isAutoSyncSetup = true;
    bookUserState.flushHandler = () => this.flushNow();

    // Ensure outbox processor exists
    this.setupOutboxProcessor();

    // Interval flush every 30s gated by hasLiveSession
    this.autoSyncInterval = setInterval(() => {
      void this.flushWithGate();
    }, intervalMs);

    this.stopCatchUpTriggers = startCatchUpTriggers({
      run: () => this.flushThenCatchUp(),
      canRun: () =>
        hasLiveSession() && !(typeof navigator !== 'undefined' && navigator.onLine === false),
    });

    if (hasLiveSession()) void this.flushThenCatchUp();
  }

  /**
   * Pushes local changes before pulling remote ones, so a pulled row never
   * lands on top of a newer local edit still waiting in the outbox.
   */
  static async flushThenCatchUp(): Promise<void> {
    await this.flushWithGate();
    await readerSyncState.catchUp();
  }

  static teardownAutoSync(): void {
    if (this.autoSyncInterval) {
      clearInterval(this.autoSyncInterval);
      this.autoSyncInterval = null;
    }
    if (this.retryTimer) {
      clearTimeout(this.retryTimer);
      this.retryTimer = null;
    }
    this.stopCatchUpTriggers?.();
    this.stopCatchUpTriggers = null;
    this.isAutoSyncSetup = false;
    bookUserState.flushHandler = null;
    this.retryAttempt = 0;
  }

  static async flushNow(): Promise<void> {
    await this.flushWithGate();
  }

  private static async flushWithGate(): Promise<void> {
    if (!hasLiveSession()) return;
    if (typeof navigator !== 'undefined' && !navigator.onLine) return;
    if (this.outboxService?.isBreakerPaused()) return;
    try {
      // Prefer outboxService flush (handles per-row handler + breaker)
      // but gated flush already checks hasLiveSession; on success update health
      await this.outboxService?.flush();
      this.lastError = null;
      this.retryAttempt = 0;
      if (this.retryTimer) {
        clearTimeout(this.retryTimer);
        this.retryTimer = null;
      }
    } catch (e) {
      const msg = describeError(e);
      this.lastError = msg;
      this.scheduleRetry();
    }
  }

  private static scheduleRetry(): void {
    if (this.retryTimer) return;
    // Exponential backoff 1s -> 2s -> 4s -> 8s -> 16s -> 30s max + jitter
    const base = 1000 * Math.pow(2, this.retryAttempt);
    const capped = Math.min(base, 30_000);
    const jitter = Math.random() * 200;
    const delay = capped + jitter;
    this.retryAttempt = Math.min(this.retryAttempt + 1, 5);
    this.retryTimer = setTimeout(() => {
      this.retryTimer = null;
      void this.flushWithGate();
    }, delay);
  }

  static async getSyncHealth(): Promise<SyncHealth> {
    let pendingCount = 0;
    const pendingUserId = authState.userId;
    try {
      // Pending count is this owner's queue: counting another account's rows
      // would report a sync backlog the user cannot act on. Rows waiting out a
      // retry backoff count too; they are still unsent.
      pendingCount = pendingUserId ? await this.healthDao.countPending(pendingUserId) : 0;
    } catch {
      pendingCount = 0;
    }

    // Realtime status derived from supabase getChannels
    let realtimeStatus: RealtimeStatus = 'closed';
    let realtimeMap: Record<string, RealtimeStatus> = {};
    try {
      const client = getSessionClient() as unknown as {
        getChannels?: () => Array<{ topic?: string; state?: string }>;
        getChannel?: (name: string) => { state?: string } | undefined;
      };
      const uid = authState.userId;
      if (uid && typeof client.getChannels === 'function') {
        const channels = client.getChannels();
        const relevant = channels.filter((c) => (c.topic ?? '').includes(uid));
        const mapState = (s: string): RealtimeStatus => {
          if (s === 'subscribed' || s === 'joined') return 'connected';
          if (s === 'joining' || s === 'connecting') return 'connecting';
          if (s === 'closed' || s === 'leaving' || s === 'unsubscribed') return 'closed';
          if (s === 'errored' || s === 'error') return 'error';
          return 'closed';
        };
        if (relevant.length > 0) {
          // Overall = worst status: error > closed > connecting > connected
          const rank: Record<RealtimeStatus, number> = {
            error: 3,
            closed: 2,
            connecting: 1,
            connected: 0,
          };
          let worst: RealtimeStatus = 'connected';
          for (const ch of relevant) {
            const st = mapState(ch.state ?? '');
            realtimeMap[ch.topic ?? 'unknown'] = st;
            if (rank[st] > rank[worst]) worst = st;
          }
          realtimeStatus = worst;
        }
      }
    } catch {
      realtimeStatus = 'closed';
    }

    return {
      // The last complete download from the server for this account.
      lastSyncAt: pendingUserId ? readLastPull(pendingUserId) : null,
      pendingCount,
      lastError: this.lastError,
      realtimeStatus,
      outboxDepth: pendingCount,
      realtime: realtimeMap,
    };
  }

  /**
   * Sync book metadata catalog with Supabase.
   *
   * Flow:
   * 1. Fetch remote catalog from user_books table
   * 2. Get local books from SQLite
   * 3. Reconcile: push local books that are missing from the remote catalog
   *
   * The shelf "Available from other devices" section is no longer fed from
   * user_books — it lists Drive directly via
   * `downloadableCatalog.loadAvailableFromDrive()` (T-03).
   */
  static async syncBookCatalog(): Promise<void> {
    if (!authState.userId) return;
    // D1: re-verify the live session once for silent drops (DA-1 "stale without event").
    if (!(await recheckLiveSession())) return;

    try {
      const catalogSync = new SupabaseBookCatalogSync(authState.userId);

      // 1. Fetch remote catalog
      const remoteBooks = await catalogSync.fetchCatalog();

      // 2. Get local books — library listing for coverPath, book listing for filePath
      const [booksWithCover, sourceBooks] = await Promise.all([
        this.libraryPort.listLibraryBooks(),
        this.libraryPort.listBooks(),
      ]);
      const filePathByBookId = new Map(sourceBooks.map((b) => [b.id, b.filePath]));
      const localBooks = booksWithCover.map((lb) => ({
        ...lb,
        filePath: filePathByBookId.get(lb.id) ?? '',
      }));

      const remoteIds = new Set(remoteBooks.map((b) => b.id));
      const driveConnected = await isDriveAuthorized();

      // 3. Reconcile: push any local book missing from remote catalog, or
      // present in the catalog but without a Drive remote ref (the outbox
      // BOOK/UPSERT may have been lost silently, leaving metadata-only rows).
      for (const book of localBooks) {
        const isAudiobook = isAudiobookFormat(book.format);
        const remoteBook = remoteBooks.find((rb) => rb.id === book.id);
        const missingFromCatalog = !remoteIds.has(book.id);
        // Audiobooks are multi-track directories or large audio bundles, not
        // flat Drive files, so they never carry a Drive remoteProvider.
        const missingRemoteRef =
          driveConnected && !isAudiobook && Boolean(remoteBook && !remoteBook.remoteProvider);
        if (!missingFromCatalog && !missingRemoteRef) continue;
        try {
          // Cover upload: try to read the cover file and upload to Storage
          let coverUrl: string | null = null;
          try {
            if (book.coverPath) {
              const coverBytes = await this.libraryPort.getFileBytes(book.coverPath);
              coverUrl = await catalogSync.uploadCover(
                authState.userId,
                book.id,
                new Uint8Array(coverBytes).buffer as ArrayBuffer,
              );
            }
          } catch (e) {
            reportCoverFailure(book.id, e);
          }

          // Binary upload to Drive + remote-ref persistence (DRP-1) when the
          // local file exists and the catalog row has no remote ref yet. The
          // upload must succeed before refs are written; on failure the error
          // is non-blocking for metadata but no partial refs are persisted.
          let remoteRefs: ReturnType<typeof buildRemoteRefs> | null = null;
          let contentHash: string | undefined;
          if (book.filePath && missingRemoteRef && !isAudiobook) {
            try {
              const fileBytes = await this.libraryPort.getFileBytes(book.filePath);
              contentHash = await computeContentHash(fileBytes);
              const format = book.format || 'epub';
              const expectedName = canonicalBookName(book.id, format);
              // New upload: readable `Title -- id.ext` (see the local-only pass
              // below for the identity/collision rationale).
              const guarded = await guardedUploadWithRetry(
                this.gdrive,
                canonicalName(book.id),
                format,
                new Uint8Array(fileBytes),
                () => recallBase(expectedName),
                undefined,
                readableDriveObjectName(book.title, book.id, format),
              );
              this.rememberManifestObject(guarded.objectName, guarded.marker);
              remoteRefs = buildRemoteRefs(book.id, format, guarded.fileId);
            } catch (e) {
              if (isTransientFileLockError(e)) {
                logger.warn(
                  'Skipped book file upload (temporarily locked by OS); will retry on next sync',
                  { bookId: book.id, error: describeError(e) },
                  'sync',
                );
              } else {
                logger.error(
                  'Failed to upload book file',
                  { bookId: book.id, error: describeError(e) },
                  'sync',
                );
              }
            }
          }

          await catalogSync.upsertBook({
            id: book.id,
            userId: authState.userId,
            title: book.title,
            author: book.author || null,
            format: book.format,
            filePath: book.filePath || null,
            coverUrl: coverUrl,
            description: book.description ?? null,
            publisher: book.publisher ?? null,
            tags: book.tags ?? [],
            totalPages: book.totalPages > 0 ? book.totalPages : null,
            sourceDevice: 'desktop',
            sourceAddonId: book.sourceAddonId,
            sourceItemId: book.sourceItemId,
            importedAt: book.createdAt,
            updatedAt: book.updatedAt,
            ...(remoteRefs ?? {}),
            ...(contentHash ? { contentHash } : {}),
          });
          recordCatalogSyncSuccess(book.id);
        } catch (e) {
          // Aggregate, never a toast: a background cycle surfaces the typed
          // per-book failure in the Data/Storage panel status line instead.
          recordCatalogSyncFailure(book.id, toSyncError(e, book.id).code);
          logger.error(
            'Failed to push local book to catalog',
            { bookId: book.id, error: describeError(e) },
            'sync',
          );
        }
      }
    } catch (e) {
      // SR-3: typed AUTH_REQUIRED/AUTH_EXPIRED must surface, never console.error-only.
      reportAuthError(e);
      logger.error('Failed to sync book catalog:', { error: describeError(e) }, 'sync');
    }
  }

  static async syncMetadata(): Promise<void> {
    if (!authState.isSignedIn) return;
    // D1: async sync path re-verifies the live session once (DA-1.2).
    if (!(await recheckLiveSession())) return;

    if (this.metadataSyncPromise) return this.metadataSyncPromise;

    const syncPromise = Promise.all([this.syncBooks(), this.syncState(), this.syncBookCatalog()])
      .then(() => {
        // One tray entry per sync-run outcome (feed-only; no OS for sync).
        notify({
          source: 'sync',
          severity: 'success',
          i18nKey: 'notifications.kind.syncSuccess',
          target: { kind: 'route', route: 'sync' },
        });
        return undefined;
      })
      .catch((error: unknown) => {
        if (isNetworkFailure(error)) {
          // Offline is a state, not a failure: no toast and no tray entry per run.
          logger.warn(
            'Startup metadata sync skipped: offline',
            { error: describeError(error) },
            'sync',
          );
          return;
        }
        notify({
          source: 'sync',
          severity: 'error',
          i18nKey: 'notifications.kind.syncFailure',
          i18nParams: { detail: error instanceof Error ? error.message : 'Failed' },
          target: { kind: 'route', route: 'sync' },
        });
        reportAuthError(error);
        logger.error('Failed to sync startup metadata:', { error: describeError(error) }, 'sync');
      })
      .finally(() => {
        if (this.metadataSyncPromise === syncPromise) {
          this.metadataSyncPromise = null;
        }
      });

    this.metadataSyncPromise = syncPromise;
    return syncPromise;
  }

  /**
   * On first sync after login, run the one-time import of Drive progress,
   * bookmarks, highlights, and tags to Supabase.
   */
  private static async ensureSupabaseImport(): Promise<void> {
    if (this.supabaseImportDone) return;
    if (
      this.readingProgressSync === 'drive' &&
      this.bookmarkSync === 'drive' &&
      this.highlightSync === 'drive'
    )
      return;
    if (!authState.userId) return;
    // The in-memory flag resets on every launch; without the persisted marker each
    // start re-upserted every local highlight with `updated_at = createdAt`.
    const importDoneKey = `sync.supabaseImportDone.${authState.userId}`;
    if (localStorage.getItem(importDoneKey) === '1') {
      this.supabaseImportDone = true;
      return;
    }
    // D1: re-verify the live session once for silent drops (DA-1.2).
    if (!(await recheckLiveSession())) return;

    try {
      const sync = new SupabaseProgressSync(authState.userId);
      const localBooks = await this.libraryPort.listBooks();

      // ── Import progress ──
      if (this.readingProgressSync !== 'drive') {
        const progressRows: Array<{
          userId: string;
          bookId: string;
          cfiLocation: string;
          percentage: number;
          updatedAt: string;
        }> = [];

        for (const book of localBooks) {
          const progress = await this.viewerPort.getProgress(book.id);
          if (progress) {
            progressRows.push({
              userId: authState.userId,
              bookId: progress.bookId,
              cfiLocation: progress.cfiLocation,
              percentage: progress.percentage,
              updatedAt: progress.updatedAt,
            });
          }
        }

        if (progressRows.length > 0) {
          await sync.importFromDrive(progressRows);
        }
      }

      // ── Import bookmarks ──
      if (this.bookmarkSync !== 'drive') {
        const bookmarkRows: Array<{
          userId: string;
          bookId: string;
          cfiLocation: string;
          titleSnippet: string | null;
          updatedAt: string;
        }> = [];

        for (const book of localBooks) {
          const bookmarks = await this.viewerPort.listBookmarks(book.id);
          for (const b of bookmarks) {
            bookmarkRows.push({
              userId: authState.userId,
              bookId: b.bookId,
              cfiLocation: '',
              titleSnippet: b.title ?? null,
              updatedAt: b.createdAt,
            });
          }
        }

        if (bookmarkRows.length > 0) {
          await sync.importBookmarksFromDrive(
            bookmarkRows.map((b) => ({
              ...b,
              id: crypto.randomUUID(),
              locatorJson: null,
              deletedAt: null,
            })),
          );
        }
      }

      // ── Import highlights + tags ──
      if (this.highlightSync !== 'drive') {
        const highlightRows: Array<{
          id: string;
          userId: string;
          bookId: string;
          cfiRange: string;
          textContent: string;
          note: string | null;
          color: string;
          rectJson: HighlightRectJson | null;
          updatedAt: string;
        }> = [];

        for (const book of localBooks) {
          const highlights = await this.viewerPort.listHighlights(book.id);
          for (const h of highlights) {
            highlightRows.push({
              id: h.id,
              userId: authState.userId,
              bookId: h.bookId,
              cfiRange: h.cfi ?? '',
              textContent: h.text,
              note: h.note ?? null,
              color: h.color,
              // The stored envelope, or nothing. A zeroed box would claim
              // geometry at the page origin, which a restore would then paint.
              rectJson: toHighlightRectJson(h.rectJson),
              updatedAt: h.createdAt,
            });
          }

          // Import tags for each highlight
          for (const h of highlights) {
            const tags: TagDto[] = await this.viewerPort.listTagsForHighlight(h.id).catch(() => []);
            for (const tag of tags) {
              const tagRow = await sync.upsertTag({
                userId: authState.userId,
                name: tag.name,
                color: tag.color ?? null,
              });
              await sync.linkTagToHighlight(h.id, tagRow.id!);
            }
          }
        }

        if (highlightRows.length > 0) {
          await sync.importHighlightsFromDrive(
            highlightRows.map((h) => ({
              ...h,
              type: null,
              locatorJson: null,
              deletedAt: null,
            })),
          );
        }
      }

      this.supabaseImportDone = true;
      localStorage.setItem(importDoneKey, '1');
    } catch (e) {
      logger.error('Failed to import data to Supabase:', { error: describeError(e) }, 'sync');
      // Non-blocking — retry on next sync
    }
  }

  /**
   * FR-07 Phase A: for each local book, adopt an already-canonical remote
   * object or copy a legacy-named one to the canonical name. The source is
   * never deleted; a failed verification leaves it in place. Reuses the caller's
   * remote listing so no extra Drive round-trip is issued.
   */
  private static async reconcileDriveNames(
    localBooks: Awaited<ReturnType<LibraryPort['listBooks']>>,
    remoteBookFiles: string[],
  ): Promise<void> {
    const books = localBooks.map((book) => ({
      bookId: book.id,
      extension: book.format || 'epub',
    }));
    const actions = planReconciliation(
      books,
      remoteBookFiles.map((name) => ({ name })),
    );

    for (const action of actions) {
      if (action.kind === 'flag-mismatch') {
        logger.warn(
          'Drive reconcile: canonical/legacy twin mismatch',
          { canonicalName: action.canonicalName },
          'sync',
        );
        continue;
      }
      if (action.kind !== 'copy-to-canonical') continue;
      try {
        const sourceBytes = await this.gdrive.download(action.sourceName);
        const extension = action.canonicalName.split('.').pop() ?? 'epub';
        const guarded = await guardedUploadWithRetry(
          this.gdrive,
          canonicalName(action.bookId),
          extension,
          sourceBytes,
          () => recallBase(action.canonicalName),
        );
        this.rememberManifestObject(guarded.objectName, guarded.marker);
        const verifyBytes = await this.gdrive.download(guarded.objectName);
        if (verifyBytes.length !== sourceBytes.length) {
          logger.error(
            'Drive reconcile: verification failed; source kept',
            { canonicalName: action.canonicalName },
            'sync',
          );
        }
      } catch (e) {
        reportAuthError(e);
        logger.error(
          'Drive reconcile failed',
          { sourceName: action.sourceName, error: describeError(e) },
          'sync',
        );
      }
    }
  }

  /**
   * Sync book files with Drive — download missing files, upload local-only files.
   * Book metadata (title, author) stays local-only (no table sync).
   */
  private static async syncBooks(): Promise<void> {
    const userId = authState.userId;
    if (!userId) return;
    // D1: re-verify the live session once for silent drops (DA-1.2).
    if (!(await recheckLiveSession())) return;
    if (!(await isDriveReadyForSync())) return;

    // 1. List remote book files from Drive
    const remoteFiles = await this.gdrive.list('');
    const remoteBookFiles = remoteFiles.filter((f) => !f.endsWith('_state.json'));

    // 2. Get local books from SQLite
    const localBooks = await this.libraryPort.listBooks();
    // Audiobooks are multi-track directories or large audio bundles, not single
    // flat document files (`.epub`/`.pdf`), so Drive flat-file sync skips them.
    const driveSyncableBooks = localBooks.filter((book) => !isAudiobookFormat(book.format));

    // 2b. FR-07 Phase A reconciliation: adopt an already-canonical remote
    // object, or copy a legacy-named one to the canonical name without ever
    // deleting the source. Reuses the listing above (no extra Drive round-trip).
    await this.reconcileDriveNames(driveSyncableBooks, remoteBookFiles);

    // 3. Download book files that are on Drive but missing locally.
    // Match on parsed identity, not the exact name, so BOTH an id-only file
    // (`<id>.epub`) and a readable one (`<title> -- <id>.epub`) resolve to the
    // owning book.
    for (const remoteFile of remoteBookFiles) {
      const parsedRemote = parseCanonicalBookName(remoteFile);
      const localBook = parsedRemote
        ? driveSyncableBooks.find((b) => b.id === parsedRemote.bookId)
        : undefined;

      if (localBook) {
        const existsLocally = await this.libraryPort.fileExists(localBook.filePath);
        if (!existsLocally) {
          try {
            logger.debug('Syncing missing file for book', { bookId: localBook.id }, 'sync');
            const fileData = await this.gdrive.download(remoteFile);
            // The row may still carry the placeholder title the FK guard gave it
            // (`Unknown Title (sync stub) …`). Passing the stored title back
            // would be a no-op for that row and pointless for a healthy one, so
            // only the real metadata is offered — and only when the stored title
            // is a placeholder, so a metadata-less write never rewrites a good
            // title with the raw id (the Rust side preserves on absent meta).
            const meta = await extractRestoredBookMeta(localBook, fileData);
            await this.libraryPort.saveBookFile(
              localBook.id,
              Array.from(fileData),
              meta ?? undefined,
            );
          } catch (e) {
            reportAuthError(e);
            logger.error(
              'Failed to sync book file',
              { bookId: localBook.id, error: describeError(e) },
              'sync',
            );
          }
        }
      }
    }

    // 4. Upload local-only books to Drive (file only, not metadata).
    // A book counts as already-remote when ANY remote file resolves to its id —
    // whether id-only or readable — so a readable-named upload is never
    // duplicated as a second id-only file (and vice versa).
    const remoteBookIds = new Set(
      remoteBookFiles
        .map((name) => parseCanonicalBookName(name)?.bookId)
        .filter((id): id is string => id != null),
    );
    for (const localBook of driveSyncableBooks) {
      const expectedName = canonicalBookName(localBook.id, localBook.format || 'epub');
      if (!remoteBookIds.has(localBook.id)) {
        try {
          const existsLocally = await this.libraryPort.fileExists(localBook.filePath);
          if (existsLocally) {
            const fileBytes = await this.libraryPort.getFileBytes(localBook.filePath);
            const contentHash = await computeContentHash(fileBytes);
            const format = localBook.format || 'epub';
            // New uploads use the readable `Title -- id.ext` name so the user can
            // identify the file in Drive. The id stays embedded for stable
            // identity and collision-free concurrent uploads. An existing
            // id-only file for the same book is never renamed or duplicated: when
            // the canonical name is already remote, this branch is skipped.
            const guarded = await guardedUploadWithRetry(
              this.gdrive,
              canonicalName(localBook.id),
              format,
              new Uint8Array(fileBytes),
              () => recallBase(expectedName),
              undefined,
              readableDriveObjectName(localBook.title, localBook.id, format),
            );
            this.rememberManifestObject(guarded.objectName, guarded.marker);
            // Persist the remote ref (DRP-1): the upload fileId was previously
            // discarded. The merge upsert preserves existing fields and never
            // lowers catalog_version (DRP-2).
            try {
              const bookSync = new SupabaseBookCatalogSync(userId);
              await bookSync.upsertBook({
                id: localBook.id,
                userId,
                title: localBook.title,
                author: localBook.author || null,
                format: localBook.format,
                filePath: null,
                coverUrl: null,
                description: null,
                totalPages: null,
                sourceDevice: 'desktop',
                sourceAddonId: localBook.sourceAddonId,
                sourceItemId: localBook.sourceItemId,
                ...buildRemoteRefs(localBook.id, localBook.format, guarded.fileId),
                contentHash,
                importedAt: localBook.createdAt,
                updatedAt: new Date().toISOString(),
              });
            } catch (persistError) {
              logger.error(
                'Failed to persist Drive refs for book',
                {
                  bookId: localBook.id,
                  error: describeError(persistError),
                },
                'sync',
              );
            }
          }
        } catch (e) {
          if (isTransientFileLockError(e)) {
            logger.warn(
              'Skipped book file upload (temporarily locked by OS); will retry on next sync',
              { bookId: localBook.id, error: describeError(e) },
              'sync',
            );
          } else {
            reportAuthError(e);
            logger.error(
              'Failed to upload book file',
              { bookId: localBook.id, error: describeError(e) },
              'sync',
            );
          }
        }
      }
    }

    try {
      await this.flushManifest();
    } catch (e) {
      logger.error('Failed to persist Drive manifest:', { error: describeError(e) }, 'sync');
    }
  }

  /**
   * Sync reading state — PR2: Supabase SoT hot only.
   * Drive hot push/pull removed; cold backup is DriveColdBackupService (PR3).
   * Hot state is handled via outbox → Supabase (setupOutboxProcessor) + Realtime supervisor.
   * This method now only runs the one-time Drive→Supabase import for migrated users.
   */
  private static async syncState(): Promise<void> {
    if (!(await recheckLiveSession())) return;
    await this.ensureSupabaseImport();
    // PR2: no Drive hot sync — Supabase Realtime + outbox is sole hot path.
    // Import above covers legacy Drive state.json migration; do not pull/push Drive.
  }
}
