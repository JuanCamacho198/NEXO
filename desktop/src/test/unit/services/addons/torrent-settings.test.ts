/**
 * Desktop torrent settings (T9): service state, endpoint validation, Tauri
 * command wire, master-switch gating in AddonFanoutCatalogProvider and the
 * global withdrawal seam when the master switch is turned off.
 */
import { afterEach, describe, expect, it, vi } from 'vitest';
import { invoke } from '@tauri-apps/api/core';
import {
  createAddonClient,
  type AddonClient,
  type AddonDescriptor,
  type AddonManifestV3,
  type ResourceTransport,
} from '@nexo/addon-protocol';
import {
  DEFAULT_TORRENT_SETTINGS,
  TORRENT_DEFAULT_ENDPOINT,
  bpsToKbps,
  buildTorrentEndpoint,
  clearTorrentCredentials,
  getTorrentDownloadDirSize,
  getTorrentSettings,
  hydrateTorrentMasterSwitch,
  isTorrentMasterEnabled,
  kbpsToBps,
  normalizeConnectionResult,
  normalizeTorrentSettings,
  resetTorrentMasterSwitchForTests,
  saveTorrentCredentials,
  saveTorrentSettings,
  testTorrentConnection,
  validateBuiltinSettings,
  validateTorrentEndpoint,
  type TorrentSettings,
  type TorrentSettingsInput,
} from '$lib/shared/services/addons/torrentSettings';
import {
  isTorrentStopAllQueued,
  registerTorrentTransferController,
  resetTorrentTransfersForTests,
  stopAllTorrents,
} from '$lib/shared/services/addons/torrentTransfers';
import {
  AddonFanoutCatalogProvider,
  EMPTY_ADDON_ACCESS,
} from '$lib/shared/services/addons/AddonCatalogProvider';
import {
  AddonConsentService,
  InMemoryAddonConsentStore,
} from '$lib/shared/services/addons/AddonConsent';
import { addonSource, type CatalogBook } from '$lib/shared/services/catalog/CatalogProvider';

const ADDON = 'aaaaaaaaaaaaaaaa';
const HASH = '8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70';
const BOOK: CatalogBook = {
  id: 'gutenberg:1342',
  provider: addonSource(ADDON),
  title: 'Moby Dick',
  authors: ['Herman Melville'],
  coverUrl: null,
  languages: ['en'],
  subjects: ['sea'],
  downloadUrl: null,
};

function settingsDto(overrides: Partial<TorrentSettings> = {}): TorrentSettings {
  return {
    ...DEFAULT_TORRENT_SETTINGS,
    ...overrides,
  };
}

function settingsInput(overrides: Partial<TorrentSettingsInput> = {}): TorrentSettingsInput {
  return {
    enabled: false,
    scheme: 'http',
    endpointHost: '127.0.0.1',
    endpointPort: 8080,
    endpointBasePath: '/gui/',
    allowLan: false,
    consentAcknowledged: false,
    engine: 'builtin',
    builtinDownloadDir: '',
    builtinListenPort: 0,
    builtinDht: true,
    builtinLsd: false,
    builtinUpnp: false,
    builtinSeedPolicy: 'stop-after-import',
    seedRatioLimit: null,
    seedTimeLimitMinutes: null,
    builtinDownloadRateCapBps: 0,
    builtinUploadRateCapBps: 0,
    builtinSocksProxyUrl: null,
    builtinBindIp: null,
    ...overrides,
  };
}

afterEach(() => {
  resetTorrentMasterSwitchForTests();
  resetTorrentTransfersForTests();
  vi.mocked(invoke).mockReset();
});

