/**
 * Local-only per-addon health, mirroring the Rust `installed_addons` row.
 * Health is never synced; it is derived from two local timestamps so a newer
 * success supersedes an older error (and vice versa).
 */
export type AddonHealth = 'ok' | 'error' | 'unknown';
export interface AddonHealthFields {
  health?: AddonHealth | string | null;
  lastOkAt?: number | null;
  lastErrorAt?: number | null;
}
export function normalizeAddonHealth(value: unknown): AddonHealth {
  return value === 'ok' || value === 'error' || value === 'unknown' ? value : 'unknown';
}
/**
 * Error at the same millisecond as the last ok wins; neither timestamp set
 * falls back to a supplied status (tests/fixtures) or `unknown`.
 */
export function deriveAddonHealth(row: AddonHealthFields): AddonHealth {
  const ok = row.lastOkAt ?? 0;
  const error = row.lastErrorAt ?? 0;
  if (ok === 0 && error === 0) {
    return row.health === undefined || row.health === null
      ? 'unknown'
      : normalizeAddonHealth(row.health);
  }
  return error >= ok ? 'error' : 'ok';
}
/** Failure reason from the protocol fanout → stable local error code. */
export function addonFailureReasonCode(reason: string): string {
  switch (reason) {
    case 'timeout':
      return 'ADDON_TIMEOUT';
    case 'network':
      return 'ADDON_NETWORK';
    case 'status':
      return 'ADDON_STATUS';
    case 'payload':
      return 'ADDON_PAYLOAD';
    default:
      return 'ADDON_ERROR';
  }
}
