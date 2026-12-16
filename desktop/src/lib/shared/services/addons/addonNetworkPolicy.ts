import type { SettingsPort } from '$lib/shared/ports/SettingsPort';
import { TauriSettingsAdapter } from '$lib/shared/ports/adapters/tauri/TauriSettingsAdapter';
import type { AppSettingDto } from '$lib/shared/types';

/** Setting read by the Rust fetchAddonResource SSRF guard. */
export const ADDON_ALLOW_LOCAL_NETWORK_KEY = 'addons.allowLocalNetwork' as const;

export type AddonNetworkPolicyDeps = {
  getSettings?: () => Promise<AppSettingDto[]>;
  upsertSettings?: (settings: AppSettingDto[]) => Promise<void>;
  now?: () => string;
};

const defaultSettingsPort: SettingsPort = new TauriSettingsAdapter();

export function parseAddonAllowLocalNetwork(
  settings: readonly AppSettingDto[] | null | undefined,
): boolean {
  if (!Array.isArray(settings)) return false;
  const row = settings.find((entry) => entry.key === ADDON_ALLOW_LOCAL_NETWORK_KEY);
  if (!row) return false;
  try {
    return JSON.parse(row.valueJson) === true;
  } catch {
    return false;
  }
}

export async function getAddonAllowLocalNetwork(
  deps: AddonNetworkPolicyDeps = {},
): Promise<boolean> {
  const readSettings = deps.getSettings ?? (() => defaultSettingsPort.getAppSettings());
  try {
    const settings = await readSettings();
    return parseAddonAllowLocalNetwork(settings);
  } catch {
    return false;
  }
}

export async function setAddonAllowLocalNetwork(
  enabled: boolean,
  deps: AddonNetworkPolicyDeps = {},
): Promise<void> {
  const writeSettings =
    deps.upsertSettings ??
    ((settings: AppSettingDto[]) => defaultSettingsPort.upsertAppSettings(settings));
  const now = deps.now ?? (() => new Date().toISOString());
  await writeSettings([
    {
      key: ADDON_ALLOW_LOCAL_NETWORK_KEY,
      valueJson: JSON.stringify(enabled),
      updatedAt: now(),
    },
  ]);
}
