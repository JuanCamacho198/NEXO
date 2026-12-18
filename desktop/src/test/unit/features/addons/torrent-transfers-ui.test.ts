/**
 * T11 minimal UI: torrent options in the read sheet require an explicit click,
 * are hidden when the gated resolution omits them, and the transfers panel
 * renders live status/progress with pause/resume/cancel actions.
 */
import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import AddonReadSheet from '$lib/features/addons/components/AddonReadSheet.svelte';
import TorrentTransfersPanel from '$lib/features/addons/components/TorrentTransfersPanel.svelte';
import type { AddonReadState } from '$lib/features/addons/useAddonReadSheet.svelte';
import type { TorrentAccessOption } from '$lib/shared/services/catalog/CatalogProvider';
import type { MessageKey } from '$lib/shared/i18n';
import {
  TorrentTransfersStore,
  type TorrentTransferInvoke,
  type TorrentTransferListen,
} from '$lib/shared/services/addons/torrentTransfersStore.svelte';
const t = (key: MessageKey): string => key;
const ADDON = 'aaaaaaaaaaaaaaaa';
const HASH = '8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70';
const OPTION: TorrentAccessOption = {
  source: 'torrent',
  addonId: ADDON,
  infoHash: HASH,
  name: 'Example Torrents',
  title: 'Moby Dick, EPUB',
  accessType: 'public-domain',
  format: 'epub',
  formatHint: 'epub',
  sources: ['https://tracker-a.example/announce'],
  contributors: [ADDON],
};
const LOADED_WITH_TORRENT: AddonReadState = {
  kind: 'Loaded',
  addonName: 'Space Books',
  access: {
    canDownloadInApp: false,
    downloadUrl: null,
    options: [],
    torrentOptions: [OPTION],
  },
};
const LOADED_OPTIONS_ONLY: AddonReadState = {
  kind: 'Loaded',
  addonName: 'Space Books',
  access: {
    canDownloadInApp: false,
    downloadUrl: null,
    options: [
      {
        group: 'FREE',
        titleKey: 'discover.accessOpen',
        url: 'https://example.org/book',
        opensInApp: false,
      },
    ],
  },
};
function readSheetProps(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    t,
    state: LOADED_WITH_TORRENT,
    onClose: vi.fn(),
    onRetry: vi.fn(),
    onAllow: vi.fn(),
    onDeny: vi.fn(),
    onCancel: vi.fn(),
    ...overrides,
  };
}
function transferDto(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    infoHash: HASH,
    addonId: ADDON,
    title: 'Moby Dick, EPUB',
    sources: ['https://tracker-a.example/announce'],
    status: 'downloading',
    progressPercent: 37.5,
    downloadedBytes: 768,
    totalBytes: 2048,
    downloadSpeedBps: 1024,
    uploadSpeedBps: 0,
    etaSeconds: 12,
    addedAt: 1000,
    updatedAt: 1000,
    ...overrides,
  };
}
describe('AddonReadSheet torrent options', () => {
  it('shows torrent options only when the gated resolution exposes them', () => {
    const { container } = render(AddonReadSheet, readSheetProps());
    expect(screen.getByText('addons.readSheet.torrent.title')).toBeTruthy();
    expect(screen.getByText('Moby Dick, EPUB')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'addons.readSheet.torrent.start' })).toBeTruthy();
    expect(container.textContent).toContain('Moby Dick, EPUB');
  });
  it('hides the torrent section when the resolution omits torrentOptions', () => {
    render(AddonReadSheet, readSheetProps({ state: LOADED_OPTIONS_ONLY }));
    expect(screen.queryByText('addons.readSheet.torrent.title')).toBeNull();
    expect(screen.queryByRole('button', { name: 'addons.readSheet.torrent.start' })).toBeNull();
    expect(screen.getByText('discover.accessOpen')).toBeTruthy();
  });
  it('starts only on explicit click and passes the option callback', async () => {
    const user = userEvent.setup();
    const onStartTorrent = vi.fn();
    render(AddonReadSheet, readSheetProps({ onStartTorrent }));
    expect(onStartTorrent).not.toHaveBeenCalled();
    await user.click(screen.getByRole('button', { name: 'addons.readSheet.torrent.start' }));
    expect(onStartTorrent).toHaveBeenCalledTimes(1);
    expect(onStartTorrent).toHaveBeenCalledWith(OPTION);
  });
});
function panelStore() {
  const calls: Array<{ command: string; args?: Record<string, unknown> }> = [];
  const invoke = vi.fn(async (command: string, args?: Record<string, unknown>) => {
    calls.push({ command, args });
    if (command === 'getTorrentTransfers') return [transferDto()];
    if (command === 'pauseTorrentTransfer') return [transferDto({ status: 'paused' })];
    if (command === 'resumeTorrentTransfer') {
      return [transferDto({ status: 'downloading', progressPercent: 80 })];
    }
    if (command === 'cancelTorrentTransfer') return [];
    return [];
  });
  const listenImpl: TorrentTransferListen = async (_event, handler) => {
    eventHandler = handler;
    return () => undefined;
  };
  let eventHandler: ((event: { payload: unknown }) => void) | null = null;
  const store = new TorrentTransfersStore({
    invoke: invoke as unknown as TorrentTransferInvoke,
    listen: listenImpl,
  });
  return { store, invoke, calls, emit: (payload: unknown) => eventHandler?.({ payload }) };
}
describe('TorrentTransfersPanel', () => {
  it('renders live progress and drives pause, resume and cancel actions', async () => {
    const user = userEvent.setup();
    const { store, emit } = panelStore();
    render(TorrentTransfersPanel, { t, store });
    await vi.waitFor(() => expect(screen.getByText('Moby Dick, EPUB')).toBeTruthy());
    expect(screen.getByText('addons.torrentTransfers.status.downloading')).toBeTruthy();
    expect(screen.getByText('38%')).toBeTruthy();
    emit([transferDto({ status: 'downloading', progressPercent: 75 })]);
    await vi.waitFor(() => expect(screen.getByText('75%')).toBeTruthy());
    await user.click(screen.getByRole('button', { name: 'addons.torrentTransfers.pause' }));
    await vi.waitFor(() =>
      expect(screen.getByText('addons.torrentTransfers.status.paused')).toBeTruthy(),
    );
    expect(store.transfers[0]?.status).toBe('paused');
    await user.click(screen.getByRole('button', { name: 'addons.torrentTransfers.resume' }));
    await vi.waitFor(() =>
      expect(screen.getByText('addons.torrentTransfers.status.downloading')).toBeTruthy(),
    );
    await user.click(screen.getByRole('button', { name: 'addons.torrentTransfers.cancel' }));
    await vi.waitFor(() => expect(screen.queryByText('Moby Dick, EPUB')).toBeNull());
  });
  it('shows a localized message and recovery hint for typed client failures', async () => {
    const invoke = vi.fn(async (command: string) => {
      if (command === 'getTorrentTransfers') {
        return [
          transferDto({
            status: 'error',
            errorCode: 'TORRENT_CLIENT_DISK_FULL',
            progressPercent: 0,
          }),
          transferDto({
            infoHash: '1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b',
            title: 'Second book',
            status: 'error',
            errorCode: 'TORRENT_CLIENT_CONNECTION_REFUSED',
            progressPercent: 0,
          }),
        ];
      }
      return [];
    });
    const store = new TorrentTransfersStore({
      invoke: invoke as unknown as TorrentTransferInvoke,
      listen: async () => () => undefined,
    });
    render(TorrentTransfersPanel, { t, store });
    await vi.waitFor(() =>
      expect(screen.getByText('addons.torrentTransfers.error.diskFull')).toBeTruthy(),
    );
    expect(screen.getByText('addons.torrentTransfers.hint.diskFull')).toBeTruthy();
    expect(screen.getByText('addons.torrentTransfers.error.connectionRefused')).toBeTruthy();
    expect(screen.getByText('addons.torrentTransfers.hint.connectionRefused')).toBeTruthy();
  });
  it('shows a stalled warning with a refresh affordance and recovers', async () => {
    const user = userEvent.setup();
    let stalled = true;
    const invoke = vi.fn(async (command: string) => {
      if (command === 'getTorrentTransfers') {
        return [transferDto({ warningCode: stalled ? 'TORRENT_TRANSFER_STALLED' : undefined })];
      }
      if (command === 'pollTorrentTransfers') {
        stalled = false;
        return [transferDto({ status: 'downloading', progressPercent: 80 })];
      }
      return [];
    });
    const store = new TorrentTransfersStore({
      invoke: invoke as unknown as TorrentTransferInvoke,
      listen: async () => () => undefined,
    });
    render(TorrentTransfersPanel, { t, store });
    await vi.waitFor(() =>
      expect(screen.getByText('addons.torrentTransfers.warning.stalled')).toBeTruthy(),
    );
    expect(screen.getByText('addons.torrentTransfers.hint.stalled')).toBeTruthy();
    await user.click(screen.getByRole('button', { name: 'addons.torrentTransfers.refresh' }));
    await vi.waitFor(() =>
      expect(screen.queryByText('addons.torrentTransfers.warning.stalled')).toBeNull(),
    );
    expect(invoke).toHaveBeenCalledWith('pollTorrentTransfers');
    expect(store.transfers[0]?.warningCode).toBeUndefined();
  });
  it('disables row actions while an action is in flight', async () => {
    const pending: { resolve: ((value: unknown) => void) | null } = { resolve: null };
    const invoke = vi.fn((command: string) => {
      if (command === 'getTorrentTransfers') {
        return Promise.resolve([transferDto({ status: 'paused' })]);
      }
      if (command === 'resumeTorrentTransfer') {
        return new Promise((resolve) => {
          pending.resolve = resolve;
        });
      }
      return Promise.resolve([]);
    });
    const store = new TorrentTransfersStore({
      invoke: invoke as unknown as TorrentTransferInvoke,
      listen: async () => () => undefined,
    });
    render(TorrentTransfersPanel, { t, store });
    await vi.waitFor(() =>
      expect(screen.getByRole('button', { name: 'addons.torrentTransfers.resume' })).toBeTruthy(),
    );
    const resumePromise = store.resume(HASH);
    await vi.waitFor(() => expect(store.busyInfoHash).toBe(HASH));
    const resumeButton = screen.getByRole('button', { name: 'addons.torrentTransfers.resume' });
    expect((resumeButton as HTMLButtonElement).disabled).toBe(true);
    const cancelButton = screen.getByRole('button', { name: 'addons.torrentTransfers.cancel' });
    expect((cancelButton as HTMLButtonElement).disabled).toBe(true);
    pending.resolve?.([transferDto({ status: 'downloading' })]);
    await resumePromise;
    expect(store.busyInfoHash).toBeNull();
  });
  it('shows a typed error alert when a transfer command is blocked', async () => {
    const invoke = vi.fn(async (command: string) => {
      if (command === 'getTorrentTransfers') {
        return [
          transferDto({
            status: 'error',
            errorCode: 'TORRENT_TRANSFER_NOT_IN_CLIENT',
            progressPercent: 0,
          }),
        ];
      }
      if (command === 'pauseTorrentTransfer') {
        throw { code: 'TORRENT_DISABLED', message: 'off', recoverable: false };
      }
      return [];
    });
    const store = new TorrentTransfersStore({
      invoke: invoke as unknown as TorrentTransferInvoke,
      listen: async () => () => undefined,
    });
    render(TorrentTransfersPanel, { t, store });
    await vi.waitFor(() =>
      expect(screen.getByText('addons.torrentTransfers.error.notInClient')).toBeTruthy(),
    );
    await store.pause(HASH);
    await vi.waitFor(() =>
      expect(screen.getByText('addons.torrentTransfers.error.disabled')).toBeTruthy(),
    );
  });
  it('renders resolving_metadata, telemetry, open-book CTA, retry, delete-files and file picker modal', async () => {
    const user = userEvent.setup();
    const onOpenBook = vi.fn();
    const invoke = vi.fn(async (command: string, args?: Record<string, unknown>) => {
      if (command === 'getTorrentTransfers') {
        return [
          transferDto({
            infoHash: HASH,
            title: 'Active Book',
            status: 'downloading',
            progressPercent: 50,
            downloadedBytes: 1024 * 1024,
            totalBytes: 2 * 1024 * 1024,
            downloadSpeedBps: 512 * 1024,
            uploadSpeedBps: 64 * 1024,
            etaSeconds: 90,
            peersConnected: 5,
            peersSeen: 12,
          }),
          transferDto({
            infoHash: '1111111111111111111111111111111111111111',
            title: 'Resolving Book',
            status: 'resolving_metadata',
            progressPercent: 0,
          }),
          transferDto({
            infoHash: '2222222222222222222222222222222222222222',
            title: 'Paused Imported Book',
            status: 'paused',
            progressPercent: 100,
            importStatus: 'imported',
            importBookId: 'book-42',
          }),
          transferDto({
            infoHash: '3333333333333333333333333333333333333333',
            title: 'Failed Book',
            status: 'error',
            errorCode: 'TORRENT_CLIENT_TIMEOUT',
            errorMessage: 'upstream socket timed out',
          }),
        ];
      }
      if (command === 'getTorrentFiles') {
        return [
          {
            index: 0,
            name: 'book.epub',
            sizeBytes: 1024 * 1024,
            downloadedBytes: 512 * 1024,
            selected: true,
            isReadableBook: true,
          },
          {
            index: 1,
            name: 'readme.txt',
            sizeBytes: 1024,
            downloadedBytes: 0,
            selected: false,
            isReadableBook: false,
          },
        ];
      }
      if (command === 'selectTorrentFiles') {
        return [
          {
            index: 0,
            name: 'book.epub',
            sizeBytes: 1024 * 1024,
            downloadedBytes: 512 * 1024,
            selected: true,
            isReadableBook: true,
          },
          {
            index: 1,
            name: 'readme.txt',
            sizeBytes: 1024,
            downloadedBytes: 0,
            selected: true,
            isReadableBook: false,
          },
        ];
      }
      if (command === 'retryTorrentTransfer') {
        return transferDto({
          infoHash: String(args?.infoHash ?? ''),
          title: 'Failed Book',
          status: 'resolving_metadata',
        });
      }
      if (command === 'removeTorrentTransferWithData') {
        return [];
      }
      return [];
    });
    const store = new TorrentTransfersStore({
      invoke: invoke as unknown as TorrentTransferInvoke,
      listen: async () => () => undefined,
    });
    render(TorrentTransfersPanel, { t, store, onOpenBook });

    await vi.waitFor(() => expect(screen.getByText('Active Book')).toBeTruthy());
    expect(screen.getByText('addons.torrentTransfers.status.resolving_metadata')).toBeTruthy();
    expect(screen.getAllByTestId('transfer-bytes')[0]?.textContent).toContain('1 MB / 2 MB');
    expect(screen.getAllByTestId('transfer-dl-speed')[0]?.textContent).toContain('512 KB/s');
    expect(screen.getByTestId('transfer-ul-speed').textContent).toContain('64 KB/s');
    expect(screen.getByTestId('transfer-eta')).toBeTruthy();
    expect(screen.getByTestId('transfer-peers')).toBeTruthy();
    expect(screen.getByTestId('transfer-error-message').textContent).toBe(
      'upstream socket timed out',
    );

    // Paused at 100% with imported status shows Open book CTA
    await user.click(screen.getByTestId('transfer-open-book'));
    expect(onOpenBook).toHaveBeenCalledWith('book-42');

    // Retry button on errored transfer
    await user.click(screen.getByRole('button', { name: 'addons.torrentTransfers.retry' }));
    expect(invoke).toHaveBeenCalledWith('retryTorrentTransfer', {
      infoHash: '3333333333333333333333333333333333333333',
    });

    // Files modal on active transfer
    const filesButtons = screen.getAllByRole('button', { name: 'addons.torrentTransfers.files' });
    await user.click(filesButtons[0]!);
    await vi.waitFor(() => expect(screen.getByTestId('torrent-files-list')).toBeTruthy());
    expect(screen.getByTestId('torrent-file-readable-badge-0')).toBeTruthy();
    await user.click(screen.getByTestId('torrent-file-checkbox-1'));
    await user.click(
      screen.getByRole('button', { name: 'addons.torrentTransfers.filesModal.apply' }),
    );
    await vi.waitFor(() =>
      expect(invoke).toHaveBeenCalledWith('selectTorrentFiles', {
        infoHash: HASH,
        fileIndices: [0, 1],
      }),
    );

    // Delete files action
    const deleteButtons = screen.getAllByRole('button', {
      name: 'addons.torrentTransfers.deleteFiles',
    });
    await user.click(deleteButtons[0]!);
    await vi.waitFor(() =>
      expect(invoke).toHaveBeenCalledWith('removeTorrentTransferWithData', { infoHash: HASH }),
    );
  });
});
