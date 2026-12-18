/**
 * T11 torrent transfer store + withdrawal controller wire.
 *
 * The store mirrors the Rust registry over IPC: explicit start invokes
 * `startTorrentTransfer`, live progress arrives on the update event, a poll
 * fallback runs only while a transfer is active, pause/resume/cancel invoke
 * their commands, and the backend withdrawal controller replays queued stops.
 */
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  TORRENT_TRANSFER_EVENT,
  TORRENT_TRANSFER_POLL_MS,
  TorrentTransfersStore,
  formatBytes,
  formatEta,
  formatSpeed,
  isTorrentTransferActive,
  normalizeTorrentTransferList,
  parseTorrentTransferError,
  shouldShowImportState,
  torrentTransferErrorMessageKey,
  type TorrentTransfer,
  type TorrentTransferInvoke,
  type TorrentTransferListen,
} from '$lib/shared/services/addons/torrentTransfersStore.svelte';
import {
  bindBackendTorrentTransferController,
  createBackendTorrentTransferController,
  queuedTorrentWithdrawals,
  resetTorrentTransfersForTests,
  stopAddonTorrents,
  stopAllTorrents,
} from '$lib/shared/services/addons/torrentTransfers';
const HASH = '8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70';
const ADDON = 'aaaaaaaaaaaaaaaa';
const BOOK = 'gutenberg:1342';
function dto(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    infoHash: HASH,
    addonId: ADDON,
    bookId: BOOK,
    title: 'Moby Dick, EPUB',
    name: 'Example Torrents',
    formatHint: 'epub',
    fileMustInclude: 'moby-dick.epub',
    sources: ['https://tracker-a.example/announce'],
    status: 'queued',
    progressPercent: 0,
    downloadedBytes: 0,
    totalBytes: 2048,
    downloadSpeedBps: 0,
    uploadSpeedBps: 0,
    etaSeconds: 0,
    addedAt: 1000,
    updatedAt: 1000,
    ...overrides,
  };
}
function makeListen(options: { fail?: boolean } = {}) {
  const state: { handler: ((event: { payload: unknown }) => void) | null; unlisten: number } = {
    handler: null,
    unlisten: 0,
  };
  const listenImpl: TorrentTransferListen = async (event, handler) => {
    if (options.fail) throw new Error('event bridge unavailable');
    expect(event).toBe(TORRENT_TRANSFER_EVENT);
    state.handler = handler;
    return () => {
      state.unlisten += 1;
    };
  };
  return { listenImpl, state };
}
afterEach(() => {
  resetTorrentTransfersForTests();
  vi.useRealTimers();
});
describe('torrent transfers store', () => {
  it('loads the registry snapshot and updates from the live event', async () => {
    const invoke = vi.fn(async (command: string) => {
      if (command === 'getTorrentTransfers') return [dto()];
      return [];
    });
    const { listenImpl, state } = makeListen();
    const store = new TorrentTransfersStore({
      invoke: invoke as unknown as TorrentTransferInvoke,
      listen: listenImpl,
    });
    await store.init();
    expect(invoke).toHaveBeenCalledWith('getTorrentTransfers');
    expect(store.transfers[0]?.infoHash).toBe(HASH);
    expect(store.transfers[0]?.title).toBe('Moby Dick, EPUB');
    expect(store.hasActive).toBe(true);
    state.handler?.({
      payload: [dto({ status: 'downloading', progressPercent: 42.5, downloadSpeedBps: 1024 })],
    });
    expect(store.transfers[0]?.status).toBe('downloading');
    expect(store.transfers[0]?.progressPercent).toBe(42.5);
    expect(store.transfers[0]?.downloadSpeedBps).toBe(1024);
    state.handler?.({ payload: [dto({ status: 'done', progressPercent: 100 })] });
    expect(store.transfers[0]?.status).toBe('done');
    expect(store.hasActive).toBe(false);
    store.dispose();
    expect(state.unlisten).toBe(1);
  });
  it('start invokes the command with the option snapshot and never auto-starts on load', async () => {
    const invoke = vi.fn(async (command: string) => {
      if (command === 'getTorrentTransfers') return [];
      if (command === 'startTorrentTransfer') return dto({ status: 'queued' });
      return [];
    });
    const { listenImpl } = makeListen();
    const store = new TorrentTransfersStore({
      invoke: invoke as unknown as TorrentTransferInvoke,
      listen: listenImpl,
    });
    await store.init();
    expect(invoke.mock.calls.map((call) => call[0])).toEqual(['getTorrentTransfers']);
    const transfer = await store.start({
      addonId: ADDON,
      bookId: BOOK,
      infoHash: HASH,
      title: 'Moby Dick, EPUB',
      name: 'Example Torrents',
      formatHint: 'epub',
      fileIdx: 2,
      fileMustInclude: 'moby-dick.epub',
      sources: ['https://tracker-a.example/announce'],
    });
    expect(transfer?.infoHash).toBe(HASH);
    expect(invoke).toHaveBeenCalledWith('startTorrentTransfer', {
      input: {
        addonId: ADDON,
        bookId: BOOK,
        infoHash: HASH,
        title: 'Moby Dick, EPUB',
        name: 'Example Torrents',
        formatHint: 'epub',
        fileIdx: 2,
        fileMustInclude: 'moby-dick.epub',
        sources: ['https://tracker-a.example/announce'],
      },
    });
    expect(store.transfers).toHaveLength(1);
    expect(store.transfers[0]?.status).toBe('queued');
    expect(store.lastErrorCode).toBeNull();
    store.dispose();
  });
  it('surfaces typed backend gating errors without adding a transfer', async () => {
    const invoke = vi.fn(async (command: string) => {
      if (command === 'startTorrentTransfer') {
        throw { code: 'TORRENT_ADDON_CONSENT_REQUIRED', message: 'denied', recoverable: false };
      }
      return [];
    });
    const { listenImpl } = makeListen();
    const store = new TorrentTransfersStore({
      invoke: invoke as unknown as TorrentTransferInvoke,
      listen: listenImpl,
    });
    const result = await store.start({ addonId: ADDON, infoHash: HASH, sources: [] });
    expect(result).toBeNull();
    expect(store.transfers).toEqual([]);
    expect(store.lastErrorCode).toBe('TORRENT_ADDON_CONSENT_REQUIRED');
    expect(torrentTransferErrorMessageKey(store.lastErrorCode ?? '')).toBe(
      'addons.torrentTransfers.error.addonConsent',
    );
    // JSON-string backend errors (legacy Result<T, String>) parse the same.
    expect(parseTorrentTransferError(JSON.stringify({ code: 'TORRENT_DISABLED' })).code).toBe(
      'TORRENT_DISABLED',
    );
    expect(torrentTransferErrorMessageKey('TORRENT_CLIENT_CONNECTION_REFUSED')).toBe(
      'addons.torrentTransfers.error.connectionRefused',
    );
  });
  it('maps every typed torrent client failure to a distinct message and recovery hint', async () => {
    const { torrentTransferErrorHintKey } =
      await import('$lib/shared/services/addons/torrentTransfersStore.svelte');
    const cases: Array<[string, string, string]> = [
      [
        'TORRENT_CLIENT_CONNECTION_REFUSED',
        'addons.torrentTransfers.error.connectionRefused',
        'addons.torrentTransfers.hint.connectionRefused',
      ],
      [
        'TORRENT_CLIENT_UNREACHABLE',
        'addons.torrentTransfers.error.unreachable',
        'addons.torrentTransfers.hint.unreachable',
      ],
      [
        'TORRENT_CLIENT_WRONG_PORT',
        'addons.torrentTransfers.error.wrongPort',
        'addons.torrentTransfers.hint.wrongPort',
      ],
      [
        'TORRENT_CLIENT_AUTH_FAILED',
        'addons.torrentTransfers.error.authFailed',
        'addons.torrentTransfers.hint.authFailed',
      ],
      [
        'TORRENT_CLIENT_TOKEN_FAILED',
        'addons.torrentTransfers.error.tokenFailed',
        'addons.torrentTransfers.hint.tokenFailed',
      ],
      [
        'TORRENT_CLIENT_UNEXPECTED_STATUS',
        'addons.torrentTransfers.error.unexpectedStatus',
        'addons.torrentTransfers.hint.unexpectedStatus',
      ],
      [
        'TORRENT_CLIENT_PARSE_ERROR',
        'addons.torrentTransfers.error.parseError',
        'addons.torrentTransfers.hint.parseError',
      ],
      [
        'TORRENT_CLIENT_TIMEOUT',
        'addons.torrentTransfers.error.timeout',
        'addons.torrentTransfers.hint.timeout',
      ],
      [
        'TORRENT_NO_PEERS',
        'addons.torrentTransfers.error.noPeers',
        'addons.torrentTransfers.hint.noPeers',
      ],
      [
        'TORRENT_CLIENT_RESPONSE_TOO_LARGE',
        'addons.torrentTransfers.error.responseTooLarge',
        'addons.torrentTransfers.hint.responseTooLarge',
      ],
      [
        'TORRENT_CLIENT_API_ERROR',
        'addons.torrentTransfers.error.apiError',
        'addons.torrentTransfers.hint.apiError',
      ],
      [
        'TORRENT_CLIENT_INVALID_CONFIG',
        'addons.torrentTransfers.error.invalidConfig',
        'addons.torrentTransfers.hint.invalidConfig',
      ],
      [
        'TORRENT_CLIENT_ENDPOINT_NOT_ALLOWED',
        'addons.torrentTransfers.error.endpointNotAllowed',
        'addons.torrentTransfers.hint.endpointNotAllowed',
      ],
      [
        'TORRENT_CLIENT_DISK_FULL',
        'addons.torrentTransfers.error.diskFull',
        'addons.torrentTransfers.hint.diskFull',
      ],
      [
        'TORRENT_TRANSFER_STALLED',
        'addons.torrentTransfers.warning.stalled',
        'addons.torrentTransfers.hint.stalled',
      ],
      [
        'TORRENT_IMPORT_FILE_NOT_FOUND',
        'addons.torrentTransfers.import.notFound',
        'addons.torrentTransfers.hint.importNotFound',
      ],
      [
        'TORRENT_UNKNOWN_ERROR',
        'addons.torrentTransfers.error.generic',
        'addons.torrentTransfers.hint.generic',
      ],
    ];
    for (const [code, messageKey, hintKey] of cases) {
      expect(torrentTransferErrorMessageKey(code)).toBe(messageKey);
      expect(torrentTransferErrorHintKey(code)).toBe(hintKey);
    }
  });
  it('pause, resume and cancel invoke their commands with the info hash', async () => {
    const invoke = vi.fn(async (command: string) => {
      if (command === 'getTorrentTransfers') return [dto({ status: 'downloading' })];
      if (command === 'pauseTorrentTransfer') return [dto({ status: 'paused' })];
      if (command === 'resumeTorrentTransfer') return [dto({ status: 'queued' })];
      if (command === 'cancelTorrentTransfer') return [];
      return [];
    });
    const { listenImpl } = makeListen();
    const store = new TorrentTransfersStore({
      invoke: invoke as unknown as TorrentTransferInvoke,
      listen: listenImpl,
    });
    await store.init();
    expect(await store.pause(HASH)).toBe(true);
    expect(invoke).toHaveBeenCalledWith('pauseTorrentTransfer', { infoHash: HASH });
    expect(store.transfers[0]?.status).toBe('paused');
    expect(await store.resume(HASH)).toBe(true);
    expect(invoke).toHaveBeenCalledWith('resumeTorrentTransfer', { infoHash: HASH });
    expect(store.transfers[0]?.status).toBe('queued');
    expect(await store.cancel(HASH)).toBe(true);
    expect(invoke).toHaveBeenCalledWith('cancelTorrentTransfer', { infoHash: HASH });
    expect(store.transfers).toEqual([]);
    store.dispose();
  });
  it('falls back to pollTorrentTransfers only while active when events are unavailable', async () => {
    vi.useFakeTimers();
    let pollCount = 0;
    const invoke = vi.fn(async (command: string) => {
      if (command === 'getTorrentTransfers') {
        return [dto({ status: 'downloading', progressPercent: 10 })];
      }
      if (command === 'pollTorrentTransfers') {
        pollCount += 1;
        return [
          dto({
            status: pollCount >= 2 ? 'done' : 'downloading',
            progressPercent: pollCount >= 2 ? 100 : 50,
          }),
        ];
      }
      return [];
    });
    const { listenImpl } = makeListen({ fail: true });
    const store = new TorrentTransfersStore({
      invoke: invoke as unknown as TorrentTransferInvoke,
      listen: listenImpl,
    });
    await store.init();
    expect(store.transfers[0]?.progressPercent).toBe(10);
    await vi.advanceTimersByTimeAsync(TORRENT_TRANSFER_POLL_MS);
    expect(invoke).toHaveBeenCalledWith('pollTorrentTransfers');
    expect(store.transfers[0]?.progressPercent).toBe(50);
    await vi.advanceTimersByTimeAsync(TORRENT_TRANSFER_POLL_MS);
    expect(store.transfers[0]?.status).toBe('done');
    await vi.advanceTimersByTimeAsync(TORRENT_TRANSFER_POLL_MS * 2);
    expect(pollCount).toBe(2);
    store.dispose();
  });
  it('normalizes malformed snapshots defensively', () => {
    const list = normalizeTorrentTransferList([
      null,
      { infoHash: 'ABC', addonId: ADDON, sources: 'nope', status: 'weird', progressPercent: 500 },
      { infoHash: HASH, addonId: ADDON, sources: ['https://t.example/a'], status: 'downloading' },
    ]);
    expect(list).toHaveLength(2);
    expect(list[0]?.infoHash).toBe('abc');
    expect(list[0]?.status).toBe('error');
    expect(list[0]?.sources).toEqual([]);
    expect(list[0]?.progressPercent).toBe(100);
    expect(list[1]?.status).toBe('downloading');
  });
  it('supports resolving_metadata, peers, errorMessage, formatting helpers and showImportState', () => {
    expect(isTorrentTransferActive('resolving_metadata')).toBe(true);
    const list = normalizeTorrentTransferList([
      dto({
        status: 'resolving_metadata',
        peersConnected: 4,
        peersSeen: 18,
        errorMessage: 'tracker timeout',
      }),
    ]);
    expect(list[0]?.status).toBe('resolving_metadata');
    expect(list[0]?.peersConnected).toBe(4);
    expect(list[0]?.peersSeen).toBe(18);
    expect(list[0]?.errorMessage).toBe('tracker timeout');

    expect(formatBytes(0)).toBe('0 B');
    expect(formatBytes(1536)).toBe('1.5 KB');
    expect(formatBytes(10 * 1024 * 1024)).toBe('10 MB');
    expect(formatSpeed(2048)).toBe('2 KB/s');
    expect(formatEta(0)).toBeNull();
    expect(formatEta(45)).toBe('45s');
    expect(formatEta(135)).toBe('2m 15s');
    expect(formatEta(3660)).toBe('1h 1m');

    const base = normalizeTorrentTransferList([dto()])[0] as TorrentTransfer;
    expect(shouldShowImportState({ ...base, status: 'downloading', importStatus: 'pending' })).toBe(
      false,
    );
    expect(
      shouldShowImportState({
        ...base,
        status: 'paused',
        progressPercent: 100,
        importStatus: 'pending',
      }),
    ).toBe(true);
    expect(
      shouldShowImportState({
        ...base,
        status: 'paused',
        progressPercent: 50,
        importStatus: 'imported',
      }),
    ).toBe(true);
  });
  it('supports retryTransfer, removeTransferWithData, getFiles and selectFiles', async () => {
    const invoke = vi.fn(async (command: string, args?: Record<string, unknown>) => {
      if (command === 'getTorrentTransfers') return [dto({ status: 'error' })];
      if (command === 'retryTorrentTransfer') return dto({ status: 'resolving_metadata' });
      if (command === 'removeTorrentTransferWithData') return [];
      if (command === 'getTorrentFiles') {
        return [
          {
            index: 0,
            name: 'moby-dick.epub',
            sizeBytes: 2048,
            downloadedBytes: 1024,
            selected: true,
            isReadableBook: true,
          },
        ];
      }
      if (command === 'selectTorrentFiles') {
        expect(args).toEqual({ infoHash: HASH, fileIndices: [0] });
        return [
          {
            index: 0,
            name: 'moby-dick.epub',
            sizeBytes: 2048,
            downloadedBytes: 1024,
            selected: true,
            isReadableBook: true,
          },
        ];
      }
      return [];
    });
    const { listenImpl } = makeListen();
    const store = new TorrentTransfersStore({
      invoke: invoke as unknown as TorrentTransferInvoke,
      listen: listenImpl,
    });
    await store.init();
    const retried = await store.retryTransfer(HASH);
    expect(retried?.status).toBe('resolving_metadata');
    expect(store.transfers[0]?.status).toBe('resolving_metadata');

    const files = await store.getFiles(HASH);
    expect(files).toHaveLength(1);
    expect(files?.[0]?.isReadableBook).toBe(true);

    const updatedFiles = await store.selectFiles(HASH, [0]);
    expect(updatedFiles?.[0]?.selected).toBe(true);

    expect(await store.removeTransferWithData(HASH)).toBe(true);
    expect(invoke).toHaveBeenCalledWith('removeTorrentTransferWithData', { infoHash: HASH });
    expect(store.transfers).toEqual([]);
    store.dispose();
  });
});
describe('torrent transfer withdrawal controller', () => {
  it('backend controller invokes the stop commands and binds the seam', async () => {
    const invoke = vi.fn(async () => []);
    await stopAddonTorrents(ADDON);
    expect(queuedTorrentWithdrawals()).toEqual([ADDON]);
    await stopAllTorrents();
    await bindBackendTorrentTransferController({
      invoke: invoke as unknown as TorrentTransferInvoke,
    });
    expect(invoke).toHaveBeenCalledWith('stopAllTorrentTransfers');
    expect(invoke).toHaveBeenCalledWith('stopAddonTorrentTransfers', { addonId: ADDON });
    expect(queuedTorrentWithdrawals()).toEqual([]);
  });
  it('createBackendTorrentTransferController exposes both withdrawal hooks', async () => {
    const invoke = vi.fn(async () => []);
    const controller = createBackendTorrentTransferController({
      invoke: invoke as unknown as TorrentTransferInvoke,
    });
    await controller.stopAddonTorrents('addon-a');
    await controller.stopAllTorrents?.();
    expect(invoke).toHaveBeenNthCalledWith(1, 'stopAddonTorrentTransfers', { addonId: 'addon-a' });
    expect(invoke).toHaveBeenNthCalledWith(2, 'stopAllTorrentTransfers');
  });
});
