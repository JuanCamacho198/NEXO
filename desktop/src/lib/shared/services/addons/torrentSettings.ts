/**
 * Desktop torrent settings service + live master-switch cache.
 *
 * Non-secret settings and credentials live in the Rust backend: settings in
 * `app_settings` (reserved `torrent.*` keys managed only by the dedicated
 * commands) and credentials only in the DPAPI-backed CredentialStore. The
 * renderer renders what `getTorrentSettings` / `saveTorrentSettings` return;
 * the endpoint guard and the master-switch consent invariant are enforced in
 * Rust, so a renderer-side value can never bypass them.
 *
 * `isTorrentMasterEnabled` is the fail-closed live getter wired into
 * `liveComposite` -> `AddonFanoutCatalogProvider`; it is false until the
 * persisted settings hydrate, updates on every successful save, and turning
 * the master switch off triggers the global torrent withdrawal seam.
 */
import { invoke } from '@tauri-apps/api/core';
import { stopAllTorrents as defaultStopAllTorrents } from './torrentTransfers';

export const TORRENT_DEFAULT_HOST = '127.0.0.1';
export const TORRENT_DEFAULT_PORT = 8080;
export const TORRENT_DEFAULT_BASE_PATH = '/gui/';
export const TORRENT_DEFAULT_ENDPOINT = 'http://127.0.0.1:8080/gui/';
export const TORRENT_DEFAULT_ENGINE: TorrentEngine = 'builtin';
export const TORRENT_DEFAULT_BUILTIN_LISTEN_PORT = 0;
export const TORRENT_DEFAULT_SEED_POLICY: TorrentSeedPolicy = 'stop-after-import';
export const TORRENT_MAX_BUILTIN_DOWNLOAD_DIR_CHARS = 1024;
export const TORRENT_MAX_BUILTIN_RATE_CAP_BPS = 1_000_000_000;

export type TorrentEngine = 'builtin' | 'utorrent';
export type TorrentSeedPolicy = 'stop-after-import' | 'keep-seeding';

export type TorrentSettings = {
  enabled: boolean;
  endpointHost: string;
  endpointPort: number;
  endpointBasePath: string;
  allowLan: boolean;
  consentAcknowledged: boolean;
  hasStoredUsername: boolean;
  hasStoredPassword: boolean;
  engine: TorrentEngine;
  /** Custom builtin folder; empty string means the server-resolved default. */
  builtinDownloadDir: string;
  /** Server-resolved default folder (`<app_data>/torrents`). */
  builtinDefaultDownloadDir: string;
  builtinListenPort: number;
  builtinDht: boolean;
  builtinLsd: boolean;
  builtinUpnp: boolean;
  builtinSeedPolicy: TorrentSeedPolicy;
  builtinDownloadRateCapBps: number;
  builtinUploadRateCapBps: number;
};

export type TorrentSettingsInput = {
  enabled: boolean;
  endpointHost: string;
  endpointPort: number;
  endpointBasePath: string;
  allowLan: boolean;
  consentAcknowledged: boolean;
  engine: TorrentEngine;
  builtinDownloadDir: string;
  builtinListenPort: number;
  builtinDht: boolean;
  builtinLsd: boolean;
  builtinUpnp: boolean;
  builtinSeedPolicy: TorrentSeedPolicy;
  builtinDownloadRateCapBps: number;
  builtinUploadRateCapBps: number;
};

export type TorrentCredentialsInput = {
  username: string;
  /** Empty string stores a blank password; omitted preserves the stored one. */
  password?: string;
};

export type TorrentCredentialsStatus = {
  hasStoredUsername: boolean;
  hasStoredPassword: boolean;
};

export type TorrentConnectionStatus =
  | 'ok'
  | 'endpointRejected'
  | 'authFailed'
  | 'unreachable'
  | 'connectionRefused'
  | 'timeout'
  | 'wrongPort'
  | 'badToken'
  | 'unexpectedStatus'
  | 'parseError'
  | 'responseTooLarge'
  | 'apiError'
  | 'invalidConfig'
  | 'invalidInput'
  | 'missingCredentials'
  | 'credentialStoreError'
  | 'internalError';

export type TorrentConnectionResult = {
  status: TorrentConnectionStatus;
  detail?: string | null;
};

export type TorrentEndpointValidationError =
  'hostRequired' | 'hostInvalid' | 'portInvalid' | 'basePathInvalid';

export type TorrentBuiltinValidationError = 'portInvalid' | 'dirInvalid' | 'rateCapInvalid';

