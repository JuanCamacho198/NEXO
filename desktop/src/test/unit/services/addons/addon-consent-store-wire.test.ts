/**
 * Tauri consent store wire for the `torrent` scope.
 *
 * The renderer never touches SQLite directly: the store invokes the Rust
 * `listAddonConsents` / `setAddonConsent` commands with a scope-qualified key
 * (`<addonId>#torrent`, mirroring `addon_consent.rs`). Hydration maps the
 * suffix back to the torrent map; a bare stream row never answers as torrent.
 */
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { invoke } from '@tauri-apps/api/core';
import {
  AddonConsentService,
  TauriAddonConsentStore,
} from '$lib/shared/services/addons/AddonConsent';

const ADDON = 'a1b2c3d4e5f60718';

describe('Tauri consent store torrent wire', () => {
  beforeEach(() => {
    vi.mocked(invoke).mockReset();
  });

  it('persists a torrent grant under the addon#torrent key', async () => {
    vi.mocked(invoke).mockResolvedValueOnce([]).mockResolvedValueOnce(undefined);
    const service = new AddonConsentService(new TauriAddonConsentStore());
    await service.grantTorrent(ADDON);
    expect(invoke).toHaveBeenNthCalledWith(1, 'listAddonConsents');
    expect(invoke).toHaveBeenNthCalledWith(2, 'setAddonConsent', {
      id: `${ADDON}#torrent`,
      granted: true,
    });
  });

  it('persists a torrent withdrawal under the same scoped key', async () => {
    vi.mocked(invoke).mockResolvedValueOnce([]).mockResolvedValueOnce(undefined);
    const service = new AddonConsentService(new TauriAddonConsentStore());
    await service.revokeTorrent(ADDON);
    expect(invoke).toHaveBeenNthCalledWith(2, 'setAddonConsent', {
      id: `${ADDON}#torrent`,
      granted: false,
    });
  });

  it('hydrates the torrent map from scoped rows, never from the bare stream row', async () => {
    vi.mocked(invoke).mockResolvedValue([
      { addonId: ADDON, granted: true },
      { addonId: `${ADDON}#library_meta`, granted: true },
      { addonId: `${ADDON}#torrent`, granted: true },
    ]);
    const service = new AddonConsentService(new TauriAddonConsentStore());
    await service.ensureLoaded();
    expect(service.hasConsent(ADDON)).toBe(true);
    expect(service.hasLibraryMetaConsent(ADDON)).toBe(true);
    expect(service.hasTorrentConsent(ADDON)).toBe(true);
  });

  it('a stream row alone leaves torrent consent denied', async () => {
    vi.mocked(invoke).mockResolvedValue([{ addonId: ADDON, granted: true }]);
    const service = new AddonConsentService(new TauriAddonConsentStore());
    await service.ensureLoaded();
    expect(service.hasConsent(ADDON)).toBe(true);
    expect(service.hasTorrentConsent(ADDON)).toBe(false);
  });
});
