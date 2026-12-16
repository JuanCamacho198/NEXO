<script lang="ts">
  import Panel from '$lib/shared/ui/layout/Panel.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import {
    createSettingsTorrentState,
    endpointValidationMessageKey,
    torrentConnectionMessageKey,
  } from '../useSettingsTorrent.svelte';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let { t }: Props = $props();

  const state = createSettingsTorrentState({
    get t() {
      return t;
    },
  });

  $effect(() => {
    void state.refresh();
  });

  const isBusy = $derived(
    state.isLoading || state.isSavingSettings || state.isSavingCredentials || state.isTesting,
  );
  const endpointErrorKey = $derived(
    state.endpointValidationError === null
      ? null
      : endpointValidationMessageKey(state.endpointValidationError),
  );
  const credentialsStatusKey = $derived(
    state.credentialsStatus === 'stored'
      ? 'settings.torrent.credentials.statusStored'
      : state.credentialsStatus === 'usernameOnly'
        ? 'settings.torrent.credentials.statusUsernameOnly'
        : 'settings.torrent.credentials.statusNone',
  );
  const testResultKey = $derived(
    state.testResult === null ? null : torrentConnectionMessageKey(state.testResult.status),
  );

  async function onMasterChange(event: Event): Promise<void> {
    const input = event.currentTarget as HTMLInputElement;
    await state.handleToggleEnabled(input.checked);
    input.checked = state.enabled;
  }

  async function onAllowLanChange(event: Event): Promise<void> {
    const input = event.currentTarget as HTMLInputElement;
    await state.handleToggleAllowLan(input.checked);
    input.checked = state.allowLan;
  }
</script>

