/**
 * Torrent transfer withdrawal seam.
 *
 * The internal torrent transfer registry (which knows the hashes NEXO started
 * and how to pause/stop them in the local client) arrives in T11. Until a
 * controller binds here, withdrawals are queued by addon id; binding a
 * controller replays the queue so a consent withdrawal is never lost.
 *
 * Backend note: `has_addon_torrent_consent` in `addon_consent.rs` is the
 * canonical backend consent check for torrent commands (T11); this seam only
 * reacts to a renderer-side withdrawal after that consent row is persisted.
 */
export type TorrentWithdrawalHook = (addonId: string) => void | Promise<void>;

export interface TorrentTransferController {
  /**
   * Pause or stop every torrent transfer NEXO started for `addonId`.
   * Implementations must be idempotent and never touch user-added torrents.
   */
  stopAddonTorrents(addonId: string): void | Promise<void>;
}

let controller: TorrentTransferController | null = null;
const queued = new Set<string>();

async function invokeStop(active: TorrentTransferController, addonId: string): Promise<void> {
  try {
    await active.stopAddonTorrents(addonId);
  } catch {
    // A failing controller must not break consent withdrawal or the replay loop.
  }
}

/**
 * Bind (or unbind) the T11 transfer controller. Binding a controller replays
 * every withdrawal that happened while none was registered.
 */
export async function registerTorrentTransferController(
  next: TorrentTransferController | null,
): Promise<void> {
  controller = next;
  if (next === null) return;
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

/** Addon ids whose withdrawal is waiting for a controller (diagnostics/tests). */
export function queuedTorrentWithdrawals(): readonly string[] {
  return [...queued];
}

/** Clear the seam state between tests. */
export function resetTorrentTransfersForTests(): void {
  controller = null;
  queued.clear();
}
