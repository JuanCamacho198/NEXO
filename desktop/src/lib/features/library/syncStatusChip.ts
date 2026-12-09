import type { MessageKey } from '$lib/shared/i18n';

export type SyncChipInput = {
  offline: boolean;
  pending: number;
  flushing: boolean;
};

export type SyncChipState =
  | { kind: 'offline'; labelKey: MessageKey; count?: number }
  | { kind: 'syncing'; labelKey: MessageKey };

/**
 * The library header's single connection/sync chip. Online and idle shows
 * nothing, and so does online with changes that keep failing for a non-network
 * reason: that case keeps its own error surfacing.
 */
export function deriveSyncChipState({
  offline,
  pending,
  flushing,
}: SyncChipInput): SyncChipState | null {
  const count = Math.max(0, Math.floor(pending));
  if (offline) {
    if (count === 0) return { kind: 'offline', labelKey: 'discover.offlineLabel' };
    return {
      kind: 'offline',
      labelKey: count === 1 ? 'sync.chip.offlinePending.one' : 'sync.chip.offlinePending.other',
      count,
    };
  }
  if (flushing && count > 0) return { kind: 'syncing', labelKey: 'sync.status.syncing' };
  return null;
}
