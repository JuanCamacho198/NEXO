<script lang="ts">
  import { appState } from '$lib/shared/stores/AppState.svelte';
  import { libraryState } from '$lib/shared/stores/LibraryDomainState.svelte';
  import { bulkImportState } from '$lib/shared/stores/BulkImportDomainState.svelte';
  import {
    EditMetadataModal,
    BulkImportModal,
    RemoveBookModal,
    SaveWebArticleModal,
  } from '$lib/features/library';
  import ShelfDetailModal from '$lib/features/library/ShelfDetailModal.svelte';
  import { navigationState } from '$lib/shared/stores/NavigationDomainState.svelte';
  import type { ReaderBook } from '$lib/shared/types';
  import ErrorToast from '$lib/shared/ui/feedback/ErrorToast.svelte';
  import ErrorFallback from '$lib/shared/ui/feedback/ErrorFallback.svelte';
  import FinishPrompt from '$lib/shared/ui/feedback/FinishPrompt.svelte';
  import ToastHost from '$lib/shared/ui/feedback/ToastHost.svelte';
  import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
  import FeedbackDialog from '$lib/shared/ui/feedback/FeedbackDialog.svelte';
  import AddonInstallConfirmDialog from '$lib/shared/ui/addons/AddonInstallConfirmDialog.svelte';
  import AddonCollectionConfirmDialog from '$lib/shared/ui/addons/AddonCollectionConfirmDialog.svelte';
  import {
    getAddonRegistry,
    defaultAddonTransport,
  } from '$lib/shared/services/addons/AddonRegistry';
  import { createInstallDeepLink } from '$lib/features/settings/useInstallDeepLink.svelte';
  import { createCollectionDeepLink } from '$lib/features/addons/useCollectionDeepLink.svelte';
  import { setInstallDeepLinkHandler } from '$lib/features/addons/installDeepLink';
  import { openConfigurePage } from '$lib/shared/services/addons/addonConfigure';
  import { setCollectionDeepLinkHandler } from '$lib/features/addons/collectionDeepLink';
  import {
    isDismissed,
    readLastEventId,
    startAutoFlush,
    flushFeedbackQueue,
    feedbackBookContext,
    type FlushTransport,
  } from '$lib/shared/feedback/feedbackStore';
  import * as Sentry from '@sentry/browser';

  // Spec D3 — triggers: ErrorFallback (desktop) opens the feedback dialog;
  // on next-launch-after-crash the persisted last-event-id is read on mount
  // and the dialog opens automatically. The dialog itself owns the dismiss
  // marker so a dismissed eventId never re-prompts.

  // The book details live here, once, for every screen that can ask for them
  // (Home's shelf, the library grid and list, statistics, notifications). They
  // used to be mounted inside Home's shelf only, so "Ver detalles" anywhere
  // else set the request and nothing answered it.
  const shelfDetailsBook = $derived(
    navigationState.shelfDetailsBookId
      ? (libraryState.books.find((b) => b.id === navigationState.shelfDetailsBookId) ?? null)
      : null,
  );
  let shelfDetailsOpen = $state(false);
  $effect(() => {
    shelfDetailsOpen = shelfDetailsBook !== null;
  });
  $effect(() => {
    if (!shelfDetailsOpen && navigationState.shelfDetailsBookId)
      navigationState.closeShelfDetails();
  });

  let feedbackOpen = $state(false);
  let feedbackEventId = $state<string | null>(null);

  // Public for ErrorFallback — see the listen-for-event pattern below.
  export function openFeedback(eventId: string | null = null): void {
    feedbackEventId = eventId ?? readLastEventId();
    feedbackOpen = true;
  }

  // Auto-prompt on next launch after a crash (post-crash next-launch trigger).
  // We only fire when a non-dismissed eventId is persisted in localStorage.
  // The dismissed-set is checked here so a once-dismissed crash never
  // re-nags even if the user reopens the app weeks later. The dialog itself
  // handles the online/offline gate by queueing on `navigator.onLine === false`.
  $effect(() => {
    if (typeof window === 'undefined') return;
    const lastId = readLastEventId();
    if (lastId && !isDismissed(lastId)) {
      feedbackEventId = lastId;
      feedbackOpen = true;
    }
  });

  // Spec D3 — ErrorFallback trigger. ErrorFallback dispatches
  // `np:open-feedback` (no eventId payload — by the time the fallback
  // renders, Sentry.lastEventId() has already been persisted to
  // `np.feedback.lastEventId` so we just call openFeedback(null) and
  // fall back to readLastEventId() inside the function).
  $effect(() => {
    if (typeof window === 'undefined') return;
    const onOpen = (): void => {
      openFeedback(null);
    };
    window.addEventListener('np:open-feedback', onOpen);
    return () => window.removeEventListener('np:open-feedback', onOpen);
  });

  // Wire the auto-flush listener: every time `online` fires we try to
  // drain the offline queue through Sentry.captureFeedback. The transport
  // mirrors the dialog's own send path so failures fall back to re-queue.
  $effect(() => {
    if (typeof window === 'undefined') return;
    const transport: FlushTransport = {
      send: async (item) => {
        try {
          Sentry.withScope((scope) => {
            const book = feedbackBookContext(item);
            if (book) scope.setContext('book', book as unknown as Record<string, unknown>);
            // Consent-gated diagnostics bundle carried by the queued entry.
            // Oversized bundles were already dropped by flushFeedbackQueue.
            if (item.bundle) {
              scope.setContext('diagnostics', { bundle: item.bundle });
            }
            scope.setTag('feedback.source', 'desktop-modal-flush');
            Sentry.captureFeedback({
              message: item.message,
              // eventId is `string | null`; captureFeedback wants `string | undefined`.
              associatedEventId:
                item.eventId == null || item.eventId === 'no-event' ? undefined : item.eventId,
            });
          });
          return true;
        } catch {
          return false;
        }
      },
    };
    const handle = startAutoFlush(transport);
    // Best-effort initial flush on mount — covers the case where the
    // browser was already online when the app started.
    void flushFeedbackQueue(transport);
    return () => handle();
  });

  // sdd/addon-deeplink-v1: single shared registry + deep-link install flow.
  // setInstallDeepLinkHandler routes parsed install URLs from main.ts's
  // handleDeepLinkUrls (cold onOpenUrl + warm single-instance event) here.
  const installDeepLink = createInstallDeepLink({
    registry: getAddonRegistry(),
    transport: defaultAddonTransport(),
  });
  setInstallDeepLinkHandler((url) => void installDeepLink.handleInstallUrl(url));

  // task 15: one link installs a whole set. Same registry + transport as the
  // single-addon flow, so a collection entry is stored by the same code path.
  const collectionDeepLink = createCollectionDeepLink({
    registry: getAddonRegistry(),
    transport: defaultAddonTransport(),
  });
  setCollectionDeepLinkHandler((url) => void collectionDeepLink.handleCollectionUrl(url));

  async function findCoverFromOpenLibrary(
    book: import('$lib/shared/types').LibraryBookDto,
  ): Promise<'updated' | 'not_found' | 'error'> {
    const outcome = await libraryState.handleFindOpenLibraryCover(book);
    if (outcome === 'updated') {
      pushToast('success', appState.t('shelf.coverUpdated'));
    } else if (outcome === 'not_found') {
      pushToast('info', appState.t('shelf.coverNotFound'));
    } else {
      pushToast('error', appState.t('shelf.coverLookupFailed'));
    }
    return outcome;
  }
