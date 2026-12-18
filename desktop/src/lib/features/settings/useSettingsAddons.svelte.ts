import { pushToast as defaultPushToast } from '$lib/shared/stores/ToastQueue.svelte';
import type { MessageKey } from '$lib/shared/i18n';
import {
  AddonConfigurationRequiredError,
  AddonRegistry as DefaultAddonRegistry,
  type InstalledAddonRow,
} from '$lib/shared/services/addons/AddonRegistry';
import type {
  AddonRefreshOptions,
  AddonRefreshSummary,
} from '$lib/shared/services/addons/addonRefresh';
import { AddonFetchError, AddonFetchErrorCode } from '@nexo/manifest-validator';
import { resolveConfigureUrl } from '@nexo/addon-protocol';

export type AddonsDeps = {
  registry?: {
    listInstalled(): Promise<InstalledAddonRow[]>;
    install(url: string): Promise<unknown>;
    setEnabled(id: string, enabled: boolean): Promise<void>;
    uninstall(id: string): Promise<void>;
    reorderAddon?: (id: string, direction: 'up' | 'down') => Promise<void>;
    refreshManifests?: (options?: AddonRefreshOptions) => Promise<AddonRefreshSummary>;
    /** Registry-mutation hook: fires after install/enable/disable/uninstall. */
    onChanged?: (listener: (version: number) => void) => () => void;
  };
  /** Called when the registry mutates so the live Discover composite rebuilds. */
  onAddonsChanged?: () => void;
  pushToast?: typeof defaultPushToast;
  t?: (key: MessageKey, params?: Record<string, string | number>) => string;
};

/** Inline install state for the Addons screen (Settings keeps its toast). */
export type InstallOutcome =
  | { kind: 'idle' }
  | { kind: 'installing' }
  | { kind: 'error'; code?: AddonFetchErrorCode; configureUrl?: string }
  | { kind: 'offline' };

