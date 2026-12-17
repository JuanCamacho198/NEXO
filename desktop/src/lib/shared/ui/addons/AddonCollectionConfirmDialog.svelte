<!--
  AddonCollectionConfirmDialog — task 15.
  Confirmation before installing a whole addon set from a deep link: every addon
  by name and version, the ones that request `stream` marked, which ones update
  an existing install, and how many entries the import refused.
-->
<script lang="ts">
  import Button from '../forms/Button.svelte';
  import Modal from '../layout/Modal.svelte';
  import type { CollectionPreviewEntry } from '$lib/features/addons/useCollectionDeepLink.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import AddonLinkErrorDialog from './AddonLinkErrorDialog.svelte';
  import { addonInstallErrorKey } from './addonInstallError';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    open: boolean;
    entries: CollectionPreviewEntry[];
    skipped?: number;
    alreadyInstalled?: string[];
    busy?: boolean;
    error?: string | null;
    onconfirm: () => void;
    oncancel: () => void;
  };

  let {
    t,
    open = $bindable(false),
    entries,
    skipped = 0,
    alreadyInstalled = [],
    busy = false,
    error = null,
    onconfirm,
    oncancel,
  }: Props = $props();

  const installedUrls = $derived(new Set(alreadyInstalled));
  const anyStream = $derived(entries.some((entry) => entry.requestsStream));
</script>

{#if open && entries.length === 0 && error}
  <AddonLinkErrorDialog
    {t}
    title={t('addons.collectionDialog.errorTitle')}
    {error}
    onclose={oncancel}
  />
{:else if open && entries.length > 0}
  <Modal
    bind:open
    size="sm"
    title={t('addons.collectionDialog.title')}
    description={t('addons.collectionDialog.description')}
    onOpenChange={(v) => {
      if (!v) oncancel();
    }}
  >
    {#snippet children()}
      <div class="flex flex-col gap-2 text-sm text-(--color-text-muted)">
        <ul class="flex flex-col gap-1">
          {#each entries as entry (entry.transportUrl)}
            <li class="flex flex-col">
              <span class="font-semibold text-(--color-text-primary)">
                {entry.manifest.name} v{entry.manifest.version}
              </span>
              {#if entry.requestsStream}
                <span class="text-xs text-(--color-accent)"
                  >{t('addons.collectionDialog.streamLabel')}</span
                >
              {/if}
              {#if installedUrls.has(entry.transportUrl)}
                <span class="text-xs text-(--color-text-muted)">
                  {t('addons.installDialog.alreadyInstalled')}
                </span>
              {/if}
            </li>
          {/each}
        </ul>
        {#if skipped > 0}
          <p class="text-xs text-(--color-text-muted)">
            {skipped === 1
              ? t('addons.collectionDialog.skippedOne')
              : t('addons.collectionDialog.skippedMany', { count: skipped })}
          </p>
        {/if}
        {#if anyStream}
          <p class="text-xs">{t('addons.collectionDialog.streamNote')}</p>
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
      <Button variant="primary" size="sm" disabled={busy} onclick={onconfirm}>
        {busy ? t('settings.addons.installing') : t('addons.collectionDialog.installAll')}
      </Button>
    {/snippet}
  </Modal>
{/if}