describe('torrent settings defaults and normalization', () => {
  it('defaults are off, loopback-only and the canonical endpoint', () => {
    expect(DEFAULT_TORRENT_SETTINGS.enabled).toBe(false);
    expect(DEFAULT_TORRENT_SETTINGS.allowLan).toBe(false);
    expect(DEFAULT_TORRENT_SETTINGS.consentAcknowledged).toBe(false);
    expect(DEFAULT_TORRENT_SETTINGS.endpointHost).toBe('127.0.0.1');
    expect(DEFAULT_TORRENT_SETTINGS.endpointPort).toBe(8080);
    expect(DEFAULT_TORRENT_SETTINGS.endpointBasePath).toBe('/gui/');
    expect(buildTorrentEndpoint(DEFAULT_TORRENT_SETTINGS)).toBe(TORRENT_DEFAULT_ENDPOINT);
    expect(isTorrentMasterEnabled()).toBe(false);
    expect(DEFAULT_TORRENT_SETTINGS.engine).toBe('builtin');
    expect(DEFAULT_TORRENT_SETTINGS.builtinDownloadDir).toBe('');
    expect(DEFAULT_TORRENT_SETTINGS.builtinDefaultDownloadDir).toBe('');
    expect(DEFAULT_TORRENT_SETTINGS.builtinListenPort).toBe(0);
    expect(DEFAULT_TORRENT_SETTINGS.builtinDht).toBe(true);
    expect(DEFAULT_TORRENT_SETTINGS.builtinLsd).toBe(false);
    expect(DEFAULT_TORRENT_SETTINGS.builtinUpnp).toBe(false);
    expect(DEFAULT_TORRENT_SETTINGS.builtinSeedPolicy).toBe('stop-after-import');
    expect(DEFAULT_TORRENT_SETTINGS.builtinDownloadRateCapBps).toBe(0);
    expect(DEFAULT_TORRENT_SETTINGS.builtinUploadRateCapBps).toBe(0);
  });

  it('getTorrentSettings fail-closed on backend failure and keeps live master off', async () => {
    const settings = await getTorrentSettings({
      invoke: vi.fn(async () => {
        throw new Error('backend unavailable');
      }),
    });
    expect(settings).toEqual(DEFAULT_TORRENT_SETTINGS);
    expect(isTorrentMasterEnabled()).toBe(false);
  });

  it('normalizes malformed DTOs and refuses enabled without consent acknowledgement', async () => {
    const settings = await getTorrentSettings({
      invoke: vi.fn(async () => ({
        enabled: true,
        consentAcknowledged: false,
        endpointHost: '',
        endpointPort: 70000,
        endpointBasePath: '',
        allowLan: 'yes',
        hasStoredPassword: true,
      })),
    });
    expect(settings.enabled).toBe(false);
    expect(settings.consentAcknowledged).toBe(false);
    expect(settings.allowLan).toBe(false);
    expect(settings.endpointHost).toBe('127.0.0.1');
    expect(settings.endpointPort).toBe(8080);
    expect(settings.endpointBasePath).toBe('/gui/');
    expect(settings.hasStoredPassword).toBe(true);
    expect(isTorrentMasterEnabled()).toBe(false);
    // Missing/invalid engine settings fail closed to defaults.
    expect(settings.engine).toBe('builtin');
    expect(settings.builtinDownloadDir).toBe('');
    expect(settings.builtinDefaultDownloadDir).toBe('');
    expect(settings.builtinListenPort).toBe(0);
    expect(settings.builtinDht).toBe(true);
    expect(settings.builtinLsd).toBe(false);
    expect(settings.builtinUpnp).toBe(false);
    expect(settings.builtinSeedPolicy).toBe('stop-after-import');
    expect(settings.builtinDownloadRateCapBps).toBe(0);
    expect(settings.builtinUploadRateCapBps).toBe(0);
  });

  it('normalizes persisted engine and builtin settings from the backend DTO', async () => {
    const settings = normalizeTorrentSettings({
      enabled: true,
      consentAcknowledged: true,
      engine: 'utorrent',
      builtinDownloadDir: '  C:\\Torrents  ',
      builtinDefaultDownloadDir: ' C:\\AppData\\torrents ',
      builtinListenPort: 51413,
      builtinDht: false,
      builtinLsd: true,
      builtinUpnp: true,
      builtinSeedPolicy: 'keep-seeding',
      builtinDownloadRateCapBps: 125000,
      builtinUploadRateCapBps: 25000,
    });
    expect(settings.engine).toBe('utorrent');
    expect(settings.builtinDownloadDir).toBe('C:\\Torrents');
    expect(settings.builtinDefaultDownloadDir).toBe('C:\\AppData\\torrents');
    expect(settings.builtinListenPort).toBe(51413);
    expect(settings.builtinDht).toBe(false);
    expect(settings.builtinLsd).toBe(true);
    expect(settings.builtinUpnp).toBe(true);
    expect(settings.builtinSeedPolicy).toBe('keep-seeding');
    expect(settings.builtinDownloadRateCapBps).toBe(125000);
    expect(settings.builtinUploadRateCapBps).toBe(25000);
  });

  it('hydrates the live master switch from persisted settings', async () => {
    await hydrateTorrentMasterSwitch({
      invoke: vi.fn(async () => settingsDto({ enabled: true, consentAcknowledged: true })),
    });
    expect(isTorrentMasterEnabled()).toBe(true);
  });
});

