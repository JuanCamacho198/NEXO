<script lang="ts">
  import Download from 'lucide-svelte/icons/download';
  import { discoverState } from '$lib/features/discover/DiscoverDomainState.svelte';
  import { downloadableCatalog } from '$lib/stores/downloadableCatalog.svelte';
  import { audiobookPlayerStore } from '$lib/features/audiobook/audiobookPlayerStore.svelte';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  export interface BackgroundDownloadPillItem {
    id: string;
    title: string;
    status: 'downloading' | 'importing';
    percent: number | null;
  }

  let {
    t,
    lifted = false,
    items = undefined,
  }: {
    t: Translate;
    lifted?: boolean;
    /** Optional override for unit tests; defaults to live Discover + Drive + Offline Audio state. */
    items?: BackgroundDownloadPillItem[];
  } = $props();

  const activeItems = $derived.by((): BackgroundDownloadPillItem[] => {
    if (items !== undefined) return items;
    const list: BackgroundDownloadPillItem[] = [];
    for (const item of discoverState.activeDownloads) {
      list.push({
        id: `discover:${item.bookId}`,
        title: item.title,
        status: item.status,
        percent: item.percent,
      });
    }
    for (const item of downloadableCatalog.activeDownloads) {
      list.push({
        id: `drive:${item.bookId}`,
        title: item.title,
        status: 'downloading',
        percent: null,
      });
    }
    if (audiobookPlayerStore.isDownloadingOffline && audiobookPlayerStore.bookId) {
      list.push({
        id: `audio-offline:${audiobookPlayerStore.bookId}`,
        title: audiobookPlayerStore.title || t('audiobook.formatLabel'),
        status: 'downloading',
        percent: null,
      });
    }
    return list;
  });

  const primary = $derived(activeItems[0] ?? null);
  const extraCount = $derived(Math.max(0, activeItems.length - 1));
  const label = $derived.by(() => {
    if (!primary) return '';
    if (primary.status === 'importing') {
      return t('downloads.pillImporting', { title: primary.title });
    }
    if (primary.percent !== null) {
      return t('downloads.pillSingleProgress', {
        title: primary.title,
        percent: primary.percent,
      });
    }
    return t('downloads.pillSingle', { title: primary.title });
  });
</script>

{#if primary}
  <div
    role="status"
    aria-live="polite"
    data-testid="background-downloads-pill"
    class="fixed right-5 z-60 flex max-w-xs flex-col overflow-hidden rounded-full border border-(--color-edge) bg-(--color-elevated)/95 shadow-lg backdrop-blur-md transition-[bottom] duration-200 {lifted
      ? 'bottom-24'
      : 'bottom-5'}"
  >
    <div class="flex items-center gap-2.5 px-3.5 py-2 text-xs font-medium text-(--color-primary)">
      <span
        class="inline-flex size-5 shrink-0 items-center justify-center rounded-full bg-(--color-brand-soft) text-(--color-brand-text)"
        aria-hidden="true"
      >
        <Download size={12} strokeWidth={2.2} class="animate-pulse" />
      </span>
      <span
        class="min-w-0 truncate tabular-nums"
        title={label}
        data-testid="background-downloads-pill-label"
      >
        {label}
      </span>
      {#if extraCount > 0}
        <span
          data-testid="background-downloads-pill-extra"
          class="shrink-0 rounded-full bg-(--color-surface-subtle) px-1.5 py-0.5 text-[11px] font-semibold text-(--color-secondary) tabular-nums"
        >
          {t('downloads.pillExtraCount', { count: extraCount })}
        </span>
      {/if}
    </div>
    {#if primary.percent !== null}
      <div
        class="h-0.5 w-full bg-(--color-edge)"
        role="progressbar"
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={primary.percent}
      >
        <div
          class="h-full origin-left bg-(--color-brand) transition-transform duration-200 ease-out"
          style={`transform: scaleX(${Math.min(1, Math.max(0, primary.percent / 100))})`}
        ></div>
      </div>
    {/if}
  </div>
{/if}