</script>

<ShelfDetailModal
  bind:open={shelfDetailsOpen}
  book={shelfDetailsBook}
  t={appState.t}
  onClose={() => navigationState.closeShelfDetails()}
  onStartReading={(b) => {
    navigationState.closeShelfDetails();
    void appState.startReading(b as unknown as ReaderBook);
  }}
  onEdit={(b) => libraryState.handleEditBook(b as unknown as ReaderBook)}
  onStatusChange={(b, s) =>
    libraryState.handleStatusChange(
      b as unknown as ReaderBook,
      s as 'to_read' | 'reading' | 'completed' | null,
    )}
  onToggleFavorite={(b) => libraryState.handleToggleFavorite(b as unknown as ReaderBook)}
  onRemove={(b) => {
    libraryState.pendingRemoveBook = b as unknown as ReaderBook;
  }}
  onFindCover={(b) => findCoverFromOpenLibrary(b)}
/>

<FinishPrompt t={appState.t} />

<EditMetadataModal
  book={libraryState.editingBook as import('$lib/shared/types').LibraryBookDto | null}
  open={libraryState.editingBook !== null}
  onClose={() => {
    libraryState.editingBook = null;
  }}
  onSave={(book) => libraryState.handleSaveEditedBook(book)}
  onReplaceCover={(bookId, cover) => libraryState.handleReplaceCover(bookId, cover)}
  onRemoveCover={(book) => libraryState.handleDeleteCover(book)}
  onFindCover={(book) => findCoverFromOpenLibrary(book)}
  t={appState.t}
