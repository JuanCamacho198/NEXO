/**
 * T12 torrent import ledger UI: finished transfers show imported / not found /
 * error import state and expose an explicit retry command.
 */
import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import TorrentTransfersPanel from '$lib/features/addons/components/TorrentTransfersPanel.svelte';
import type { MessageKey } from '$lib/shared/i18n';
import {
  TorrentTransfersStore,
  normalizeTorrentTransferList,
  torrentTransferErrorMessageKey,
  type TorrentTransferInvoke,
  type TorrentTransferListen,
} from '$lib/shared/services/addons/torrentTransfersStore.svelte';
const t = (key: MessageKey): string => key;
const ADDON = 'aaaaaaaaaaaaaaaa';
const HASH = '8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70';
function transferDto(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    infoHash: HASH,
    addonId: ADDON,
    title: 'Moby Dick, EPUB',
    sources: ['https://tracker-a.example/announce'],
    status: 'done',
    progressPercent: 100,
    downloadedBytes: 2048,
    totalBytes: 2048,
    downloadSpeedBps: 0,
    uploadSpeedBps: 0,
    etaSeconds: 0,
    addedAt: 1000,
    updatedAt: 1000,
    importStatus: 'imported',
    importBookId: 'gutenberg:1342',
    importFileName: 'moby-dick.epub',
    ...overrides,
  };
}
function makeStore(initial: Record<string, unknown>, retryResult: Record<string, unknown>[]) {
  const invocations: Array<{ command: string; args?: Record<string, unknown> }> = [];
  const invoke = vi.fn(async (command: string, args?: Record<string, unknown>) => {
    invocations.push({ command, args });
    if (command === 'getTorrentTransfers') return [initial];
    if (command === 'importFinishedTorrentTransfer') return retryResult;
    return [];
  });
  const listen: TorrentTransferListen = async () => () => undefined;
  const store = new TorrentTransfersStore({
    invoke: invoke as unknown as TorrentTransferInvoke,
    listen,
  });
  return { store, invoke, invocations };
}
describe('torrent import ledger state', () => {
  it('normalizes import status and error codes and maps them to message keys', () => {
    const list = normalizeTorrentTransferList([
      transferDto({
        status: 'done',
        importStatus: 'not_found',
        importErrorCode: 'TORRENT_IMPORT_FILE_NOT_FOUND',
      }),
      transferDto({
        infoHash: '1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b',
        importStatus: 'error',
        importErrorCode: 'TORRENT_IMPORT_TOO_LARGE',
      }),
      transferDto({
        infoHash: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
        importStatus: 'bogus',
      }),
    ]);
    expect(list[0]?.importStatus).toBe('not_found');
    expect(list[0]?.importErrorCode).toBe('TORRENT_IMPORT_FILE_NOT_FOUND');
    expect(list[1]?.importStatus).toBe('error');
    expect(list[2]?.importStatus).toBeUndefined();
    expect(torrentTransferErrorMessageKey('TORRENT_IMPORT_FILE_NOT_FOUND')).toBe(
      'addons.torrentTransfers.import.notFound',
    );
    expect(torrentTransferErrorMessageKey('TORRENT_IMPORT_TOO_LARGE')).toBe(
      'addons.torrentTransfers.import.tooLarge',
    );
    expect(torrentTransferErrorMessageKey('TORRENT_IMPORT_UNSAFE_PATH')).toBe(
      'addons.torrentTransfers.import.unsafePath',
    );
    expect(torrentTransferErrorMessageKey('TORRENT_CLIENT_TIMEOUT')).toBe(
      'addons.torrentTransfers.error.clientUnavailable',
    );
  });
  it('retryImport invokes the manual command and surfaces typed errors', async () => {
    const invoke = vi.fn(async (command: string) => {
      if (command === 'getTorrentTransfers') {
        return [
          transferDto({
            importStatus: 'not_found',
            importErrorCode: 'TORRENT_IMPORT_FILE_NOT_FOUND',
          }),
        ];
      }
      if (command === 'importFinishedTorrentTransfer') {
        return [transferDto({ importStatus: 'imported' })];
      }
      return [];
    });
    const store = new TorrentTransfersStore({
      invoke: invoke as unknown as TorrentTransferInvoke,
      listen: async () => () => undefined,
    });
    await store.init();
    expect(await store.retryImport(HASH)).toBe(true);
    expect(invoke).toHaveBeenCalledWith('importFinishedTorrentTransfer', { infoHash: HASH });
    expect(store.transfers[0]?.importStatus).toBe('imported');

    const failing = vi.fn(async (command: string) => {
      if (command === 'getTorrentTransfers') {
        return [transferDto({ importStatus: 'not_found' })];
      }
      if (command === 'importFinishedTorrentTransfer') {
        throw { code: 'TORRENT_IMPORT_NOT_READY', message: 'not done', recoverable: true };
      }
      return [];
    });
    const failingStore = new TorrentTransfersStore({
      invoke: failing as unknown as TorrentTransferInvoke,
      listen: async () => () => undefined,
    });
    await failingStore.init();
    expect(await failingStore.retryImport(HASH)).toBe(false);
    expect(failingStore.lastErrorCode).toBe('TORRENT_IMPORT_NOT_READY');
  });
});
describe('TorrentTransfersPanel import ledger', () => {
  it('shows the imported state without a retry button', async () => {
    const { store } = makeStore(transferDto({ importStatus: 'imported' }), []);
    render(TorrentTransfersPanel, { t, store });
    await vi.waitFor(() =>
      expect(screen.getByText('addons.torrentTransfers.import.imported')).toBeTruthy(),
    );
    expect(
      screen.queryByRole('button', { name: 'addons.torrentTransfers.import.retry' }),
    ).toBeNull();
  });
  it('shows not-found state with an explicit retry button that calls the command', async () => {
    const user = userEvent.setup();
    const { store, invocations } = makeStore(
      transferDto({ importStatus: 'not_found', importErrorCode: 'TORRENT_IMPORT_FILE_NOT_FOUND' }),
      [transferDto({ importStatus: 'imported' })],
    );
    render(TorrentTransfersPanel, { t, store });
    await vi.waitFor(() =>
      expect(screen.getByText('addons.torrentTransfers.import.notFound')).toBeTruthy(),
    );
    await user.click(screen.getByRole('button', { name: 'addons.torrentTransfers.import.retry' }));
    await vi.waitFor(() =>
      expect(screen.getByText('addons.torrentTransfers.import.imported')).toBeTruthy(),
    );
    expect(
      invocations.some(
        (entry) =>
          entry.command === 'importFinishedTorrentTransfer' && entry.args?.infoHash === HASH,
      ),
    ).toBe(true);
  });
  it('shows an import error code with retry', async () => {
    const { store } = makeStore(
      transferDto({
        status: 'seeding',
        importStatus: 'error',
        importErrorCode: 'TORRENT_IMPORT_TOO_LARGE',
      }),
      [],
    );
    render(TorrentTransfersPanel, { t, store });
    await vi.waitFor(() =>
      expect(screen.getByText('addons.torrentTransfers.import.tooLarge')).toBeTruthy(),
    );
    expect(
      screen.getByRole('button', { name: 'addons.torrentTransfers.import.retry' }),
    ).toBeTruthy();
  });
});
