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

export const TORRENT_DEFAULT_SCHEME: TorrentScheme = 'http';
export const TORRENT_DEFAULT_HOST = '127.0.0.1';
export const TORRENT_DEFAULT_PORT = 8080;
export const TORRENT_DEFAULT_BASE_PATH = '/gui/';
export const TORRENT_DEFAULT_ENDPOINT = 'http://127.0.0.1:8080/gui/';
export const TORRENT_DEFAULT_ENGINE: TorrentEngine = 'builtin';
export const TORRENT_DEFAULT_BUILTIN_LISTEN_PORT = 0;
export const TORRENT_DEFAULT_SEED_POLICY: TorrentSeedPolicy = 'stop-after-import';
export const TORRENT_MAX_BUILTIN_DOWNLOAD_DIR_CHARS = 1024;
export const TORRENT_MAX_BUILTIN_RATE_CAP_BPS = 1_000_000_000;
export const TORRENT_MAX_BUILTIN_RATE_CAP_KBPS = Math.floor(
  TORRENT_MAX_BUILTIN_RATE_CAP_BPS / 1024,
);
export const TORRENT_MAX_SEED_RATIO_LIMIT = 100;
export const TORRENT_MAX_SEED_TIME_LIMIT_MINUTES = 525_600;

export type TorrentScheme = 'http' | 'https';
export type TorrentEngine = 'builtin' | 'utorrent';
export type TorrentSeedPolicy =
  'stop-after-import' | 'keep-seeding' | 'remove-and-delete-after-import';

export function kbpsToBps(kbps: number): number {
  if (!Number.isFinite(kbps) || kbps < 0) return -1;
  return Math.round(kbps * 1024);
}

export function bpsToKbps(bps: number): number {
  if (!Number.isFinite(bps) || bps <= 0) return 0;
  return Math.round(bps / 1024);
}

export type TorrentSettings = {
  enabled: boolean;
  scheme: TorrentScheme;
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
  seedRatioLimit: number | null;
  seedTimeLimitMinutes: number | null;
  builtinDownloadRateCapBps: number;
  builtinUploadRateCapBps: number;
  builtinSocksProxyUrl: string | null;
  builtinBindIp: string | null;
};

