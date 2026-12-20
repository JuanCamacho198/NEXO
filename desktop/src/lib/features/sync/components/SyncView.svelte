<script lang="ts">
  import Activity from 'lucide-svelte/icons/activity';
  import BookA from 'lucide-svelte/icons/book-a';
  import BookOpen from 'lucide-svelte/icons/book-open';
  import Bookmark from 'lucide-svelte/icons/bookmark';
  import ChevronDown from 'lucide-svelte/icons/chevron-down';
  import CircleAlert from 'lucide-svelte/icons/circle-alert';
  import CircleCheck from 'lucide-svelte/icons/circle-check';
  import Clock from 'lucide-svelte/icons/clock';
  import Cloud from 'lucide-svelte/icons/cloud';
  import Highlighter from 'lucide-svelte/icons/highlighter';
  import Library from 'lucide-svelte/icons/library';
  import RefreshCw from 'lucide-svelte/icons/refresh-cw';
  import SlidersHorizontal from 'lucide-svelte/icons/sliders-horizontal';
  import TriangleAlert from 'lucide-svelte/icons/triangle-alert';
  import { headingMarker, panelClass } from '$lib/shared/ui/emberStyles';
  import { onDestroy, onMount } from 'svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { SyncScope } from '$lib/shared/types/book';
  import { authState } from '$lib/shared/stores/AuthState.svelte';
  import { SyncService } from '$lib/shared/services/SyncService';
  import { syncHealthState } from '$lib/shared/stores/SyncHealthState.svelte';
  import { discardedCount } from '$lib/shared/stores/discardedChanges.svelte';
  import {
    clockOffsetMinutes,
    clockOffsetMs,
    isClockOff,
  } from '$lib/shared/stores/clockOffset.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import DriveSection from './DriveSection.svelte';

  type Props = { t: (key: MessageKey, params?: Record<string, string | number>) => string };
  let { t }: Props = $props();

  let isSyncing = $state(false);
  let syncError = $state<string | null>(null);

  const health = $derived(syncHealthState.health);
  const scopes = $derived(syncHealthState.scopes);

  type ScopeItem = { key: SyncScope; label: MessageKey };

  const primaryScopes: ScopeItem[] = [
    { key: 'progress', label: 'sync.scope.progress' },
    { key: 'catalog', label: 'sync.scope.catalog' },
    { key: 'dictionary', label: 'sync.scope.dictionary' },
  ];

  const annotationScopes: ScopeItem[] = [
    { key: 'bookmarks', label: 'sync.scope.bookmarks' },
    { key: 'highlights', label: 'sync.scope.highlights' },
    { key: 'sessions', label: 'sync.scope.sessions' },
  ];

  function formatRelative(iso: string): string {
    const diff = Date.now() - new Date(iso).getTime();
    if (diff < 60000) return t('sync.relative.now');
    const mins = Math.floor(diff / 60000);
    if (mins < 60) return t('sync.relative.minutes', { count: mins });
    const hours = Math.floor(mins / 60);
    if (hours < 24) return t('sync.relative.hours', { count: hours });
    const days = Math.floor(hours / 24);
    return t('sync.relative.days', { count: days });
  }

  const lastSyncAt = $derived(health?.lastSyncAt ?? null);
  const pendingCount = $derived(health?.pendingCount ?? 0);
  const discarded = $derived(discardedCount(authState.userId));
  const clockOffset = $derived(clockOffsetMs());

  const rawError = $derived(syncError ?? health?.lastError ?? null);
  const hasError = $derived(rawError !== null);

  const statusKind = $derived(
    isSyncing
      ? 'syncing'
      : !authState.isAuthenticated
        ? 'signedOut'
        : hasError
          ? 'error'
          : pendingCount > 0
            ? 'pending'
            : 'upToDate',
  );

  const statusText = $derived.by(() => {
    if (statusKind === 'syncing') return t('sync.status.syncing');
    if (statusKind === 'signedOut') return t('settings.sync.signedOut');
    if (statusKind === 'error') return t('sync.status.failed');
    if (statusKind === 'pending') return t('sync.status.pending');
    return t('sync.status.upToDate');
  });

  const iconBadgeClass = $derived.by(() => {
    if (statusKind === 'syncing') return 'bg-(--color-brand-soft) text-(--color-brand-text)';
    if (statusKind === 'upToDate') return 'bg-(--color-success)/12 text-(--color-success)';
    if (statusKind === 'error') return 'bg-(--color-error)/12 text-(--color-error)';
    return 'bg-(--color-warning)/12 text-(--color-warning)';
  });

  const statusPillClass = $derived.by(() => {
    if (statusKind === 'syncing') {
      return 'border-(--color-brand)/30 bg-(--color-brand-soft) text-(--color-brand-text)';
    }
    if (statusKind === 'upToDate') {
      return 'border-(--color-success)/30 bg-(--color-success)/10 text-(--color-success)';
    }
    if (statusKind === 'error') {
      return 'border-(--color-error)/30 bg-(--color-error)/10 text-(--color-error)';
    }
    return 'border-(--color-warning)/30 bg-(--color-warning)/10 text-(--color-warning)';
  });

  const statusDotClass = $derived.by(() => {
    if (statusKind === 'upToDate') return 'bg-(--color-success)';
    if (statusKind === 'error') return 'bg-(--color-error)';
    return 'bg-(--color-warning)';
  });

  onMount(() => {
    void syncHealthState.refresh();
    syncHealthState.startPoll();
  });

  onDestroy(() => {
    syncHealthState.stopPoll();
  });

  async function handleSyncNow(): Promise<void> {
    if (isSyncing) return;
    isSyncing = true;
    syncError = null;
    try {
      await SyncService.syncMetadata();
      await SyncService.flushThenCatchUp();
      await syncHealthState.refresh();
    } catch (e) {
      syncError = e instanceof Error ? e.message : t('errors.commandFailure');
    } finally {
      isSyncing = false;
    }
  }

  function toggleScope(scope: SyncScope): void {
    const enabled = scopes[scope] !== false;
    syncHealthState.setScopeEnabled(scope, !enabled);
  }