describe('torrent endpoint validation', () => {
  const base = { endpointHost: '127.0.0.1', endpointPort: 8080, endpointBasePath: '/gui/' };

  it('accepts loopback, localhost and bracketed IPv6 with valid ports and paths', () => {
    expect(validateTorrentEndpoint(base)).toBeNull();
    expect(validateTorrentEndpoint({ ...base, endpointHost: 'localhost' })).toBeNull();
    expect(validateTorrentEndpoint({ ...base, endpointHost: '[::1]' })).toBeNull();
    expect(validateTorrentEndpoint({ ...base, endpointBasePath: '' })).toBeNull();
    expect(validateTorrentEndpoint({ ...base, endpointBasePath: '/custom/' })).toBeNull();
  });

  it('rejects missing/injected hosts, invalid ports and bad paths', () => {
    expect(validateTorrentEndpoint({ ...base, endpointHost: '   ' })).toBe('hostRequired');
    expect(validateTorrentEndpoint({ ...base, endpointHost: '127.0.0.1/evil' })).toBe(
      'hostInvalid',
    );
    expect(validateTorrentEndpoint({ ...base, endpointHost: 'http://127.0.0.1' })).toBe(
      'hostInvalid',
    );
    expect(validateTorrentEndpoint({ ...base, endpointHost: 'user@127.0.0.1' })).toBe(
      'hostInvalid',
    );
    expect(validateTorrentEndpoint({ ...base, endpointHost: '::1' })).toBe('hostInvalid');
    expect(validateTorrentEndpoint({ ...base, endpointPort: 0 })).toBe('portInvalid');
    expect(validateTorrentEndpoint({ ...base, endpointPort: 65536 })).toBe('portInvalid');
    expect(validateTorrentEndpoint({ ...base, endpointPort: 80.5 })).toBe('portInvalid');
    expect(validateTorrentEndpoint({ ...base, endpointBasePath: '/gui/?x=1' })).toBe(
      'basePathInvalid',
    );
    expect(validateTorrentEndpoint({ ...base, endpointBasePath: '/../gui/' })).toBe(
      'basePathInvalid',
    );
  });

  it('builds a normalized endpoint preview respecting scheme', () => {
    expect(
      buildTorrentEndpoint({
        endpointHost: 'localhost',
        endpointPort: 44822,
        endpointBasePath: 'gui',
      }),
    ).toBe('http://localhost:44822/gui/');
    expect(
      buildTorrentEndpoint({
        scheme: 'https',
        endpointHost: '192.168.1.10',
        endpointPort: 8443,
        endpointBasePath: '/gui/',
      }),
    ).toBe('https://192.168.1.10:8443/gui/');
  });
});