export const DEFAULT_TORRENT_SETTINGS: TorrentSettings = {
  enabled: false,
  endpointHost: TORRENT_DEFAULT_HOST,
  endpointPort: TORRENT_DEFAULT_PORT,
  endpointBasePath: TORRENT_DEFAULT_BASE_PATH,
  allowLan: false,
  consentAcknowledged: false,
  hasStoredUsername: false,
  hasStoredPassword: false,
  engine: TORRENT_DEFAULT_ENGINE,
  builtinDownloadDir: '',
  builtinDefaultDownloadDir: '',
  builtinListenPort: TORRENT_DEFAULT_BUILTIN_LISTEN_PORT,
  builtinDht: true,
  builtinLsd: false,
  builtinUpnp: false,
  builtinSeedPolicy: TORRENT_DEFAULT_SEED_POLICY,
  builtinDownloadRateCapBps: 0,
  builtinUploadRateCapBps: 0,
};

export type TorrentInvoke = (command: string, args?: Record<string, unknown>) => Promise<unknown>;

export type TorrentSettingsDeps = {
  invoke?: TorrentInvoke;
  stopAll?: () => void | Promise<void>;
};

function defaultInvoke(command: string, args?: Record<string, unknown>): Promise<unknown> {
  return args === undefined ? invoke<unknown>(command) : invoke<unknown>(command, args);
}

let liveMasterEnabled = false;

/** Fail-closed live master switch for AddonCatalogProvider gating. */
export function isTorrentMasterEnabled(): boolean {
  return liveMasterEnabled;
}

/** Reset the module-level live cache between tests. */
export function resetTorrentMasterSwitchForTests(): void {
  liveMasterEnabled = false;
}

function applySettings(settings: TorrentSettings): void {
  liveMasterEnabled = settings.enabled;
}

function validPort(raw: unknown): raw is number {
  return typeof raw === 'number' && Number.isInteger(raw) && raw >= 1 && raw <= 65535;
}

function validBuiltinPort(raw: unknown): raw is number {
  return typeof raw === 'number' && Number.isInteger(raw) && raw >= 0 && raw <= 65535;
}

function validRateCap(raw: unknown): raw is number {
  return (
    typeof raw === 'number' &&
    Number.isInteger(raw) &&
    raw >= 0 &&
    raw <= TORRENT_MAX_BUILTIN_RATE_CAP_BPS
  );
}

/** Defensive parse of backend DTOs; any unexpected shape fails closed to off. */
export function normalizeTorrentSettings(raw: unknown): TorrentSettings {
  const source = (raw && typeof raw === 'object' ? raw : {}) as Record<string, unknown>;
  const consentAcknowledged = source.consentAcknowledged === true;
  const host =
    typeof source.endpointHost === 'string' && source.endpointHost.trim() !== ''
      ? source.endpointHost.trim()
      : TORRENT_DEFAULT_HOST;
  const basePath =
    typeof source.endpointBasePath === 'string' && source.endpointBasePath.trim() !== ''
      ? source.endpointBasePath.trim()
      : TORRENT_DEFAULT_BASE_PATH;
  return {
    enabled: source.enabled === true && consentAcknowledged,
    endpointHost: host,
    endpointPort: validPort(source.endpointPort) ? source.endpointPort : TORRENT_DEFAULT_PORT,
    endpointBasePath: basePath,
    allowLan: source.allowLan === true,
    consentAcknowledged,
    hasStoredUsername: source.hasStoredUsername === true,
    hasStoredPassword: source.hasStoredPassword === true,
    engine: source.engine === 'utorrent' ? 'utorrent' : 'builtin',
    builtinDownloadDir:
      typeof source.builtinDownloadDir === 'string' ? source.builtinDownloadDir.trim() : '',
    builtinDefaultDownloadDir:
      typeof source.builtinDefaultDownloadDir === 'string'
        ? source.builtinDefaultDownloadDir.trim()
        : '',
    builtinListenPort: validBuiltinPort(source.builtinListenPort)
      ? source.builtinListenPort
      : TORRENT_DEFAULT_BUILTIN_LISTEN_PORT,
    builtinDht: source.builtinDht !== false,
    builtinLsd: source.builtinLsd === true,
    builtinUpnp: source.builtinUpnp === true,
    builtinSeedPolicy:
      source.builtinSeedPolicy === 'keep-seeding' ? 'keep-seeding' : 'stop-after-import',
    builtinDownloadRateCapBps: validRateCap(source.builtinDownloadRateCapBps)
      ? source.builtinDownloadRateCapBps
      : 0,
    builtinUploadRateCapBps: validRateCap(source.builtinUploadRateCapBps)
      ? source.builtinUploadRateCapBps
      : 0,
  };
}

