<script lang="ts">
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import {
    formatBytes,
    formatEta,
    formatSpeed,
    isTorrentTransferActive,
    shouldShowImportState,
    torrentTransferErrorHintKey,
    torrentTransferErrorMessageKey,
    torrentTransfersStore,
    type TorrentTransfer,
    type TorrentTransferStatus,
    type TorrentTransfersStore,
  } from '$lib/shared/services/addons/torrentTransfersStore.svelte';
  import { openImportedBook } from '../openImportedBook';
  import TorrentFilesModal from './TorrentFilesModal.svelte';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;
  type Props = {
    t: Translate;
    store?: TorrentTransfersStore;
    onOpenBook?: (bookId: string) => void | Promise<void>;
    embedded?: boolean;
  };
  let { t, store = torrentTransfersStore, onOpenBook, embedded = false }: Props = $props();

  const STATUS_KEY: Record<TorrentTransferStatus, MessageKey> = {
    resolving_metadata: 'addons.torrentTransfers.status.resolving_metadata',
    queued: 'addons.torrentTransfers.status.queued',
    downloading: 'addons.torrentTransfers.status.downloading',
    seeding: 'addons.torrentTransfers.status.seeding',
    error: 'addons.torrentTransfers.status.error',
    paused: 'addons.torrentTransfers.status.paused',
    checking: 'addons.torrentTransfers.status.checking',
    done: 'addons.torrentTransfers.status.done',
  };

  let filesModalTransfer = $state<TorrentTransfer | null>(null);
  let filesModalOpen = $state(false);

  $effect(() => {
    void store.init();
    return () => store.dispose();
  });

  function labelOf(transfer: TorrentTransfer): string {
    return transfer.title ?? transfer.name ?? transfer.infoHash;
  }
  function errorKey(code: string | null): MessageKey {
    return torrentTransferErrorMessageKey(code ?? '');
  }
  function hintKey(code: string | null): MessageKey {
    return torrentTransferErrorHintKey(code ?? '');
  }
  function showProgress(transfer: TorrentTransfer): boolean {
    return (
      transfer.status === 'downloading' ||
      transfer.status === 'seeding' ||
      transfer.status === 'checking' ||
      transfer.status === 'paused' ||
      transfer.status === 'done'
    );
  }
  function showImportState(transfer: TorrentTransfer): boolean {
    return shouldShowImportState(transfer);
  }
  function importMessageKey(transfer: TorrentTransfer): MessageKey {
    switch (transfer.importStatus) {
      case 'imported':
        return 'addons.torrentTransfers.import.imported';
      case 'not_found':
        return 'addons.torrentTransfers.import.notFound';
      case 'error':
        return errorKey(transfer.importErrorCode ?? '');
      default:
        return 'addons.torrentTransfers.import.pending';
    }
  }
  function canRetryImport(transfer: TorrentTransfer): boolean {
    return transfer.importStatus === 'not_found' || transfer.importStatus === 'error';
  }
  function canPickFiles(transfer: TorrentTransfer): boolean {
    return transfer.status !== 'resolving_metadata' && transfer.status !== 'error';
  }
  function openFilesModal(transfer: TorrentTransfer): void {
    filesModalTransfer = transfer;
    filesModalOpen = true;
  }
  function closeFilesModal(): void {
    filesModalOpen = false;
    filesModalTransfer = null;
  }
  function handleOpenBook(bookId: string): void {
    if (onOpenBook) {
      void onOpenBook(bookId);
      return;
    }
    void openImportedBook(bookId);
  }
  function peersText(transfer: TorrentTransfer): string | null {
    if (transfer.peersConnected == null) return null;
    if (transfer.peersSeen != null) {
      return t('addons.torrentTransfers.peers', {
        connected: transfer.peersConnected,
        seen: transfer.peersSeen,
      });
    }
    return t('addons.torrentTransfers.peersConnected', {
      connected: transfer.peersConnected,
    });
  }
