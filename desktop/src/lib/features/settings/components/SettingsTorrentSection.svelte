<script lang="ts">
  import Panel from '$lib/shared/ui/layout/Panel.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import {
    builtinValidationMessageKey,
    createSettingsTorrentState,
    endpointValidationMessageKey,
    torrentConnectionMessageKey,
  } from '../useSettingsTorrent.svelte';
  import {
    TORRENT_MAX_BUILTIN_RATE_CAP_KBPS,
    TORRENT_MAX_SEED_RATIO_LIMIT,
    TORRENT_MAX_SEED_TIME_LIMIT_MINUTES,
    type TorrentEngine,
    type TorrentScheme,
    type TorrentSeedPolicy,
  } from '$lib/shared/services/addons/torrentSettings';
  import { formatBytes } from '$lib/shared/services/addons/torrentTransfersStore.svelte';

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
  const builtinErrorKey = $derived(
    state.builtinValidationError === null
      ? null
      : builtinValidationMessageKey(state.builtinValidationError),
  );
  const credentialsStatusKey = $derived(
    state.credentialsStatus === 'stored'
      ? 'settings.torrent.credentials.statusStored'
      : state.credentialsStatus === 'usernameOnly'
        ? 'settings.torrent.credentials.statusUsernameOnly'
        : 'settings.torrent.credentials.statusNone',
  );
  const testResultKey = $derived(
    state.testResult === null
      ? null
      : torrentConnectionMessageKey(state.testResult.status, state.engine),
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

  function onEngineChange(event: Event): void {
    const value = (event.currentTarget as HTMLSelectElement).value;
    state.setEngine(value === 'utorrent' ? 'utorrent' : ('builtin' as TorrentEngine));
  }

  function onSeedPolicyChange(event: Event): void {
    const value = (event.currentTarget as HTMLSelectElement).value;
    if (value === 'keep-seeding' || value === 'remove-and-delete-after-import') {
      state.setBuiltinSeedPolicy(value);
    } else {
      state.setBuiltinSeedPolicy('stop-after-import' as TorrentSeedPolicy);
    }
  }

  function onSchemeChange(event: Event): void {
    const value = (event.currentTarget as HTMLSelectElement).value;
    state.setScheme(value === 'https' ? 'https' : ('http' as TorrentScheme));
  }

  function parseOptionalNumber(raw: string): number | null {
    const trimmed = raw.trim();
    if (trimmed === '') return null;
    const numeric = Number(trimmed);
    return Number.isFinite(numeric) ? numeric : Number.NaN;
  }

  function onBuiltinToggle(event: Event, setter: (value: boolean) => void): void {
    setter((event.currentTarget as HTMLInputElement).checked);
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
      <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
        {t('settings.torrent.engine.label')}
        <select
          class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
          value={state.engine}
          disabled={isBusy}
          data-testid="torrent-engine-select"
          onchange={onEngineChange}
        >
          <option value="builtin">{t('settings.torrent.engine.builtin')}</option>
          <option value="utorrent">{t('settings.torrent.engine.utorrent')}</option>
        </select>
      </label>
      <p class="m-0 text-xs text-(--color-text-muted)" data-testid="torrent-engine-description">
        {state.engine === 'builtin'
          ? t('settings.torrent.engine.builtinDescription')
          : t('settings.torrent.engine.utorrentDescription')}
      </p>
    </div>

    {#if state.engine === 'builtin'}
      <div
        class="flex flex-col gap-3 rounded-lg border border-(--color-border) bg-(--color-surface-subtle) p-3"
        data-testid="torrent-builtin-section"
      >
        <div class="flex flex-col gap-1">
          <p class="m-0 text-sm font-medium text-(--color-primary)">
            {t('settings.torrent.builtin.title')}
          </p>
          <p class="m-0 text-xs text-(--color-text-muted)">
            {t('settings.torrent.builtin.description')}
          </p>
        </div>

        <div class="flex flex-wrap items-center justify-between gap-2">
          <p
            class="m-0 text-xs text-(--color-text-muted)"
            data-testid="torrent-builtin-default-dir"
          >
            {t('settings.torrent.builtin.defaultDir', {
              dir: state.builtinDefaultDownloadDir || '',
            })}
          </p>
          {#if state.downloadDirSizeBytes !== null}
            <p
              class="m-0 text-xs tabular-nums text-(--color-text-muted)"
              data-testid="torrent-builtin-dir-size"
            >
              {t('settings.torrent.builtin.downloadDir.size', {
                size: formatBytes(state.downloadDirSizeBytes),
              })}
            </p>
          {/if}
        </div>

        <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
          {t('settings.torrent.builtin.downloadDir.label')}
          <div class="flex items-center gap-2">
            <input
              type="text"
              class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) placeholder:text-(--color-text-muted) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
              placeholder={t('settings.torrent.builtin.downloadDir.placeholder')}
              value={state.builtinDownloadDir}
              disabled={isBusy}
              data-testid="torrent-builtin-download-dir"
              oninput={(event) =>
                state.setBuiltinDownloadDir((event.currentTarget as HTMLInputElement).value)}
            />
            <Button
              variant="secondary"
              size="sm"
              disabled={isBusy}
              onclick={() => void state.handleBrowseDownloadDir()}
              data-testid="torrent-builtin-browse-dir"
            >
              {t('settings.torrent.builtin.downloadDir.browse')}
            </Button>
          </div>
          <span class="font-normal text-(--color-text-muted)">
            {t('settings.torrent.builtin.downloadDir.hint')}
          </span>
        </label>

        <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
          {t('settings.torrent.builtin.listenPort.label')}
          <input
            type="number"
            min="0"
            max="65535"
            step="1"
            class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
            value={state.builtinListenPort}
            disabled={isBusy}
            data-testid="torrent-builtin-listen-port"
            oninput={(event) =>
              state.setBuiltinListenPort(Number((event.currentTarget as HTMLInputElement).value))}
          />
          <span class="font-normal text-(--color-text-muted)">
            {t('settings.torrent.builtin.listenPort.hint')}
          </span>
        </label>

        <label class="flex items-start gap-2 text-sm text-(--color-primary)">
          <input
            type="checkbox"
            class="mt-0.5 h-4 w-4 shrink-0 accent-(--color-accent)"
            checked={state.builtinDht}
            disabled={isBusy}
            data-testid="torrent-builtin-dht"
            onchange={(event) => onBuiltinToggle(event, state.setBuiltinDht)}
          />
          <span class="flex flex-col gap-0.5">
            <span class="font-medium">{t('settings.torrent.builtin.dht.label')}</span>
            <span class="text-xs text-(--color-text-muted)">
              {t('settings.torrent.builtin.dht.description')}
            </span>
          </span>
        </label>

        <label class="flex items-start gap-2 text-sm text-(--color-primary)">
          <input
            type="checkbox"
            class="mt-0.5 h-4 w-4 shrink-0 accent-(--color-accent)"
            checked={state.builtinLsd}
            disabled={isBusy}
            data-testid="torrent-builtin-lsd"
            onchange={(event) => onBuiltinToggle(event, state.setBuiltinLsd)}
          />
          <span class="flex flex-col gap-0.5">
            <span class="font-medium">{t('settings.torrent.builtin.lsd.label')}</span>
            <span class="text-xs text-(--color-text-muted)">
              {t('settings.torrent.builtin.lsd.description')}
            </span>
          </span>
        </label>

        <label class="flex items-start gap-2 text-sm text-(--color-primary)">
          <input
            type="checkbox"
            class="mt-0.5 h-4 w-4 shrink-0 accent-(--color-accent)"
            checked={state.builtinUpnp}
            disabled={isBusy}
            data-testid="torrent-builtin-upnp"
            onchange={(event) => onBuiltinToggle(event, state.setBuiltinUpnp)}
          />
          <span class="flex flex-col gap-0.5">
            <span class="font-medium">{t('settings.torrent.builtin.upnp.label')}</span>
            <span class="text-xs text-(--color-text-muted)">
              {t('settings.torrent.builtin.upnp.description')}
            </span>
          </span>
        </label>

        <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
          {t('settings.torrent.builtin.seedPolicy.label')}
          <select
            class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
            value={state.builtinSeedPolicy}
            disabled={isBusy}
            data-testid="torrent-builtin-seed-policy"
            onchange={onSeedPolicyChange}
          >
            <option value="stop-after-import">
              {t('settings.torrent.builtin.seedPolicy.stopAfterImport')}
            </option>
            <option value="keep-seeding">
              {t('settings.torrent.builtin.seedPolicy.keepSeeding')}
            </option>
            <option value="remove-and-delete-after-import">
              {t('settings.torrent.builtin.seedPolicy.removeAndDeleteAfterImport')}
            </option>
          </select>
          <span class="font-normal text-(--color-text-muted)">
            {t('settings.torrent.builtin.seedPolicy.hint')}
          </span>
        </label>

        {#if state.builtinSeedPolicy === 'keep-seeding'}
          <div class="grid grid-cols-1 gap-3 sm:grid-cols-2" data-testid="torrent-seed-limits">
            <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
              {t('settings.torrent.builtin.seedRatioLimit.label')}
              <input
                type="number"
                min="0"
                max={TORRENT_MAX_SEED_RATIO_LIMIT}
                step="0.1"
                class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
                value={state.seedRatioLimit ?? ''}
                disabled={isBusy}
                data-testid="torrent-builtin-seed-ratio"
                oninput={(event) =>
                  state.setSeedRatioLimit(
                    parseOptionalNumber((event.currentTarget as HTMLInputElement).value),
                  )}
              />
              <span class="font-normal text-(--color-text-muted)">
                {t('settings.torrent.builtin.seedRatioLimit.hint')}
              </span>
            </label>
            <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
              {t('settings.torrent.builtin.seedTimeLimitMinutes.label')}
              <input
                type="number"
                min="0"
                max={TORRENT_MAX_SEED_TIME_LIMIT_MINUTES}
                step="1"
                class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
                value={state.seedTimeLimitMinutes ?? ''}
                disabled={isBusy}
                data-testid="torrent-builtin-seed-time"
                oninput={(event) =>
                  state.setSeedTimeLimitMinutes(
                    parseOptionalNumber((event.currentTarget as HTMLInputElement).value),
                  )}
              />
              <span class="font-normal text-(--color-text-muted)">
                {t('settings.torrent.builtin.seedTimeLimitMinutes.hint')}
              </span>
            </label>
          </div>
        {/if}

        <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
            {t('settings.torrent.builtin.downloadRateCap.label')}
            <input
              type="number"
              min="0"
              max={TORRENT_MAX_BUILTIN_RATE_CAP_KBPS}
              step="1"
              class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
              value={state.builtinDownloadRateCapKbps}
              disabled={isBusy}
              data-testid="torrent-builtin-download-cap"
              oninput={(event) =>
                state.setBuiltinDownloadRateCapKbps(
                  Number((event.currentTarget as HTMLInputElement).value),
                )}
            />
          </label>
          <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
            {t('settings.torrent.builtin.uploadRateCap.label')}
            <input
              type="number"
              min="0"
              max={TORRENT_MAX_BUILTIN_RATE_CAP_KBPS}
              step="1"
              class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
              value={state.builtinUploadRateCapKbps}
              disabled={isBusy}
              data-testid="torrent-builtin-upload-cap"
              oninput={(event) =>
                state.setBuiltinUploadRateCapKbps(
                  Number((event.currentTarget as HTMLInputElement).value),
                )}
            />
          </label>
        </div>
        <p class="m-0 text-xs text-(--color-text-muted)">
          {t('settings.torrent.builtin.rateCap.hint')}
        </p>

        <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
            {t('settings.torrent.builtin.socksProxyUrl.label')}
            <input
              type="text"
              class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) placeholder:text-(--color-text-muted) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
              placeholder={t('settings.torrent.builtin.socksProxyUrl.placeholder')}
              value={state.builtinSocksProxyUrl}
              disabled={isBusy}
              data-testid="torrent-builtin-socks-proxy"
              oninput={(event) =>
                state.setBuiltinSocksProxyUrl((event.currentTarget as HTMLInputElement).value)}
            />
            <span class="font-normal text-(--color-text-muted)">
              {t('settings.torrent.builtin.socksProxyUrl.hint')}
            </span>
          </label>
          <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
            {t('settings.torrent.builtin.bindIp.label')}
            <input
              type="text"
              class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) placeholder:text-(--color-text-muted) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
              placeholder={t('settings.torrent.builtin.bindIp.placeholder')}
              value={state.builtinBindIp}
              disabled={isBusy}
              data-testid="torrent-builtin-bind-ip"
              oninput={(event) =>
                state.setBuiltinBindIp((event.currentTarget as HTMLInputElement).value)}
            />
            <span class="font-normal text-(--color-text-muted)">
              {t('settings.torrent.builtin.bindIp.hint')}
            </span>
          </label>
        </div>

        {#if builtinErrorKey}
          <p role="alert" class="m-0 text-xs text-(--color-danger)">{t(builtinErrorKey)}</p>
        {/if}
      </div>
    {/if}

    {#if state.engine === 'utorrent'}
      <div
        class="flex flex-col gap-3 rounded-lg border border-(--color-border) bg-(--color-surface-subtle) p-3"
        data-testid="torrent-utorrent-section"
      >
        <div class="flex flex-col gap-1">
          <p class="m-0 text-sm font-medium text-(--color-primary)">
            {t('settings.torrent.endpoint.title')}
          </p>
          <p class="m-0 text-xs text-(--color-text-muted)">
            {t('settings.torrent.endpoint.description')}
          </p>
        </div>
        <div class="grid grid-cols-1 gap-3 sm:grid-cols-4">
          <label class="flex flex-col gap-1 text-xs font-medium text-(--color-secondary)">
            {t('settings.torrent.endpoint.scheme')}
            <select
              class="w-full rounded-lg border border-(--color-border) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent)"
              value={state.scheme}
              disabled={isBusy}
              data-testid="torrent-endpoint-scheme"
              onchange={onSchemeChange}
            >
              <option value="http">http</option>
              <option value="https">https</option>
            </select>
          </label>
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
        {#if state.allowLan && state.scheme === 'http'}
          <p
            role="alert"
            data-testid="torrent-allow-lan-http-warning"
            class="m-0 rounded-md border border-(--color-warning)/50 bg-(--color-warning)/10 px-2.5 py-1.5 text-xs text-(--color-warning)"
          >
            {t('settings.torrent.allowLan.httpWarning')}
          </p>
        {/if}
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
              oninput={(event) =>
                state.setUsername((event.currentTarget as HTMLInputElement).value)}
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
              oninput={(event) =>
                state.setPassword((event.currentTarget as HTMLInputElement).value)}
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
    {/if}

    <div class="flex flex-wrap items-center gap-2">
      <Button
        variant="secondary"
        size="sm"
        disabled={isBusy || endpointErrorKey !== null || builtinErrorKey !== null}
        onclick={() => void state.handleSaveSettings()}
      >
        {t('settings.torrent.save')}
      </Button>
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
