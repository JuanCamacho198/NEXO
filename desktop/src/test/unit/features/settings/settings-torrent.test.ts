/**
 * Settings → Torrent UI state and component behavior (T9).
 *
 * Covers defaults off, consent acknowledgement gating the master switch,
 * endpoint validation, write-only credential fields, typed test-connection
 * results, and the composition wiring in SettingsPanel / liveComposite.
 */
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import { readFileSync } from 'node:fs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import { invoke } from '@tauri-apps/api/core';
import SettingsTorrentSection from '$lib/features/settings/components/SettingsTorrentSection.svelte';
import {
  builtinValidationMessageKey,
  createSettingsTorrentState,
  endpointValidationMessageKey,
  torrentConnectionMessageKey,
} from '$lib/features/settings/useSettingsTorrent.svelte';
import {
  DEFAULT_TORRENT_SETTINGS,
  normalizeTorrentSettings,
  resetTorrentMasterSwitchForTests,
  type TorrentConnectionResult,
  type TorrentCredentialsInput,
  type TorrentCredentialsStatus,
  type TorrentSettings,
  type TorrentSettingsInput,
} from '$lib/shared/services/addons/torrentSettings';
import { resetTorrentTransfersForTests } from '$lib/shared/services/addons/torrentTransfers';
import type { MessageKey } from '$lib/shared/i18n';

const here = dirname(fileURLToPath(import.meta.url));
const readSource = (rel: string): string => readFileSync(resolve(here, rel), 'utf8');
const t = (key: MessageKey): string => key;

function echoSettings(
  input: TorrentSettingsInput,
  flags: Pick<TorrentSettings, 'hasStoredUsername' | 'hasStoredPassword'> = {
    hasStoredUsername: false,
    hasStoredPassword: false,
  },
): TorrentSettings {
  return normalizeTorrentSettings({ ...input, ...flags });
}

function hooked(overrides: Partial<Parameters<typeof createSettingsTorrentState>[0]> = {}) {
  const get = vi.fn(async () => ({ ...DEFAULT_TORRENT_SETTINGS }));
  const save = vi.fn(async (input: TorrentSettingsInput) => echoSettings(input));
  const saveCredentials = vi.fn(
    async (_input: TorrentCredentialsInput): Promise<TorrentCredentialsStatus> => ({
      hasStoredUsername: true,
      hasStoredPassword: true,
    }),
  );
  const clearCredentials = vi.fn(async (): Promise<TorrentCredentialsStatus> => ({
    hasStoredUsername: false,
    hasStoredPassword: false,
  }));
  const testConnection = vi.fn(async (): Promise<TorrentConnectionResult> => ({
    status: 'ok',
    detail: null,
  }));
  const pushToast = vi.fn();
  const state = createSettingsTorrentState({
    get,
    save,
    saveCredentials,
    clearCredentials,
    testConnection,
    pushToast,
    t,
    ...overrides,
  });
  return { state, get, save, saveCredentials, clearCredentials, testConnection, pushToast };
}

afterEach(() => {
  resetTorrentMasterSwitchForTests();
  resetTorrentTransfersForTests();
  vi.mocked(invoke).mockReset();
});