describe('saveTorrentSettings wire and withdrawal seam', () => {
  it('invokes saveTorrentSettings with the camelCase input and updates live state', async () => {
    const runInvoke = vi.fn(async (_cmd: string, _args?: Record<string, unknown>) =>
      settingsDto({ enabled: true, consentAcknowledged: true, hasStoredUsername: true }),
    );
    const saved = await saveTorrentSettings(
      settingsInput({ enabled: true, endpointHost: ' localhost ', consentAcknowledged: true }),
      { invoke: runInvoke },
    );
    expect(runInvoke).toHaveBeenCalledWith('saveTorrentSettings', {
      input: settingsInput({ enabled: true, endpointHost: 'localhost', consentAcknowledged: true }),
    });
    expect(saved.enabled).toBe(true);
    expect(saved.hasStoredUsername).toBe(true);
    expect(isTorrentMasterEnabled()).toBe(true);
  });

  it('rejects invalid endpoints and enabled without acknowledgement before IPC', async () => {
    const runInvoke = vi.fn();
    await expect(
      saveTorrentSettings(settingsInput({ endpointHost: '127.0.0.1/evil' }), { invoke: runInvoke }),
    ).rejects.toThrow(/invalid torrent endpoint/);
    await expect(
      saveTorrentSettings(settingsInput({ enabled: true }), { invoke: runInvoke }),
    ).rejects.toThrow(/consent acknowledgement/);
    expect(runInvoke).not.toHaveBeenCalled();
    expect(isTorrentMasterEnabled()).toBe(false);
  });

  it('turning the master switch off invokes the global stop seam', async () => {
    const stopAll = vi.fn();
    const runInvoke = vi
      .fn()
      .mockResolvedValueOnce(settingsDto({ enabled: true, consentAcknowledged: true }))
      .mockResolvedValueOnce(settingsDto({ enabled: false, consentAcknowledged: true }))
      .mockResolvedValueOnce(settingsDto({ enabled: false, consentAcknowledged: true }));
    const deps = { invoke: runInvoke, stopAll };
    await getTorrentSettings(deps);
    expect(isTorrentMasterEnabled()).toBe(true);
    await saveTorrentSettings(settingsInput({ consentAcknowledged: true }), deps);
    expect(isTorrentMasterEnabled()).toBe(false);
    expect(stopAll).toHaveBeenCalledTimes(1);

    // A save while already off must not re-trigger the stop.
    await saveTorrentSettings(settingsInput({ consentAcknowledged: true }), deps);
    expect(stopAll).toHaveBeenCalledTimes(1);
  });

  it('master off without a bound controller queues the global stop for T11', async () => {
    const runInvoke = vi
      .fn()
      .mockResolvedValueOnce(settingsDto({ enabled: true, consentAcknowledged: true }))
      .mockResolvedValueOnce(settingsDto({ enabled: false, consentAcknowledged: true }));
    const deps = { invoke: runInvoke };
    await getTorrentSettings(deps);
    await saveTorrentSettings(settingsInput({ consentAcknowledged: true }), deps);
    expect(isTorrentStopAllQueued()).toBe(true);

    const stopAllSpy = vi.fn();
    const stopAddonSpy = vi.fn();
    await registerTorrentTransferController({
      stopAddonTorrents: stopAddonSpy,
      stopAllTorrents: stopAllSpy,
    });
    expect(stopAllSpy).toHaveBeenCalledTimes(1);
    expect(isTorrentStopAllQueued()).toBe(false);
  });

  it('stopAll queues until a capable controller binds; per-addon stubs keep it pending', async () => {
    await stopAllTorrents();
    expect(isTorrentStopAllQueued()).toBe(true);
    await registerTorrentTransferController({ stopAddonTorrents: vi.fn() });
    expect(isTorrentStopAllQueued()).toBe(true);
    const stopAllSpy = vi.fn();
    await registerTorrentTransferController({
      stopAddonTorrents: vi.fn(),
      stopAllTorrents: stopAllSpy,
    });
    expect(stopAllSpy).toHaveBeenCalledTimes(1);
    expect(isTorrentStopAllQueued()).toBe(false);
  });

  it('a failing stopAllTorrents controller never rejects the withdrawal', async () => {
    await registerTorrentTransferController({
      stopAddonTorrents: vi.fn(),
      stopAllTorrents: async () => {
        throw new Error('client offline');
      },
    });
    await expect(stopAllTorrents()).resolves.toBeUndefined();
  });
});

