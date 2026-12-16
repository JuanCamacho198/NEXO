/**
 * useInstallDeepLink — install deep-link state machine (sdd/addon-deeplink-v1
 * Work Unit A). Svelte 5 runes store mirroring useSettingsAddons patterns:
 * idle → parsing → fetching → confirming → installing → done | error.
 * Fetches + validates the manifest for preview (transport + validateManifest),
 * then installs via AddonRegistry.installManifest on confirm (single fetch).
 */
import {
  AddonFetchError,
  AddonFetchErrorCode,
  assertHttpsInstallUrl,
  type AddonManifest,
} from '@nexo/manifest-validator';
import {
  AddonConfigurationRequiredError,
  type AddonTransport,
} from '$lib/shared/services/addons/AddonRegistry';
import { loadManifest, resolveConfigureUrl, type AddonManifestV3 } from '@nexo/addon-protocol';

export interface InstallDeepLinkRegistry {
  /** The installed manifest as the registry parsed it (v3; v2 rows adapt). */
  installManifest(
    url: string,
    manifest: AddonManifestV3 | AddonManifest,
  ): Promise<AddonManifestV3 | AddonManifest>;
  listInstalled(): Promise<{ id: string; url: string }[]>;
}

export interface InstallDeepLinkDeps {
  registry: InstallDeepLinkRegistry;
  transport?: AddonTransport;
}

export type InstallDeepLinkState =
  'idle' | 'parsing' | 'fetching' | 'confirming' | 'installing' | 'done' | 'error';

export function createInstallDeepLink(deps: InstallDeepLinkDeps): {
  state: InstallDeepLinkState;
  manifest: AddonManifestV3 | AddonManifest | null;
  errorCode: AddonFetchErrorCode | null;
  configureUrl: string | null;
  dialogOpen: boolean;
  alreadyInstalled: boolean;
  handleInstallUrl: (url: string) => Promise<void>;
  confirm: () => Promise<void>;
  cancel: () => void;
} {
  const registry = deps.registry;
  const transport =
    deps.transport ??
    (async () => {
      throw new AddonFetchError(AddonFetchErrorCode.NETWORK, 'no transport');
    });
  let state = $state<InstallDeepLinkState>('idle');
  let manifest = $state<AddonManifestV3 | AddonManifest | null>(null);
  let errorCode = $state<AddonFetchErrorCode | null>(null);
  let configureUrl = $state<string | null>(null);
  let dialogOpen = $state(false);
  let alreadyInstalled = $state(false);
  let pendingUrl: string | null = null;
  let busy = false;

  async function handleInstallUrl(url: string): Promise<void> {
    if (busy) return;
    busy = true;
    state = 'parsing';
    errorCode = null;
    configureUrl = null;
    try {
      assertHttpsInstallUrl(url);
      pendingUrl = url;
      state = 'fetching';
      const fetched = await transport(url);
      if (fetched.status < 200 || fetched.status >= 300) {
        throw new AddonFetchError(
          AddonFetchErrorCode.NETWORK,
          `addon fetch status ${fetched.status}`,
        );
      }
      const loaded = loadManifest(fetched.body, fetched.contentType);
      manifest = loaded;
      if (loaded.behaviorHints?.configurationRequired === true) {
        pendingUrl = null;
        configureUrl = resolveConfigureUrl(url, loaded.nexo?.configure);
        errorCode = AddonFetchErrorCode.CONFIGURATION_REQUIRED;
        state = 'error';
        dialogOpen = true;
        return;
      }
      const rows = await registry.listInstalled();
      alreadyInstalled = rows.some((row) => row.url === url);
      state = 'confirming';
      dialogOpen = true;
    } catch (e) {
      state = 'error';
      errorCode = e instanceof AddonFetchError ? e.code : AddonFetchErrorCode.INVALID_MANIFEST;
      dialogOpen = true;
      pendingUrl = null;
    } finally {
      busy = false;
    }
  }

  async function confirm(): Promise<void> {
    if (!pendingUrl || !manifest || busy) return;
    busy = true;
    state = 'installing';
    try {
      await registry.installManifest(pendingUrl, manifest);
      state = 'done';
      dialogOpen = false;
      pendingUrl = null;
      manifest = null;
      configureUrl = null;
    } catch (e) {
      state = 'error';
      errorCode = e instanceof AddonFetchError ? e.code : AddonFetchErrorCode.INVALID_MANIFEST;
      if (e instanceof AddonConfigurationRequiredError) configureUrl = e.configureUrl;
      else if (errorCode === AddonFetchErrorCode.CONFIGURATION_REQUIRED && pendingUrl) {
        configureUrl = resolveConfigureUrl(pendingUrl);
      }
      dialogOpen = true;
    } finally {
      busy = false;
    }
  }

  function cancel(): void {
    state = 'idle';
    errorCode = null;
    configureUrl = null;
    dialogOpen = false;
    pendingUrl = null;
    manifest = null;
  }

  return {
    get state() {
      return state;
    },
    get manifest() {
      return manifest;
    },
    get errorCode() {
      return errorCode;
    },
    get configureUrl() {
      return configureUrl;
    },
    get dialogOpen() {
      return dialogOpen;
    },
    get alreadyInstalled() {
      return alreadyInstalled;
    },
    handleInstallUrl,
    confirm,
    cancel,
  };
}
