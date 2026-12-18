import { describe, it, expect, vi } from 'vitest';

import { createSettingsAddons } from '$lib/features/settings/useSettingsAddons.svelte';
import {
  AddonConfigurationRequiredError,
  AddonFetchError,
  AddonFetchErrorCode,
  type InstalledAddonRow,
} from '$lib/shared/services/addons/AddonRegistry';

const ROW: InstalledAddonRow = {
  id: 'addon-id-1',
  url: 'https://example.com/manifest.json',
  manifest: {
    id: 'my-addon',
    name: 'My Addon',
    version: '1.0.0',
    catalogs: [{ type: 'book', id: 'main', name: 'Main catalog' }],
    resources: ['catalog'],
  },
  enabled: true,
  addedAt: 1,
  position: 0,
  updatedAt: 1,
};

function fakeRegistry() {
  let rows: InstalledAddonRow[] = [];
  return {
    setRows(next: InstalledAddonRow[]) {
      rows = next;
    },
    listInstalled: vi.fn(async () => rows),
    install: vi.fn(async (url: string) => {
      rows = [...rows, { ...ROW, id: `id-${url}`, url }];
      return ROW.manifest;
    }),
    setEnabled: vi.fn(async (id: string, enabled: boolean) => {
      rows = rows.map((r) => (r.id === id ? { ...r, enabled } : r));
    }),
    uninstall: vi.fn(async (id: string) => {
      rows = rows.filter((r) => r.id !== id);
    }),
    reorderAddon: vi.fn(async (id: string, direction: 'up' | 'down') => {
      const index = rows.findIndex((r) => r.id === id);
      const target = direction === 'up' ? index - 1 : index + 1;
      if (index < 0 || target < 0 || target >= rows.length) return;
      const next = rows.slice();
      [next[index], next[target]] = [next[target], next[index]];
      rows = next.map((row, position) => ({ ...row, position }));
    }),
  };
}