export type TorrentSettingsInput = {
  enabled: boolean;
  scheme?: TorrentScheme | null;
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
  seedRatioLimit?: number | null;
  seedTimeLimitMinutes?: number | null;
  builtinDownloadRateCapBps: number;
  builtinUploadRateCapBps: number;
  builtinSocksProxyUrl?: string | null;
  builtinBindIp?: string | null;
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

export type TorrentBuiltinValidationError =
  | 'portInvalid'
  | 'dirInvalid'
  | 'rateCapInvalid'
  | 'seedRatioInvalid'
  | 'seedTimeInvalid'
  | 'socksProxyInvalid'
  | 'bindIpInvalid';

export const DEFAULT_TORRENT_SETTINGS: TorrentSettings = {
  enabled: false,
  scheme: TORRENT_DEFAULT_SCHEME,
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
  seedRatioLimit: null,
  seedTimeLimitMinutes: null,
  builtinDownloadRateCapBps: 0,
  builtinUploadRateCapBps: 0,
  builtinSocksProxyUrl: null,
  builtinBindIp: null,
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

function parseScheme(raw: unknown): TorrentScheme {
  return raw === 'https' ? 'https' : 'http';
}

function parseSeedPolicy(raw: unknown): TorrentSeedPolicy {
  if (raw === 'keep-seeding') return 'keep-seeding';
  if (raw === 'remove-and-delete-after-import') return 'remove-and-delete-after-import';
  return 'stop-after-import';
}

function validSeedRatio(raw: unknown): raw is number {
  return (
    typeof raw === 'number' &&
    Number.isFinite(raw) &&
    raw >= 0 &&
    raw <= TORRENT_MAX_SEED_RATIO_LIMIT
  );
}

function validSeedTime(raw: unknown): raw is number {
  return (
    typeof raw === 'number' &&
    Number.isInteger(raw) &&
    raw >= 0 &&
    raw <= TORRENT_MAX_SEED_TIME_LIMIT_MINUTES
  );
}

function isValidIpv4(ip: string): boolean {
  const parts = ip.split('.');
  if (parts.length !== 4) return false;
  return parts.every((part) => {
    if (!/^\d{1,3}$/.test(part)) return false;
    const value = Number(part);
    return value >= 0 && value <= 255;
  });
}

function isValidIpv6(ip: string): boolean {
  if (!ip.includes(':')) return false;
  if (/[^0-9a-fA-F:]/.test(ip)) return false;
  const doubleColons = ip.split('::');
  if (doubleColons.length > 2) return false;
  const left = doubleColons[0] === '' ? [] : doubleColons[0].split(':');
  const right =
    doubleColons.length === 2 && doubleColons[1] !== '' ? doubleColons[1].split(':') : [];
  const allGroups = [...left, ...right];
  if (allGroups.some((g) => !/^[0-9a-fA-F]{1,4}$/.test(g))) return false;
  if (doubleColons.length === 2) {
    return allGroups.length < 8;
  }
  return allGroups.length === 8;
}

function isValidIp(ip: string): boolean {
  return isValidIpv4(ip) || isValidIpv6(ip);
}

function isValidSocksProxyUrl(url: string): boolean {
  if (/[\s\u0000-\u001f\u007f]/.test(url)) return false;
  if (!url.startsWith('socks5://') && !url.startsWith('socks5h://')) return false;
  const rest = url.slice(url.indexOf('://') + 3);
  return rest.length > 0 && !rest.startsWith('/');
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
  const socksProxy =
    typeof source.builtinSocksProxyUrl === 'string' && source.builtinSocksProxyUrl.trim() !== ''
      ? source.builtinSocksProxyUrl.trim()
      : null;
  const bindIp =
    typeof source.builtinBindIp === 'string' && source.builtinBindIp.trim() !== ''
      ? source.builtinBindIp.trim()
      : null;
  const seedRatioLimit =
    validSeedRatio(source.seedRatioLimit) && source.seedRatioLimit > 0
      ? source.seedRatioLimit
      : null;
  const seedTimeLimitMinutes =
    validSeedTime(source.seedTimeLimitMinutes) && source.seedTimeLimitMinutes > 0
      ? source.seedTimeLimitMinutes
      : null;
  return {
    enabled: source.enabled === true && consentAcknowledged,
    scheme: parseScheme(source.scheme),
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
    builtinSeedPolicy: parseSeedPolicy(source.builtinSeedPolicy),
    seedRatioLimit,
    seedTimeLimitMinutes,
    builtinDownloadRateCapBps: validRateCap(source.builtinDownloadRateCapBps)
      ? source.builtinDownloadRateCapBps
      : 0,
    builtinUploadRateCapBps: validRateCap(source.builtinUploadRateCapBps)
      ? source.builtinUploadRateCapBps
      : 0,
    builtinSocksProxyUrl: socksProxy,
    builtinBindIp: bindIp,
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
  seedRatioLimit?: number | null;
  seedTimeLimitMinutes?: number | null;
  builtinSocksProxyUrl?: string | null;
  builtinBindIp?: string | null;
}): TorrentBuiltinValidationError | null {
  if (!validBuiltinPort(input.builtinListenPort)) return 'portInvalid';
  if (
    !validRateCap(input.builtinDownloadRateCapBps) ||
    !validRateCap(input.builtinUploadRateCapBps)
  ) {
    return 'rateCapInvalid';
  }
  if (input.seedRatioLimit != null && !validSeedRatio(input.seedRatioLimit)) {
    return 'seedRatioInvalid';
  }
  if (input.seedTimeLimitMinutes != null && !validSeedTime(input.seedTimeLimitMinutes)) {
    return 'seedTimeInvalid';
  }
  const socks = (input.builtinSocksProxyUrl ?? '').trim();
  if (socks !== '' && !isValidSocksProxyUrl(socks)) {
    return 'socksProxyInvalid';
  }
  const bindIp = (input.builtinBindIp ?? '').trim();
  if (bindIp !== '' && !isValidIp(bindIp)) {
    return 'bindIpInvalid';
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
  scheme?: TorrentScheme | null;
  endpointHost: string;
  endpointPort: number;
  endpointBasePath: string;
}): string {
  const scheme = parseScheme(input.scheme);
  const host = input.endpointHost.trim();
  const path = normalizeBasePath(input.endpointBasePath);
  return `${scheme}://${host}:${input.endpointPort}${path}`;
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
  const trimmedSocks = (input.builtinSocksProxyUrl ?? '').trim();
  const trimmedBindIp = (input.builtinBindIp ?? '').trim();
  const payload: TorrentSettingsInput = {
    enabled: input.enabled,
    scheme: parseScheme(input.scheme),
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
    builtinSeedPolicy: parseSeedPolicy(input.builtinSeedPolicy),
    seedRatioLimit:
      input.seedRatioLimit != null && input.seedRatioLimit > 0 ? input.seedRatioLimit : null,
    seedTimeLimitMinutes:
      input.seedTimeLimitMinutes != null && input.seedTimeLimitMinutes > 0
        ? input.seedTimeLimitMinutes
        : null,
    builtinDownloadRateCapBps: input.builtinDownloadRateCapBps,
    builtinUploadRateCapBps: input.builtinUploadRateCapBps,
    builtinSocksProxyUrl: trimmedSocks === '' ? null : trimmedSocks,
    builtinBindIp: trimmedBindIp === '' ? null : trimmedBindIp,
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

export async function getTorrentDownloadDirSize(
  deps: TorrentSettingsDeps = {},
): Promise<number | null> {
  const runInvoke = deps.invoke ?? defaultInvoke;
  try {
    const raw = await runInvoke('getTorrentDownloadDirSize');
    return typeof raw === 'number' && Number.isFinite(raw) && raw >= 0 ? raw : null;
  } catch {
    return null;
  }
}
