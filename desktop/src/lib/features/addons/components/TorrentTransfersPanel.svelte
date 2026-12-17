<script lang="ts">
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import {
    isTorrentTransferActive,
    torrentTransferErrorHintKey,
    torrentTransferErrorMessageKey,
    torrentTransfersStore,
    type TorrentTransfer,
    type TorrentTransferStatus,
    type TorrentTransfersStore,
  } from '$lib/shared/services/addons/torrentTransfersStore.svelte';
  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;
  type Props = {
    t: Translate;
    store?: TorrentTransfersStore;
  };
  let { t, store = torrentTransfersStore }: Props = $props();
  const STATUS_KEY: Record<TorrentTransferStatus, MessageKey> = {
    queued: 'addons.torrentTransfers.status.queued',
    downloading: 'addons.torrentTransfers.status.downloading',
    seeding: 'addons.torrentTransfers.status.seeding',
    error: 'addons.torrentTransfers.status.error',
    paused: 'addons.torrentTransfers.status.paused',
    checking: 'addons.torrentTransfers.status.checking',
    done: 'addons.torrentTransfers.status.done',
  };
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
    return (
      transfer.importStatus !== undefined &&
      (transfer.status === 'done' || transfer.status === 'seeding')
    );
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
</script>

{#if store.transfers.length > 0 || store.lastErrorCode !== null}
  <section
    aria-labelledby="torrent-transfers-heading"
    class="flex max-w-2xl flex-col gap-2 rounded-lg border border-(--color-border) p-3"
  >
    <h2 id="torrent-transfers-heading" class="m-0 text-base font-semibold">
      {t('addons.torrentTransfers.title')}
    </h2>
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
    <ul class="m-0 flex list-none flex-col gap-2 p-0">
      {#each store.transfers as transfer (transfer.infoHash)}
        <li class="flex flex-col gap-1">
          <div class="flex items-center gap-2">
            <span class="text-sm font-medium">{labelOf(transfer)}</span>
            <span class="text-xs text-(--color-text-muted)">{t(STATUS_KEY[transfer.status])}</span>
          </div>
          {#if showProgress(transfer)}
            <progress class="w-full" value={transfer.progressPercent} max="100">
              {transfer.progressPercent}
            </progress>
            <span class="text-xs text-(--color-text-muted)">
              {Math.round(transfer.progressPercent)}%
            </span>
          {/if}
          {#if transfer.status === 'error'}
            <p role="status" class="m-0 text-xs text-(--color-text-muted)">
              {t(errorKey(transfer.errorCode ?? null))}
            </p>
            <p class="m-0 text-xs text-(--color-text-muted)">
              {t(hintKey(transfer.errorCode ?? null))}
            </p>
          {/if}
          {#if transfer.warningCode}
            <div class="flex items-center gap-2">
              <p role="status" class="m-0 text-xs text-(--color-text-muted)">
                {t(errorKey(transfer.warningCode))}
              </p>
              <button
                type="button"
                class="text-sm"
                disabled={store.busyInfoHash === transfer.infoHash}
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
              <div class="flex items-center gap-2">
                <p role="status" class="m-0 text-xs text-(--color-text-muted)">
                  {t(importMessageKey(transfer))}
                </p>
                {#if canRetryImport(transfer)}
                  <button
                    type="button"
                    class="text-sm"
                    disabled={store.busyInfoHash === transfer.infoHash}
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
          <div class="flex gap-2">
            {#if transfer.status === 'paused'}
              <button
                type="button"
                class="text-sm"
                disabled={store.busyInfoHash === transfer.infoHash}
                onclick={() => void store.resume(transfer.infoHash)}
              >
                {t('addons.torrentTransfers.resume')}
              </button>
            {:else if isTorrentTransferActive(transfer.status)}
              <button
                type="button"
                class="text-sm"
                disabled={store.busyInfoHash === transfer.infoHash}
                onclick={() => void store.pause(transfer.infoHash)}
              >
                {t('addons.torrentTransfers.pause')}
              </button>
            {/if}
            <button
              type="button"
              class="text-sm"
              disabled={store.busyInfoHash === transfer.infoHash}
              onclick={() => void store.cancel(transfer.infoHash)}
            >
              {t('addons.torrentTransfers.cancel')}
            </button>
          </div>
        </li>
      {/each}
    </ul>
  </section>
{/if}
