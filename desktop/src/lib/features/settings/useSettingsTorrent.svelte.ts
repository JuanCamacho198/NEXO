/**
 * Settings → Torrent (uTorrent) state hook.
 *
 * Owns the write-only credential form state and mirrors the persisted backend
 * DTO. Credentials are never pre-filled: `username`/`password` start empty and
 * are cleared after a save, clear, or successful test. The master switch and
 * consent acknowledgement persist immediately (the backend enforces the same
 * invariants); the global withdrawal seam fires inside the settings service
 * when the master switch transitions from on to off.
 */
import { open as openDialog } from '@tauri-apps/plugin-dialog';
import { pushToast as defaultPushToast } from '$lib/shared/stores/ToastQueue.svelte';
import type { MessageKey } from '$lib/shared/i18n';
import {
  DEFAULT_TORRENT_SETTINGS,
  TORRENT_DEFAULT_BASE_PATH,
  TORRENT_DEFAULT_BUILTIN_LISTEN_PORT,
  TORRENT_DEFAULT_ENGINE,
  TORRENT_DEFAULT_HOST,
  TORRENT_DEFAULT_PORT,
  TORRENT_DEFAULT_SCHEME,
  TORRENT_DEFAULT_SEED_POLICY,
  bpsToKbps,
  buildTorrentEndpoint,
  clearTorrentCredentials as defaultClearCredentials,
  getTorrentDownloadDirSize as defaultGetDownloadDirSize,
  getTorrentSettings as defaultGetSettings,
  kbpsToBps,
  normalizeConnectionResult,
  normalizeCredentialStatus,
  normalizeTorrentSettings,
  saveTorrentCredentials as defaultSaveCredentials,
  saveTorrentSettings as defaultSaveSettings,
  testTorrentConnection as defaultTestConnection,
  validateBuiltinSettings,
  validateTorrentEndpoint,
  type TorrentBuiltinValidationError,
  type TorrentConnectionResult,
  type TorrentConnectionStatus,
  type TorrentCredentialsInput,
  type TorrentCredentialsStatus,
  type TorrentEndpointValidationError,
  type TorrentEngine,
  type TorrentScheme,
  type TorrentSeedPolicy,
  type TorrentSettings,
  type TorrentSettingsInput,
} from '$lib/shared/services/addons/torrentSettings';

export type SettingsTorrentDeps = {
  get?: () => Promise<TorrentSettings>;
  save?: (input: TorrentSettingsInput) => Promise<TorrentSettings>;
  saveCredentials?: (input: TorrentCredentialsInput) => Promise<TorrentCredentialsStatus>;
  clearCredentials?: () => Promise<TorrentCredentialsStatus>;
  testConnection?: () => Promise<TorrentConnectionResult>;
  getDownloadDirSize?: () => Promise<number | null>;
  pickDownloadDir?: () => Promise<string | null>;
  pushToast?: typeof defaultPushToast;
  t?: (key: MessageKey, params?: Record<string, string | number>) => string;
};

export function endpointValidationMessageKey(code: TorrentEndpointValidationError): MessageKey {
  switch (code) {
    case 'hostRequired':
      return 'settings.torrent.endpoint.errors.hostRequired';
    case 'hostInvalid':
      return 'settings.torrent.endpoint.errors.hostInvalid';
    case 'portInvalid':
      return 'settings.torrent.endpoint.errors.portInvalid';
    case 'basePathInvalid':
      return 'settings.torrent.endpoint.errors.basePathInvalid';
  }
}

export function builtinValidationMessageKey(code: TorrentBuiltinValidationError): MessageKey {
  switch (code) {
    case 'portInvalid':
      return 'settings.torrent.builtin.errors.portInvalid';
    case 'dirInvalid':
      return 'settings.torrent.builtin.errors.dirInvalid';
    case 'rateCapInvalid':
      return 'settings.torrent.builtin.errors.rateCapInvalid';
    case 'seedRatioInvalid':
      return 'settings.torrent.builtin.errors.seedRatioInvalid';
    case 'seedTimeInvalid':
      return 'settings.torrent.builtin.errors.seedTimeInvalid';
    case 'socksProxyInvalid':
      return 'settings.torrent.builtin.errors.socksProxyInvalid';
    case 'bindIpInvalid':
      return 'settings.torrent.builtin.errors.bindIpInvalid';
  }
}

