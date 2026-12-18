<!--
  AddonInstallConfirmDialog — sdd/addon-deeplink-v1 Work Unit A.
  Confirmation before installing an addon from a deep-link manifest preview:
  name, version, id, already-installed note, busy state, error text. A link that
  failed before its manifest loaded shows the error alone.
  Modal + Button atoms; primary confirm (install is not destructive).
-->
<script lang="ts">
  import Button from '../forms/Button.svelte';
  import Modal from '../layout/Modal.svelte';
  import type { AddonManifest } from '@nexo/manifest-validator';
  import type { AddonManifestV3 } from '@nexo/addon-protocol';
  import type { MessageKey } from '$lib/shared/i18n';
  import AddonLinkErrorDialog from './AddonLinkErrorDialog.svelte';
  import { addonInstallErrorKey } from './addonInstallError';

  type Props = {
    t: (key: MessageKey) => string;
    open: boolean;
    manifest: AddonManifest | AddonManifestV3 | null;
    busy?: boolean;
    error?: string | null;
    configureUrl?: string | null;
    alreadyInstalled?: boolean;
    onconfirm: () => void;
    onconfigure?: () => void;
    oncancel: () => void;
  };

  let {
    t,
    open = $bindable(false),
    manifest,
    busy = false,
    error = null,
    configureUrl = null,
    alreadyInstalled = false,
    onconfirm,
    onconfigure,
    oncancel,
  }: Props = $props();

  const configurationRequired = $derived(error === 'ADDON_FETCH_CONFIGURATION_REQUIRED');
</script>

{#if open && !manifest && error}
  <AddonLinkErrorDialog
    {t}
    title={t('addons.installDialog.errorTitle')}
    {error}
    onclose={oncancel}
  />
{:else if open && manifest}
  <Modal
    bind:open
    size="sm"
    title={t('addons.installDialog.title')}
    description={t('addons.installDialog.description')}
    onOpenChange={(v) => {
      if (!v) oncancel();
    }}
  >
    {#snippet children()}
      <div class="flex flex-col gap-2 text-sm text-(--color-text-muted)">
        <p class="text-base font-bold text-(--color-text-primary)">{manifest.name}</p>
        <div class="flex flex-col gap-1">
          <div class="flex justify-between gap-4">
            <span>{t('addons.installDialog.version')}</span>
            <span class="font-semibold text-(--color-text-primary)">{manifest.version}</span>
          </div>
          <div class="flex justify-between gap-4">
            <span>{t('addons.installDialog.id')}</span>
            <span class="font-semibold text-(--color-text-primary)">{manifest.id}</span>
          </div>
        </div>
        {#if alreadyInstalled}
          <p class="text-xs text-(--color-accent)">{t('addons.installDialog.alreadyInstalled')}</p>
        {/if}
        {#if error}
          <p class="text-xs text-(--color-error)" role="alert">
            {t(addonInstallErrorKey(error, true))}
          </p>
        {/if}
      </div>
    {/snippet}
    {#snippet footer()}
      <Button variant="secondary" size="sm" disabled={busy} onclick={oncancel}>
        {t('addons.uninstall.cancel')}
      </Button>
      {#if configurationRequired && configureUrl}
        <Button variant="primary" size="sm" disabled={busy} onclick={() => onconfigure?.()}>
          {t('addons.configure')}
        </Button>
      {:else}
        <Button variant="primary" size="sm" disabled={busy} onclick={onconfirm}>
          {#if busy}
            <svg
              class="h-3.5 w-3.5 animate-spin"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
              aria-hidden="true"
            >
              <path d="M21 12a9 9 0 1 1-6.2-8.56" />
            </svg>
            {t('settings.addons.installing')}
          {:else}
            {t('settings.addons.install')}
          {/if}
        </Button>
      {/if}
    {/snippet}
  </Modal>
{/if}