</script>

{#snippet transferList()}
  {#if store.lastErrorCode !== null}
    <div role="alert" class="flex flex-col gap-0.5">
      <p class="m-0 text-sm text-(--color-text-muted)">
        {t(errorKey(store.lastErrorCode))}
      </p>
      <p class="m-0 text-xs text-(--color-text-muted)">
        {t(hintKey(store.lastErrorCode))}
      </p>
    </div>
  {/if}
  <ul class="m-0 flex list-none flex-col gap-3 p-0">
    {#each store.transfers as transfer (transfer.infoHash)}
      {@const eta = transfer.status === 'downloading' ? formatEta(transfer.etaSeconds) : null}
      {@const peers = peersText(transfer)}
      {@const isBusy = store.busyInfoHash === transfer.infoHash}
      <li
        class="flex flex-col gap-1.5 rounded-lg border border-(--color-edge)/60 bg-(--color-surface-subtle)/50 p-2.5"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <span class="text-sm font-medium text-(--color-primary)">{labelOf(transfer)}</span>
          <span class="text-xs text-(--color-text-muted)">{t(STATUS_KEY[transfer.status])}</span>
        </div>

        {#if transfer.status === 'resolving_metadata'}
          <progress
            class="w-full"
            aria-label={t('addons.torrentTransfers.status.resolving_metadata')}
          ></progress>
        {:else if showProgress(transfer)}
          <progress class="w-full" value={transfer.progressPercent} max="100">
            {transfer.progressPercent}
          </progress>
          <div
            class="flex flex-wrap items-center gap-x-3 gap-y-0.5 text-xs tabular-nums text-(--color-text-muted)"
          >
            <span>{Math.round(transfer.progressPercent)}%</span>
            {#if transfer.totalBytes > 0 || transfer.downloadedBytes > 0}
              <span data-testid="transfer-bytes">
                {formatBytes(transfer.downloadedBytes)} / {formatBytes(transfer.totalBytes)}
              </span>
            {/if}
            {#if transfer.downloadSpeedBps > 0}
              <span data-testid="transfer-dl-speed">↓ {formatSpeed(transfer.downloadSpeedBps)}</span
              >
            {/if}
            {#if transfer.uploadSpeedBps > 0}
              <span data-testid="transfer-ul-speed">↑ {formatSpeed(transfer.uploadSpeedBps)}</span>
            {/if}
            {#if eta !== null}
              <span data-testid="transfer-eta">{t('addons.torrentTransfers.eta', { eta })}</span>
            {/if}
            {#if peers !== null}
              <span data-testid="transfer-peers">{peers}</span>
            {/if}
          </div>
        {:else if peers !== null}
          <div
            class="flex flex-wrap items-center gap-x-3 gap-y-0.5 text-xs tabular-nums text-(--color-text-muted)"
          >
            <span data-testid="transfer-peers">{peers}</span>
          </div>
        {/if}

        {#if transfer.status === 'error'}
          <p role="status" class="m-0 text-xs text-(--color-danger)">
            {t(errorKey(transfer.errorCode ?? null))}
          </p>
          {#if transfer.errorMessage}
            <p class="m-0 text-xs text-(--color-text-muted)" data-testid="transfer-error-message">
              {transfer.errorMessage}
            </p>
          {/if}
          <p class="m-0 text-xs text-(--color-text-muted)">
            {t(hintKey(transfer.errorCode ?? null))}
          </p>
        {/if}

        {#if transfer.warningCode}
          <div class="flex items-center gap-2">
            <p role="status" class="m-0 text-xs text-(--color-warning)">
              {t(errorKey(transfer.warningCode))}
            </p>
            <button
              type="button"
              class="text-sm underline"
              disabled={isBusy}
              onclick={() => void store.poll()}
            >
              {t('addons.torrentTransfers.refresh')}
            </button>
          </div>
          <p class="m-0 text-xs text-(--color-text-muted)">
            {t(hintKey(transfer.warningCode))}
          </p>
        {/if}

        {#if showImportState(transfer)}
          <div class="flex flex-col gap-0.5">
            <div class="flex flex-wrap items-center gap-2">
              <p role="status" class="m-0 text-xs text-(--color-text-muted)">
                {t(importMessageKey(transfer))}
              </p>
              {#if transfer.importStatus === 'imported' && transfer.importBookId}
                <button
                  type="button"
                  class="rounded-md bg-(--color-accent) px-2 py-0.5 text-xs font-medium text-(--color-background) transition-opacity hover:opacity-90"
                  disabled={isBusy}
                  data-testid="transfer-open-book"
                  onclick={() => handleOpenBook(transfer.importBookId!)}
                >
                  {t('addons.torrentTransfers.openBook')}
                </button>
              {/if}
              {#if canRetryImport(transfer)}
                <button
                  type="button"
                  class="text-sm underline"
                  disabled={isBusy}
                  onclick={() => void store.retryImport(transfer.infoHash)}
                >
                  {t('addons.torrentTransfers.import.retry')}
                </button>
              {/if}
            </div>
            {#if canRetryImport(transfer)}
              <p class="m-0 text-xs text-(--color-text-muted)">
                {t(hintKey(transfer.importErrorCode ?? null))}
              </p>
            {/if}
          </div>
        {/if}

        <div class="flex flex-wrap items-center gap-2 pt-0.5">
          {#if transfer.status === 'error'}
            <button
              type="button"
              class="text-sm"
              disabled={isBusy}
              onclick={() => void store.retryTransfer(transfer.infoHash)}
            >
              {t('addons.torrentTransfers.retry')}
            </button>
          {:else if transfer.status === 'paused'}
            <button
              type="button"
              class="text-sm"
              disabled={isBusy}
              onclick={() => void store.resume(transfer.infoHash)}
            >
              {t('addons.torrentTransfers.resume')}
            </button>
          {:else if isTorrentTransferActive(transfer.status)}
            <button
              type="button"
              class="text-sm"
              disabled={isBusy}
              onclick={() => void store.pause(transfer.infoHash)}
            >
              {t('addons.torrentTransfers.pause')}
            </button>
          {/if}
          {#if canPickFiles(transfer)}
            <button
              type="button"
              class="text-sm"
              disabled={isBusy}
              onclick={() => openFilesModal(transfer)}
            >
              {t('addons.torrentTransfers.files')}
            </button>
          {/if}
          <button
            type="button"
            class="text-sm"
            disabled={isBusy}
            onclick={() => void store.cancel(transfer.infoHash)}
          >
            {t('addons.torrentTransfers.cancel')}
          </button>
          <button
            type="button"
            class="text-sm text-(--color-danger)"
            disabled={isBusy}
            onclick={() => void store.removeTransferWithData(transfer.infoHash)}
          >
            {t('addons.torrentTransfers.deleteFiles')}
          </button>
        </div>
      </li>
    {/each}
  </ul>
{/snippet}

{#if store.transfers.length > 0 || store.lastErrorCode !== null}
  {#if embedded}
    <div class="flex flex-col gap-2">
      {@render transferList()}
    </div>
  {:else}
    <section
      aria-labelledby="torrent-transfers-heading"
      class="flex max-w-2xl flex-col gap-2 rounded-lg border border-(--color-border) p-3"
    >
      <h2 id="torrent-transfers-heading" class="m-0 text-base font-semibold">
        {t('addons.torrentTransfers.title')}
      </h2>
      {@render transferList()}
    </section>
  {/if}
{/if}

<TorrentFilesModal
  bind:open={filesModalOpen}
  transfer={filesModalTransfer}
  {store}
  {t}
  onClose={closeFilesModal}
/>