export function torrentConnectionMessageKey(
  status: TorrentConnectionStatus,
  engine: TorrentEngine = 'utorrent',
): MessageKey {
  switch (status) {
    case 'ok':
      return engine === 'builtin' ? 'settings.torrent.test.okBuiltin' : 'settings.torrent.test.ok';
    case 'endpointRejected':
      return 'settings.torrent.test.endpointRejected';
    case 'authFailed':
      return 'settings.torrent.test.authFailed';
    case 'unreachable':
      return 'settings.torrent.test.unreachable';
    case 'connectionRefused':
      return 'settings.torrent.test.connectionRefused';
    case 'timeout':
      return 'settings.torrent.test.timeout';
    case 'wrongPort':
      return 'settings.torrent.test.wrongPort';
    case 'badToken':
      return 'settings.torrent.test.badToken';
    case 'unexpectedStatus':
      return 'settings.torrent.test.unexpectedStatus';
    case 'missingCredentials':
      return 'settings.torrent.test.missingCredentials';
    case 'credentialStoreError':
      return 'settings.torrent.test.credentialStoreError';
    case 'invalidConfig':
    case 'invalidInput':
      return 'settings.torrent.test.invalidConfig';
    case 'parseError':
    case 'responseTooLarge':
    case 'apiError':
    case 'internalError':
      return 'settings.torrent.test.failed';
  }
}

export type CredentialsStatusKind = 'none' | 'usernameOnly' | 'stored';

export interface SettingsTorrentState {
  readonly enabled: boolean;
  readonly consentAcknowledged: boolean;
  readonly allowLan: boolean;
  readonly scheme: TorrentScheme;
  readonly endpointHost: string;
  readonly endpointPort: number;
  readonly endpointBasePath: string;
  readonly endpointPreview: string;
  readonly endpointValidationError: TorrentEndpointValidationError | null;
  readonly engine: TorrentEngine;
  readonly builtinDownloadDir: string;
  readonly builtinDefaultDownloadDir: string;
  readonly downloadDirSizeBytes: number | null;
  readonly builtinListenPort: number;
  readonly builtinDht: boolean;
  readonly builtinLsd: boolean;
  readonly builtinUpnp: boolean;
  readonly builtinSeedPolicy: TorrentSeedPolicy;
  readonly seedRatioLimit: number | null;
  readonly seedTimeLimitMinutes: number | null;
  readonly builtinDownloadRateCapBps: number;
  readonly builtinUploadRateCapBps: number;
  readonly builtinDownloadRateCapKbps: number;
  readonly builtinUploadRateCapKbps: number;
  readonly builtinSocksProxyUrl: string;
  readonly builtinBindIp: string;
  readonly builtinValidationError: TorrentBuiltinValidationError | null;
  readonly username: string;
  readonly password: string;
  readonly hasStoredUsername: boolean;
  readonly hasStoredPassword: boolean;
  readonly credentialsStatus: CredentialsStatusKind;
  readonly isLoading: boolean;
  readonly isSavingSettings: boolean;
  readonly isSavingCredentials: boolean;
  readonly isTesting: boolean;
  readonly testResult: TorrentConnectionResult | null;
  readonly lastErrorKey: MessageKey | null;
  refresh: () => Promise<void>;
  handleToggleEnabled: (next: boolean) => Promise<void>;
  handleToggleConsentAcknowledged: (next: boolean) => Promise<void>;
  handleToggleAllowLan: (next: boolean) => Promise<void>;
  handleSaveSettings: () => Promise<void>;
  handleSaveCredentials: () => Promise<void>;
  handleClearCredentials: () => Promise<void>;
  handleTestConnection: () => Promise<void>;
  handleBrowseDownloadDir: () => Promise<void>;
  setEngine: (value: TorrentEngine) => void;
  setScheme: (value: TorrentScheme) => void;
  setBuiltinDownloadDir: (value: string) => void;
  setBuiltinListenPort: (value: number) => void;
  setBuiltinDht: (value: boolean) => void;
  setBuiltinLsd: (value: boolean) => void;
  setBuiltinUpnp: (value: boolean) => void;
  setBuiltinSeedPolicy: (value: TorrentSeedPolicy) => void;
  setSeedRatioLimit: (value: number | null) => void;
  setSeedTimeLimitMinutes: (value: number | null) => void;
  setBuiltinDownloadRateCapBps: (value: number) => void;
  setBuiltinUploadRateCapBps: (value: number) => void;
  setBuiltinDownloadRateCapKbps: (value: number) => void;
  setBuiltinUploadRateCapKbps: (value: number) => void;
  setBuiltinSocksProxyUrl: (value: string) => void;
  setBuiltinBindIp: (value: string) => void;
  setEndpointHost: (value: string) => void;
  setEndpointPort: (value: number) => void;
  setEndpointBasePath: (value: string) => void;
  setUsername: (value: string) => void;
  setPassword: (value: string) => void;
}

