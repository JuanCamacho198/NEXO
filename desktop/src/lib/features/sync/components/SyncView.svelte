<script lang="ts">
  import { sectionClass } from '$lib/shared/ui/emberStyles';
  import { headingMarker } from '$lib/shared/ui/emberStyles';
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

  type ScopeEntry =
    | { kind: 'row'; key: SyncScope; label: MessageKey }
    | { kind: 'group'; label: MessageKey; scopes: { key: SyncScope; label: MessageKey }[] };
  const scopeEntries: ScopeEntry[] = [
    { kind: 'row', key: 'progress', label: 'sync.scope.progress' },
    {
      kind: 'group',
      label: 'sync.scope.group.annotations',
      scopes: [
        { key: 'bookmarks', label: 'sync.scope.bookmarks' },
        { key: 'highlights', label: 'sync.scope.highlights' },
        { key: 'sessions', label: 'sync.scope.sessions' },
      ],
    },
    { kind: 'row', key: 'catalog', label: 'sync.scope.catalog' },
    { kind: 'row', key: 'dictionary', label: 'sync.scope.dictionary' },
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

  const statusClass = $derived(
    statusKind === 'error' ? 'text-(--color-error)' : 'text-(--color-primary)',
  );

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

  <!-- One derived status line; the text carries the state, not a colour dot. -->
  <div class="{sectionClass} space-y-3">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <p
        class="text-sm font-medium {statusClass}"
        role="status"
        aria-live="polite"
        data-testid="sync-status"
      >
        {statusText}
      </p>
      <div class="flex shrink-0 items-center gap-2">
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
    </div>
    {#if authState.isAuthenticated}
      <dl class="grid grid-cols-1 gap-x-6 gap-y-1 text-xs sm:grid-cols-2">
        <div class="flex items-baseline justify-between gap-3">
          <dt class="text-(--color-text-muted)">{t('sync.lastSynced.label')}</dt>
          <dd class="text-(--color-primary)" data-testid="sync-last-synced">
            {lastSyncAt ? formatRelative(lastSyncAt) : t('sync.lastSynced.never')}
          </dd>
        </div>
        <div class="flex items-baseline justify-between gap-3">
          <dt class="text-(--color-text-muted)">{t('sync.pending.label')}</dt>
          <dd class="tabular-nums text-(--color-primary)" data-testid="sync-pending">
            {t(pendingCount === 1 ? 'sync.pending.one' : 'sync.pending.other', {
              count: pendingCount,
            })}
          </dd>
        </div>
      </dl>
      {#if discarded > 0}
        <p class="text-xs text-(--color-warning)" data-testid="sync-discarded">
          {t(discarded === 1 ? 'sync.discarded.one' : 'sync.discarded.other', {
            count: discarded,
          })}
        </p>
      {/if}
      {#if clockOffset !== null && isClockOff(clockOffset)}
        <p class="text-xs text-(--color-warning)" data-testid="sync-clock-off">
          {t('sync.clockOff', { minutes: clockOffsetMinutes(clockOffset) })}
        </p>
      {/if}
    {:else}
      <p class="text-xs text-(--color-warning)">{t('settings.authDescription')}</p>
    {/if}
  </div>

  <DriveSection {t} />

  <!-- Advanced: scope controls and raw support values, collapsed by default. -->
  <details class="group {sectionClass}">
    <summary
      class="cursor-pointer select-none text-sm font-semibold text-(--color-primary) marker:text-(--color-brand-text) hover:text-(--color-brand-text)"
    >
      {t('sync.advanced.title')}
    </summary>
    <div class="space-y-6 pt-5">
      <div>
        <h3 class="text-sm font-semibold text-(--color-primary)">{t('sync.scope.title')}</h3>
        <div class="mt-3 divide-y divide-(--color-edge)">
          {#each scopeEntries as entry, index (index)}
            {#if entry.kind === 'row'}
              <label class="flex cursor-pointer items-center justify-between gap-3 py-2">
                <span class="text-sm text-(--color-primary)">{t(entry.label)}</span>
                <input
                  type="checkbox"
                  checked={scopes[entry.key] !== false}
                  onchange={() => toggleScope(entry.key)}
                  class="size-4 accent-(--color-brand)"
                />
              </label>
            {:else}
              <div class="py-2">
                <p class="text-xs font-medium text-(--color-text-muted)">
                  {t(entry.label)}
                </p>
                <div class="mt-1 divide-y divide-(--color-edge)">
                  {#each entry.scopes as scope (scope.key)}
                    <label class="flex cursor-pointer items-center justify-between gap-3 py-2">
                      <span class="text-sm text-(--color-primary)">{t(scope.label)}</span>
                      <input
                        type="checkbox"
                        checked={scopes[scope.key] !== false}
                        onchange={() => toggleScope(scope.key)}
                        class="size-4 accent-(--color-brand)"
                      />
                    </label>
                  {/each}
                </div>
              </div>
            {/if}
          {/each}
        </div>
        <p class="mt-3 text-xs text-(--color-text-muted)">{t('sync.scope.hint')}</p>
      </div>

      <div>
        <h3 class="text-sm font-semibold text-(--color-primary)">{t('sync.raw.title')}</h3>
        <dl class="mt-3 grid grid-cols-1 gap-x-6 gap-y-2 text-xs sm:grid-cols-2">
          <div class="flex items-baseline justify-between gap-3">
            <dt class="text-(--color-text-muted)">{t('sync.raw.realtime')}</dt>
            <dd class="truncate text-(--color-primary)">{health?.realtimeStatus ?? '—'}</dd>
          </div>
          <div class="flex items-baseline justify-between gap-3">
            <dt class="text-(--color-text-muted)">{t('sync.raw.lastError')}</dt>
            <dd class="truncate {rawError ? 'text-(--color-error)' : 'text-(--color-primary)'}">
              {rawError ?? t('sync.raw.none')}
            </dd>
          </div>
        </dl>
      </div>
    </div>
  </details>
</section>
