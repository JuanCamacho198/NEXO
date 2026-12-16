/**
 * Addon configure-page helpers. Opening a configure page is a browser launch
 * only: it never reads or mutates the registry, consent, or sync outbox.
 */
import { openUrl } from '@tauri-apps/plugin-opener';
import { resolveConfigureUrl, type AddonManifestV3 } from '@nexo/addon-protocol';
import type { AddonManifest } from '@nexo/manifest-validator';

export type ConfigureManifest = AddonManifestV3 | AddonManifest;

export function addonIsConfigurable(manifest?: ConfigureManifest | null): boolean {
  return (manifest as AddonManifestV3 | null | undefined)?.behaviorHints?.configurable === true;
}

export function addonConfigureUrl(installUrl: string, manifest?: ConfigureManifest | null): string {
  const override = (manifest as AddonManifestV3 | null | undefined)?.nexo?.configure;
  return resolveConfigureUrl(installUrl, override ?? null);
}

export async function openConfigurePage(configureUrl: string): Promise<void> {
  if (configureUrl.length === 0) return;
  await openUrl(configureUrl);
}

export async function openAddonConfigureUrl(
  installUrl: string,
  manifest?: ConfigureManifest | null,
): Promise<void> {
  await openConfigurePage(addonConfigureUrl(installUrl, manifest));
}