async function defaultPickDownloadDir(): Promise<string | null> {
  try {
    const selected = await openDialog({ directory: true, multiple: false });
    return typeof selected === 'string' && selected.trim() !== '' ? selected : null;
  } catch {
    return null;
  }
}

export function createSettingsTorrentState(deps: SettingsTorrentDeps = {}): SettingsTorrentState {
  const read = deps.get ?? (() => defaultGetSettings());
  const write = deps.save ?? ((input: TorrentSettingsInput) => defaultSaveSettings(input));
  const writeCredentials =
    deps.saveCredentials ?? ((input: TorrentCredentialsInput) => defaultSaveCredentials(input));
  const removeCredentials = deps.clearCredentials ?? (() => defaultClearCredentials());
  const runTest = deps.testConnection ?? (() => defaultTestConnection());
  const readDirSize = deps.getDownloadDirSize ?? (() => defaultGetDownloadDirSize());
  const pickDir = deps.pickDownloadDir ?? defaultPickDownloadDir;
  const translate = (key: MessageKey, params?: Record<string, string | number>): string =>
    (deps.t ?? ((k: MessageKey) => k))(key, params);
  const notify = (kind: 'success' | 'error', message: string): void =>
    (deps.pushToast ?? defaultPushToast)(kind, message);

  let enabled = $state(false);
  let consentAcknowledged = $state(false);
  let allowLan = $state(false);
  let scheme = $state<TorrentScheme>(TORRENT_DEFAULT_SCHEME);
  let endpointHost = $state(TORRENT_DEFAULT_HOST);
  let endpointPort = $state(TORRENT_DEFAULT_PORT);
  let endpointBasePath = $state(TORRENT_DEFAULT_BASE_PATH);
  let engine = $state<TorrentEngine>(TORRENT_DEFAULT_ENGINE);
  let builtinDownloadDir = $state('');
  let builtinDefaultDownloadDir = $state('');
  let downloadDirSizeBytes = $state<number | null>(null);
  let builtinListenPort = $state(TORRENT_DEFAULT_BUILTIN_LISTEN_PORT);
  let builtinDht = $state(true);
  let builtinLsd = $state(false);
  let builtinUpnp = $state(false);
  let builtinSeedPolicy = $state<TorrentSeedPolicy>(TORRENT_DEFAULT_SEED_POLICY);
  let seedRatioLimit = $state<number | null>(null);
  let seedTimeLimitMinutes = $state<number | null>(null);
  let builtinDownloadRateCapBps = $state(0);
  let builtinUploadRateCapBps = $state(0);
  let builtinSocksProxyUrl = $state('');
  let builtinBindIp = $state('');
  let username = $state('');
  let password = $state('');
  let hasStoredUsername = $state(false);
  let hasStoredPassword = $state(false);
  let isLoading = $state(true);
  let isSavingSettings = $state(false);
  let isSavingCredentials = $state(false);
  let isTesting = $state(false);
  let testResult = $state<TorrentConnectionResult | null>(null);
  let lastErrorKey = $state<MessageKey | null>(null);
  let lastSaved: TorrentSettings = { ...DEFAULT_TORRENT_SETTINGS };

  function builtinInputSnapshot(): Pick<
    TorrentSettingsInput,
    | 'builtinDownloadDir'
    | 'builtinListenPort'
    | 'builtinDht'
    | 'builtinLsd'
    | 'builtinUpnp'
    | 'builtinSeedPolicy'
    | 'seedRatioLimit'
    | 'seedTimeLimitMinutes'
    | 'builtinDownloadRateCapBps'
    | 'builtinUploadRateCapBps'
    | 'builtinSocksProxyUrl'
    | 'builtinBindIp'
  > {
    const trimmedSocks = builtinSocksProxyUrl.trim();
    const trimmedBindIp = builtinBindIp.trim();
    return {
      builtinDownloadDir: builtinDownloadDir.trim(),
      builtinListenPort,
      builtinDht,
      builtinLsd,
      builtinUpnp,
      builtinSeedPolicy,
      seedRatioLimit,
      seedTimeLimitMinutes,
      builtinDownloadRateCapBps,
      builtinUploadRateCapBps,
      builtinSocksProxyUrl: trimmedSocks === '' ? null : trimmedSocks,
      builtinBindIp: trimmedBindIp === '' ? null : trimmedBindIp,
    };
  }

  function applyLoaded(settings: TorrentSettings, resetCredentialInputs = false): void {
    lastSaved = settings;
    enabled = settings.enabled;
    consentAcknowledged = settings.consentAcknowledged;
    allowLan = settings.allowLan;
    scheme = settings.scheme;
    endpointHost = settings.endpointHost;
    endpointPort = settings.endpointPort;
    endpointBasePath = settings.endpointBasePath;
    engine = settings.engine;
    builtinDownloadDir = settings.builtinDownloadDir;
    builtinDefaultDownloadDir = settings.builtinDefaultDownloadDir;
    builtinListenPort = settings.builtinListenPort;
    builtinDht = settings.builtinDht;
    builtinLsd = settings.builtinLsd;
    builtinUpnp = settings.builtinUpnp;
    builtinSeedPolicy = settings.builtinSeedPolicy;
    seedRatioLimit = settings.seedRatioLimit;
    seedTimeLimitMinutes = settings.seedTimeLimitMinutes;
    builtinDownloadRateCapBps = settings.builtinDownloadRateCapBps;
    builtinUploadRateCapBps = settings.builtinUploadRateCapBps;
    builtinSocksProxyUrl = settings.builtinSocksProxyUrl ?? '';
    builtinBindIp = settings.builtinBindIp ?? '';
    hasStoredUsername = settings.hasStoredUsername;
    hasStoredPassword = settings.hasStoredPassword;
    if (resetCredentialInputs) {
      username = '';
      password = '';
    }
  }

  function currentInput(overrides: Partial<TorrentSettingsInput> = {}): TorrentSettingsInput {
    return {
      enabled,
      scheme,
      endpointHost: endpointHost.trim(),
      endpointPort,
      endpointBasePath: endpointBasePath.trim(),
      allowLan,
      consentAcknowledged,
      engine,
      ...builtinInputSnapshot(),
      ...overrides,
    };
  }

  async function refreshDownloadDirSize(): Promise<void> {
    try {
      downloadDirSizeBytes = await readDirSize();
    } catch {
      downloadDirSizeBytes = null;
    }
  }

  async function persist(
    overrides: Partial<TorrentSettingsInput>,
    fallbackToSavedEndpoint: boolean,
  ): Promise<TorrentSettings | null> {
    let input = currentInput(overrides);
    let invalid = validateTorrentEndpoint(input);
    let builtinInvalid = validateBuiltinSettings(input);
    if ((invalid !== null || builtinInvalid !== null) && fallbackToSavedEndpoint) {
      input = {
        ...input,
        scheme: lastSaved.scheme,
        endpointHost: lastSaved.endpointHost,
        endpointPort: lastSaved.endpointPort,
        endpointBasePath: lastSaved.endpointBasePath,
        builtinDownloadDir: lastSaved.builtinDownloadDir,
        builtinListenPort: lastSaved.builtinListenPort,
        builtinDht: lastSaved.builtinDht,
        builtinLsd: lastSaved.builtinLsd,
        builtinUpnp: lastSaved.builtinUpnp,
        builtinSeedPolicy: lastSaved.builtinSeedPolicy,
        seedRatioLimit: lastSaved.seedRatioLimit,
        seedTimeLimitMinutes: lastSaved.seedTimeLimitMinutes,
        builtinDownloadRateCapBps: lastSaved.builtinDownloadRateCapBps,
        builtinUploadRateCapBps: lastSaved.builtinUploadRateCapBps,
        builtinSocksProxyUrl: lastSaved.builtinSocksProxyUrl,
        builtinBindIp: lastSaved.builtinBindIp,
      };
      invalid = validateTorrentEndpoint(input);
      builtinInvalid = validateBuiltinSettings(input);
    }
    if (invalid !== null) {
      lastErrorKey = endpointValidationMessageKey(invalid);
      notify('error', translate(lastErrorKey));
      return null;
    }
    if (builtinInvalid !== null) {
      lastErrorKey = builtinValidationMessageKey(builtinInvalid);
      notify('error', translate(lastErrorKey));
      return null;
    }
    if (input.enabled && !input.consentAcknowledged) {
      lastErrorKey = 'settings.torrent.ackRequired';
      notify('error', translate(lastErrorKey));
      return null;
    }
    isSavingSettings = true;
    try {
      const saved = normalizeTorrentSettings(await write(input));
      applyLoaded(saved);
      lastErrorKey = null;
      void refreshDownloadDirSize();
      return saved;
    } catch (e) {
      lastErrorKey = 'settings.torrent.saveFailed';
      notify('error', e instanceof Error ? e.message : translate('settings.torrent.saveFailed'));
      return null;
    } finally {
      isSavingSettings = false;
    }
  }

  async function persistCredentials(): Promise<TorrentCredentialsStatus | null> {
    const trimmed = username.trim();
    if (trimmed === '') {
      lastErrorKey = 'settings.torrent.credentials.usernameRequired';
      notify('error', translate('settings.torrent.credentials.usernameRequired'));
      return null;
    }
    isSavingCredentials = true;
    try {
      const status = normalizeCredentialStatus(
        await writeCredentials({ username: trimmed, password }),
      );
      hasStoredUsername = status.hasStoredUsername;
      hasStoredPassword = status.hasStoredPassword;
      username = '';
      password = '';
      lastErrorKey = null;
      return status;
    } catch (e) {
      lastErrorKey = 'settings.torrent.credentials.saveFailed';
      notify(
        'error',
        e instanceof Error ? e.message : translate('settings.torrent.credentials.saveFailed'),
      );
      return null;
    } finally {
      isSavingCredentials = false;
    }
  }

  async function refresh(): Promise<void> {
    isLoading = true;
    try {
      applyLoaded(normalizeTorrentSettings(await read()), true);
    } catch {
      applyLoaded({ ...DEFAULT_TORRENT_SETTINGS }, true);
    } finally {
      isLoading = false;
    }
    void refreshDownloadDirSize();
  }

  async function handleToggleEnabled(next: boolean): Promise<void> {
    if (isSavingSettings || isLoading) return;
    if (next && !consentAcknowledged) {
      lastErrorKey = 'settings.torrent.ackRequired';
      notify('error', translate('settings.torrent.ackRequired'));
      return;
    }
    lastErrorKey = null;
    if (!next) {
      await persist({ enabled: false }, true);
      return;
    }
    await persist({ enabled: true }, false);
  }

  async function handleToggleConsentAcknowledged(next: boolean): Promise<void> {
    if (isSavingSettings || isLoading) return;
    lastErrorKey = null;
    const overrides: Partial<TorrentSettingsInput> = next
      ? { consentAcknowledged: true }
      : { consentAcknowledged: false, enabled: false };
    await persist(overrides, !next);
  }

  async function handleToggleAllowLan(next: boolean): Promise<void> {
    if (isSavingSettings || isLoading) return;
    lastErrorKey = null;
    await persist({ allowLan: next }, false);
  }

  async function handleSaveSettings(): Promise<void> {
    if (isSavingSettings || isLoading) return;
    lastErrorKey = null;
    await persist({}, false);
  }

  async function handleSaveCredentials(): Promise<void> {
    if (isSavingCredentials || isLoading) return;
    lastErrorKey = null;
    await persistCredentials();
  }

  async function handleClearCredentials(): Promise<void> {
    if (isSavingCredentials || isLoading) return;
    lastErrorKey = null;
    isSavingCredentials = true;
    try {
      const status = normalizeCredentialStatus(await removeCredentials());
      hasStoredUsername = status.hasStoredUsername;
      hasStoredPassword = status.hasStoredPassword;
      username = '';
      password = '';
    } catch (e) {
      lastErrorKey = 'settings.torrent.credentials.clearFailed';
      notify(
        'error',
        e instanceof Error ? e.message : translate('settings.torrent.credentials.clearFailed'),
      );
    } finally {
      isSavingCredentials = false;
    }
  }

  async function handleTestConnection(): Promise<void> {
    if (isTesting || isSavingSettings || isSavingCredentials || isLoading) return;
    lastErrorKey = null;
    testResult = null;
    const invalid = validateTorrentEndpoint({ endpointHost, endpointPort, endpointBasePath });
    if (invalid !== null) {
      lastErrorKey = endpointValidationMessageKey(invalid);
      notify('error', translate(lastErrorKey));
      return;
    }
    const builtinInvalid = validateBuiltinSettings(currentInput());
    if (builtinInvalid !== null) {
      lastErrorKey = builtinValidationMessageKey(builtinInvalid);
      notify('error', translate(lastErrorKey));
      return;
    }
    if (engine === 'utorrent' && username.trim() === '' && password !== '') {
      lastErrorKey = 'settings.torrent.credentials.usernameRequired';
      notify('error', translate(lastErrorKey));
      return;
    }
    isTesting = true;
    try {
      const saved = await persist({}, false);
      if (saved === null) return;
      if (saved.engine === 'utorrent' && username.trim() !== '') {
        const savedCredentials = await persistCredentials();
        if (savedCredentials === null) return;
      }
      try {
        testResult = normalizeConnectionResult(await runTest());
      } catch (e) {
        testResult = {
          status: 'internalError',
          detail: e instanceof Error ? e.message : null,
        };
      }
    } finally {
      isTesting = false;
    }
  }

  async function handleBrowseDownloadDir(): Promise<void> {
    if (isLoading || isSavingSettings || isTesting) return;
    const picked = await pickDir();
    if (picked !== null) {
      builtinDownloadDir = picked;
      lastErrorKey = null;
    }
  }

  function setEngine(value: TorrentEngine): void {
    engine = value === 'utorrent' ? 'utorrent' : 'builtin';
    lastErrorKey = null;
    testResult = null;
  }

  function setScheme(value: TorrentScheme): void {
    scheme = value === 'https' ? 'https' : 'http';
    lastErrorKey = null;
  }

  function setBuiltinDownloadDir(value: string): void {
    builtinDownloadDir = value;
    lastErrorKey = null;
  }

  function setBuiltinListenPort(value: number): void {
    builtinListenPort = value;
    lastErrorKey = null;
  }

  function setBuiltinDht(value: boolean): void {
    builtinDht = value;
    lastErrorKey = null;
  }

  function setBuiltinLsd(value: boolean): void {
    builtinLsd = value;
    lastErrorKey = null;
  }

  function setBuiltinUpnp(value: boolean): void {
    builtinUpnp = value;
    lastErrorKey = null;
  }

  function setBuiltinSeedPolicy(value: TorrentSeedPolicy): void {
    if (value === 'keep-seeding' || value === 'remove-and-delete-after-import') {
      builtinSeedPolicy = value;
    } else {
      builtinSeedPolicy = 'stop-after-import';
    }
    lastErrorKey = null;
  }

  function setSeedRatioLimit(value: number | null): void {
    seedRatioLimit = value;
    lastErrorKey = null;
  }

  function setSeedTimeLimitMinutes(value: number | null): void {
    seedTimeLimitMinutes = value;
    lastErrorKey = null;
  }

  function setBuiltinDownloadRateCapBps(value: number): void {
    builtinDownloadRateCapBps = value;
    lastErrorKey = null;
  }

  function setBuiltinUploadRateCapBps(value: number): void {
    builtinUploadRateCapBps = value;
    lastErrorKey = null;
  }

  function setBuiltinDownloadRateCapKbps(value: number): void {
    builtinDownloadRateCapBps = kbpsToBps(value);
    lastErrorKey = null;
  }

  function setBuiltinUploadRateCapKbps(value: number): void {
    builtinUploadRateCapBps = kbpsToBps(value);
    lastErrorKey = null;
  }

  function setBuiltinSocksProxyUrl(value: string): void {
    builtinSocksProxyUrl = value;
    lastErrorKey = null;
  }

  function setBuiltinBindIp(value: string): void {
    builtinBindIp = value;
    lastErrorKey = null;
  }

  function setEndpointHost(value: string): void {
    endpointHost = value;
    lastErrorKey = null;
  }

  function setEndpointPort(value: number): void {
    endpointPort = value;
    lastErrorKey = null;
  }

  function setEndpointBasePath(value: string): void {
    endpointBasePath = value;
    lastErrorKey = null;
  }

  function setUsername(value: string): void {
    username = value;
    lastErrorKey = null;
  }

  function setPassword(value: string): void {
    password = value;
    lastErrorKey = null;
  }

  return {
    get enabled() {
      return enabled;
    },
    get consentAcknowledged() {
      return consentAcknowledged;
    },
    get allowLan() {
      return allowLan;
    },
    get scheme() {
      return scheme;
    },
    get endpointHost() {
      return endpointHost;
    },
    get endpointPort() {
      return endpointPort;
    },
    get endpointBasePath() {
      return endpointBasePath;
    },
    get endpointPreview() {
      return buildTorrentEndpoint({ scheme, endpointHost, endpointPort, endpointBasePath });
    },
    get endpointValidationError() {
      return validateTorrentEndpoint({ endpointHost, endpointPort, endpointBasePath });
    },
    get engine() {
      return engine;
    },
    get builtinDownloadDir() {
      return builtinDownloadDir;
    },
    get builtinDefaultDownloadDir() {
      return builtinDefaultDownloadDir;
    },
    get downloadDirSizeBytes() {
      return downloadDirSizeBytes;
    },
    get builtinListenPort() {
      return builtinListenPort;
    },
    get builtinDht() {
      return builtinDht;
    },
    get builtinLsd() {
      return builtinLsd;
    },
    get builtinUpnp() {
      return builtinUpnp;
    },
    get builtinSeedPolicy() {
      return builtinSeedPolicy;
    },
    get seedRatioLimit() {
      return seedRatioLimit;
    },
    get seedTimeLimitMinutes() {
      return seedTimeLimitMinutes;
    },
    get builtinDownloadRateCapBps() {
      return builtinDownloadRateCapBps;
    },
    get builtinUploadRateCapBps() {
      return builtinUploadRateCapBps;
    },
    get builtinDownloadRateCapKbps() {
      return bpsToKbps(builtinDownloadRateCapBps);
    },
    get builtinUploadRateCapKbps() {
      return bpsToKbps(builtinUploadRateCapBps);
    },
    get builtinSocksProxyUrl() {
      return builtinSocksProxyUrl;
    },
    get builtinBindIp() {
      return builtinBindIp;
    },
    get builtinValidationError() {
      return validateBuiltinSettings({
        builtinDownloadDir,
        builtinListenPort,
        builtinDownloadRateCapBps,
        builtinUploadRateCapBps,
        seedRatioLimit,
        seedTimeLimitMinutes,
        builtinSocksProxyUrl,
        builtinBindIp,
      });
    },
    get username() {
      return username;
    },
    get password() {
      return password;
    },
    get hasStoredUsername() {
      return hasStoredUsername;
    },
    get hasStoredPassword() {
      return hasStoredPassword;
    },
    get credentialsStatus(): CredentialsStatusKind {
      if (hasStoredUsername && hasStoredPassword) return 'stored';
      if (hasStoredUsername) return 'usernameOnly';
      return 'none';
    },
    get isLoading() {
      return isLoading;
    },
    get isSavingSettings() {
      return isSavingSettings;
    },
    get isSavingCredentials() {
      return isSavingCredentials;
    },
    get isTesting() {
      return isTesting;
    },
    get testResult() {
      return testResult;
    },
    get lastErrorKey() {
      return lastErrorKey;
    },
    refresh,
    handleToggleEnabled,
    handleToggleConsentAcknowledged,
    handleToggleAllowLan,
    handleSaveSettings,
    handleSaveCredentials,
    handleClearCredentials,
    handleTestConnection,
    handleBrowseDownloadDir,
    setEngine,
    setScheme,
    setBuiltinDownloadDir,
    setBuiltinListenPort,
    setBuiltinDht,
    setBuiltinLsd,
    setBuiltinUpnp,
    setBuiltinSeedPolicy,
    setSeedRatioLimit,
    setSeedTimeLimitMinutes,
    setBuiltinDownloadRateCapBps,
    setBuiltinUploadRateCapBps,
    setBuiltinDownloadRateCapKbps,
    setBuiltinUploadRateCapKbps,
    setBuiltinSocksProxyUrl,
    setBuiltinBindIp,
    setEndpointHost,
    setEndpointPort,
    setEndpointBasePath,
    setUsername,
    setPassword,
  };
}
