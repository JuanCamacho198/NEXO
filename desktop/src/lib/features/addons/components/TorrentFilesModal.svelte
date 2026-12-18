<script lang="ts">
  import Modal from '$lib/shared/ui/layout/Modal.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import {
    formatBytes,
    type TorrentFileDto,
    type TorrentTransfer,
    type TorrentTransfersStore,
  } from '$lib/shared/services/addons/torrentTransfersStore.svelte';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  type Props = {
    open: boolean;
    transfer: TorrentTransfer | null;
    store: TorrentTransfersStore;
    t: Translate;
    onClose: () => void;
  };

  let { open = $bindable(false), transfer, store, t, onClose }: Props = $props();

  let files = $state<TorrentFileDto[]>([]);
  let selectedIndices = $state<Set<number>>(new Set());
  let loading = $state(false);
  let saving = $state(false);

  $effect(() => {
    if (!open || !transfer) return;
    const infoHash = transfer.infoHash;
    let cancelled = false;
    loading = true;
    files = [];
    selectedIndices = new Set();
    void store.getFiles(infoHash).then((result) => {
      if (cancelled) return;
      const list = result ?? [];
      files = list;
      selectedIndices = new Set(list.filter((f) => f.selected).map((f) => f.index));
      loading = false;
    });
    return () => {
      cancelled = true;
    };
  });

  function toggleFile(index: number): void {
    const next = new Set(selectedIndices);
    if (next.has(index)) {
      next.delete(index);
    } else {
      next.add(index);
    }
    selectedIndices = next;
  }

  function fileProgressPercent(file: TorrentFileDto): number {
    if (file.sizeBytes <= 0) return 0;
    return Math.min(100, Math.round((file.downloadedBytes / file.sizeBytes) * 100));
  }

  async function handleApply(): Promise<void> {
    if (!transfer || saving) return;
    saving = true;
    try {
      const indices = [...selectedIndices].sort((a, b) => a - b);
      const updated = await store.selectFiles(transfer.infoHash, indices);
      if (updated !== null) {
        files = updated;
        selectedIndices = new Set(updated.filter((f) => f.selected).map((f) => f.index));
        open = false;
        onClose();
      }
    } finally {
      saving = false;
    }
  }

  function handleCancel(): void {
    open = false;
    onClose();
  }
</script>

<Modal
  bind:open
  title={t('addons.torrentTransfers.filesModal.title')}
  description={t('addons.torrentTransfers.filesModal.description')}
  size="lg"
  onOpenChange={(next) => {
    if (!next) onClose();
  }}
>
  {#if loading}
    <p class="m-0 py-6 text-center text-sm text-(--color-text-muted)" role="status">
      {t('addons.torrentTransfers.filesModal.loading')}
    </p>
  {:else if files.length === 0}
    <p class="m-0 py-6 text-center text-sm text-(--color-text-muted)">
      {t('addons.torrentTransfers.filesModal.empty')}
    </p>
  {:else}
    <ul
      class="m-0 flex list-none flex-col divide-y divide-(--color-edge) p-0"
      data-testid="torrent-files-list"
    >
      {#each files as file (file.index)}
        <li class="py-2">
          <label
            class={`flex cursor-pointer items-start gap-3 rounded-lg px-2 py-1.5 transition-colors hover:bg-(--color-surface-subtle) ${
              file.isReadableBook ? 'bg-(--color-surface-subtle)/60' : ''
            }`}
          >
            <input
              type="checkbox"
              class="mt-0.5 h-4 w-4 shrink-0 accent-(--color-accent)"
              checked={selectedIndices.has(file.index)}
              disabled={saving}
              data-testid={`torrent-file-checkbox-${file.index}`}
              onchange={() => toggleFile(file.index)}
            />
            <span class="flex min-w-0 flex-1 flex-col gap-0.5">
              <span class="flex flex-wrap items-center gap-2">
                <span class="truncate text-sm font-medium text-(--color-primary)">
                  {file.name}
                </span>
                {#if file.isReadableBook}
                  <span
                    class="rounded-full border border-(--color-accent)/40 bg-(--color-accent)/10 px-2 py-0.5 text-[11px] font-semibold text-(--color-accent)"
                    data-testid={`torrent-file-readable-badge-${file.index}`}
                  >
                    {t('addons.torrentTransfers.filesModal.readableBook')}
                  </span>
                {/if}
              </span>
              <span class="text-xs tabular-nums text-(--color-text-muted)">
                {formatBytes(file.downloadedBytes)} / {formatBytes(file.sizeBytes)} · {fileProgressPercent(
                  file,
                )}%
              </span>
            </span>
          </label>
        </li>
      {/each}
    </ul>
  {/if}

  {#snippet footer()}
    <Button variant="secondary" size="sm" disabled={saving} onclick={handleCancel}>
      {t('addons.torrentTransfers.filesModal.cancel')}
    </Button>
    <Button
      variant="primary"
      size="sm"
      disabled={loading || saving || files.length === 0}
      onclick={() => void handleApply()}
    >
      {saving
        ? t('addons.torrentTransfers.filesModal.saving')
        : t('addons.torrentTransfers.filesModal.apply')}
    </Button>
  {/snippet}
</Modal>