describe('builtin engine settings validation and payload', () => {
  const validBuiltin = {
    builtinDownloadDir: '',
    builtinListenPort: 0,
    builtinDownloadRateCapBps: 0,
    builtinUploadRateCapBps: 0,
  };

  it('validates listen port, custom folder and rate caps', () => {
    expect(validateBuiltinSettings(validBuiltin)).toBeNull();
    expect(validateBuiltinSettings({ ...validBuiltin, builtinListenPort: 65535 })).toBeNull();
    expect(validateBuiltinSettings({ ...validBuiltin, builtinListenPort: -1 })).toBe('portInvalid');
    expect(validateBuiltinSettings({ ...validBuiltin, builtinListenPort: 65536 })).toBe(
      'portInvalid',
    );
    expect(validateBuiltinSettings({ ...validBuiltin, builtinListenPort: 80.5 })).toBe(
      'portInvalid',
    );
    expect(
      validateBuiltinSettings({ ...validBuiltin, builtinDownloadDir: 'C:\\Torrents' }),
    ).toBeNull();
    expect(
      validateBuiltinSettings({ ...validBuiltin, builtinDownloadDir: '/home/u/torrents' }),
    ).toBeNull();
    expect(
      validateBuiltinSettings({ ...validBuiltin, builtinDownloadDir: 'relative/torrents' }),
    ).toBe('dirInvalid');
    expect(
      validateBuiltinSettings({ ...validBuiltin, builtinDownloadDir: 'C:\\Torrents\\..\\escape' }),
    ).toBe('dirInvalid');
    expect(
      validateBuiltinSettings({ ...validBuiltin, builtinDownloadDir: '\\\\?\\C:\\device' }),
    ).toBe('dirInvalid');
    expect(
      validateBuiltinSettings({ ...validBuiltin, builtinDownloadDir: 'C:\\bad\u0001dir' }),
    ).toBe('dirInvalid');
    expect(validateBuiltinSettings({ ...validBuiltin, builtinDownloadDir: 'C:\\' })).toBe(
      'dirInvalid',
    );
    expect(validateBuiltinSettings({ ...validBuiltin, builtinDownloadDir: 'x'.repeat(1025) })).toBe(
      'dirInvalid',
    );
    expect(validateBuiltinSettings({ ...validBuiltin, builtinDownloadRateCapBps: -1 })).toBe(
      'rateCapInvalid',
    );
    expect(validateBuiltinSettings({ ...validBuiltin, builtinUploadRateCapBps: 1000000001 })).toBe(
      'rateCapInvalid',
    );
    expect(
      validateBuiltinSettings({ ...validBuiltin, builtinDownloadRateCapBps: 1000000000 }),
    ).toBeNull();
  });

  it('rejects invalid builtin fields before IPC and sends the full camelCase payload', async () => {
    const runInvoke = vi.fn(async (_cmd: string, _args?: Record<string, unknown>) =>
      settingsDto({ enabled: true, consentAcknowledged: true }),
    );
    await expect(
      saveTorrentSettings(settingsInput({ builtinListenPort: 70000 }), { invoke: runInvoke }),
    ).rejects.toThrow(/invalid builtin torrent settings: portInvalid/);
    await expect(
      saveTorrentSettings(settingsInput({ builtinDownloadDir: '../escape' }), {
        invoke: runInvoke,
      }),
    ).rejects.toThrow(/invalid builtin torrent settings: dirInvalid/);
    await expect(
      saveTorrentSettings(settingsInput({ builtinUploadRateCapBps: 1000000001 }), {
        invoke: runInvoke,
      }),
    ).rejects.toThrow(/invalid builtin torrent settings: rateCapInvalid/);
    expect(runInvoke).not.toHaveBeenCalled();

    await saveTorrentSettings(
      settingsInput({
        engine: 'builtin',
        builtinDownloadDir: '  C:\\Torrents  ',
        builtinListenPort: 51413,
        builtinDht: false,
        builtinLsd: true,
        builtinUpnp: true,
        builtinSeedPolicy: 'keep-seeding',
        builtinDownloadRateCapBps: 125000,
        builtinUploadRateCapBps: 25000,
      }),
      { invoke: runInvoke },
    );
    expect(runInvoke).toHaveBeenCalledWith('saveTorrentSettings', {
      input: settingsInput({
        engine: 'builtin',
        builtinDownloadDir: 'C:\\Torrents',
        builtinListenPort: 51413,
        builtinDht: false,
        builtinLsd: true,
        builtinUpnp: true,
        builtinSeedPolicy: 'keep-seeding',
        builtinDownloadRateCapBps: 125000,
        builtinUploadRateCapBps: 25000,
      }),
    });

    await saveTorrentSettings(settingsInput({ engine: 'utorrent' }), { invoke: runInvoke });
    expect(runInvoke).toHaveBeenLastCalledWith('saveTorrentSettings', {
      input: settingsInput({ engine: 'utorrent' }),
    });
  });

  it('converts rate caps between KB/s and B/s and validates seed limits, SOCKS5 proxy and bind IP', async () => {
    expect(kbpsToBps(0)).toBe(0);
    expect(kbpsToBps(500)).toBe(512000);
    expect(kbpsToBps(-1)).toBe(-1);
    expect(bpsToKbps(512000)).toBe(500);
    expect(bpsToKbps(0)).toBe(0);

    expect(
      validateBuiltinSettings({ ...validBuiltin, seedRatioLimit: 2.5, seedTimeLimitMinutes: 60 }),
    ).toBeNull();
    expect(validateBuiltinSettings({ ...validBuiltin, seedRatioLimit: 101 })).toBe(
      'seedRatioInvalid',
    );
    expect(validateBuiltinSettings({ ...validBuiltin, seedRatioLimit: -0.5 })).toBe(
      'seedRatioInvalid',
    );
    expect(validateBuiltinSettings({ ...validBuiltin, seedTimeLimitMinutes: 525601 })).toBe(
      'seedTimeInvalid',
    );
    expect(validateBuiltinSettings({ ...validBuiltin, seedTimeLimitMinutes: 1.5 })).toBe(
      'seedTimeInvalid',
    );
    expect(
      validateBuiltinSettings({
        ...validBuiltin,
        builtinSocksProxyUrl: 'socks5h://127.0.0.1:1080',
      }),
    ).toBeNull();
    expect(
      validateBuiltinSettings({
        ...validBuiltin,
        builtinSocksProxyUrl: 'http://127.0.0.1:8080',
      }),
    ).toBe('socksProxyInvalid');
    expect(validateBuiltinSettings({ ...validBuiltin, builtinBindIp: '10.0.0.2' })).toBeNull();
    expect(validateBuiltinSettings({ ...validBuiltin, builtinBindIp: '::1' })).toBeNull();
    expect(validateBuiltinSettings({ ...validBuiltin, builtinBindIp: 'not-an-ip' })).toBe(
      'bindIpInvalid',
    );

    const normalized = normalizeTorrentSettings({
      scheme: 'https',
      builtinSeedPolicy: 'remove-and-delete-after-import',
      seedRatioLimit: 1.5,
      seedTimeLimitMinutes: 120,
      builtinSocksProxyUrl: '  socks5://127.0.0.1:1080  ',
      builtinBindIp: ' 10.0.0.2 ',
    });
    expect(normalized.scheme).toBe('https');
    expect(normalized.builtinSeedPolicy).toBe('remove-and-delete-after-import');
    expect(normalized.seedRatioLimit).toBe(1.5);
    expect(normalized.seedTimeLimitMinutes).toBe(120);
    expect(normalized.builtinSocksProxyUrl).toBe('socks5://127.0.0.1:1080');
    expect(normalized.builtinBindIp).toBe('10.0.0.2');

    const dirSize = await getTorrentDownloadDirSize({
      invoke: vi.fn(async (cmd: string) => (cmd === 'getTorrentDownloadDirSize' ? 4096 : null)),
    });
    expect(dirSize).toBe(4096);
  });
});

