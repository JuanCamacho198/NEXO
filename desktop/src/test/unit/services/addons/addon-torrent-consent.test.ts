/**
 * Per-addon `torrent` consent scope (T8).
 *
 * The torrent scope is independent from `stream` and `library_meta`, defaults
 * off, persists through the store, survives a restart, and its withdrawal
 * invokes the transfer-withdrawal hook (service-level + queued seam). The
 * production singleton wires the Tauri store, exercised at the IPC boundary in
 * the companion store-wire test.
 */
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  AddonConsentService,
  InMemoryAddonConsentStore,
} from '$lib/shared/services/addons/AddonConsent';
import {
  queuedTorrentWithdrawals,
  registerTorrentTransferController,
  resetTorrentTransfersForTests,
  stopAddonTorrents,
} from '$lib/shared/services/addons/torrentTransfers';

const ADDON = 'a1b2c3d4e5f60718';

describe('AddonConsentService torrent scope', () => {
  it('defaults off before and after hydration', async () => {
    const service = new AddonConsentService(new InMemoryAddonConsentStore());
    expect(service.hasTorrentConsent(ADDON)).toBe(false);
    await service.ensureLoaded();
    expect(service.hasTorrentConsent(ADDON)).toBe(false);
  });

  it('a stream or library_meta grant never implies torrent', async () => {
    const service = new AddonConsentService(new InMemoryAddonConsentStore());
    await service.grant(ADDON);
    await service.grantLibraryMeta(ADDON);
    expect(service.hasConsent(ADDON)).toBe(true);
    expect(service.hasLibraryMetaConsent(ADDON)).toBe(true);
    expect(service.hasTorrentConsent(ADDON)).toBe(false);
  });

  it('a torrent grant never implies stream or library_meta', async () => {
    const service = new AddonConsentService(new InMemoryAddonConsentStore());
    await service.grantTorrent(ADDON);
    expect(service.hasTorrentConsent(ADDON)).toBe(true);
    expect(service.hasConsent(ADDON)).toBe(false);
    expect(service.hasLibraryMetaConsent(ADDON)).toBe(false);
  });

  it('grant and withdrawal persist under the torrent scope only', async () => {
    const store = new InMemoryAddonConsentStore();
    const setSpy = vi.spyOn(store, 'set');
    const service = new AddonConsentService(store);
    await service.grantTorrent(ADDON);
    expect(setSpy).toHaveBeenLastCalledWith(ADDON, true, 'torrent');
    expect(service.hasTorrentConsent(ADDON)).toBe(true);
    await service.revokeTorrent(ADDON);
    expect(setSpy).toHaveBeenLastCalledWith(ADDON, false, 'torrent');
    expect(service.hasTorrentConsent(ADDON)).toBe(false);
    expect(setSpy.mock.calls.every((call) => call[2] === 'torrent')).toBe(true);
  });

  it('survives a restart over the same store without touching other scopes', async () => {
    const store = new InMemoryAddonConsentStore();
    await new AddonConsentService(store).grantTorrent(ADDON);
    const restarted = new AddonConsentService(store);
    expect(restarted.hasTorrentConsent(ADDON)).toBe(false);
    await restarted.ensureLoaded();
    expect(restarted.hasTorrentConsent(ADDON)).toBe(true);
    expect(restarted.hasConsent(ADDON)).toBe(false);
    expect(restarted.hasLibraryMetaConsent(ADDON)).toBe(false);
  });

  it('is per addon: granting one addon does not grant another', async () => {
    const service = new AddonConsentService(new InMemoryAddonConsentStore());
    await service.grantTorrent(ADDON);
    expect(service.hasTorrentConsent('b1b2c3d4e5f60718')).toBe(false);
  });

  it('withdrawal invokes the hook with the addon id', async () => {
    const hook = vi.fn();
    const service = new AddonConsentService(new InMemoryAddonConsentStore(), undefined, hook);
    await service.grantTorrent(ADDON);
    await service.revokeTorrent(ADDON);
    expect(hook).toHaveBeenCalledTimes(1);
    expect(hook).toHaveBeenCalledWith(ADDON);
  });

  it('a failing hook never blocks or rolls back the withdrawal', async () => {
    const hook = vi.fn(async () => {
      throw new Error('torrent controller offline');
    });
    const service = new AddonConsentService(new InMemoryAddonConsentStore(), undefined, hook);
    await service.grantTorrent(ADDON);
    await expect(service.revokeTorrent(ADDON)).resolves.toBeUndefined();
    expect(service.hasTorrentConsent(ADDON)).toBe(false);
  });

  it('forget clears all three scopes and stops torrents for the addon', async () => {
    const hook = vi.fn();
    const store = new InMemoryAddonConsentStore();
    const service = new AddonConsentService(store, undefined, hook);
    await service.grant(ADDON);
    await service.grantLibraryMeta(ADDON);
    await service.grantTorrent(ADDON);
    await service.forget(ADDON);
    expect(service.hasConsent(ADDON)).toBe(false);
    expect(service.hasLibraryMetaConsent(ADDON)).toBe(false);
    expect(service.hasTorrentConsent(ADDON)).toBe(false);
    expect(hook).toHaveBeenCalledWith(ADDON);
    const restarted = new AddonConsentService(store);
    await restarted.ensureLoaded();
    expect(restarted.hasTorrentConsent(ADDON)).toBe(false);
  });
});

describe('torrent transfer withdrawal seam', () => {
  afterEach(() => {
    resetTorrentTransfersForTests();
  });

  it('queues withdrawals when no controller is registered', async () => {
    const hook = new AddonConsentService(
      new InMemoryAddonConsentStore(),
      undefined,
      stopAddonTorrents,
    );
    await hook.grantTorrent(ADDON);
    await hook.revokeTorrent(ADDON);
    expect(queuedTorrentWithdrawals()).toEqual([ADDON]);
  });

  it('replays queued withdrawals when a controller binds, then calls it directly', async () => {
    const stopAddonTorrentsSpy = vi.fn();
    await stopAddonTorrents(ADDON);
    expect(queuedTorrentWithdrawals()).toEqual([ADDON]);
    await registerTorrentTransferController({ stopAddonTorrents: stopAddonTorrentsSpy });
    expect(stopAddonTorrentsSpy).toHaveBeenCalledWith(ADDON);
    expect(queuedTorrentWithdrawals()).toEqual([]);
    await stopAddonTorrents('b1b2c3d4e5f60718');
    expect(stopAddonTorrentsSpy).toHaveBeenLastCalledWith('b1b2c3d4e5f60718');
  });

  it('a controller failure never rejects consent withdrawal', async () => {
    await registerTorrentTransferController({
      stopAddonTorrents: async () => {
        throw new Error('client gone');
      },
    });
    await expect(stopAddonTorrents(ADDON)).resolves.toBeUndefined();
  });
});