describe('settings torrent state', () => {
  it('refresh defaults to off, loopback endpoint and empty write-only fields', async () => {
    const { state } = hooked();
    await state.refresh();
    expect(state.enabled).toBe(false);
    expect(state.consentAcknowledged).toBe(false);
    expect(state.allowLan).toBe(false);
    expect(state.endpointHost).toBe('127.0.0.1');
    expect(state.endpointPort).toBe(8080);
    expect(state.endpointBasePath).toBe('/gui/');
    expect(state.endpointPreview).toBe('http://127.0.0.1:8080/gui/');
    expect(state.username).toBe('');
    expect(state.password).toBe('');
    expect(state.hasStoredUsername).toBe(false);
    expect(state.hasStoredPassword).toBe(false);
    expect(state.credentialsStatus).toBe('none');
    expect(state.engine).toBe('builtin');
    expect(state.builtinDownloadDir).toBe('');
    expect(state.builtinDefaultDownloadDir).toBe('');
    expect(state.builtinListenPort).toBe(0);
    expect(state.builtinDht).toBe(true);
    expect(state.builtinLsd).toBe(false);
    expect(state.builtinUpnp).toBe(false);
    expect(state.builtinSeedPolicy).toBe('stop-after-import');
    expect(state.builtinDownloadRateCapBps).toBe(0);
    expect(state.builtinUploadRateCapBps).toBe(0);
    expect(state.builtinValidationError).toBeNull();
  });

  it('engine switch keeps the master switch/consent untouched and persists the chosen engine', async () => {
    const { state, save } = hooked();
    await state.refresh();
    await state.handleToggleConsentAcknowledged(true);
    state.setEngine('utorrent');
    expect(state.engine).toBe('utorrent');
    expect(state.consentAcknowledged).toBe(true);
    expect(state.enabled).toBe(false);
    await state.handleSaveSettings();
    expect(save).toHaveBeenLastCalledWith(
      expect.objectContaining({
        engine: 'utorrent',
        builtinDht: true,
        builtinSeedPolicy: 'stop-after-import',
        builtinListenPort: 0,
      }),
    );
    state.setEngine('builtin');
    expect(state.engine).toBe('builtin');
  });

  it('builtin settings validation blocks saving invalid values and reports the key', async () => {
    const { state, save, pushToast } = hooked();
    await state.refresh();
    state.setBuiltinDownloadDir('relative/folder');
    expect(state.builtinValidationError).toBe('dirInvalid');
    expect(builtinValidationMessageKey('dirInvalid')).toBe(
      'settings.torrent.builtin.errors.dirInvalid',
    );
    await state.handleSaveSettings();
    expect(save).not.toHaveBeenCalled();
    expect(state.lastErrorKey).toBe('settings.torrent.builtin.errors.dirInvalid');
    expect(pushToast).toHaveBeenCalledWith('error', 'settings.torrent.builtin.errors.dirInvalid');

    state.setBuiltinDownloadDir('');
    state.setBuiltinListenPort(70000);
    expect(state.builtinValidationError).toBe('portInvalid');
    state.setBuiltinListenPort(0);
    state.setBuiltinUploadRateCapBps(1000000001);
    expect(state.builtinValidationError).toBe('rateCapInvalid');
    state.setBuiltinUploadRateCapBps(0);
    expect(state.builtinValidationError).toBeNull();
    await state.handleSaveSettings();
    expect(save).toHaveBeenCalledTimes(1);
  });

  it('builtin test connection skips credentials and uses the builtin ok message', async () => {
    const testConnection = vi.fn(async (): Promise<TorrentConnectionResult> => ({
      status: 'ok',
      detail: null,
    }));
    const { state, save, saveCredentials } = hooked({ testConnection });
    await state.refresh();
    state.setBuiltinDownloadDir('C:\\Torrents');
    state.setBuiltinListenPort(51413);
    state.setBuiltinDht(false);
    state.setBuiltinSeedPolicy('keep-seeding');
    state.setUsername('admin');
    state.setPassword('secret');
    await state.handleTestConnection();
    expect(save).toHaveBeenLastCalledWith(
      expect.objectContaining({
        engine: 'builtin',
        builtinDownloadDir: 'C:\\Torrents',
        builtinListenPort: 51413,
        builtinDht: false,
        builtinSeedPolicy: 'keep-seeding',
      }),
    );
    expect(saveCredentials).not.toHaveBeenCalled();
    expect(testConnection).toHaveBeenCalledTimes(1);
    expect(state.testResult).toEqual({ status: 'ok', detail: null });
    expect(torrentConnectionMessageKey('ok', 'builtin')).toBe('settings.torrent.test.okBuiltin');
    expect(torrentConnectionMessageKey('ok')).toBe('settings.torrent.test.ok');
    expect(torrentConnectionMessageKey('timeout', 'builtin')).toBe('settings.torrent.test.timeout');
  });

  it('master switch stays off until the legal acknowledgement is confirmed', async () => {
    const { state, save, pushToast } = hooked();
    await state.refresh();
    await state.handleToggleEnabled(true);
    expect(save).not.toHaveBeenCalled();
    expect(state.enabled).toBe(false);
    expect(state.lastErrorKey).toBe('settings.torrent.ackRequired');
    expect(pushToast).toHaveBeenCalledWith('error', 'settings.torrent.ackRequired');
  });

  it('acknowledging then enabling persists both flags; disabling saves off', async () => {
    const { state, save } = hooked();
    await state.refresh();
    await state.handleToggleConsentAcknowledged(true);
    expect(save).toHaveBeenLastCalledWith(
      expect.objectContaining({ enabled: false, consentAcknowledged: true }),
    );
    expect(state.consentAcknowledged).toBe(true);
    await state.handleToggleEnabled(true);
    expect(save).toHaveBeenLastCalledWith(
      expect.objectContaining({ enabled: true, consentAcknowledged: true }),
    );
    expect(state.enabled).toBe(true);
    await state.handleToggleEnabled(false);
    expect(save).toHaveBeenLastCalledWith(
      expect.objectContaining({ enabled: false, consentAcknowledged: true }),
    );
    expect(state.enabled).toBe(false);
  });

  it('turning the master switch off falls back to the last saved endpoint when fields are invalid', async () => {
    const { state, save } = hooked({
      get: vi.fn(async () => ({
        ...DEFAULT_TORRENT_SETTINGS,
        enabled: true,
        consentAcknowledged: true,
      })),
    });
    await state.refresh();
    state.setEndpointHost('127.0.0.1/evil');
    expect(state.endpointValidationError).toBe('hostInvalid');
    await state.handleToggleEnabled(false);
    expect(save).toHaveBeenCalledWith(
      expect.objectContaining({ enabled: false, endpointHost: '127.0.0.1' }),
    );
    expect(state.enabled).toBe(false);
  });

  it('unchecking the acknowledgement also turns the master switch off', async () => {
    const { state, save } = hooked({
      get: vi.fn(async () => ({
        ...DEFAULT_TORRENT_SETTINGS,
        enabled: true,
        consentAcknowledged: true,
      })),
    });
    await state.refresh();
    await state.handleToggleConsentAcknowledged(false);
    expect(save).toHaveBeenLastCalledWith(
      expect.objectContaining({ enabled: false, consentAcknowledged: false }),
    );
    expect(state.enabled).toBe(false);
    expect(state.consentAcknowledged).toBe(false);
  });

  it('LAN opt-in persists on toggle (off by default)', async () => {
    const { state, save } = hooked();
    await state.refresh();
    await state.handleToggleAllowLan(true);
    expect(save).toHaveBeenLastCalledWith(expect.objectContaining({ allowLan: true }));
    expect(state.allowLan).toBe(true);
  });

  it('endpoint validation blocks saving invalid fields and reports the key', async () => {
    const { state, save, pushToast } = hooked();
    await state.refresh();
    state.setEndpointHost('127.0.0.1/evil');
    expect(state.endpointValidationError).toBe('hostInvalid');
    expect(endpointValidationMessageKey('hostInvalid')).toBe(
      'settings.torrent.endpoint.errors.hostInvalid',
    );
    await state.handleSaveSettings();
    expect(save).not.toHaveBeenCalled();
    expect(state.lastErrorKey).toBe('settings.torrent.endpoint.errors.hostInvalid');
    expect(pushToast).toHaveBeenCalledWith('error', 'settings.torrent.endpoint.errors.hostInvalid');

    state.setEndpointHost('127.0.0.1');
    state.setEndpointPort(0);
    expect(state.endpointValidationError).toBe('portInvalid');
    state.setEndpointPort(8080);
    expect(state.endpointValidationError).toBeNull();
    await state.handleSaveSettings();
    expect(save).toHaveBeenCalledTimes(1);
  });

  it('credential save is write-only, allows a blank password, and clears inputs', async () => {
    const { state, saveCredentials, pushToast } = hooked();
    await state.refresh();
    await state.handleSaveCredentials();
    expect(saveCredentials).not.toHaveBeenCalled();
    expect(state.lastErrorKey).toBe('settings.torrent.credentials.usernameRequired');
    expect(pushToast).toHaveBeenCalledWith(
      'error',
      'settings.torrent.credentials.usernameRequired',
    );

    state.setUsername('admin');
    state.setPassword('secret');
    await state.handleSaveCredentials();
    expect(saveCredentials).toHaveBeenLastCalledWith({ username: 'admin', password: 'secret' });
    expect(state.hasStoredUsername).toBe(true);
    expect(state.hasStoredPassword).toBe(true);
    expect(state.credentialsStatus).toBe('stored');
    expect(state.username).toBe('');
    expect(state.password).toBe('');

    state.setUsername('guest');
    await state.handleSaveCredentials();
    expect(saveCredentials).toHaveBeenLastCalledWith({ username: 'guest', password: '' });
  });

  it('clear credentials resets stored flags and fields', async () => {
    const { state, clearCredentials } = hooked({
      get: vi.fn(async () => ({
        ...DEFAULT_TORRENT_SETTINGS,
        hasStoredUsername: true,
        hasStoredPassword: true,
      })),
    });
    await state.refresh();
    state.setUsername('admin');
    state.setPassword('secret');
    await state.handleClearCredentials();
    expect(clearCredentials).toHaveBeenCalledTimes(1);
    expect(state.hasStoredUsername).toBe(false);
    expect(state.hasStoredPassword).toBe(false);
    expect(state.credentialsStatus).toBe('none');
    expect(state.username).toBe('');
    expect(state.password).toBe('');
  });

  it('test connection refuses invalid endpoints without calling the backend', async () => {
    const { state, testConnection, pushToast } = hooked();
    await state.refresh();
    state.setEndpointHost('http://127.0.0.1');
    await state.handleTestConnection();
    expect(testConnection).not.toHaveBeenCalled();
    expect(state.lastErrorKey).toBe('settings.torrent.endpoint.errors.hostInvalid');
    expect(pushToast).toHaveBeenCalled();
    expect(state.testResult).toBeNull();
  });

  it('test connection saves pending settings and credentials first, then stores typed result', async () => {
    const order: string[] = [];
    const { state } = hooked({
      save: vi.fn(async (input: TorrentSettingsInput) => {
        order.push('save');
        return echoSettings(input);
      }),
      saveCredentials: vi.fn(async (input: TorrentCredentialsInput) => {
        order.push(`saveCredentials:${input.username}:${input.password}`);
        return { hasStoredUsername: true, hasStoredPassword: true };
      }),
      testConnection: vi.fn(async (): Promise<TorrentConnectionResult> => {
        order.push('test');
        return { status: 'timeout', detail: 'timed out' };
      }),
    });
    await state.refresh();
    state.setEngine('utorrent');
    state.setEndpointHost('localhost');
    state.setUsername('admin');
    state.setPassword('secret');
    await state.handleTestConnection();
    expect(order).toEqual(['save', 'saveCredentials:admin:secret', 'test']);
    expect(state.testResult).toEqual({ status: 'timeout', detail: 'timed out' });
    expect(torrentConnectionMessageKey('timeout')).toBe('settings.torrent.test.timeout');
    expect(state.username).toBe('');
    expect(state.password).toBe('');
  });

  it('test connection stores typed missing-credentials failures from the backend', async () => {
    const { state } = hooked({
      get: vi.fn(async () => ({
        ...DEFAULT_TORRENT_SETTINGS,
        hasStoredUsername: true,
        hasStoredPassword: true,
      })),
      testConnection: vi.fn(async (): Promise<TorrentConnectionResult> => ({
        status: 'missingCredentials',
        detail: 'none',
      })),
    });
    await state.refresh();
    await state.handleTestConnection();
    expect(state.testResult?.status).toBe('missingCredentials');
    expect(torrentConnectionMessageKey('missingCredentials')).toBe(
      'settings.torrent.test.missingCredentials',
    );
  });
});