</script>

{#snippet scopeIcon(scope: SyncScope)}
  {#if scope === 'progress'}
    <BookOpen
      size={15}
      strokeWidth={1.8}
      class="shrink-0 text-(--color-text-muted)"
      aria-hidden="true"
    />
  {:else if scope === 'bookmarks'}
    <Bookmark
      size={15}
      strokeWidth={1.8}
      class="shrink-0 text-(--color-text-muted)"
      aria-hidden="true"
    />
  {:else if scope === 'highlights'}
    <Highlighter
      size={15}
      strokeWidth={1.8}
      class="shrink-0 text-(--color-text-muted)"
      aria-hidden="true"
    />
  {:else if scope === 'sessions'}
    <Clock
      size={15}
      strokeWidth={1.8}
      class="shrink-0 text-(--color-text-muted)"
      aria-hidden="true"
    />
  {:else if scope === 'catalog'}
    <Library
      size={15}
      strokeWidth={1.8}
      class="shrink-0 text-(--color-text-muted)"
      aria-hidden="true"
    />
  {:else}
    <BookA
      size={15}
      strokeWidth={1.8}
      class="shrink-0 text-(--color-text-muted)"
      aria-hidden="true"
    />
  {/if}
{/snippet}

{#snippet scopeToggle(item: ScopeItem)}
  <label
    class="flex cursor-pointer items-center justify-between gap-3 rounded-(--radius-md) border border-(--color-edge)/70 bg-(--color-surface-subtle)/60 px-3.5 py-2.5 transition-colors hover:border-(--color-brand)/40 hover:bg-(--color-surface-hover)"
  >
    <span class="flex min-w-0 items-center gap-2.5">
      {@render scopeIcon(item.key)}
      <span class="truncate text-sm font-medium text-(--color-primary)">{t(item.label)}</span>
    </span>
    <input
      type="checkbox"
      checked={scopes[item.key] !== false}
      onchange={() => toggleScope(item.key)}
      class="size-4 shrink-0 cursor-pointer accent-(--color-brand)"
    />
  </label>
{/snippet}

<section class="w-full max-w-5xl space-y-6">
  <header class="flex flex-col gap-1">
    <div class="flex items-center gap-3">
      <div class="h-7 {headingMarker}" aria-hidden="true"></div>
      <h1 class="m-0 text-[1.75rem] font-bold tracking-[-0.02em] text-(--color-primary)">
        {t('sync.title')}
      </h1>
    </div>
    <p class="text-sm text-(--color-text-muted)">{t('sync.subtitle')}</p>
  </header>

  <!-- Hero 2-column grid: NEXO Cloud Sync + Google Drive -->
  <div class="grid gap-5 md:grid-cols-2">
    <section class="{panelClass} flex flex-col justify-between gap-4 p-5">
      <div class="space-y-4">
        <div class="flex items-start gap-3">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-(--radius-md) {iconBadgeClass}"
            aria-hidden="true"
          >
            {#if statusKind === 'syncing'}
              <RefreshCw size={17} strokeWidth={1.8} class="animate-spin" />
            {:else if statusKind === 'upToDate'}
              <CircleCheck size={17} strokeWidth={1.8} />
            {:else if statusKind === 'error'}
              <CircleAlert size={17} strokeWidth={1.8} />
            {:else}
              <Cloud size={17} strokeWidth={1.8} />
            {/if}
          </div>
          <div class="min-w-0 flex-1">
            <div class="flex flex-wrap items-center gap-2">
              <h2 class="m-0 text-base font-semibold text-(--color-primary)">NEXO Cloud</h2>
              <span
                class="inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium {statusPillClass}"
                role="status"
                aria-live="polite"
                data-testid="sync-status"
              >
                {#if statusKind === 'syncing'}
                  <RefreshCw size={11} strokeWidth={2.2} class="animate-spin" aria-hidden="true" />
                {:else}
                  <span class="size-1.5 shrink-0 rounded-full {statusDotClass}" aria-hidden="true"
                  ></span>
                {/if}
                {statusText}
              </span>
            </div>
          </div>
        </div>

        {#if authState.isAuthenticated}
          <dl
            class="grid grid-cols-2 gap-3 rounded-(--radius-md) border border-(--color-edge)/60 bg-(--color-surface-subtle) p-3 text-xs"
          >
            <div class="flex flex-col gap-0.5">
              <dt class="text-(--color-text-muted)">{t('sync.lastSynced.label')}</dt>
              <dd class="font-medium text-(--color-primary)" data-testid="sync-last-synced">
                {lastSyncAt ? formatRelative(lastSyncAt) : t('sync.lastSynced.never')}
              </dd>
            </div>
            <div class="flex flex-col gap-0.5 border-l border-(--color-edge)/60 pl-3">
              <dt class="text-(--color-text-muted)">{t('sync.pending.label')}</dt>
              <dd
                class="font-medium tabular-nums text-(--color-primary)"
                data-testid="sync-pending"
              >
                {t(pendingCount === 1 ? 'sync.pending.one' : 'sync.pending.other', {
                  count: pendingCount,
                })}
              </dd>
            </div>
          </dl>

          {#if discarded > 0}
            <div
              class="flex items-start gap-2 rounded-(--radius-md) border border-(--color-warning)/35 bg-(--color-warning)/10 px-3 py-2 text-xs text-(--color-warning)"
              data-testid="sync-discarded"
            >
              <TriangleAlert size={14} strokeWidth={2} class="mt-0.5 shrink-0" aria-hidden="true" />
              <span>
                {t(discarded === 1 ? 'sync.discarded.one' : 'sync.discarded.other', {
                  count: discarded,
                })}
              </span>
            </div>
          {/if}

          {#if clockOffset !== null && isClockOff(clockOffset)}
            <div
              class="flex items-start gap-2 rounded-(--radius-md) border border-(--color-warning)/35 bg-(--color-warning)/10 px-3 py-2 text-xs text-(--color-warning)"
              data-testid="sync-clock-off"
            >
              <TriangleAlert size={14} strokeWidth={2} class="mt-0.5 shrink-0" aria-hidden="true" />
              <span>{t('sync.clockOff', { minutes: clockOffsetMinutes(clockOffset) })}</span>
            </div>
          {/if}
        {:else}
          <div
            class="flex items-start gap-2 rounded-(--radius-md) border border-(--color-warning)/35 bg-(--color-warning)/10 px-3 py-2.5 text-xs text-(--color-warning)"
          >
            <CircleAlert size={14} strokeWidth={2} class="mt-0.5 shrink-0" aria-hidden="true" />
            <span>{t('settings.authDescription')}</span>
          </div>
        {/if}
      </div>

      <div
        class="mt-auto flex flex-wrap items-center justify-end gap-2 border-t border-(--color-edge)/60 pt-3.5"
      >
        {#if statusKind === 'error'}
          <!-- T16 (#20): on failure the two buttons ran the same handler, so the
               screen presented two primaries for one decision. Retry keeps the
               primary weight; the standing manual action drops to secondary so
               the recovery step is the obvious one. -->
          <Button
            variant="secondary"
            size="sm"
            disabled={isSyncing || !authState.isAuthenticated}
            onclick={() => void handleSyncNow()}
            data-action-emphasis="secondary"
          >
            {t('settings.sync.syncNow')}
          </Button>
          <Button
            variant="accent"
            size="sm"
            onclick={() => void handleSyncNow()}
            data-action-emphasis="primary"
          >
            {t('error.retry')}
          </Button>
        {:else}
          <Button
            variant="secondary"
            size="sm"
            disabled={isSyncing || !authState.isAuthenticated}
            onclick={() => void handleSyncNow()}
            data-action-emphasis="primary"
          >
            {#if isSyncing}
              <span
                class="mr-2 h-3.5 w-3.5 animate-spin rounded-full border-2 border-current border-t-transparent"
                aria-hidden="true"
              ></span>
            {/if}
            {isSyncing ? t('settings.notifications.syncingNow') : t('settings.sync.syncNow')}
          </Button>
        {/if}
      </div>
    </section>

    <DriveSection {t} />
  </div>

  <!-- Advanced: scope controls and raw support values, collapsed by default. -->
  <details class="group {panelClass} overflow-hidden">
    <summary
      class="flex cursor-pointer list-none items-center justify-between gap-3 px-5 py-4 select-none transition-colors hover:bg-(--color-surface-hover)/50 [&::-webkit-details-marker]:hidden"
    >
      <span class="flex items-center gap-2.5 text-sm font-semibold text-(--color-primary)">
        <SlidersHorizontal
          size={16}
          strokeWidth={1.8}
          class="shrink-0 text-(--color-text-muted)"
          aria-hidden="true"
        />
        {t('sync.advanced.title')}
      </span>
      <ChevronDown
        size={16}
        strokeWidth={1.8}
        class="shrink-0 text-(--color-text-muted) transition-transform duration-200 group-open:rotate-180"
        aria-hidden="true"
      />
    </summary>

    <div class="space-y-5 border-t border-(--color-edge) px-5 pt-4 pb-5">
      <div class="space-y-4">
        <div>
          <h3 class="m-0 text-sm font-semibold text-(--color-primary)">{t('sync.scope.title')}</h3>
          <p class="mt-1 mb-0 text-xs text-(--color-text-muted)">{t('sync.scope.hint')}</p>
        </div>

        <div class="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
          {#each primaryScopes as item (item.key)}
            {@render scopeToggle(item)}
          {/each}
        </div>

        <div class="space-y-2">
          <p class="m-0 text-xs font-medium text-(--color-text-muted)">
            {t('sync.scope.group.annotations')}
          </p>
          <div class="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
            {#each annotationScopes as item (item.key)}
              {@render scopeToggle(item)}
            {/each}
          </div>
        </div>
      </div>

      <div class="border-t border-(--color-edge) pt-4">
        <div class="flex items-center gap-2">
          <Activity
            size={15}
            strokeWidth={1.8}
            class="shrink-0 text-(--color-text-muted)"
            aria-hidden="true"
          />
          <h3 class="m-0 text-sm font-semibold text-(--color-primary)">{t('sync.raw.title')}</h3>
        </div>
        <dl
          class="mt-3 grid grid-cols-1 gap-3 rounded-(--radius-md) border border-(--color-edge)/60 bg-(--color-surface-subtle) p-3 text-xs sm:grid-cols-2"
        >
          <div class="flex items-baseline justify-between gap-3">
            <dt class="text-(--color-text-muted)">{t('sync.raw.realtime')}</dt>
            <dd class="truncate font-medium text-(--color-primary)">
              {health?.realtimeStatus ?? '—'}
            </dd>
          </div>
          <div class="flex items-baseline justify-between gap-3">
            <dt class="text-(--color-text-muted)">{t('sync.raw.lastError')}</dt>
            <dd
              class="truncate font-medium {rawError
                ? 'text-(--color-error)'
                : 'text-(--color-primary)'}"
            >
              {rawError ?? t('sync.raw.none')}
            </dd>
          </div>
        </dl>
      </div>
    </div>
  </details>
</section>