export function normalizeCredentialStatus(raw: unknown): TorrentCredentialsStatus {
  const source = (raw && typeof raw === 'object' ? raw : {}) as Record<string, unknown>;
  return {
    hasStoredUsername: source.hasStoredUsername === true,
    hasStoredPassword: source.hasStoredPassword === true,
  };
}

const CONNECTION_STATUSES: readonly TorrentConnectionStatus[] = [
  'ok',
  'endpointRejected',
  'authFailed',
  'unreachable',
  'connectionRefused',
  'timeout',
  'wrongPort',
  'badToken',
  'unexpectedStatus',
  'parseError',
  'responseTooLarge',
  'apiError',
  'invalidConfig',
  'invalidInput',
  'missingCredentials',
  'credentialStoreError',
];

export function normalizeConnectionResult(raw: unknown): TorrentConnectionResult {
  const source = (raw && typeof raw === 'object' ? raw : {}) as Record<string, unknown>;
  const status =
    typeof source.status === 'string' &&
    (CONNECTION_STATUSES as readonly string[]).includes(source.status)
      ? (source.status as TorrentConnectionStatus)
      : 'internalError';
  const detail = typeof source.detail === 'string' ? source.detail : null;
  return { status, detail };
}

function normalizeBasePath(raw: string): string {
  let path = raw.trim();
  if (path === '' || path === '/') return TORRENT_DEFAULT_BASE_PATH;
  if (!path.startsWith('/')) path = `/${path}`;
  if (!path.endsWith('/')) path = `${path}/`;
  return path;
}