describe('SettingsTorrentSection component', () => {
  function installBackend(
    testResult: TorrentConnectionResult = { status: 'connectionRefused', detail: 'refused' },
    initial: Partial<TorrentSettings> = {},
  ): { current: TorrentSettings; calls: string[] } {
    const backend = {
      current: { ...DEFAULT_TORRENT_SETTINGS, ...initial } as TorrentSettings,
      calls: [] as string[],
    };
    vi.mocked(invoke).mockImplementation(async (cmd: string, args?: unknown) => {
      backend.calls.push(cmd);
      switch (cmd) {
        case 'getTorrentSettings':
          return backend.current;
        case 'saveTorrentSettings': {
          const input = (args as { input: TorrentSettingsInput }).input;
          backend.current = echoSettings(input, {
            hasStoredUsername: backend.current.hasStoredUsername,
            hasStoredPassword: backend.current.hasStoredPassword,
          });
          return backend.current;
        }
        case 'saveTorrentCredentials':
          backend.current = {
            ...backend.current,
            hasStoredUsername: true,
            hasStoredPassword: true,
          };
          return { hasStoredUsername: true, hasStoredPassword: true };
        case 'clearTorrentCredentials':
          backend.current = {
            ...backend.current,
            hasStoredUsername: false,
            hasStoredPassword: false,
          };
          return { hasStoredUsername: false, hasStoredPassword: false };
        case 'testTorrentConnection':
          return testResult;
        case 'getTorrentDownloadDirSize':
          return 15 * 1024 * 1024;
        default:
          throw new Error(`unexpected command ${cmd}`);
      }
    });
    return backend;
  }

  it('defaults to the builtin engine, keeps warnings and consent visible and adapts the connection test', async () => {
    const user = userEvent.setup();
    const backend = installBackend();
    render(SettingsTorrentSection, { t });
    const master = screen.getByTestId('torrent-master-switch') as HTMLButtonElement;
    await waitFor(() => expect(master.disabled).toBe(false));
    expect(master.getAttribute('aria-checked')).toBe('false');
    // The app's one switch look (SwitchTrack), not a green one of its own.
    expect(master.parentElement?.innerHTML).toContain('bg-(--color-surface-hover)');
    expect(master.parentElement?.innerHTML).not.toContain('--color-success');
    // Its wrapper is not a flex box, where an inline track has no size at all.
    const track = master.parentElement?.querySelector('[aria-hidden="true"]');
    expect(track).toHaveClass('block', 'h-6', 'w-11');
    expect(screen.getByText('settings.torrent.warning')).toBeTruthy();
    // Progressive disclosure: engine selector and engine settings stay hidden while disabled.
    expect(screen.queryByTestId('torrent-engine-select')).toBeNull();
    expect(screen.queryByTestId('torrent-builtin-section')).toBeNull();
    expect(screen.queryByTestId('torrent-builtin-default-dir')).toBeNull();
    expect(screen.queryByTestId('torrent-endpoint-host')).toBeNull();
    expect(screen.queryByTestId('torrent-allow-lan-switch')).toBeNull();
    expect(screen.queryByTestId('torrent-username')).toBeNull();
    expect(screen.queryByText('settings.torrent.allowLan.warning')).toBeNull();

    await user.click(master);
    expect(master.getAttribute('aria-checked')).toBe('false');
    expect(screen.getByTestId('torrent-error').textContent).toBe('settings.torrent.ackRequired');
    expect(backend.current.enabled).toBe(false);
    expect(screen.queryByTestId('torrent-engine-select')).toBeNull();

    await user.click(screen.getByTestId('torrent-consent-ack'));
    await waitFor(() => expect(backend.current.consentAcknowledged).toBe(true));
    await user.click(master);
    await waitFor(() => expect(master.getAttribute('aria-checked')).toBe('true'));
    expect(backend.current.enabled).toBe(true);

    // Once enabled, the builtin engine selector and settings appear.
    expect((screen.getByTestId('torrent-engine-select') as HTMLSelectElement).value).toBe(
      'builtin',
    );
    expect(screen.getByTestId('torrent-builtin-section')).toBeTruthy();
    expect(screen.getByTestId('torrent-builtin-default-dir')).toBeTruthy();
    expect(screen.queryByTestId('torrent-endpoint-host')).toBeNull();
    expect(screen.queryByTestId('torrent-allow-lan-switch')).toBeNull();
    expect(screen.queryByTestId('torrent-username')).toBeNull();
    expect(screen.queryByText('settings.torrent.allowLan.warning')).toBeNull();

    await user.click(screen.getByRole('button', { name: 'settings.torrent.test.button' }));
    const result = await screen.findByTestId('torrent-test-result');
    expect(result.getAttribute('data-status')).toBe('connectionRefused');
    expect(result.textContent).toContain('settings.torrent.test.connectionRefused');
  });

  it('saves builtin settings from the UI and shows the builtin ok message', async () => {
    const user = userEvent.setup();
    const backend = installBackend(
      { status: 'ok', detail: null },
      { enabled: true, consentAcknowledged: true },
    );
    render(SettingsTorrentSection, { t });
    const master = screen.getByTestId('torrent-master-switch') as HTMLButtonElement;
    await waitFor(() => expect(master.disabled).toBe(false));

    const dirInput = screen.getByTestId('torrent-builtin-download-dir') as HTMLInputElement;
    await user.type(dirInput, 'C:\\Torrents');
    const portInput = screen.getByTestId('torrent-builtin-listen-port') as HTMLInputElement;
    await user.clear(portInput);
    await user.type(portInput, '51413');
    await user.click(screen.getByTestId('torrent-builtin-lsd'));
    await user.selectOptions(screen.getByTestId('torrent-builtin-seed-policy'), 'keep-seeding');
    const downloadCap = screen.getByTestId('torrent-builtin-download-cap') as HTMLInputElement;
    await user.clear(downloadCap);
    await user.type(downloadCap, '125');

    await user.click(screen.getByRole('button', { name: 'settings.torrent.save' }));
    await waitFor(() => expect(backend.current.builtinLsd).toBe(true));
    expect(backend.current.engine).toBe('builtin');
    expect(backend.current.builtinDownloadDir).toBe('C:\\Torrents');
    expect(backend.current.builtinListenPort).toBe(51413);
    expect(backend.current.builtinSeedPolicy).toBe('keep-seeding');
    expect(backend.current.builtinDownloadRateCapBps).toBe(125 * 1024);

    await user.click(screen.getByRole('button', { name: 'settings.torrent.test.button' }));
    const result = await screen.findByTestId('torrent-test-result');
    expect(result.getAttribute('data-status')).toBe('ok');
    expect(result.textContent).toContain('settings.torrent.test.okBuiltin');
  });

  it('shows seed limits for keep-seeding, privacy fields, dir size, and LAN HTTP warning', async () => {
    const user = userEvent.setup();
    const backend = installBackend(undefined, { enabled: true, consentAcknowledged: true });
    render(SettingsTorrentSection, { t });
    const master = screen.getByTestId('torrent-master-switch') as HTMLButtonElement;
    await waitFor(() => expect(master.disabled).toBe(false));

    expect(await screen.findByTestId('torrent-builtin-dir-size')).toBeTruthy();
    expect(screen.queryByTestId('torrent-seed-limits')).toBeNull();

    await user.selectOptions(screen.getByTestId('torrent-builtin-seed-policy'), 'keep-seeding');
    expect(screen.getByTestId('torrent-seed-limits')).toBeTruthy();

    await user.type(screen.getByTestId('torrent-builtin-seed-ratio'), '2.5');
    await user.type(screen.getByTestId('torrent-builtin-seed-time'), '120');
    await user.type(screen.getByTestId('torrent-builtin-socks-proxy'), 'socks5://127.0.0.1:1080');
    await user.type(screen.getByTestId('torrent-builtin-bind-ip'), '10.0.0.5');

    await user.click(screen.getByRole('button', { name: 'settings.torrent.save' }));
    await waitFor(() => expect(backend.current.seedRatioLimit).toBe(2.5));
    expect(backend.current.seedTimeLimitMinutes).toBe(120);
    expect(backend.current.builtinSocksProxyUrl).toBe('socks5://127.0.0.1:1080');
    expect(backend.current.builtinBindIp).toBe('10.0.0.5');

    await user.selectOptions(
      screen.getByTestId('torrent-builtin-seed-policy'),
      'remove-and-delete-after-import',
    );
    expect(screen.queryByTestId('torrent-seed-limits')).toBeNull();

    await user.selectOptions(screen.getByTestId('torrent-engine-select'), 'utorrent');
    expect(screen.queryByTestId('torrent-allow-lan-http-warning')).toBeNull();
    await user.click(screen.getByTestId('torrent-allow-lan-switch'));
    await waitFor(() => expect(backend.current.allowLan).toBe(true));
    expect(screen.getByTestId('torrent-allow-lan-http-warning')).toBeTruthy();

    await user.selectOptions(screen.getByTestId('torrent-endpoint-scheme'), 'https');
    expect(screen.queryByTestId('torrent-allow-lan-http-warning')).toBeNull();
  });

  it('switches between builtin and uTorrent sections', async () => {
    const user = userEvent.setup();
    installBackend(undefined, { enabled: true, consentAcknowledged: true });
    render(SettingsTorrentSection, { t });
    const engine = (await screen.findByTestId('torrent-engine-select')) as HTMLSelectElement;
    await waitFor(() => expect(engine.disabled).toBe(false));

    await user.selectOptions(engine, 'utorrent');
    expect(screen.getByTestId('torrent-utorrent-section')).toBeTruthy();
    expect(screen.queryByTestId('torrent-builtin-section')).toBeNull();
    expect(screen.getByText('settings.torrent.allowLan.warning')).toBeTruthy();
    expect((screen.getByTestId('torrent-endpoint-host') as HTMLInputElement).value).toBe(
      '127.0.0.1',
    );
    expect((screen.getByTestId('torrent-endpoint-port') as HTMLInputElement).value).toBe('8080');
    expect((screen.getByTestId('torrent-endpoint-base-path') as HTMLInputElement).value).toBe(
      '/gui/',
    );

    await user.selectOptions(engine, 'builtin');
    expect(screen.getByTestId('torrent-builtin-section')).toBeTruthy();
    expect(screen.queryByTestId('torrent-endpoint-host')).toBeNull();
  });

  it('shows builtin validation errors, disables save, and keeps credentials write-only', async () => {
    const user = userEvent.setup();
    const backend = installBackend(undefined, { enabled: true, consentAcknowledged: true });
    render(SettingsTorrentSection, { t });
    const master = screen.getByTestId('torrent-master-switch') as HTMLButtonElement;
    await waitFor(() => expect(master.disabled).toBe(false));

    const dirInput = screen.getByTestId('torrent-builtin-download-dir') as HTMLInputElement;
    await user.type(dirInput, 'relative/folder');
    expect(screen.getByRole('alert').textContent).toBe(
      'settings.torrent.builtin.errors.dirInvalid',
    );
    const saveButton = screen.getByRole('button', { name: 'settings.torrent.save' });
    expect((saveButton as HTMLButtonElement).disabled).toBe(true);
    const saveCallsBefore = backend.calls.filter((cmd) => cmd === 'saveTorrentSettings').length;
    await user.click(saveButton);
    expect(backend.calls.filter((cmd) => cmd === 'saveTorrentSettings').length).toBe(
      saveCallsBefore,
    );
    await user.clear(dirInput);

    await user.selectOptions(screen.getByTestId('torrent-engine-select'), 'utorrent');
    const hostInput = screen.getByTestId('torrent-endpoint-host') as HTMLInputElement;
    await user.clear(hostInput);
    await user.type(hostInput, '127.0.0.1/evil');
    expect(screen.getByRole('alert').textContent).toBe(
      'settings.torrent.endpoint.errors.hostInvalid',
    );
    expect((saveButton as HTMLButtonElement).disabled).toBe(true);

    await user.clear(hostInput);
    await user.type(hostInput, 'localhost');
    await user.type(screen.getByTestId('torrent-username'), 'admin');
    await user.type(screen.getByTestId('torrent-password'), 'secret');
    await user.click(screen.getByRole('button', { name: 'settings.torrent.credentials.save' }));
    await waitFor(() =>
      expect(screen.getByTestId('torrent-credentials-status').textContent).toBe(
        'settings.torrent.credentials.statusStored',
      ),
    );
    expect((screen.getByTestId('torrent-username') as HTMLInputElement).value).toBe('');
    expect((screen.getByTestId('torrent-password') as HTMLInputElement).value).toBe('');
    expect((saveButton as HTMLButtonElement).disabled).toBe(false);
  });
});