/>

<BulkImportModal
  open={bulkImportState.isBulkImportOpen}
  folderName={bulkImportState.bulkImportFolderName}
  folderPath={bulkImportState.bulkImportFolderPath}
  scanResult={bulkImportState.bulkScanResult}
  isScanning={bulkImportState.isBulkScanning}
  scanError={bulkImportState.bulkScanError}
  isImporting={bulkImportState.isBulkImporting}
  importProgress={bulkImportState.bulkImportProgress}
  importSummary={bulkImportState.bulkImportSummary}
  onClose={() => bulkImportState.closeBulkImportModal()}
  onPickFolder={() =>
    bulkImportState.handlePickBulkImportFolder(appState.t('library.bulkImport.selectFolderTitle'))}
  onScan={() => bulkImportState.handleScanBulkImportFolder()}
  onStartImport={() => bulkImportState.handleStartBulkImport()}
  onCancelImport={() => bulkImportState.handleCancelBulkImport()}
  t={appState.t}
/>

<ErrorToast />
<ErrorFallback />

<FeedbackDialog
  bind:open={feedbackOpen}
  eventId={feedbackEventId}
  onDismiss={(id) => {
    if (id) {
      // markDismissed is called inside the dialog; here we just close.
    }
    feedbackEventId = null;
  }}
/>

<RemoveBookModal
  open={libraryState.pendingRemoveBook !== null}
  onClose={() => {
    libraryState.pendingRemoveBook = null;
  }}
  t={appState.t}
/>

<SaveWebArticleModal
  open={libraryState.isSaveWebArticleOpen}
  onClose={() => libraryState.closeSaveWebArticleModal()}
  onSave={(input) => libraryState.importWebArticle(input)}
  onFetchFeed={(url) => libraryState.fetchRssFeed(url)}
  onImported={async (book) => {
    libraryState.closeSaveWebArticleModal();
    await appState.loadLibrary();
    pushToast('success', appState.t('library.webArticle.savedToast', { title: book.title }));
    const loaded = libraryState.getBookById(book.id);
    if (loaded) {
      void appState.startReading(loaded);
    }
  }}
  t={appState.t}
/>

<!-- sdd/addon-deeplink-v1: confirm-install flow (cold + warm deep link). -->
<AddonInstallConfirmDialog
  t={appState.t}
  open={installDeepLink.dialogOpen}
  manifest={installDeepLink.manifest}
  busy={installDeepLink.state === 'installing'}
  error={installDeepLink.errorCode}
  configureUrl={installDeepLink.configureUrl}
  alreadyInstalled={installDeepLink.alreadyInstalled}
  onconfirm={() => void installDeepLink.confirm()}
  onconfigure={() => {
    if (installDeepLink.configureUrl) void openConfigurePage(installDeepLink.configureUrl);
  }}
  oncancel={() => installDeepLink.cancel()}
/>

<!-- task 15: confirm-install flow for a whole collection link. -->
<AddonCollectionConfirmDialog
  t={appState.t}
  open={collectionDeepLink.dialogOpen}
  entries={collectionDeepLink.entries}
  skipped={collectionDeepLink.skipped}
  alreadyInstalled={collectionDeepLink.alreadyInstalled}
  busy={collectionDeepLink.state === 'installing' || collectionDeepLink.state === 'fetching'}
  error={collectionDeepLink.errorCode}
  onconfirm={() => void collectionDeepLink.confirm()}
  oncancel={() => collectionDeepLink.cancel()}
/>

<ToastHost />