export function createSettingsAddons(deps: AddonsDeps = {}): {
  url: string;
  installed: InstalledAddonRow[];
  isBusy: boolean;
  isRefreshingManifests: boolean;
  lastRefreshSummary: AddonRefreshSummary | null;
  installOutcome: InstallOutcome;
  refresh: () => Promise<void>;
  refreshManifests: (options?: AddonRefreshOptions) => Promise<AddonRefreshSummary | null>;
  handleInstall: () => Promise<void>;
  handleToggle: (id: string, enabled: boolean) => Promise<void>;
  handleUninstall: (id: string) => Promise<void>;
  handleReorder: (id: string, direction: 'up' | 'down') => Promise<void>;
} {
  const registry = deps.registry ?? new DefaultAddonRegistry();
  // t/pushToast resolve PER CALL (not once at construction) so the app-wide
  // singleton (created at module load) still uses the mounted surface's
  // translator and toast host.
  const translate = (key: MessageKey, params?: Record<string, string | number>): string =>
    (deps.t ?? ((k: MessageKey) => k))(key, params);
  const notify = (kind: 'success' | 'error', message: string): void =>
    (deps.pushToast ?? defaultPushToast)(kind, message);
  registry.onChanged?.(() => {
    deps.onAddonsChanged?.();
    // An addon installed or changed elsewhere (a link, the first-party list)
    // makes the last by-URL failure stale.
    if (installOutcome.kind === 'error' || installOutcome.kind === 'offline') {
      installOutcome = { kind: 'idle' };
    }
    void refresh();
  });

  let url = $state('');
  let installed = $state<InstalledAddonRow[]>([]);
  let isBusy = $state(false);
  let isRefreshingManifests = $state(false);
  let lastRefreshSummary = $state<AddonRefreshSummary | null>(null);
  let autoRefreshStarted = false;
  let installOutcome = $state<InstallOutcome>({ kind: 'idle' });

  async function refreshManifests(
    options: AddonRefreshOptions = { force: true },
  ): Promise<AddonRefreshSummary | null> {
    if (!registry.refreshManifests) return null;
    if (isRefreshingManifests) return lastRefreshSummary;
    isRefreshingManifests = true;
    try {
      const summary = await registry.refreshManifests(options);
      lastRefreshSummary = summary;
      await refresh();
      return summary;
    } catch (e) {
      notify('error', e instanceof Error ? e.message : translate('settings.addons.installFailed'));
      return null;
    } finally {
      isRefreshingManifests = false;
    }
  }

  async function refresh(): Promise<void> {
    try {
      installed = await registry.listInstalled();
    } catch (e) {
      // A registry read failure must surface through the existing toast
      // plumbing, never escape as an unhandled rejection from a mount effect.
      notify('error', e instanceof Error ? e.message : translate('settings.addons.installFailed'));
      return;
    }
    if (!autoRefreshStarted && registry.refreshManifests) {
      autoRefreshStarted = true;
      // Non-forced: only manifests past the 24h TTL are checked. Fire and
      // forget so the installed list never waits on the network.
      void refreshManifests({ force: false });
    }
  }

  async function handleInstall(): Promise<void> {
    const target = url.trim();
    if (target === '') return;
    // Fail fast when offline: no registry I/O is attempted.
    if (typeof navigator !== 'undefined' && navigator.onLine === false) {
      installOutcome = { kind: 'offline' };
      notify('error', translate('settings.addons.installFailed'));
      return;
    }
    isBusy = true;
    installOutcome = { kind: 'installing' };
    try {
      await registry.install(target);
      url = '';
      installOutcome = { kind: 'idle' };
      await refresh();
      notify('success', translate('settings.addons.installedToast'));
    } catch (e) {
      const code = e instanceof AddonFetchError ? e.code : undefined;
      if (code === AddonFetchErrorCode.CONFIGURATION_REQUIRED) {
        const configureUrl =
          e instanceof AddonConfigurationRequiredError
            ? e.configureUrl
            : resolveConfigureUrl(target);
        installOutcome = { kind: 'error', code, configureUrl };
        notify('error', translate('addons.configureRequired'));
      } else {
        installOutcome =
          code === AddonFetchErrorCode.NETWORK ? { kind: 'offline' } : { kind: 'error', code };
        notify(
          'error',
          e instanceof Error ? e.message : translate('settings.addons.installFailed'),
        );
      }
    } finally {
      isBusy = false;
    }
  }

  async function handleToggle(id: string, enabled: boolean): Promise<void> {
    isBusy = true;
    try {
      await registry.setEnabled(id, enabled);
      await refresh();
    } finally {
      isBusy = false;
    }
  }

  async function handleUninstall(id: string): Promise<void> {
    isBusy = true;
    try {
      await registry.uninstall(id);
      await refresh();
      notify('success', translate('addons.uninstall.removedToast'));
    } catch (e) {
      notify('error', e instanceof Error ? e.message : translate('settings.addons.installFailed'));
    } finally {
      isBusy = false;
    }
  }

  async function handleReorder(id: string, direction: 'up' | 'down'): Promise<void> {
    if (!registry.reorderAddon) return;
    isBusy = true;
    try {
      // Optimistic swap so the row moves immediately; refresh reconciles state.
      const rows = installed.slice();
      const index = rows.findIndex((row) => row.id === id);
      const target = direction === 'up' ? index - 1 : index + 1;
      if (index >= 0 && target >= 0 && target < rows.length) {
        [rows[index], rows[target]] = [rows[target], rows[index]];
        installed = rows;
      }
      await registry.reorderAddon(id, direction);
      await refresh();
    } catch (e) {
      notify('error', e instanceof Error ? e.message : translate('addons.reorder.failed'));
      await refresh();
    } finally {
      isBusy = false;
    }
  }

  return {
    get url() {
      return url;
    },
    set url(v: string) {
      url = v;
    },
    get installed() {
      return installed;
    },
    get isBusy() {
      return isBusy;
    },
    get isRefreshingManifests() {
      return isRefreshingManifests;
    },
    get lastRefreshSummary() {
      return lastRefreshSummary;
    },
    get installOutcome() {
      return installOutcome;
    },
    refresh,
    refreshManifests,
    handleInstall,
    handleToggle,
    handleUninstall,
    handleReorder,
  };
}
