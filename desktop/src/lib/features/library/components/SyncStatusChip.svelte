<script lang="ts">
  import { connectionStatus } from '$lib/stores/connectionStatus.svelte';
  import { outboxStatus } from '$lib/shared/outbox/outboxStatus.svelte';
  import { authState } from '$lib/shared/stores/AuthState.svelte';
  import { deriveSyncChipState } from '$lib/features/library/syncStatusChip';
  import type { MessageKey } from '$lib/shared/i18n';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    onOpenSyncStatus?: () => void;
  };

  let { t, onOpenSyncStatus }: Props = $props();

  $effect(() => {
    void authState.userId;
    void outboxStatus.refresh();
  });

  const chip = $derived(
    deriveSyncChipState({
      offline: connectionStatus.offline,
      pending: outboxStatus.pending,
      flushing: outboxStatus.flushing,
    }),
  );
  const label = $derived(
    chip
      ? t(chip.labelKey, chip.kind === 'offline' && chip.count ? { count: chip.count } : {})
      : '',
  );

  const chipClass =
    'inline-flex shrink-0 items-center gap-2 rounded-full border border-(--color-edge) bg-(--color-surface-subtle) px-3 py-1.5 text-xs font-medium text-(--color-text-muted)';
</script>

{#if chip}
  {#if onOpenSyncStatus}
    <button
      type="button"
      class="{chipClass} transition-colors hover:text-(--color-primary)"
      data-testid="sync-status-chip"
      data-state={chip.kind}
      aria-live="polite"
      onclick={onOpenSyncStatus}
    >
      {label}
    </button>
  {:else}
    <span role="status" class={chipClass} data-testid="sync-status-chip" data-state={chip.kind}>
      {label}
    </span>
  {/if}
{/if}
