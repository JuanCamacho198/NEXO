import { pushToast as defaultPushToast } from '$lib/shared/stores/ToastQueue.svelte';
import type { MessageKey } from '$lib/shared/i18n';
import {
  getAddonAllowLocalNetwork,
  setAddonAllowLocalNetwork,
} from '$lib/shared/services/addons/addonNetworkPolicy';

export type AddonLocalNetworkDeps = {
  get?: () => Promise<boolean>;
  set?: (enabled: boolean) => Promise<void>;
  pushToast?: typeof defaultPushToast;
  t?: (key: MessageKey, params?: Record<string, string | number>) => string;
};

export function createAddonLocalNetworkState(deps: AddonLocalNetworkDeps = {}): {
  enabled: boolean;
  isLoading: boolean;
  isSaving: boolean;
  refresh: () => Promise<void>;
  handleToggle: (next: boolean) => Promise<void>;
} {
  const read = deps.get ?? (() => getAddonAllowLocalNetwork());
  const write = deps.set ?? ((enabled: boolean) => setAddonAllowLocalNetwork(enabled));
  const translate = (key: MessageKey, params?: Record<string, string | number>): string =>
    (deps.t ?? ((k: MessageKey) => k))(key, params);
  const notify = (kind: 'success' | 'error', message: string): void =>
    (deps.pushToast ?? defaultPushToast)(kind, message);

  let enabled = $state(false);
  let isLoading = $state(true);
  let isSaving = $state(false);

  async function refresh(): Promise<void> {
    isLoading = true;
    try {
      enabled = await read();
    } catch {
      enabled = false;
    } finally {
      isLoading = false;
    }
  }

  async function handleToggle(next: boolean): Promise<void> {
    if (isSaving) return;
    const previous = enabled;
    enabled = next;
    isSaving = true;
    try {
      await write(next);
    } catch (e) {
      enabled = previous;
      notify('error', e instanceof Error ? e.message : translate('addons.localNetwork.saveFailed'));
    } finally {
      isSaving = false;
    }
  }

  return {
    get enabled() {
      return enabled;
    },
    get isLoading() {
      return isLoading;
    },
    get isSaving() {
      return isSaving;
    },
    refresh,
    handleToggle,
  };
}
