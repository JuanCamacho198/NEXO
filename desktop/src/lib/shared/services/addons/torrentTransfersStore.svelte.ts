/**
 * Torrent transfers store (T11).
 *
 * Mirrors the Rust transfer registry over IPC: initial snapshot from
 * `getTorrentTransfers`, live snapshots on the `torrent-transfer://update`
 * Tauri event, and a bounded poll fallback (`pollTorrentTransfers`) when the
 * event listener is unavailable. Every mutation (start/pause/resume/cancel)
 * goes through the backend commands; the renderer never talks to a torrent
 * client directly and never auto-starts a transfer.
 */
import { invoke } from '@tauri-apps/api/core';
import { listen, type UnlistenFn } from '@tauri-apps/api/event';
import type { MessageKey } from '$lib/shared/i18n/messages.en';
export const TORRENT_TRANSFER_EVENT = 'torrent-transfer://update';
export const TORRENT_TRANSFER_POLL_MS = 4000;
export type TorrentTransferStatus =
  | 'resolving_metadata'
  | 'queued'
  | 'downloading'
  | 'seeding'
  | 'error'
  | 'paused'
  | 'checking'
  | 'done';
export type TorrentImportStatus = 'pending' | 'imported' | 'not_found' | 'error';
const IMPORT_STATUSES: readonly TorrentImportStatus[] = [
  'pending',
  'imported',
  'not_found',
  'error',
];
const STATUSES: readonly TorrentTransferStatus[] = [
  'resolving_metadata',
  'queued',
  'downloading',
  'seeding',
  'error',
  'paused',
  'checking',
  'done',
];
export interface TorrentFileDto {
  index: number;
  name: string;
  sizeBytes: number;
  downloadedBytes: number;
  selected: boolean;
  isReadableBook: boolean;
}
export interface TorrentTransfer {
  infoHash: string;
  addonId: string;
  bookId?: string;
  name?: string;
  title?: string;
  formatHint?: string;
  fileIdx?: number;
  fileMustInclude?: string;
  sources: string[];
  status: TorrentTransferStatus;
  progressPercent: number;
  downloadedBytes: number;
  totalBytes: number;
  downloadSpeedBps: number;
  uploadSpeedBps: number;
  etaSeconds: number;
  peersConnected?: number | null;
  peersSeen?: number | null;
  errorCode?: string;
  errorMessage?: string | null;
  warningCode?: string;
  importStatus?: TorrentImportStatus;
  importErrorCode?: string;
  importBookId?: string;
  importFileName?: string;
  addedAt: number;
  updatedAt: number;
}
export interface StartTorrentTransferInput {
  addonId: string;
  bookId?: string;
  infoHash: string;
  name?: string;
  title?: string;
  formatHint?: string;
  fileIdx?: number;
  fileMustInclude?: string;
  sources: string[];
}
export interface TorrentTransferErrorInfo {
  code: string;
  message: string;
  recoverable: boolean;
}
export type TorrentTransferInvoke = <T>(
  command: string,
  args?: Record<string, unknown>,
) => Promise<T>;
export type TorrentTransferListen = (
  event: string,
  handler: (event: { payload: unknown }) => void,
) => Promise<UnlistenFn>;
export interface TorrentTransfersDeps {
  invoke?: TorrentTransferInvoke;
  listen?: TorrentTransferListen;
}
export function isTorrentTransferActive(status: TorrentTransferStatus): boolean {
  return (
    status === 'resolving_metadata' ||
    status === 'queued' ||
    status === 'downloading' ||
    status === 'checking' ||
    status === 'seeding'
  );
}
export function isTransferBadgeWorthy(transfer: TorrentTransfer): boolean {
  return (
    isTorrentTransferActive(transfer.status) ||
    transfer.status === 'error' ||
    transfer.importStatus === 'imported'
  );
}
export function shouldShowImportState(transfer: TorrentTransfer): boolean {
  if (transfer.importStatus === undefined) return false;
  return (
    transfer.status === 'done' ||
    transfer.status === 'seeding' ||
    (transfer.status === 'paused' && transfer.progressPercent >= 100) ||
    transfer.importStatus !== 'pending'
  );
}
export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let value = bytes;
  let unitIdx = 0;
  while (value >= 1024 && unitIdx < units.length - 1) {
    value /= 1024;
    unitIdx += 1;
  }
  const formatted =
    unitIdx === 0
      ? String(Math.round(value))
      : value >= 100
        ? value.toFixed(0)
        : value.toFixed(1).replace(/\.0$/, '');
  return `${formatted} ${units[unitIdx]}`;
}
export function formatSpeed(bps: number): string {
  return `${formatBytes(bps)}/s`;
}
export function formatEta(seconds: number): string | null {
  if (!Number.isFinite(seconds) || seconds <= 0 || seconds > 365 * 86400) return null;
  const total = Math.round(seconds);
  if (total < 60) return `${total}s`;
  const minutes = Math.floor(total / 60);
  const remSeconds = total % 60;
  if (minutes < 60) return remSeconds > 0 ? `${minutes}m ${remSeconds}s` : `${minutes}m`;
  const hours = Math.floor(minutes / 60);
  const remMinutes = minutes % 60;
  if (hours < 24) return remMinutes > 0 ? `${hours}h ${remMinutes}m` : `${hours}h`;
  const days = Math.floor(hours / 24);
  const remHours = hours % 24;
  return remHours > 0 ? `${days}d ${remHours}h` : `${days}d`;
}
function parseStatus(raw: unknown): TorrentTransferStatus {
  return typeof raw === 'string' && (STATUSES as readonly string[]).includes(raw)
    ? (raw as TorrentTransferStatus)
    : 'error';
}
function parseImportStatus(raw: unknown): TorrentImportStatus | undefined {
  return typeof raw === 'string' && (IMPORT_STATUSES as readonly string[]).includes(raw)
    ? (raw as TorrentImportStatus)
    : undefined;
}
function numberOr(value: unknown, fallback = 0): number {
  const numeric = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(numeric) ? numeric : fallback;
}
function optionalString(value: unknown): string | undefined {
  return typeof value === 'string' && value.length > 0 ? value : undefined;
}
function optionalNumber(value: unknown): number | undefined {
  return typeof value === 'number' && Number.isFinite(value) ? value : undefined;
}
function normalizeTransfer(raw: unknown): TorrentTransfer | null {
  if (raw === null || typeof raw !== 'object') return null;
  const record = raw as Record<string, unknown>;
  if (typeof record.infoHash !== 'string' || record.infoHash.length === 0) return null;
  if (typeof record.addonId !== 'string') return null;
  const sources = Array.isArray(record.sources)
    ? record.sources.filter((entry): entry is string => typeof entry === 'string')
    : [];
  const transfer: TorrentTransfer = {
    infoHash: record.infoHash.toLowerCase(),
    addonId: record.addonId,
    sources,
    status: parseStatus(record.status),
    progressPercent: Math.min(100, Math.max(0, numberOr(record.progressPercent))),
    downloadedBytes: numberOr(record.downloadedBytes),
    totalBytes: numberOr(record.totalBytes),
    downloadSpeedBps: numberOr(record.downloadSpeedBps),
    uploadSpeedBps: numberOr(record.uploadSpeedBps),
    etaSeconds: numberOr(record.etaSeconds),
    addedAt: numberOr(record.addedAt),
    updatedAt: numberOr(record.updatedAt),
  };
  const bookId = optionalString(record.bookId);
  if (bookId !== undefined) transfer.bookId = bookId;
  const name = optionalString(record.name);
  if (name !== undefined) transfer.name = name;
  const title = optionalString(record.title);
  if (title !== undefined) transfer.title = title;
  const formatHint = optionalString(record.formatHint);
  if (formatHint !== undefined) transfer.formatHint = formatHint;
  const fileIdx = optionalNumber(record.fileIdx);
  if (fileIdx !== undefined) transfer.fileIdx = fileIdx;
  const fileMustInclude = optionalString(record.fileMustInclude);
  if (fileMustInclude !== undefined) transfer.fileMustInclude = fileMustInclude;
  const peersConnected = optionalNumber(record.peersConnected);
  if (peersConnected !== undefined)
    transfer.peersConnected = Math.max(0, Math.floor(peersConnected));
  const peersSeen = optionalNumber(record.peersSeen);
  if (peersSeen !== undefined) transfer.peersSeen = Math.max(0, Math.floor(peersSeen));
  const errorCode = optionalString(record.errorCode);
  if (errorCode !== undefined) transfer.errorCode = errorCode;
  const errorMessage = optionalString(record.errorMessage);
  if (errorMessage !== undefined) transfer.errorMessage = errorMessage;
  const warningCode = optionalString(record.warningCode);
  if (warningCode !== undefined) transfer.warningCode = warningCode;
  const importStatus = parseImportStatus(record.importStatus);
  if (importStatus !== undefined) transfer.importStatus = importStatus;
  const importErrorCode = optionalString(record.importErrorCode);
  if (importErrorCode !== undefined) transfer.importErrorCode = importErrorCode;
  const importBookId = optionalString(record.importBookId);
  if (importBookId !== undefined) transfer.importBookId = importBookId;
  const importFileName = optionalString(record.importFileName);
  if (importFileName !== undefined) transfer.importFileName = importFileName;
  return transfer;
}
export function normalizeTorrentTransferList(raw: unknown): TorrentTransfer[] {
  if (!Array.isArray(raw)) return [];
  return raw.map(normalizeTransfer).filter((entry): entry is TorrentTransfer => entry !== null);
}
function normalizeTorrentFile(raw: unknown): TorrentFileDto | null {
  if (raw === null || typeof raw !== 'object') return null;
  const record = raw as Record<string, unknown>;
  const index = optionalNumber(record.index);
  if (index === undefined || index < 0) return null;
  const name = typeof record.name === 'string' ? record.name : '';
  return {
    index: Math.floor(index),
    name,
    sizeBytes: Math.max(0, numberOr(record.sizeBytes)),
    downloadedBytes: Math.max(0, numberOr(record.downloadedBytes)),
    selected: record.selected === true,
    isReadableBook: record.isReadableBook === true,
  };
}
export function normalizeTorrentFileList(raw: unknown): TorrentFileDto[] {
  if (!Array.isArray(raw)) return [];
  return raw.map(normalizeTorrentFile).filter((entry): entry is TorrentFileDto => entry !== null);
}
export function parseTorrentTransferError(error: unknown): TorrentTransferErrorInfo {
  const fallback: TorrentTransferErrorInfo = {
    code: 'TORRENT_UNKNOWN_ERROR',
    message: 'torrent transfer failed',
    recoverable: true,
  };
  if (typeof error === 'string') {
    try {
      const parsed = JSON.parse(error) as unknown;
      if (parsed !== null && typeof parsed === 'object') {
        return parseTorrentTransferError(parsed);
      }
    } catch {
      // plain error string (for example a Tauri argument deserialization error)
    }
    return { ...fallback, message: error };
  }
  if (error !== null && typeof error === 'object') {
    const record = error as Record<string, unknown>;
    const code = typeof record.code === 'string' ? record.code : fallback.code;
    const message = typeof record.message === 'string' ? record.message : fallback.message;
    const recoverable =
      typeof record.recoverable === 'boolean' ? record.recoverable : fallback.recoverable;
    return { code, message, recoverable };
  }
  return fallback;
}
export function torrentTransferErrorMessageKey(code: string): MessageKey {
  switch (code) {
    case 'TORRENT_DISABLED':
      return 'addons.torrentTransfers.error.disabled';
    case 'TORRENT_CONSENT_ACKNOWLEDGEMENT_REQUIRED':
      return 'addons.torrentTransfers.error.consentAck';
    case 'TORRENT_ADDON_CONSENT_REQUIRED':
      return 'addons.torrentTransfers.error.addonConsent';
    case 'TORRENT_TRANSFER_NOT_FOUND':
      return 'addons.torrentTransfers.error.notFound';
    case 'TORRENT_INVALID_INPUT':
      return 'addons.torrentTransfers.error.invalidInput';
    case 'TORRENT_REGISTRY_FULL':
      return 'addons.torrentTransfers.error.registryFull';
    case 'TORRENT_TRANSFER_NOT_IN_CLIENT':
      return 'addons.torrentTransfers.error.notInClient';
    case 'TORRENT_TRANSFER_CLIENT_ERROR':
      return 'addons.torrentTransfers.error.clientReported';
    case 'TORRENT_CLIENT_CONNECTION_REFUSED':
      return 'addons.torrentTransfers.error.connectionRefused';
    case 'TORRENT_CLIENT_UNREACHABLE':
      return 'addons.torrentTransfers.error.unreachable';
    case 'TORRENT_CLIENT_WRONG_PORT':
      return 'addons.torrentTransfers.error.wrongPort';
    case 'TORRENT_CLIENT_AUTH_FAILED':
      return 'addons.torrentTransfers.error.authFailed';
    case 'TORRENT_CLIENT_TOKEN_FAILED':
      return 'addons.torrentTransfers.error.tokenFailed';
    case 'TORRENT_CLIENT_UNEXPECTED_STATUS':
      return 'addons.torrentTransfers.error.unexpectedStatus';
    case 'TORRENT_CLIENT_PARSE_ERROR':
      return 'addons.torrentTransfers.error.parseError';
    case 'TORRENT_CLIENT_TIMEOUT':
      return 'addons.torrentTransfers.error.timeout';
    case 'TORRENT_NO_PEERS':
      return 'addons.torrentTransfers.error.noPeers';
    case 'TORRENT_CLIENT_RESPONSE_TOO_LARGE':
      return 'addons.torrentTransfers.error.responseTooLarge';
    case 'TORRENT_CLIENT_API_ERROR':
      return 'addons.torrentTransfers.error.apiError';
    case 'TORRENT_CLIENT_INVALID_CONFIG':
      return 'addons.torrentTransfers.error.invalidConfig';
    case 'TORRENT_CLIENT_ENDPOINT_NOT_ALLOWED':
      return 'addons.torrentTransfers.error.endpointNotAllowed';
    case 'TORRENT_CLIENT_DISK_FULL':
      return 'addons.torrentTransfers.error.diskFull';
    case 'TORRENT_TRANSFER_STALLED':
      return 'addons.torrentTransfers.warning.stalled';
    case 'TORRENT_IMPORT_FILE_NOT_FOUND':
      return 'addons.torrentTransfers.import.notFound';
    case 'TORRENT_IMPORT_UNREADABLE':
      return 'addons.torrentTransfers.import.unreadable';
    case 'TORRENT_IMPORT_TOO_LARGE':
      return 'addons.torrentTransfers.import.tooLarge';
    case 'TORRENT_IMPORT_UNSAFE_PATH':
      return 'addons.torrentTransfers.import.unsafePath';
    case 'TORRENT_IMPORT_UNSUPPORTED_FORMAT':
      return 'addons.torrentTransfers.import.unsupportedFormat';
    case 'TORRENT_IMPORT_PIPELINE_FAILED':
      return 'addons.torrentTransfers.import.failed';
    case 'TORRENT_IMPORT_NOT_READY':
      return 'addons.torrentTransfers.import.notReady';
    default:
      if (code.startsWith('TORRENT_CLIENT_') || code.startsWith('TORRENT_STORE_')) {
        return 'addons.torrentTransfers.error.clientUnavailable';
      }
      if (code.startsWith('TORRENT_IMPORT_')) {
        return 'addons.torrentTransfers.import.failed';
      }
      return 'addons.torrentTransfers.error.generic';
  }
}
export function torrentTransferErrorHintKey(code: string): MessageKey {
  switch (code) {
    case 'TORRENT_CLIENT_CONNECTION_REFUSED':
      return 'addons.torrentTransfers.hint.connectionRefused';
    case 'TORRENT_CLIENT_UNREACHABLE':
      return 'addons.torrentTransfers.hint.unreachable';
    case 'TORRENT_CLIENT_WRONG_PORT':
      return 'addons.torrentTransfers.hint.wrongPort';
    case 'TORRENT_CLIENT_AUTH_FAILED':
      return 'addons.torrentTransfers.hint.authFailed';
    case 'TORRENT_CLIENT_TOKEN_FAILED':
      return 'addons.torrentTransfers.hint.tokenFailed';
    case 'TORRENT_CLIENT_UNEXPECTED_STATUS':
      return 'addons.torrentTransfers.hint.unexpectedStatus';
    case 'TORRENT_CLIENT_PARSE_ERROR':
      return 'addons.torrentTransfers.hint.parseError';
    case 'TORRENT_CLIENT_TIMEOUT':
      return 'addons.torrentTransfers.hint.timeout';
    case 'TORRENT_NO_PEERS':
      return 'addons.torrentTransfers.hint.noPeers';
    case 'TORRENT_CLIENT_RESPONSE_TOO_LARGE':
      return 'addons.torrentTransfers.hint.responseTooLarge';
    case 'TORRENT_CLIENT_API_ERROR':
      return 'addons.torrentTransfers.hint.apiError';
    case 'TORRENT_CLIENT_INVALID_CONFIG':
      return 'addons.torrentTransfers.hint.invalidConfig';
    case 'TORRENT_CLIENT_ENDPOINT_NOT_ALLOWED':
      return 'addons.torrentTransfers.hint.endpointNotAllowed';
    case 'TORRENT_CLIENT_DISK_FULL':
      return 'addons.torrentTransfers.hint.diskFull';
    case 'TORRENT_TRANSFER_CLIENT_ERROR':
      return 'addons.torrentTransfers.hint.clientReported';
    case 'TORRENT_TRANSFER_NOT_IN_CLIENT':
      return 'addons.torrentTransfers.hint.notInClient';
    case 'TORRENT_TRANSFER_STALLED':
      return 'addons.torrentTransfers.hint.stalled';
    case 'TORRENT_DISABLED':
      return 'addons.torrentTransfers.hint.disabled';
    case 'TORRENT_CONSENT_ACKNOWLEDGEMENT_REQUIRED':
      return 'addons.torrentTransfers.hint.consentAck';
    case 'TORRENT_ADDON_CONSENT_REQUIRED':
      return 'addons.torrentTransfers.hint.addonConsent';
    case 'TORRENT_TRANSFER_NOT_FOUND':
      return 'addons.torrentTransfers.hint.notFound';
    case 'TORRENT_INVALID_INPUT':
      return 'addons.torrentTransfers.hint.invalidInput';
    case 'TORRENT_REGISTRY_FULL':
      return 'addons.torrentTransfers.hint.registryFull';
    case 'TORRENT_IMPORT_FILE_NOT_FOUND':
      return 'addons.torrentTransfers.hint.importNotFound';
    case 'TORRENT_IMPORT_UNREADABLE':
    case 'TORRENT_IMPORT_UNSAFE_PATH':
    case 'TORRENT_IMPORT_PIPELINE_FAILED':
      return 'addons.torrentTransfers.hint.importFailed';
    case 'TORRENT_IMPORT_TOO_LARGE':
      return 'addons.torrentTransfers.hint.importTooLarge';
    case 'TORRENT_IMPORT_UNSUPPORTED_FORMAT':
      return 'addons.torrentTransfers.hint.importUnsupported';
    case 'TORRENT_IMPORT_NOT_READY':
      return 'addons.torrentTransfers.hint.importNotReady';
    default:
      return 'addons.torrentTransfers.hint.generic';
  }
}
function startPayload(input: StartTorrentTransferInput): Record<string, unknown> {
  const payload: Record<string, unknown> = {
    addonId: input.addonId,
    infoHash: input.infoHash,
    sources: input.sources,
  };
  if (input.bookId !== undefined) payload.bookId = input.bookId;
  if (input.name !== undefined) payload.name = input.name;
  if (input.title !== undefined) payload.title = input.title;
  if (input.formatHint !== undefined) payload.formatHint = input.formatHint;
  if (input.fileIdx !== undefined) payload.fileIdx = input.fileIdx;
  if (input.fileMustInclude !== undefined) payload.fileMustInclude = input.fileMustInclude;
  return payload;
}
export class TorrentTransfersStore {
  transfers = $state<TorrentTransfer[]>([]);
  loading = $state(false);
  busyInfoHash = $state<string | null>(null);
  lastErrorCode = $state<string | null>(null);
  private initialized = false;
  private refCount = 0;
  private listenerStarted = false;
  private eventsAvailable = false;
  private unlisten: UnlistenFn | null = null;
  private fallbackTimer: ReturnType<typeof setInterval> | null = null;
  private readonly runInvoke: TorrentTransferInvoke;
  private readonly listenFn: TorrentTransferListen;
  constructor(deps: TorrentTransfersDeps = {}) {
    this.runInvoke = deps.invoke ?? (invoke as TorrentTransferInvoke);
    this.listenFn = deps.listen ?? (listen as unknown as TorrentTransferListen);
  }
  get hasActive(): boolean {
    return this.transfers.some((transfer) => isTorrentTransferActive(transfer.status));
  }
  get activeCount(): number {
    return this.transfers.filter(
      (transfer) => isTorrentTransferActive(transfer.status) || transfer.status === 'error',
    ).length;
  }
  get badgeCount(): number {
    return this.transfers.filter(isTransferBadgeWorthy).length;
  }
  async init(): Promise<void> {
    this.refCount += 1;
    if (this.initialized) return;
    this.initialized = true;
    await this.refresh();
    await this.startListening();
    this.syncFallbackPolling();
  }
  async refresh(): Promise<void> {
    this.loading = true;
    try {
      const raw = await this.runInvoke<unknown>('getTorrentTransfers');
      this.apply(raw);
    } catch (error) {
      this.lastErrorCode = parseTorrentTransferError(error).code;
    } finally {
      this.loading = false;
    }
  }
  private async startListening(): Promise<void> {
    if (this.listenerStarted) return;
    this.listenerStarted = true;
    try {
      this.unlisten = await this.listenFn(TORRENT_TRANSFER_EVENT, (event) => {
        this.apply(event.payload);
      });
      this.eventsAvailable = true;
    } catch {
      this.eventsAvailable = false;
    }
  }
  private apply(raw: unknown): void {
    this.transfers = normalizeTorrentTransferList(raw);
    this.syncFallbackPolling();
  }
  private upsert(transfer: TorrentTransfer): void {
    const index = this.transfers.findIndex((entry) => entry.infoHash === transfer.infoHash);
    if (index >= 0) {
      const next = [...this.transfers];
      next[index] = transfer;
      this.transfers = next;
    } else {
      this.transfers = [...this.transfers, transfer];
    }
    this.syncFallbackPolling();
  }
  private syncFallbackPolling(): void {
    if (this.eventsAvailable) return;
    if (!this.hasActive) {
      this.stopFallbackPolling();
      return;
    }
    if (this.fallbackTimer !== null) return;
    this.fallbackTimer = setInterval(() => {
      void this.pollFallback();
    }, TORRENT_TRANSFER_POLL_MS);
  }
  private stopFallbackPolling(): void {
    if (this.fallbackTimer !== null) {
      clearInterval(this.fallbackTimer);
      this.fallbackTimer = null;
    }
  }
  async pollFallback(): Promise<void> {
    try {
      const raw = await this.runInvoke<unknown>('pollTorrentTransfers');
      this.apply(raw);
    } catch (error) {
      this.lastErrorCode = parseTorrentTransferError(error).code;
    }
  }
  async poll(): Promise<boolean> {
    this.lastErrorCode = null;
    try {
      const raw = await this.runInvoke<unknown>('pollTorrentTransfers');
      this.apply(raw);
      return true;
    } catch (error) {
      this.lastErrorCode = parseTorrentTransferError(error).code;
      return false;
    }
  }
  async start(input: StartTorrentTransferInput): Promise<TorrentTransfer | null> {
    this.lastErrorCode = null;
    try {
      const raw = await this.runInvoke<unknown>('startTorrentTransfer', {
        input: startPayload(input),
      });
      const transfer = normalizeTransfer(raw);
      if (transfer === null) {
        this.lastErrorCode = 'TORRENT_UNKNOWN_ERROR';
        return null;
      }
      this.upsert(transfer);
      return transfer;
    } catch (error) {
      this.lastErrorCode = parseTorrentTransferError(error).code;
      return null;
    }
  }
  async pause(infoHash: string): Promise<boolean> {
    return this.runTransferAction('pauseTorrentTransfer', infoHash);
  }
  async resume(infoHash: string): Promise<boolean> {
    return this.runTransferAction('resumeTorrentTransfer', infoHash);
  }
  async cancel(infoHash: string): Promise<boolean> {
    return this.runTransferAction('cancelTorrentTransfer', infoHash);
  }
  async retryImport(infoHash: string): Promise<boolean> {
    return this.runTransferAction('importFinishedTorrentTransfer', infoHash);
  }
  async retryTransfer(infoHash: string): Promise<TorrentTransfer | null> {
    this.lastErrorCode = null;
    this.busyInfoHash = infoHash;
    try {
      const raw = await this.runInvoke<unknown>('retryTorrentTransfer', { infoHash });
      const transfer = normalizeTransfer(raw);
      if (transfer === null) {
        this.lastErrorCode = 'TORRENT_UNKNOWN_ERROR';
        return null;
      }
      this.upsert(transfer);
      return transfer;
    } catch (error) {
      this.lastErrorCode = parseTorrentTransferError(error).code;
      return null;
    } finally {
      this.busyInfoHash = null;
    }
  }
  async removeTransferWithData(infoHash: string): Promise<boolean> {
    return this.runTransferAction('removeTorrentTransferWithData', infoHash);
  }
  async getFiles(infoHash: string): Promise<TorrentFileDto[] | null> {
    this.lastErrorCode = null;
    try {
      const raw = await this.runInvoke<unknown>('getTorrentFiles', { infoHash });
      return normalizeTorrentFileList(raw);
    } catch (error) {
      this.lastErrorCode = parseTorrentTransferError(error).code;
      return null;
    }
  }
  async selectFiles(infoHash: string, fileIndices: number[]): Promise<TorrentFileDto[] | null> {
    this.lastErrorCode = null;
    this.busyInfoHash = infoHash;
    try {
      const raw = await this.runInvoke<unknown>('selectTorrentFiles', { infoHash, fileIndices });
      return normalizeTorrentFileList(raw);
    } catch (error) {
      this.lastErrorCode = parseTorrentTransferError(error).code;
      return null;
    } finally {
      this.busyInfoHash = null;
    }
  }
  private async runTransferAction(command: string, infoHash: string): Promise<boolean> {
    this.lastErrorCode = null;
    this.busyInfoHash = infoHash;
    try {
      const raw = await this.runInvoke<unknown>(command, { infoHash });
      this.apply(raw);
      return true;
    } catch (error) {
      this.lastErrorCode = parseTorrentTransferError(error).code;
      return false;
    } finally {
      this.busyInfoHash = null;
    }
  }
  dispose(): void {
    if (this.refCount > 0) this.refCount -= 1;
    if (this.refCount > 0) return;
    this.stopFallbackPolling();
    this.unlisten?.();
    this.unlisten = null;
    this.listenerStarted = false;
    this.eventsAvailable = false;
    this.initialized = false;
  }
}
export const torrentTransfersStore = new TorrentTransfersStore();
