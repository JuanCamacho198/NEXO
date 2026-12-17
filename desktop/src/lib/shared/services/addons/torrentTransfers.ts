/**
 * Torrent transfer withdrawal seam.
 *
 * The internal torrent transfer registry (which knows the hashes NEXO started
 * and how to pause/stop them in the local client) arrives in T11. Until a
 * controller binds here, withdrawals are queued by addon id (or as a global
 * stop-all signal for the master switch being turned off); binding a
 * controller replays the queue so a withdrawal is never lost.
 *
 * T11 contract: the bound controller MUST implement both `stopAddonTorrents`
 * and `stopAllTorrents`. `stopAllTorrents` pauses or stops every torrent NEXO
 * started across all addons (idempotent, never touching user-added torrents)
 * and is invoked when the global torrent master switch is turned off.
 *
 * Backend note: `has_addon_torrent_consent` in `addon_consent.rs` and the
 * persisted `torrent.enabled` setting are the canonical backend checks for
 * torrent commands (T11); this seam only reacts to a renderer-side withdrawal
 * after consent/settings are persisted.
 */
import { invoke as tauriInvoke } from '@tauri-apps/api/core';
export type TorrentWithdrawalHook = (addonId: string) => void | Promise<void>;
export type TorrentTransferInvoke = <T>(
  command: string,
  args?: Record<string, unknown>,
) => Promise<T>;
export interface BackendTorrentTransferControllerDeps {
  invoke?: TorrentTransferInvoke;
}

export interface TorrentTransferController {
  /**
   * Pause or stop every torrent transfer NEXO started for `addonId`.
   * Implementations must be idempotent and never touch user-added torrents.
   */
  stopAddonTorrents(addonId: string): void | Promise<void>;

  /**
   * Pause or stop every torrent transfer NEXO started across all addons.
   * Required by the T11 contract when the global master switch is turned off;
   * optional only so existing per-addon-only test stubs keep compiling. When
   * absent, the global stop signal stays queued for the next capable controller.
   */
  stopAllTorrents?(): void | Promise<void>;
}

let controller: TorrentTransferController | null = null;
const queued = new Set<string>();
let stopAllQueued = false;

async function invokeStop(active: TorrentTransferController, addonId: string): Promise<void> {
  try {
    await active.stopAddonTorrents(addonId);
  } catch {
    // A failing controller must not break consent withdrawal or the replay loop.
  }
}

async function invokeStopAll(active: TorrentTransferController): Promise<boolean> {
  if (typeof active.stopAllTorrents !== 'function') return false;
  try {
    await active.stopAllTorrents();
    return true;
  } catch {
    // A failing controller must not break the master-switch withdrawal.
    return true;
  }
}

/**
 * Bind (or unbind) the T11 transfer controller. Binding a controller replays
 * every withdrawal that happened while none was registered (including a queued
 * global master-switch stop).
 */
export async function registerTorrentTransferController(
  next: TorrentTransferController | null,
): Promise<void> {
  controller = next;
  if (next === null) return;
  if (stopAllQueued && typeof next.stopAllTorrents === 'function') {
    stopAllQueued = false;
    await invokeStopAll(next);
  }
  const pending = [...queued];
  queued.clear();
  await Promise.all(pending.map((addonId) => invokeStop(next, addonId)));
}

/** Withdrawal hook wired into AddonConsentService: stop or queue per addon. */
export async function stopAddonTorrents(addonId: string): Promise<void> {
  if (controller === null) {
    queued.add(addonId);
    return;
  }
  await invokeStop(controller, addonId);
}

/**
 * Global withdrawal when the torrent master switch is turned off: pause or
 * stop every NEXO-started torrent, or queue the signal until T11 binds.
 */
export async function stopAllTorrents(): Promise<void> {
  if (controller === null) {
    stopAllQueued = true;
    return;
  }
  const handled = await invokeStopAll(controller);
  if (!handled) stopAllQueued = true;
}

/**
 * Production T11 controller: pauses/stops NEXO-started transfers in the Rust
 * registry through the backend commands. The backend only ever touches hashes
 * in its own registry, so user-added torrents are never affected.
 */
export function createBackendTorrentTransferController(
  deps: BackendTorrentTransferControllerDeps = {},
): TorrentTransferController {
  const runInvoke = deps.invoke ?? (tauriInvoke as TorrentTransferInvoke);
  return {
    async stopAddonTorrents(addonId: string): Promise<void> {
      await runInvoke('stopAddonTorrentTransfers', { addonId });
    },
    async stopAllTorrents(): Promise<void> {
      await runInvoke('stopAllTorrentTransfers');
    },
  };
}
/**
 * Bind the production backend controller and replay any withdrawal queued
 * while no controller was bound (T9 master-switch off or per-addon consent
 * withdrawal before startup finished).
 */
export async function bindBackendTorrentTransferController(
  deps: BackendTorrentTransferControllerDeps = {},
): Promise<void> {
  await registerTorrentTransferController(createBackendTorrentTransferController(deps));
}
/** Addon ids whose withdrawal is waiting for a controller (diagnostics/tests). */
export function queuedTorrentWithdrawals(): readonly string[] {
  return [...queued];
}

/** Whether the global master-off stop is waiting for a capable controller. */
export function isTorrentStopAllQueued(): boolean {
  return stopAllQueued;
}

/** Clear the seam state between tests. */
export function resetTorrentTransfersForTests(): void {
  controller = null;
  queued.clear();
  stopAllQueued = false;
}