describe('settings torrent composition wiring', () => {
  it('mounts the section in SettingsPanel and wires liveComposite to the live master switch', () => {
    const panel = readSource('../../../../lib/features/settings/components/SettingsPanel.svelte');
    expect(panel).toContain('SettingsTorrentSection');
    expect(panel).toContain('<SettingsTorrentSection {t} />');
    const live = readSource('../../../../lib/shared/services/catalog/liveComposite.ts');
    expect(live).toContain('torrentMasterEnabled: isTorrentMasterEnabled');
    expect(live).toContain('hydrateTorrentMasterSwitch');
    const component = readSource(
      '../../../../lib/features/settings/components/SettingsTorrentSection.svelte',
    );
    expect(component).toContain('settings.torrent.warning');
    expect(component).toContain('settings.torrent.allowLan.warning');
    expect(component).toContain('role="switch"');
    expect(component).toContain('type="password"');
    expect(component).toContain('settings.torrent.engine.label');
    expect(component).toContain('settings.torrent.builtin.title');
  });

  it('ships English and neutral Spanish strings for every torrent settings surface', () => {
    const en = readSource('../../../../lib/shared/i18n/messages.en.ts');
    const es = readSource('../../../../lib/shared/i18n/messages.es.ts');
    for (const key of [
      'settings.torrent.warning',
      'settings.torrent.consentAck.label',
      'settings.torrent.allowLan.warning',
      'settings.torrent.test.connectionRefused',
      'settings.torrent.credentials.description',
      'settings.torrent.engine.label',
      'settings.torrent.builtin.title',
      'settings.torrent.builtin.seedPolicy.keepSeeding',
      'settings.torrent.builtin.errors.dirInvalid',
      'settings.torrent.test.okBuiltin',
    ]) {
      expect(en).toContain(`'${key}'`);
      expect(es).toContain(`'${key}'`);
    }
    expect(en).toContain('legal right');
    expect(es).toContain('derecho legal');
  });
});
