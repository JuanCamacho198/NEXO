<script lang="ts">
  import type { Snippet } from 'svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { InstalledAddonRow } from '$lib/shared/services/addons/AddonRegistry';
  import type { InstallOutcome } from '$lib/features/settings/useSettingsAddons.svelte';
  import { torrentTransferErrorMessageKey } from '$lib/shared/services/addons/torrentTransfersStore.svelte';
  import Skeleton from '$lib/shared/ui/feedback/Skeleton.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import Puzzle from 'lucide-svelte/icons/puzzle';
  import { panelClass } from '$lib/shared/ui/emberStyles';
  import RefreshCw from 'lucide-svelte/icons/refresh-cw';
  import AddonInstallForm from './AddonInstallForm.svelte';
  import AddonRow from './AddonRow.svelte';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    url: string;
    installed: InstalledAddonRow[];
    isBusy: boolean;
    installOutcome: InstallOutcome;
    /**
     * ADD-02 G: the Addons screen passes `true` while the initial registry
     * refresh is in flight so an empty registry never flashes "no addons
     * installed". Defaults to `false`: Settings and the presentational tests
     * mount the list without an initial-refresh signal and keep the previous
     * behaviour.
     */
    isLoading?: boolean;
    /**
     * ADD-01 A: the Addons screen moves the install-by-URL form to the end of
     * the screen (secondary affordance) and passes `false`. Settings keeps the
     * in-list form through the default `true`.
     */
    showInstallForm?: boolean;
    /**
     * `false` drops the card frame so the list sits open inside a Settings
     * section; the Addons screen keeps the framed list (default).
     */
    framed?: boolean;
    /** Slice 8 fills: per-addon consent control. Receives the row + current grant. */
    consentById?: Record<string, boolean>;
    /** Addon id -> torrent failure reason code for degraded addons (T13). */
    degradedByAddon?: Record<string, string>;
    onUrlChange: (value: string) => void;
    onInstall: () => void;
    onToggle: (id: string, enabled: boolean) => void;
    onUninstall: (id: string) => void;
    onReorder?: (id: string, direction: 'up' | 'down') => void;
    /** Slice 8 fill point: per-addon consent control. */
    consentControl?: Snippet<[{ addon: InstalledAddonRow; granted: boolean }]>;
    /** Slice 9 fill point: capability badges. */
    capabilityBadges?: Snippet<[InstalledAddonRow]>;
    /** Manifest refresh in flight (manual refresh disables its controls). */
    isRefreshingManifests?: boolean;
    /** Manual manifest refresh; optional addonId scopes a per-row retry. */
    onRefreshManifests?: (addonId?: string) => void;
  };

  let {
    t,
    url,
    installed,
    isBusy,
    installOutcome,
    isLoading = false,
    showInstallForm = true,
    framed = true,
    consentById = {},
    degradedByAddon = {},
    onUrlChange,
    onInstall,
    onToggle,
    onUninstall,
    onReorder,
    consentControl,
    capabilityBadges,
    isRefreshingManifests = false,
    onRefreshManifests,
  }: Props = $props();

  const frame = $derived(framed ? `${panelClass} px-5` : '');
  function degradedReasonKey(addonId: string): MessageKey | null {
    const code = degradedByAddon[addonId];
    if (code === undefined) return null;
    return torrentTransferErrorMessageKey(code.length > 0 ? code : 'TORRENT_UNKNOWN_ERROR');
  }
</script>

<!--
  AddonsInstalledList — presentational addon management. Rows live in AddonRow;
  this list owns the heading, the refresh-all action and the loading/empty
  states (skeleton rows until the initial refresh resolves, ADD-02 G). Settings
  renders the install form here through `showInstallForm`; the Addons screen
  places it itself. Owns no state: every value arrives via props and every
  mutation leaves through an on* callback. consentControl / capabilityBadges are
  render slots forwarded to each row.
-->
<div class="flex flex-col gap-3" aria-busy={isLoading}>
  <div class="flex min-h-9 items-center justify-between gap-3">
    <div class="flex items-baseline gap-2">
      <h2 class="m-0 text-base font-semibold text-(--color-primary)">
        {t('addons.installed.title')}
      </h2>
      {#if installed.length > 0}
        <span class="text-sm text-(--color-text-muted) tabular-nums">{installed.length}</span>
      {/if}
    </div>
    {#if installed.length > 0 && onRefreshManifests}
      <Button
        variant="ghost"
        size="sm"
        disabled={isBusy || isRefreshingManifests}
        aria-busy={isRefreshingManifests}
        onclick={() => onRefreshManifests?.()}
      >
        {#snippet leadingIcon()}
          <RefreshCw
            size={14}
            class={isRefreshingManifests ? 'animate-spin motion-reduce:animate-none' : ''}
          />
        {/snippet}
        {isRefreshingManifests
          ? t('addons.manifestRefresh.refreshing')
          : t('addons.manifestRefresh.action')}
      </Button>
    {/if}
  </div>
  {#if isLoading && installed.length === 0}
    <ul class="flex flex-col divide-y divide-(--color-edge) {frame}" aria-hidden="true">
      {#each [0, 1, 2] as row (row)}
        <li class="flex items-center justify-between gap-3 py-3">
          <div class="flex min-w-0 flex-1 flex-col gap-2">
            <Skeleton variant="text" width="9rem" height="0.875rem" />
            <Skeleton variant="text" width="14rem" height="0.75rem" />
          </div>
          <Skeleton variant="rounded" width="5.5rem" height="2rem" />
        </li>
      {/each}
    </ul>
  {:else if installed.length === 0}
    <div class="flex items-center gap-4 {frame} {framed ? 'py-5' : 'py-1'}">
      <span
        class="flex size-11 shrink-0 items-center justify-center rounded-full border border-(--color-edge) bg-(--color-brand-soft) text-(--color-brand-text)"
        aria-hidden="true"
      >
        <Puzzle size={20} strokeWidth={1.8} />
      </span>
      <p class="m-0 text-sm text-(--color-secondary)">{t('settings.addons.empty')}</p>
    </div>
  {:else}
    <ul class="flex flex-col divide-y divide-(--color-edge) {frame}">
      {#each installed as addon, index (addon.id)}
        {@const degradedKey = degradedReasonKey(addon.id)}
        <AddonRow
          {t}
          {addon}
          {index}
          count={installed.length}
          {isBusy}
          granted={consentById[addon.id] ?? false}
          {degradedKey}
          {isRefreshingManifests}
          {onToggle}
          {onUninstall}
          {onReorder}
          {onRefreshManifests}
          {consentControl}
          {capabilityBadges}
        />
      {/each}
    </ul>
  {/if}

  {#if showInstallForm}
    <AddonInstallForm {t} {url} {isBusy} {installOutcome} {framed} {onUrlChange} {onInstall} />
  {/if}
</div>
