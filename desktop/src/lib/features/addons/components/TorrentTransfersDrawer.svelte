<script lang="ts">
  import Modal from '$lib/shared/ui/layout/Modal.svelte';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import {
    torrentTransfersStore,
    type TorrentTransfersStore,
  } from '$lib/shared/services/addons/torrentTransfersStore.svelte';
  import { openImportedBook } from '../openImportedBook';
  import TorrentTransfersPanel from './TorrentTransfersPanel.svelte';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  type Props = {
    open: boolean;
    t: Translate;
    store?: TorrentTransfersStore;
    onOpenBook?: (bookId: string) => void | Promise<void>;
  };

  let { open = $bindable(false), t, store = torrentTransfersStore, onOpenBook }: Props = $props();

  async function handleOpenBook(bookId: string): Promise<void> {
    open = false;
    if (onOpenBook) {
      await onOpenBook(bookId);
      return;
    }
    await openImportedBook(bookId);
  }
</script>

<Modal bind:open title={t('addons.torrentTransfers.drawer.title')} size="lg">
  {#if store.transfers.length === 0 && store.lastErrorCode === null}
    <div class="flex flex-col items-center justify-center py-10 text-center">
      <p class="m-0 text-sm text-(--color-text-muted)">
        {t('addons.torrentTransfers.drawer.empty')}
      </p>
    </div>
  {:else}
    <TorrentTransfersPanel {t} {store} embedded={true} onOpenBook={handleOpenBook} />
  {/if}
</Modal>
