<script lang="ts">
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { AddonConsentScope } from '$lib/shared/services/addons/AddonConsent';
  /**
   * The scopes read differently on purpose. `library_meta` discloses the
   * reader's OWN library, so its disclosure names the books it would reveal;
   * the network scope names the addon's server instead. `torrent` discloses
   * legal responsibility and exactly what reaches the local torrent client,
   * and renders an always-visible warning in addition to the grant disclosure.
   */
  const SCOPE_KEYS: Record<
    AddonConsentScope,
    { label: MessageKey; granted: MessageKey; title: MessageKey; body: MessageKey }
  > = {
    stream: {
      label: 'addons.consent.label',
      granted: 'addons.consent.granted',
      title: 'addons.consent.title',
      body: 'addons.consent.body',
    },
    library_meta: {
      label: 'addons.libraryMeta.label',
      granted: 'addons.libraryMeta.granted',
      title: 'addons.libraryMeta.title',
      body: 'addons.libraryMeta.body',
    },
    torrent: {
      label: 'addons.torrent.label',
      granted: 'addons.torrent.granted',
      title: 'addons.torrent.title',
      body: 'addons.torrent.body',
    },
  };
  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    addonId: string;
    addonName: string;
    granted: boolean;
    /** Which grant this control writes. `stream` is the network-access grant. */
    scope?: AddonConsentScope;
    disabled?: boolean;
    onToggle: (id: string, granted: boolean) => void;
  };
  let {
    t,
    addonId,
    addonName,
    granted,
    scope = 'stream',
    disabled = false,
    onToggle,
  }: Props = $props();
  // Granting opens an inline disclosure (informed consent): the user sees
  // what the grant allows before Allow persists it. Deny closes the
  // disclosure without granting. Withdrawing an existing grant is immediate.
  //
  // The three scopes read differently on purpose. `library_meta` discloses the
  // reader's OWN library, so its disclosure names the books it would reveal;
  // the network scope names the addon's server instead; `torrent` adds the
  // legal-responsibility warning and names what is handed to the client.
  const keys = $derived(SCOPE_KEYS[scope]);
  const warningId = $derived(`addon-torrent-warning-${addonId}`);
  let confirming = $state(false);
  function onCheck(e: Event): void {
    const checked = (e.currentTarget as HTMLInputElement).checked;
    if (checked && !granted) {
      confirming = true;
      return;
    }
    confirming = false;
    onToggle(addonId, checked);
  }
</script>

<!--
  AddonConsentToggle — per-addon consent control (slice 8, extended by the
  library-metadata and torrent scopes): a checkbox bound to the persisted grant
  plus an inline disclosure shown while granting. Purely presentational: every
  value arrives via props and the grant leaves through onToggle. Fills the
  `consentControl` slot of AddonsInstalledList from the Addons screen.
-->
<div class="flex shrink-0 flex-col gap-1">
  <label class="flex cursor-pointer items-center gap-2 text-sm text-(--color-secondary)">
    <input
      type="checkbox"
      class="size-4 accent-(--color-brand)"
      checked={granted}
      {disabled}
      aria-label={t(keys.label, { name: addonName })}
      aria-describedby={scope === 'torrent' ? warningId : undefined}
      onchange={onCheck}
    />
    <span>{granted ? t(keys.granted) : t(keys.label, { name: addonName })}</span>
  </label>
  {#if scope === 'torrent'}
    <p id={warningId} class="m-0 max-w-md text-xs text-(--color-warning)">
      {t('addons.torrent.warning')}
    </p>
  {/if}
  {#if confirming && !granted}
    <div
      role="dialog"
      aria-label={t(keys.title)}
      class="flex max-w-md flex-col gap-2 rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) p-3 text-sm"
    >
      <p class="m-0 font-semibold text-(--color-primary)">{t(keys.title, { name: addonName })}</p>
      <p class="m-0 text-(--color-text-muted)">{t(keys.body, { name: addonName })}</p>
      <div class="flex gap-2">
        <Button
          variant="accent"
          size="sm"
          {disabled}
          onclick={() => {
            confirming = false;
            onToggle(addonId, true);
          }}
        >
          {t('addons.consent.allow')}
        </Button>
        <Button
          variant="secondary"
          size="sm"
          onclick={() => {
            confirming = false;
          }}
        >
          {t('addons.consent.deny')}
        </Button>
      </div>
    </div>
  {/if}
</div>