describe('torrent credentials and connection test wire', () => {
  it('saves credentials with trimmed username and explicit blank password, then clears', async () => {
    const runInvoke = vi
      .fn()
      .mockResolvedValueOnce({ hasStoredUsername: true, hasStoredPassword: true })
      .mockResolvedValueOnce({ hasStoredUsername: false, hasStoredPassword: false });
    const saved = await saveTorrentCredentials(
      { username: ' admin ', password: '' },
      { invoke: runInvoke },
    );
    expect(saved).toEqual({ hasStoredUsername: true, hasStoredPassword: true });
    expect(runInvoke).toHaveBeenNthCalledWith(1, 'saveTorrentCredentials', {
      input: { username: 'admin', password: '' },
    });

    const cleared = await clearTorrentCredentials({ invoke: runInvoke });
    expect(cleared).toEqual({ hasStoredUsername: false, hasStoredPassword: false });
    expect(runInvoke).toHaveBeenNthCalledWith(2, 'clearTorrentCredentials');
  });

  it('omits password when preserving a stored one', async () => {
    const runInvoke = vi.fn(async () => ({ hasStoredUsername: true, hasStoredPassword: true }));
    await saveTorrentCredentials({ username: 'admin' }, { invoke: runInvoke });
    expect(runInvoke).toHaveBeenCalledWith('saveTorrentCredentials', {
      input: { username: 'admin' },
    });
  });

  it('maps typed connection results and unknown statuses fail to internalError', async () => {
    const result = await testTorrentConnection({
      invoke: vi.fn(async () => ({ status: 'authFailed', detail: 'auth failed' })),
    });
    expect(result).toEqual({ status: 'authFailed', detail: 'auth failed' });
    expect(normalizeConnectionResult({ status: 'somethingNew' })).toEqual({
      status: 'internalError',
      detail: null,
    });
    expect(normalizeConnectionResult({ status: 'ok' })).toEqual({ status: 'ok', detail: null });
  });

  it('uses the Tauri invoke command names and argument shapes', async () => {
    vi.mocked(invoke).mockImplementation(async (cmd: string) => {
      switch (cmd) {
        case 'getTorrentSettings':
          return settingsDto({ enabled: true, consentAcknowledged: true });
        case 'saveTorrentSettings':
          return settingsDto({ enabled: false, consentAcknowledged: true });
        case 'saveTorrentCredentials':
          return { hasStoredUsername: true, hasStoredPassword: true };
        case 'clearTorrentCredentials':
          return { hasStoredUsername: false, hasStoredPassword: false };
        case 'testTorrentConnection':
          return { status: 'connectionRefused', detail: 'refused' };
        default:
          throw new Error(`unexpected command ${cmd}`);
      }
    });

    await getTorrentSettings();
    expect(isTorrentMasterEnabled()).toBe(true);
    await saveTorrentSettings(settingsInput({ consentAcknowledged: true }));
    expect(invoke).toHaveBeenCalledWith('saveTorrentSettings', {
      input: settingsInput({ consentAcknowledged: true }),
    });
    expect(isTorrentMasterEnabled()).toBe(false);
    await saveTorrentCredentials({ username: 'admin', password: 'secret' });
    expect(invoke).toHaveBeenCalledWith('saveTorrentCredentials', {
      input: { username: 'admin', password: 'secret' },
    });
    await clearTorrentCredentials();
    expect(invoke).toHaveBeenCalledWith('clearTorrentCredentials');
    const result = await testTorrentConnection();
    expect(result.status).toBe('connectionRefused');
    expect(invoke).toHaveBeenCalledWith('testTorrentConnection');
  });
});