/** Mirrors the Rust-side host/port/base-path validation for immediate UI feedback. */
export function validateTorrentEndpoint(input: {
  endpointHost: string;
  endpointPort: number;
  endpointBasePath: string;
}): TorrentEndpointValidationError | null {
  const host = input.endpointHost.trim();
  if (host === '') return 'hostRequired';
  if (host.length > 255) return 'hostInvalid';
  if (/[\s\u0000-\u001f\u007f]/.test(host)) return 'hostInvalid';
  if (/[/\\?#@]/.test(host)) return 'hostInvalid';
  if (host.includes(':') && !(host.startsWith('[') && host.endsWith(']'))) return 'hostInvalid';

  if (!validPort(input.endpointPort)) return 'portInvalid';

  const basePath = input.endpointBasePath.trim();
  if (basePath === '' || basePath === '/') return null;
  if (basePath.length > 256) return 'basePathInvalid';
  if (/[\s\\?#\u0000-\u001f\u007f]/.test(basePath)) return 'basePathInvalid';
  if (basePath.split('/').some((segment) => segment === '..')) return 'basePathInvalid';
  return null;
}

/** Mirrors the Rust-side builtin setting bounds for immediate UI feedback. */
export function validateBuiltinSettings(input: {
  builtinDownloadDir: string;
  builtinListenPort: number;
  builtinDownloadRateCapBps: number;
  builtinUploadRateCapBps: number;
}): TorrentBuiltinValidationError | null {
  if (!validBuiltinPort(input.builtinListenPort)) return 'portInvalid';
  if (
    !validRateCap(input.builtinDownloadRateCapBps) ||
    !validRateCap(input.builtinUploadRateCapBps)
  ) {
    return 'rateCapInvalid';
  }
  const dir = input.builtinDownloadDir.trim();
  if (dir === '') return null;
  if (dir.length > TORRENT_MAX_BUILTIN_DOWNLOAD_DIR_CHARS) return 'dirInvalid';
  if (/[\u0000-\u001f\u007f]/.test(dir)) return 'dirInvalid';
  if (dir.startsWith('\\\\?\\') || dir.startsWith('\\\\.\\')) return 'dirInvalid';
  if (dir.split(/[\\/]/).some((segment) => segment === '..' || segment === '.')) {
    return 'dirInvalid';
  }
  const isAbsolute = /^([a-zA-Z]:[\\/]|[\\/])/.test(dir);
  if (!isAbsolute) return 'dirInvalid';
  const hasNormalSegment = dir
    .replace(/^[a-zA-Z]:/, '')
    .split(/[\\/]/)
    .some((segment) => segment !== '');
  if (!hasNormalSegment) return 'dirInvalid';
  return null;
}

export function buildTorrentEndpoint(input: {
  endpointHost: string;
  endpointPort: number;
  endpointBasePath: string;
}): string {
  const host = input.endpointHost.trim();
  const path = normalizeBasePath(input.endpointBasePath);
  return `http://${host}:${input.endpointPort}${path}`;
}

export async function getTorrentSettings(deps: TorrentSettingsDeps = {}): Promise<TorrentSettings> {
  const runInvoke = deps.invoke ?? defaultInvoke;
  try {
    const raw = await runInvoke('getTorrentSettings');
    const settings = normalizeTorrentSettings(raw);
    applySettings(settings);
    return settings;
  } catch {
    applySettings(DEFAULT_TORRENT_SETTINGS);
    return { ...DEFAULT_TORRENT_SETTINGS };
  }
}

/** Load the persisted master switch into the live gating cache at startup. */
export async function hydrateTorrentMasterSwitch(deps: TorrentSettingsDeps = {}): Promise<void> {
  await getTorrentSettings(deps);
}

async function triggerStopAll(deps: TorrentSettingsDeps): Promise<void> {
  const stop = deps.stopAll ?? defaultStopAllTorrents;
  try {
    await stop();
  } catch {
    // Master switch off remains persisted even if a controller fails.
  }
}

export async function saveTorrentSettings(
  input: TorrentSettingsInput,
  deps: TorrentSettingsDeps = {},
): Promise<TorrentSettings> {
  const validationError = validateTorrentEndpoint(input);
  if (validationError !== null) {
    throw new Error(`invalid torrent endpoint: ${validationError}`);
  }
  const builtinError = validateBuiltinSettings(input);
  if (builtinError !== null) {
    throw new Error(`invalid builtin torrent settings: ${builtinError}`);
  }
  if (input.enabled && !input.consentAcknowledged) {
    throw new Error('torrent support requires consent acknowledgement');
  }
  const runInvoke = deps.invoke ?? defaultInvoke;
  const previousEnabled = liveMasterEnabled;
  const payload: TorrentSettingsInput = {
    enabled: input.enabled,
    endpointHost: input.endpointHost.trim(),
    endpointPort: input.endpointPort,
    endpointBasePath: input.endpointBasePath.trim(),
    allowLan: input.allowLan,
    consentAcknowledged: input.consentAcknowledged,
    engine: input.engine === 'utorrent' ? 'utorrent' : 'builtin',
    builtinDownloadDir: input.builtinDownloadDir.trim(),
    builtinListenPort: input.builtinListenPort,
    builtinDht: input.builtinDht,
    builtinLsd: input.builtinLsd,
    builtinUpnp: input.builtinUpnp,
    builtinSeedPolicy:
      input.builtinSeedPolicy === 'keep-seeding' ? 'keep-seeding' : 'stop-after-import',
    builtinDownloadRateCapBps: input.builtinDownloadRateCapBps,
    builtinUploadRateCapBps: input.builtinUploadRateCapBps,
  };
  const raw = await runInvoke('saveTorrentSettings', { input: payload });
  const saved = normalizeTorrentSettings(raw);
  applySettings(saved);
  if (previousEnabled && !saved.enabled) {
    await triggerStopAll(deps);
  }
  return saved;
}

export async function saveTorrentCredentials(
  input: TorrentCredentialsInput,
  deps: TorrentSettingsDeps = {},
): Promise<TorrentCredentialsStatus> {
  const runInvoke = deps.invoke ?? defaultInvoke;
  const payload: Record<string, unknown> = { username: input.username.trim() };
  if (input.password !== undefined) payload.password = input.password;
  const raw = await runInvoke('saveTorrentCredentials', { input: payload });
  return normalizeCredentialStatus(raw);
}

export async function clearTorrentCredentials(
  deps: TorrentSettingsDeps = {},
): Promise<TorrentCredentialsStatus> {
  const runInvoke = deps.invoke ?? defaultInvoke;
  const raw = await runInvoke('clearTorrentCredentials');
  return normalizeCredentialStatus(raw);
}

export async function testTorrentConnection(
  deps: TorrentSettingsDeps = {},
): Promise<TorrentConnectionResult> {
  const runInvoke = deps.invoke ?? defaultInvoke;
  const raw = await runInvoke('testTorrentConnection');
  return normalizeConnectionResult(raw);
}