describe('useSettingsAddons', () => {
  it('loads installed addons on refresh', async () => {
    const registry = fakeRegistry();
    registry.setRows([ROW]);
    const d = createSettingsAddons({ registry });
    await d.refresh();
    expect(registry.listInstalled).toHaveBeenCalled();
    expect(d.installed).toHaveLength(1);
    expect(d.installed[0].id).toBe('addon-id-1');
    expect(d.isBusy).toBe(false);
  });

  it('handleInstall installs by URL, clears input, refreshes, toasts success', async () => {
    const registry = fakeRegistry();
    const pushToast = vi.fn();
    const d = createSettingsAddons({ registry, pushToast });
    d.url = 'https://example.com/manifest.json';
    await d.handleInstall();
    expect(registry.install).toHaveBeenCalledWith('https://example.com/manifest.json');
    expect(d.url).toBe('');
    expect(d.installed).toHaveLength(1);
    expect(pushToast).toHaveBeenCalledWith('success', expect.any(String));
    expect(d.isBusy).toBe(false);
  });

  it('handleInstall toasts error and keeps URL on failure', async () => {
    const registry = fakeRegistry();
    registry.install.mockRejectedValue(new Error('ADDON_FETCH_HTTPS_REQUIRED'));
    const pushToast = vi.fn();
    const d = createSettingsAddons({ registry, pushToast });
    d.url = 'http://example.com/manifest.json';
    await d.handleInstall();
    expect(pushToast).toHaveBeenCalledWith('error', expect.any(String));
    expect(d.url).toBe('http://example.com/manifest.json');
    expect(d.isBusy).toBe(false);
  });

  it('handleInstall ignores empty or blank URLs', async () => {
    const registry = fakeRegistry();
    const d = createSettingsAddons({ registry });
    d.url = '   ';
    await d.handleInstall();
    expect(registry.install).not.toHaveBeenCalled();
  });

  it('handleToggle persists enable/disable and refreshes', async () => {
    const registry = fakeRegistry();
    registry.setRows([ROW]);
    const d = createSettingsAddons({ registry });
    await d.refresh();
    await d.handleToggle('addon-id-1', false);
    expect(registry.setEnabled).toHaveBeenCalledWith('addon-id-1', false);
    expect(d.installed[0].enabled).toBe(false);
  });

  it('handleUninstall removes the addon and refreshes', async () => {
    const registry = fakeRegistry();
    registry.setRows([ROW]);
    const d = createSettingsAddons({ registry });
    await d.refresh();
    await d.handleUninstall('addon-id-1');
    expect(registry.uninstall).toHaveBeenCalledWith('addon-id-1');
    expect(d.installed).toHaveLength(0);
  });

  it('handleReorder persists the swap and refreshes the installed order', async () => {
    const registry = fakeRegistry();
    const SECOND: InstalledAddonRow = { ...ROW, id: 'addon-id-2', position: 1 };
    registry.setRows([ROW, SECOND]);
    const d = createSettingsAddons({ registry });
    await d.refresh();
    await d.handleReorder('addon-id-2', 'up');
    expect(registry.reorderAddon).toHaveBeenCalledWith('addon-id-2', 'up');
    expect(d.installed.map((row) => row.id)).toEqual(['addon-id-2', 'addon-id-1']);
    expect(d.isBusy).toBe(false);
  });

  it('tracks installOutcome idle → installing → idle on success', async () => {
    const registry = fakeRegistry();
    let release!: (value: typeof ROW.manifest) => void;
    const gate = new Promise<typeof ROW.manifest>((resolve) => {
      release = resolve;
    });
    registry.install.mockReturnValueOnce(gate);
    const d = createSettingsAddons({ registry });
    expect(d.installOutcome).toEqual({ kind: 'idle' });
    d.url = 'https://example.com/manifest.json';
    const pending = d.handleInstall();
    expect(d.installOutcome).toEqual({ kind: 'installing' });
    release(ROW.manifest);
    await pending;
    expect(d.installOutcome).toEqual({ kind: 'idle' });
    expect(d.isBusy).toBe(false);
  });

  it('records an inline error outcome with the fetch code on install failure', async () => {
    const registry = fakeRegistry();
    registry.install.mockRejectedValue(
      new AddonFetchError(AddonFetchErrorCode.INVALID_MANIFEST, 'bad manifest'),
    );
    const pushToast = vi.fn();
    const d = createSettingsAddons({ registry, pushToast });
    d.url = 'https://example.com/manifest.json';
    await d.handleInstall();
    expect(d.installOutcome).toEqual({ kind: 'error', code: 'ADDON_FETCH_INVALID_MANIFEST' });
    expect(pushToast).toHaveBeenCalledWith('error', expect.any(String));
    expect(d.url).toBe('https://example.com/manifest.json');
    expect(d.isBusy).toBe(false);
  });

  it('an addon installed another way (a link) clears the earlier install error', async () => {
    const registry = fakeRegistry();
    let changed: (version: number) => void = () => undefined;
    const d = createSettingsAddons({
      registry: {
        ...registry,
        onChanged: (listener: (version: number) => void) => {
          changed = listener;
          return () => undefined;
        },
      },
      pushToast: vi.fn(),
    });
    registry.install.mockRejectedValueOnce(
      new AddonFetchError(AddonFetchErrorCode.INVALID_MANIFEST, 'addon fetch status 404'),
    );
    d.url = 'https://example.com/missing.json';
    await d.handleInstall();
    expect(d.installOutcome.kind).toBe('error');

    changed(1);

    expect(d.installOutcome).toEqual({ kind: 'idle' });
  });

  it('maps CONFIGURATION_REQUIRED to an error outcome with the configure URL', async () => {
    const registry = fakeRegistry();
    registry.install.mockRejectedValue(
      new AddonConfigurationRequiredError('https://example.com/addons/x/config123/configure'),
    );
    const pushToast = vi.fn();
    const d = createSettingsAddons({ registry, pushToast, t: (key) => key });
    d.url = 'https://example.com/addons/x/config123/manifest.json';
    await d.handleInstall();
    expect(d.installed).toHaveLength(0);
    expect(d.installOutcome).toEqual({
      kind: 'error',
      code: 'ADDON_FETCH_CONFIGURATION_REQUIRED',
      configureUrl: 'https://example.com/addons/x/config123/configure',
    });
    expect(pushToast).toHaveBeenCalledWith('error', 'addons.configureRequired');
    expect(d.url).toBe('https://example.com/addons/x/config123/manifest.json');
    expect(d.isBusy).toBe(false);
  });

  it('maps a transport NETWORK failure to the offline outcome', async () => {
    const registry = fakeRegistry();
    registry.install.mockRejectedValue(
      new AddonFetchError(AddonFetchErrorCode.NETWORK, 'connection down'),
    );
    const pushToast = vi.fn();
    const d = createSettingsAddons({ registry, pushToast });
    d.url = 'https://example.com/manifest.json';
    await d.handleInstall();
    expect(d.installOutcome).toEqual({ kind: 'offline' });
    expect(pushToast).toHaveBeenCalledWith('error', expect.any(String));
    expect(d.isBusy).toBe(false);
  });

  it('fails fast with offline and no registry I/O when navigator is offline', async () => {
    const restore = stubOnline(false);
    try {
      const registry = fakeRegistry();
      const pushToast = vi.fn();
      const d = createSettingsAddons({ registry, pushToast });
      d.url = 'https://example.com/manifest.json';
      await d.handleInstall();
      expect(registry.install).not.toHaveBeenCalled();
      expect(d.installOutcome).toEqual({ kind: 'offline' });
      expect(pushToast).toHaveBeenCalledWith('error', expect.any(String));
      expect(d.url).toBe('https://example.com/manifest.json');
      expect(d.isBusy).toBe(false);
    } finally {
      restore();
    }
  });

  it('resolves pushToast per call so a late-bound notifier is honored', async () => {
    const registry = fakeRegistry();
    registry.install.mockRejectedValue(new Error('boom'));
    const deps = { registry, pushToast: vi.fn() };
    const d = createSettingsAddons(deps);
    const late = vi.fn();
    deps.pushToast = late;
    d.url = 'https://example.com/manifest.json';
    await d.handleInstall();
    expect(late).toHaveBeenCalledWith('error', expect.any(String));
    expect(deps.pushToast).toBe(late);
  });

  it('shares one registry across surfaces: a mutation through one instance is observed by the other', async () => {
    const registry = fakeRegistry();
    const settingsSurface = createSettingsAddons({ registry });
    const screenSurface = createSettingsAddons({ registry });
    settingsSurface.url = 'https://example.com/manifest.json';
    await settingsSurface.handleInstall();
    await screenSurface.refresh();
    expect(screenSurface.installed).toHaveLength(1);
    expect(screenSurface.installed[0].url).toBe('https://example.com/manifest.json');
  });
  it('triggers one non-forced manifest refresh on store initialization/refresh', async () => {
    const summary = {
      total: 1,
      attempted: 1,
      updated: 0,
      notModified: 1,
      failed: 0,
      skipped: 0,
    };
    const refreshManifests = vi.fn(async () => summary);
    const registry = { ...fakeRegistry(), refreshManifests };
    registry.setRows([ROW]);
    const d = createSettingsAddons({ registry });
    await d.refresh();
    await vi.waitFor(() => expect(refreshManifests).toHaveBeenCalledTimes(1));
    expect(refreshManifests).toHaveBeenCalledWith({ force: false });
    await d.refresh();
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(refreshManifests).toHaveBeenCalledTimes(1);
    expect(d.lastRefreshSummary).toEqual(summary);
  });
  it('manual refresh forces manifest refresh and exposes the summary', async () => {
    const summary = {
      total: 2,
      attempted: 2,
      updated: 1,
      notModified: 1,
      failed: 0,
      skipped: 0,
    };
    const refreshManifests = vi.fn(async () => summary);
    const registry = { ...fakeRegistry(), refreshManifests };
    registry.setRows([ROW]);
    const d = createSettingsAddons({ registry });
    const result = await d.refreshManifests();
    expect(result).toEqual(summary);
    expect(refreshManifests).toHaveBeenCalledWith({ force: true });
    expect(d.isRefreshingManifests).toBe(false);
  });
});

/** Stub navigator.onLine; returns a restore function. */
function stubOnline(value: boolean): () => void {
  const original = Object.getOwnPropertyDescriptor(window.navigator, 'onLine');
  Object.defineProperty(window.navigator, 'onLine', { value, configurable: true });
  return () => {
    if (original) Object.defineProperty(window.navigator, 'onLine', original);
    else Reflect.deleteProperty(window.navigator, 'onLine');
  };
}