function descriptor(): AddonDescriptor {
  const manifest: AddonManifestV3 = {
    id: 'org.example.torrents',
    version: '3.0.0',
    name: 'Torrent Addon',
    types: ['book'],
    catalogs: [],
    resources: [
      { name: 'meta', types: ['book'], idPrefixes: ['gutenberg:'] },
      { name: 'stream', types: ['book'], idPrefixes: ['gutenberg:'] },
    ],
  };
  return {
    id: ADDON,
    installUrl: `https://${ADDON}.example/manifest.json`,
    addedAt: 100,
    enabled: true,
    manifest,
  };
}

function torrentClient(): AddonClient {
  const transport: ResourceTransport = async () => ({
    status: 200,
    body: {
      streams: [
        {
          name: 'Torrent option',
          infoHash: HASH,
          sources: [{ url: 'https://tracker.example/announce' }],
          behaviorHints: { accessType: 'public-domain', format: 'epub' },
        },
      ],
    },
  });
  return createAddonClient({ transport });
}

describe('gating wiring: live master switch hides torrent options when off', () => {
  it('reads the live persisted master switch at resolve time', async () => {
    const consent = new AddonConsentService(new InMemoryAddonConsentStore());
    await consent.grant(ADDON);
    await consent.grantTorrent(ADDON);
    const provider = new AddonFanoutCatalogProvider({
      loadAddons: async () => [descriptor()],
      clientFor: () => torrentClient(),
      consent,
      torrentConsent: consent,
      torrentMasterEnabled: isTorrentMasterEnabled,
    });
    expect(await provider.resolveAddonAccess(BOOK)).toEqual({
      ...EMPTY_ADDON_ACCESS,
      owned: false,
    });

    vi.mocked(invoke).mockImplementation(async (cmd: string) => {
      if (cmd === 'getTorrentSettings') {
        return settingsDto({ enabled: true, consentAcknowledged: true });
      }
      if (cmd === 'saveTorrentSettings') {
        return settingsDto({ enabled: false, consentAcknowledged: true });
      }
      return null;
    });
    await hydrateTorrentMasterSwitch();
    const withMasterOn = await provider.resolveAddonAccess(BOOK);
    expect(withMasterOn.torrentOptions).toHaveLength(1);
    expect(withMasterOn.torrentOptions?.[0]?.infoHash).toBe(HASH);

    await saveTorrentSettings(settingsInput({ consentAcknowledged: true }));
    expect(isTorrentMasterEnabled()).toBe(false);
    const withMasterOff = await provider.resolveAddonAccess(BOOK);
    expect(withMasterOff.torrentOptions).toBeUndefined();
  });
});
