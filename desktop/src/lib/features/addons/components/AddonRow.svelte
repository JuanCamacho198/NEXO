<script lang="ts">
  import type { Snippet } from 'svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { InstalledAddonRow } from '$lib/shared/services/addons/AddonRegistry';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import StatusChip from '$lib/shared/ui/forms/StatusChip.svelte';
  import SwitchTrack from '$lib/shared/ui/forms/SwitchTrack.svelte';
  import { deriveAddonHealth } from '$lib/shared/services/addons/addonHealth';
  import {
    addonIsConfigurable,
    openAddonConfigureUrl,
  } from '$lib/shared/services/addons/addonConfigure';
  import Puzzle from 'lucide-svelte/icons/puzzle';
  import ChevronUp from 'lucide-svelte/icons/chevron-up';
  import ChevronDown from 'lucide-svelte/icons/chevron-down';
  import Trash2 from 'lucide-svelte/icons/trash-2';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    addon: InstalledAddonRow;
    index: number;
    count: number;
    isBusy: boolean;
    granted: boolean;
    degradedKey?: MessageKey | null;
    isRefreshingManifests: boolean;
    onToggle: (id: string, enabled: boolean) => void;
    onUninstall: (id: string) => void;
    onReorder?: (id: string, direction: 'up' | 'down') => void;
    onRefreshManifests?: (addonId?: string) => void;
    consentControl?: Snippet<[{ addon: InstalledAddonRow; granted: boolean }]>;
    capabilityBadges?: Snippet<[InstalledAddonRow]>;
  };

  let {
    t,
    addon,
    index,
    count,
    isBusy,
    granted,
    degradedKey = null,
    isRefreshingManifests,
    onToggle,
    onUninstall,
    onReorder,
    onRefreshManifests,
    consentControl,
    capabilityBadges,
  }: Props = $props();

  const name = $derived(addon.manifest.name);
  const health = $derived(deriveAddonHealth(addon));
  const healthKey = $derived<MessageKey>(
    !addon.enabled
      ? 'addons.health.disabled'
      : health === 'ok'
        ? 'addons.health.active'
        : health === 'error'
          ? 'addons.health.error'
          : 'addons.health.unknown',
  );
  const healthLabel = $derived(t(healthKey));
  const healthTone = $derived<'accent' | 'danger' | 'neutral'>(
    !addon.enabled
      ? 'neutral'
      : health === 'ok'
        ? 'accent'
        : health === 'error'
          ? 'danger'
          : 'neutral',
  );
  const healthTitle = $derived(
    health === 'error'
      ? t('addons.health.errorDetail', { code: addon.lastErrorCode ?? 'ADDON_ERROR' })
      : healthLabel,
  );
  const host = $derived.by((): string => {
    try {
      return new URL(addon.url).host;
    } catch {
      return addon.url;
    }
  });
  const iconButton = 'size-8 px-0! py-0! text-(--color-text-muted)';

  let confirming = $state(false);
</script>