<Panel title={t('settings.torrent.title')} subtitle={t('settings.torrent.description')}>
  <div class="flex max-w-2xl flex-col gap-4">
    <p
      id="settings-torrent-warning"
      class="m-0 rounded-lg border border-(--color-warning)/40 bg-(--color-surface-subtle) px-3 py-2 text-xs text-(--color-warning)"
    >
      {t('settings.torrent.warning')}
    </p>

    <div class="flex items-start justify-between gap-4">
      <div class="flex flex-col gap-1">
        <p
          id="settings-torrent-master-label"
          class="m-0 text-sm font-medium text-(--color-primary)"
        >
          {t('settings.torrent.master.label')}
        </p>
        <p id="settings-torrent-master-description" class="m-0 text-xs text-(--color-text-muted)">
          {t('settings.torrent.master.description')}
        </p>
      </div>
      <label class="relative inline-flex shrink-0 cursor-pointer items-center">
        <input
          type="checkbox"
          role="switch"
          class="peer sr-only"
          aria-checked={state.enabled}
          aria-labelledby="settings-torrent-master-label"
          aria-describedby="settings-torrent-master-description settings-torrent-warning"
          checked={state.enabled}
          disabled={state.isLoading || state.isSavingSettings}
          data-testid="torrent-master-switch"
          onchange={(event) => void onMasterChange(event)}
        />
        <span
          class={`relative h-5 w-9 rounded-full transition-colors peer-focus-visible:ring-2 peer-focus-visible:ring-(--color-accent) peer-disabled:cursor-not-allowed peer-disabled:opacity-60 ${state.enabled ? 'bg-(--color-success)' : 'bg-(--color-border)'}`}
        >
          <span
            class={`absolute top-0.5 h-4 w-4 rounded-full bg-white transition-all ${state.enabled ? 'left-4.5' : 'left-0.5'}`}
          ></span>
        </span>
      </label>
    </div>

    <label class="flex items-start gap-2 text-sm text-(--color-primary)">
      <input
        type="checkbox"
        class="mt-0.5 h-4 w-4 shrink-0 accent-(--color-accent)"
        checked={state.consentAcknowledged}
        disabled={state.isLoading || state.isSavingSettings}
        data-testid="torrent-consent-ack"
        onchange={(event) =>
          void state.handleToggleConsentAcknowledged(
            (event.currentTarget as HTMLInputElement).checked,
          )}
      />
      <span class="flex flex-col gap-0.5">
        <span class="font-medium">{t('settings.torrent.consentAck.label')}</span>
        <span class="text-xs text-(--color-text-muted)">
          {t('settings.torrent.consentAck.description')}
        </span>
      </span>
    </label>

    <div
      class="flex flex-col gap-3 rounded-lg border border-(--color-border) bg-(--color-surface-subtle) p-3"
    >
      <div class="flex flex-col gap-1">
        <p class="m-0 text-sm font-medium text-(--color-primary)">
          {t('settings.torrent.endpoint.title')}
        </p>
        <p class="m-0 text-xs text-(--color-text-muted)">
          {t('settings.torrent.endpoint.description')}
        </p>
      </div>
      <div class="grid grid-cols-1 gap-3 sm:grid-cols-3">
        <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
          {t('settings.torrent.endpoint.host')}
          <input
            type="text"
            class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) placeholder:text-(--color-text-muted) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
            placeholder={t('settings.torrent.endpoint.hostPlaceholder')}
            value={state.endpointHost}
            disabled={isBusy}
            data-testid="torrent-endpoint-host"
            oninput={(event) =>
              state.setEndpointHost((event.currentTarget as HTMLInputElement).value)}
          />
        </label>
        <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
          {t('settings.torrent.endpoint.port')}
          <input
            type="number"
            min="1"
            max="65535"
            class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
            value={state.endpointPort}
            disabled={isBusy}
            data-testid="torrent-endpoint-port"
            oninput={(event) =>
              state.setEndpointPort(Number((event.currentTarget as HTMLInputElement).value))}
          />
        </label>
        <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
          {t('settings.torrent.endpoint.basePath')}
          <input
            type="text"
            class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) placeholder:text-(--color-text-muted) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
            placeholder={t('settings.torrent.endpoint.basePathPlaceholder')}
            value={state.endpointBasePath}
            disabled={isBusy}
            data-testid="torrent-endpoint-base-path"
            oninput={(event) =>
              state.setEndpointBasePath((event.currentTarget as HTMLInputElement).value)}
          />
        </label>
      </div>
      {#if endpointErrorKey}
        <p role="alert" class="m-0 text-xs text-(--color-danger)">{t(endpointErrorKey)}</p>
      {:else}
        <p class="m-0 text-xs text-(--color-text-muted)">
          {t('settings.torrent.endpoint.current', { endpoint: state.endpointPreview })}
        </p>
      {/if}
      <div class="flex items-center gap-2">
        <Button
          variant="secondary"
          size="sm"
          disabled={isBusy || endpointErrorKey !== null}
          onclick={() => void state.handleSaveSettings()}
        >
          {t('settings.torrent.save')}
        </Button>
      </div>
    </div>

    <div
      class="flex flex-col gap-2 rounded-lg border border-(--color-border) bg-(--color-surface-subtle) p-3"
    >
      <div class="flex items-start justify-between gap-4">
        <div class="flex flex-col gap-1">
          <p
            id="settings-torrent-allow-lan-label"
            class="m-0 text-sm font-medium text-(--color-primary)"
          >
            {t('settings.torrent.allowLan.label')}
          </p>
          <p
            id="settings-torrent-allow-lan-description"
            class="m-0 text-xs text-(--color-text-muted)"
          >
            {t('settings.torrent.allowLan.description')}
          </p>
        </div>
        <label class="relative inline-flex shrink-0 cursor-pointer items-center">
          <input
            type="checkbox"
            role="switch"
            class="peer sr-only"
            aria-checked={state.allowLan}
            aria-labelledby="settings-torrent-allow-lan-label"
            aria-describedby="settings-torrent-allow-lan-description settings-torrent-allow-lan-warning"
            checked={state.allowLan}
            disabled={state.isLoading || state.isSavingSettings}
            data-testid="torrent-allow-lan-switch"
            onchange={(event) => void onAllowLanChange(event)}
          />
          <span
            class={`relative h-5 w-9 rounded-full transition-colors peer-focus-visible:ring-2 peer-focus-visible:ring-(--color-accent) peer-disabled:cursor-not-allowed peer-disabled:opacity-60 ${state.allowLan ? 'bg-(--color-success)' : 'bg-(--color-border)'}`}
          >
            <span
              class={`absolute top-0.5 h-4 w-4 rounded-full bg-white transition-all ${state.allowLan ? 'left-4.5' : 'left-0.5'}`}
            ></span>
          </span>
        </label>
      </div>
      <p id="settings-torrent-allow-lan-warning" class="m-0 text-xs text-(--color-warning)">
        {t('settings.torrent.allowLan.warning')}
      </p>
    </div>

    <div
      class="flex flex-col gap-3 rounded-lg border border-(--color-border) bg-(--color-surface-subtle) p-3"
    >
      <div class="flex flex-col gap-1">
        <p class="m-0 text-sm font-medium text-(--color-primary)">
          {t('settings.torrent.credentials.title')}
        </p>
        <p class="m-0 text-xs text-(--color-text-muted)">
          {t('settings.torrent.credentials.description')}
        </p>
      </div>
      <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
        <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
          {t('settings.torrent.credentials.username')}
          <input
            type="text"
            autocomplete="off"
            class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
            value={state.username}
            disabled={isBusy}
            data-testid="torrent-username"
            oninput={(event) => state.setUsername((event.currentTarget as HTMLInputElement).value)}
          />
        </label>
        <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
          {t('settings.torrent.credentials.password')}
          <input
            type="password"
            autocomplete="new-password"
            class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) placeholder:text-(--color-text-muted) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
            placeholder={t('settings.torrent.credentials.passwordPlaceholder')}
            value={state.password}
            disabled={isBusy}
            data-testid="torrent-password"
            oninput={(event) => state.setPassword((event.currentTarget as HTMLInputElement).value)}
          />
        </label>
      </div>
      <p class="m-0 text-xs text-(--color-text-muted)" data-testid="torrent-credentials-status">
        {t(credentialsStatusKey)}
      </p>
      <div class="flex flex-wrap items-center gap-2">
        <Button
          variant="secondary"
          size="sm"
          disabled={isBusy || state.username.trim() === ''}
          onclick={() => void state.handleSaveCredentials()}
        >
          {t('settings.torrent.credentials.save')}
        </Button>
        <Button
          variant="secondary"
          size="sm"
          disabled={isBusy || (!state.hasStoredUsername && !state.hasStoredPassword)}
          onclick={() => void state.handleClearCredentials()}
        >
          {t('settings.torrent.credentials.clear')}
        </Button>
      </div>
    </div>

    {#if state.lastErrorKey}
      <p role="alert" class="m-0 text-xs text-(--color-danger)" data-testid="torrent-error">
        {t(state.lastErrorKey)}
      </p>
    {/if}

    <div class="flex flex-wrap items-center gap-2">
      <Button
        variant="secondary"
        size="sm"
        disabled={isBusy}
        onclick={() => void state.handleTestConnection()}
      >
        {state.isTesting ? t('settings.torrent.test.testing') : t('settings.torrent.test.button')}
      </Button>
    </div>

    {#if state.testResult && testResultKey}
      <p
        role="status"
        aria-live="polite"
        data-testid="torrent-test-result"
        data-status={state.testResult.status}
        class={`m-0 text-sm ${state.testResult.status === 'ok' ? 'text-(--color-success)' : 'text-(--color-danger)'}`}
        title={state.testResult.detail ?? undefined}
      >
        {t(testResultKey)}
      </p>
    {/if}
  </div>
</Panel>
