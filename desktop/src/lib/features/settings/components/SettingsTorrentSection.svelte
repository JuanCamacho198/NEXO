<script lang="ts">
  import SwitchTrack from '$lib/shared/ui/forms/SwitchTrack.svelte';
  import Panel from '$lib/shared/ui/layout/Panel.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import { playUiSound } from '$lib/shared/audio/uiSounds';
  import { panelClass } from '$lib/shared/ui/emberStyles';
  import Download from 'lucide-svelte/icons/download';
  import FolderOpen from 'lucide-svelte/icons/folder-open';
  import KeyRound from 'lucide-svelte/icons/key-round';
  import Server from 'lucide-svelte/icons/server';
  import Settings2 from 'lucide-svelte/icons/settings-2';
  import ShieldAlert from 'lucide-svelte/icons/shield-alert';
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

  const fieldClass =
    'w-full rounded-(--radius-md) border border-(--color-edge) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) placeholder:text-(--color-text-muted) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) disabled:opacity-60';

  async function onMasterChange(event: Event): Promise<void> {
    const input = event.currentTarget as HTMLInputElement;
    const requested = input.checked;
    await state.handleToggleEnabled(requested);
    input.checked = state.enabled;
    playUiSound(state.enabled ? 'tap' : 'toggleOff');
  }

  async function onAllowLanChange(event: Event): Promise<void> {
    const input = event.currentTarget as HTMLInputElement;
    const requested = input.checked;
    await state.handleToggleAllowLan(requested);
    input.checked = state.allowLan;
    playUiSound(state.allowLan ? 'tap' : 'toggleOff');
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
  <div class="flex w-full flex-col gap-4">
    <!-- Hero Activation Card -->
    <article class="{panelClass} overflow-hidden">
      <div class="flex flex-wrap items-center justify-between gap-4 p-5">
        <div class="flex min-w-0 flex-1 items-start gap-3.5">
          <div
            class="flex size-10 shrink-0 items-center justify-center rounded-(--radius-md) transition-colors {state.enabled
              ? 'bg-(--color-brand-soft) text-(--color-brand-text)'
              : 'bg-(--color-surface-subtle) text-(--color-secondary)'}"
            aria-hidden="true"
          >
            <Download size={18} strokeWidth={1.8} />
          </div>
          <div class="min-w-0 flex-1">
            <div class="flex flex-wrap items-center gap-2">
              <p
                id="settings-torrent-master-label"
                class="m-0 text-sm font-semibold text-(--color-primary)"
              >
                {t('settings.torrent.master.label')}
              </p>
              <span
                class="inline-flex items-center gap-1.5 rounded-full border border-(--color-edge) bg-(--color-surface-subtle) px-2.5 py-0.5 text-[11px] font-medium text-(--color-secondary)"
                data-testid="torrent-status-pill"
              >
                <span
                  class="size-1.5 shrink-0 rounded-full {state.enabled
                    ? 'bg-(--color-success)'
                    : 'bg-(--color-text-muted)/50'}"
                  aria-hidden="true"
                ></span>
                {state.enabled
                  ? state.engine === 'builtin'
                    ? t('settings.torrent.engine.builtin')
                    : t('settings.torrent.engine.utorrent')
                  : t('settings.torrent.title')}
              </span>
            </div>
            <p
              id="settings-torrent-master-description"
              class="m-0 mt-1 text-xs leading-relaxed text-(--color-text-muted)"
            >
              {t('settings.torrent.master.description')}
            </p>
          </div>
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
            class="rounded-full peer-focus-visible:ring-2 peer-focus-visible:ring-(--color-brand) peer-disabled:cursor-not-allowed peer-disabled:opacity-60"
          >
            <SwitchTrack checked={state.enabled} />
          </span>
        </label>
      </div>

      <!-- Compact Legal Notice & Acknowledgement -->
      <div
        class="flex flex-col gap-2.5 border-t border-(--color-edge) bg-(--color-surface-subtle) px-5 py-3.5"
      >
        <div class="flex items-start gap-2">
          <ShieldAlert
            size={14}
            strokeWidth={1.8}
            class="mt-0.5 shrink-0 text-(--color-warning)"
            aria-hidden="true"
          />
          <p
            id="settings-torrent-warning"
            class="m-0 text-xs leading-relaxed text-(--color-warning)"
          >
            {t('settings.torrent.warning')}
          </p>
        </div>

        <label
          class="flex cursor-pointer items-start gap-2.5 rounded-(--radius-md) border px-3 py-2.5 text-sm text-(--color-primary) transition-colors {state.consentAcknowledged
            ? 'border-(--color-edge) bg-(--color-home-card)'
            : 'border-(--color-warning)/40 bg-(--color-warning)/5'}"
        >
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
          <span class="flex min-w-0 flex-1 flex-col gap-0.5">
            <span class="text-xs font-medium text-(--color-primary)">
              {t('settings.torrent.consentAck.label')}
            </span>
            <span class="text-xs text-(--color-text-muted)">
              {t('settings.torrent.consentAck.description')}
            </span>
          </span>
        </label>

        {#if !state.enabled && state.lastErrorKey}
          <p role="alert" class="m-0 text-xs text-(--color-danger)" data-testid="torrent-error">
            {t(state.lastErrorKey)}
          </p>
        {/if}
      </div>
    </article>

    <!-- Progressive Disclosure: Engine & Configuration only when enabled -->
    {#if state.enabled}
      <!-- Engine Selector Bar -->
      <div
        class="{panelClass} flex flex-col gap-3 p-4 sm:flex-row sm:items-center sm:justify-between sm:px-5"
      >
        <div class="flex min-w-0 items-start gap-3">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-surface-subtle) text-(--color-secondary)"
            aria-hidden="true"
          >
            <Server size={16} strokeWidth={1.8} />
          </div>
          <div class="min-w-0">
            <label
              for="settings-torrent-engine-select"
              class="block text-sm font-semibold text-(--color-primary)"
            >
              {t('settings.torrent.engine.label')}
            </label>
            <p
              class="m-0 mt-0.5 text-xs text-(--color-text-muted)"
              data-testid="torrent-engine-description"
            >
              {state.engine === 'builtin'
                ? t('settings.torrent.engine.builtinDescription')
                : t('settings.torrent.engine.utorrentDescription')}
            </p>
          </div>
        </div>

        <select
          id="settings-torrent-engine-select"
          class="{fieldClass} sm:w-64 sm:shrink-0"
          value={state.engine}
          disabled={isBusy}
          data-testid="torrent-engine-select"
          onchange={onEngineChange}
        >
          <option value="builtin">{t('settings.torrent.engine.builtin')}</option>
          <option value="utorrent">{t('settings.torrent.engine.utorrent')}</option>
        </select>
      </div>

      <!-- Built-in Engine Configuration (2-column responsive grid) -->
      {#if state.engine === 'builtin'}
        <div class="grid grid-cols-1 gap-4 md:grid-cols-2" data-testid="torrent-builtin-section">
          <!-- Column 1: Storage & Peer Discovery -->
          <div class="{panelClass} flex flex-col gap-4 p-5">
            <div class="flex items-start gap-3">
              <div
                class="flex size-8 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-surface-subtle) text-(--color-secondary)"
                aria-hidden="true"
              >
                <FolderOpen size={15} strokeWidth={1.8} />
              </div>
              <div class="min-w-0">
                <p class="m-0 text-sm font-semibold text-(--color-primary)">
                  {t('settings.torrent.builtin.title')}
                </p>
                <p class="m-0 mt-0.5 text-xs leading-relaxed text-(--color-text-muted)">
                  {t('settings.torrent.builtin.description')}
                </p>
              </div>
            </div>

            <div
              class="flex flex-col gap-1.5 rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) px-3 py-2.5"
            >
              <p
                class="m-0 truncate font-mono text-[11px] text-(--color-secondary)"
                title={state.builtinDefaultDownloadDir || undefined}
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

            <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
              {t('settings.torrent.builtin.downloadDir.label')}
              <div class="flex items-center gap-2">
                <input
                  type="text"
                  class="{fieldClass} min-w-0 flex-1"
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

            <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
              {t('settings.torrent.builtin.listenPort.label')}
              <input
                type="number"
                min="0"
                max="65535"
                step="1"
                class={fieldClass}
                value={state.builtinListenPort}
                disabled={isBusy}
                data-testid="torrent-builtin-listen-port"
                oninput={(event) =>
                  state.setBuiltinListenPort(
                    Number((event.currentTarget as HTMLInputElement).value),
                  )}
              />
              <span class="font-normal text-(--color-text-muted)">
                {t('settings.torrent.builtin.listenPort.hint')}
              </span>
            </label>

            <div class="flex flex-col gap-2.5 border-t border-(--color-edge) pt-3">
              <label class="flex cursor-pointer items-start gap-2.5 text-sm text-(--color-primary)">
                <input
                  type="checkbox"
                  class="mt-0.5 h-4 w-4 shrink-0 accent-(--color-accent)"
                  checked={state.builtinDht}
                  disabled={isBusy}
                  data-testid="torrent-builtin-dht"
                  onchange={(event) => onBuiltinToggle(event, state.setBuiltinDht)}
                />
                <span class="flex flex-col gap-0.5">
                  <span class="text-xs font-medium">{t('settings.torrent.builtin.dht.label')}</span>
                  <span class="text-xs text-(--color-text-muted)">
                    {t('settings.torrent.builtin.dht.description')}
                  </span>
                </span>
              </label>

              <label class="flex cursor-pointer items-start gap-2.5 text-sm text-(--color-primary)">
                <input
                  type="checkbox"
                  class="mt-0.5 h-4 w-4 shrink-0 accent-(--color-accent)"
                  checked={state.builtinLsd}
                  disabled={isBusy}
                  data-testid="torrent-builtin-lsd"
                  onchange={(event) => onBuiltinToggle(event, state.setBuiltinLsd)}
                />
                <span class="flex flex-col gap-0.5">
                  <span class="text-xs font-medium">{t('settings.torrent.builtin.lsd.label')}</span>
                  <span class="text-xs text-(--color-text-muted)">
                    {t('settings.torrent.builtin.lsd.description')}
                  </span>
                </span>
              </label>

              <label class="flex cursor-pointer items-start gap-2.5 text-sm text-(--color-primary)">
                <input
                  type="checkbox"
                  class="mt-0.5 h-4 w-4 shrink-0 accent-(--color-accent)"
                  checked={state.builtinUpnp}
                  disabled={isBusy}
                  data-testid="torrent-builtin-upnp"
                  onchange={(event) => onBuiltinToggle(event, state.setBuiltinUpnp)}
                />
                <span class="flex flex-col gap-0.5">
                  <span class="text-xs font-medium">
                    {t('settings.torrent.builtin.upnp.label')}
                  </span>
                  <span class="text-xs text-(--color-text-muted)">
                    {t('settings.torrent.builtin.upnp.description')}
                  </span>
                </span>
              </label>
            </div>
          </div>

          <!-- Column 2: Seeding, Rate Limits & Privacy -->
          <div class="{panelClass} flex flex-col gap-4 p-5">
            <div class="flex items-start gap-3">
              <div
                class="flex size-8 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-surface-subtle) text-(--color-secondary)"
                aria-hidden="true"
              >
                <Settings2 size={15} strokeWidth={1.8} />
              </div>
              <div class="min-w-0">
                <p class="m-0 text-sm font-semibold text-(--color-primary)">
                  {t('settings.torrent.builtin.seedPolicy.label')}
                </p>
                <p class="m-0 mt-0.5 text-xs leading-relaxed text-(--color-text-muted)">
                  {t('settings.torrent.builtin.seedPolicy.hint')}
                </p>
              </div>
            </div>

            <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
              {t('settings.torrent.builtin.seedPolicy.label')}
              <select
                class={fieldClass}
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
            </label>

            {#if state.builtinSeedPolicy === 'keep-seeding'}
              <div class="grid grid-cols-1 gap-3 sm:grid-cols-2" data-testid="torrent-seed-limits">
                <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
                  {t('settings.torrent.builtin.seedRatioLimit.label')}
                  <input
                    type="number"
                    min="0"
                    max={TORRENT_MAX_SEED_RATIO_LIMIT}
                    step="0.1"
                    class={fieldClass}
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
                <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
                  {t('settings.torrent.builtin.seedTimeLimitMinutes.label')}
                  <input
                    type="number"
                    min="0"
                    max={TORRENT_MAX_SEED_TIME_LIMIT_MINUTES}
                    step="1"
                    class={fieldClass}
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

            <div class="flex flex-col gap-2 border-t border-(--color-edge) pt-3">
              <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
                  {t('settings.torrent.builtin.downloadRateCap.label')}
                  <input
                    type="number"
                    min="0"
                    max={TORRENT_MAX_BUILTIN_RATE_CAP_KBPS}
                    step="1"
                    class={fieldClass}
                    value={state.builtinDownloadRateCapKbps}
                    disabled={isBusy}
                    data-testid="torrent-builtin-download-cap"
                    oninput={(event) =>
                      state.setBuiltinDownloadRateCapKbps(
                        Number((event.currentTarget as HTMLInputElement).value),
                      )}
                  />
                </label>
                <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
                  {t('settings.torrent.builtin.uploadRateCap.label')}
                  <input
                    type="number"
                    min="0"
                    max={TORRENT_MAX_BUILTIN_RATE_CAP_KBPS}
                    step="1"
                    class={fieldClass}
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
            </div>

            <div class="grid grid-cols-1 gap-3 border-t border-(--color-edge) pt-3 sm:grid-cols-2">
              <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
                {t('settings.torrent.builtin.socksProxyUrl.label')}
                <input
                  type="text"
                  class={fieldClass}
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
              <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
                {t('settings.torrent.builtin.bindIp.label')}
                <input
                  type="text"
                  class={fieldClass}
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
        </div>
      {/if}

      <!-- uTorrent Engine Configuration (2-column responsive grid) -->
      {#if state.engine === 'utorrent'}
        <div class="grid grid-cols-1 gap-4 md:grid-cols-2" data-testid="torrent-utorrent-section">
          <!-- Column 1: Endpoint & LAN Access -->
          <div class="{panelClass} flex flex-col gap-4 p-5">
            <div class="flex items-start gap-3">
              <div
                class="flex size-8 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-surface-subtle) text-(--color-secondary)"
                aria-hidden="true"
              >
                <Server size={15} strokeWidth={1.8} />
              </div>
              <div class="min-w-0">
                <p class="m-0 text-sm font-semibold text-(--color-primary)">
                  {t('settings.torrent.endpoint.title')}
                </p>
                <p class="m-0 mt-0.5 text-xs leading-relaxed text-(--color-text-muted)">
                  {t('settings.torrent.endpoint.description')}
                </p>
              </div>
            </div>

            <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
                {t('settings.torrent.endpoint.scheme')}
                <select
                  class={fieldClass}
                  value={state.scheme}
                  disabled={isBusy}
                  data-testid="torrent-endpoint-scheme"
                  onchange={onSchemeChange}
                >
                  <option value="http">http</option>
                  <option value="https">https</option>
                </select>
              </label>
              <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
                {t('settings.torrent.endpoint.port')}
                <input
                  type="number"
                  min="1"
                  max="65535"
                  class={fieldClass}
                  value={state.endpointPort}
                  disabled={isBusy}
                  data-testid="torrent-endpoint-port"
                  oninput={(event) =>
                    state.setEndpointPort(Number((event.currentTarget as HTMLInputElement).value))}
                />
              </label>
              <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
                {t('settings.torrent.endpoint.host')}
                <input
                  type="text"
                  class={fieldClass}
                  placeholder={t('settings.torrent.endpoint.hostPlaceholder')}
                  value={state.endpointHost}
                  disabled={isBusy}
                  data-testid="torrent-endpoint-host"
                  oninput={(event) =>
                    state.setEndpointHost((event.currentTarget as HTMLInputElement).value)}
                />
              </label>
              <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
                {t('settings.torrent.endpoint.basePath')}
                <input
                  type="text"
                  class={fieldClass}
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
              <p
                class="m-0 truncate rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) px-3 py-2 font-mono text-[11px] text-(--color-secondary)"
                title={state.endpointPreview}
              >
                {t('settings.torrent.endpoint.current', { endpoint: state.endpointPreview })}
              </p>
            {/if}

            <div class="flex flex-col gap-2 border-t border-(--color-edge) pt-3.5">
              <div class="flex items-start justify-between gap-4">
                <div class="flex flex-col gap-0.5">
                  <p
                    id="settings-torrent-allow-lan-label"
                    class="m-0 text-xs font-semibold text-(--color-primary)"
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
                    class="rounded-full peer-focus-visible:ring-2 peer-focus-visible:ring-(--color-brand) peer-disabled:cursor-not-allowed peer-disabled:opacity-60"
                  >
                    <SwitchTrack checked={state.allowLan} />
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
                  class="m-0 rounded-(--radius-md) border border-(--color-warning)/50 bg-(--color-warning)/10 px-2.5 py-1.5 text-xs text-(--color-warning)"
                >
                  {t('settings.torrent.allowLan.httpWarning')}
                </p>
              {/if}
            </div>
          </div>

          <!-- Column 2: Credentials -->
          <div class="{panelClass} flex flex-col justify-between gap-4 p-5">
            <div class="flex flex-col gap-4">
              <div class="flex items-start gap-3">
                <div
                  class="flex size-8 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-surface-subtle) text-(--color-secondary)"
                  aria-hidden="true"
                >
                  <KeyRound size={15} strokeWidth={1.8} />
                </div>
                <div class="min-w-0">
                  <p class="m-0 text-sm font-semibold text-(--color-primary)">
                    {t('settings.torrent.credentials.title')}
                  </p>
                  <p class="m-0 mt-0.5 text-xs leading-relaxed text-(--color-text-muted)">
                    {t('settings.torrent.credentials.description')}
                  </p>
                </div>
              </div>

              <div class="flex flex-col gap-3">
                <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
                  {t('settings.torrent.credentials.username')}
                  <input
                    type="text"
                    autocomplete="off"
                    class={fieldClass}
                    value={state.username}
                    disabled={isBusy}
                    data-testid="torrent-username"
                    oninput={(event) =>
                      state.setUsername((event.currentTarget as HTMLInputElement).value)}
                  />
                </label>
                <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
                  {t('settings.torrent.credentials.password')}
                  <input
                    type="password"
                    autocomplete="new-password"
                    class={fieldClass}
                    placeholder={t('settings.torrent.credentials.passwordPlaceholder')}
                    value={state.password}
                    disabled={isBusy}
                    data-testid="torrent-password"
                    oninput={(event) =>
                      state.setPassword((event.currentTarget as HTMLInputElement).value)}
                  />
                </label>
              </div>
            </div>

            <div class="flex flex-col gap-3 border-t border-(--color-edge) pt-3.5">
              <p
                class="m-0 text-xs text-(--color-text-muted)"
                data-testid="torrent-credentials-status"
              >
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
          </div>
        </div>
      {/if}

      <!-- Unified Action Bar -->
      <div
        class="flex flex-wrap items-center justify-between gap-3 rounded-(--radius-lg) border border-(--color-edge) bg-(--color-surface-subtle) px-5 py-3.5"
      >
        <div class="flex flex-wrap items-center gap-2">
          <Button
            variant="accent"
            size="sm"
            disabled={isBusy || endpointErrorKey !== null || builtinErrorKey !== null}
            onclick={() => void state.handleSaveSettings()}
          >
            {t('settings.torrent.save')}
          </Button>
          <Button
            variant="secondary"
            size="sm"
            disabled={isBusy}
            onclick={() => void state.handleTestConnection()}
          >
            {state.isTesting
              ? t('settings.torrent.test.testing')
              : t('settings.torrent.test.button')}
          </Button>
        </div>

        <div class="flex flex-wrap items-center gap-3">
          {#if state.lastErrorKey}
            <p role="alert" class="m-0 text-xs text-(--color-danger)" data-testid="torrent-error">
              {t(state.lastErrorKey)}
            </p>
          {/if}

          {#if state.testResult && testResultKey}
            <p
              role="status"
              aria-live="polite"
              data-testid="torrent-test-result"
              data-status={state.testResult.status}
              class="m-0 text-xs font-medium {state.testResult.status === 'ok'
                ? 'text-(--color-success)'
                : 'text-(--color-danger)'}"
              title={state.testResult.detail ?? undefined}
            >
              {t(testResultKey)}
            </p>
          {/if}
        </div>
      </div>
    {/if}
  </div>
</Panel>