<li class="flex flex-col gap-3 py-4">
  <div class="flex flex-wrap items-start justify-between gap-x-3 gap-y-2">
    <div class="flex min-w-0 flex-1 basis-48 items-center gap-3">
      <span
        class="flex size-10 shrink-0 items-center justify-center rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) {addon.enabled
          ? 'text-(--color-brand-text)'
          : 'text-(--color-text-muted)'}"
        aria-hidden="true"
      >
        <Puzzle size={18} strokeWidth={1.8} />
      </span>
      <div class="min-w-0">
        <div class="flex min-w-0 items-center gap-2">
          <p class="m-0 truncate text-base font-semibold text-(--color-primary)" title={name}>
            {name}
          </p>
          <span
            role="status"
            class="shrink-0"
            aria-label={healthLabel}
            title={healthTitle}
            data-health={health}
          >
            <StatusChip text={healthLabel} tone={healthTone} />
          </span>
        </div>
        <p class="m-0 truncate text-xs text-(--color-text-muted)" title={addon.url}>
          {host} · v{addon.manifest.version}
        </p>
        {#if health === 'error' && addon.lastErrorCode}
          <p class="m-0 truncate text-xs text-(--color-error)">
            {t('addons.health.errorDetail', { code: addon.lastErrorCode })}
          </p>
        {/if}
        {#if degradedKey !== null}
          <p role="status" class="m-0 truncate text-xs text-(--color-text-muted)">
            {t('addons.health.torrentReason', { reason: t(degradedKey) })}
          </p>
        {/if}
      </div>
    </div>
    <div class="ml-auto flex shrink-0 items-center gap-2">
      {#if health === 'error' && onRefreshManifests}
        <Button
          variant="secondary"
          size="sm"
          aria-label={t('addons.manifestRefresh.retryAria', { name })}
          title={healthTitle}
          disabled={isBusy || isRefreshingManifests}
          onclick={() => onRefreshManifests?.(addon.id)}
        >
          {t('addons.manifestRefresh.retry')}
        </Button>
      {/if}
      {#if addonIsConfigurable(addon.manifest)}
        <Button
          variant="secondary"
          size="sm"
          aria-label={t('addons.configureAria', { name })}
          title={t('addons.configureAria', { name })}
          disabled={isBusy}
          onclick={() => void openAddonConfigureUrl(addon.url, addon.manifest)}
        >
          {t('addons.configure')}
        </Button>
      {/if}
      {#if count > 1}
        <div class="flex items-center">
          <Button
            variant="ghost"
            size="sm"
            class={iconButton}
            aria-label={t('addons.reorder.up', { name })}
            title={t('addons.reorder.up', { name })}
            disabled={isBusy || index === 0}
            onclick={() => onReorder?.(addon.id, 'up')}
          >
            <ChevronUp size={16} strokeWidth={2} />
          </Button>
          <Button
            variant="ghost"
            size="sm"
            class={iconButton}
            aria-label={t('addons.reorder.down', { name })}
            title={t('addons.reorder.down', { name })}
            disabled={isBusy || index === count - 1}
            onclick={() => onReorder?.(addon.id, 'down')}
          >
            <ChevronDown size={16} strokeWidth={2} />
          </Button>
        </div>
      {/if}
      <Button
        variant="ghost"
        size="sm"
        class="{iconButton} hover:text-(--color-danger)!"
        aria-label={t('addons.uninstall.aria', { name })}
        title={t('addons.uninstall.aria', { name })}
        disabled={isBusy}
        onclick={() => (confirming = true)}
      >
        <Trash2 size={16} strokeWidth={2} />
      </Button>
      <Button
        variant="ghost"
        size="sm"
        role="switch"
        class="-mr-1 px-1!"
        aria-checked={addon.enabled}
        aria-label={t('addons.enabledAria', { name })}
        disabled={isBusy}
        onclick={() => onToggle(addon.id, !addon.enabled)}
      >
        <SwitchTrack checked={addon.enabled} />
      </Button>
    </div>
  </div>

  {#if consentControl || capabilityBadges}
    <div class="flex flex-col gap-3 border-t border-(--color-edge) pt-3">
      <div class="flex flex-col gap-1">
        {@render consentControl?.({ addon, granted })}
      </div>
      {@render capabilityBadges?.(addon)}
    </div>
  {/if}

  {#if confirming}
    <div
      role="group"
      aria-label={t('addons.uninstall.confirm', { name })}
      class="flex flex-col gap-3 rounded-(--radius-md) border border-(--color-danger)/40 bg-(--color-error-soft) px-4 py-3"
    >
      <p class="m-0 text-sm text-(--color-primary)">{t('addons.uninstall.confirm', { name })}</p>
      <div class="flex items-center gap-2">
        <Button
          variant="danger"
          size="sm"
          disabled={isBusy}
          onclick={() => {
            confirming = false;
            onUninstall(addon.id);
          }}
        >
          {t('addons.uninstall.confirmAction')}
        </Button>
        <Button
          variant="secondary"
          size="sm"
          disabled={isBusy}
          onclick={() => (confirming = false)}
        >
          {t('addons.uninstall.cancel')}
        </Button>
      </div>
    </div>
  {/if}
</li>
