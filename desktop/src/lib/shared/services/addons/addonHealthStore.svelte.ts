/**
 * Per-addon health store (T13).
 *
 * Mirrors the backend `addon_health` table over IPC: initial snapshot from
 * `getAddonHealth` and live updates on `addon-health://update`. Only degraded
 * addons are stored; a healthy addon has no entry. Torrent failures own the
 * reason code, so the addons UI can show the same localized message used by
 * the transfers panel and de-prioritize torrent options from failing addons.
 */
import { invoke } from '@tauri-apps/api/core';
import { listen, type UnlistenFn } from '@tauri-apps/api/event';

export const ADDON_HEALTH_EVENT = 'addon-health://update';

export interface AddonHealthEntry {
  addonId: string;
  status: 'degraded';
  reasonCode?: string;
  failureCount: number;
  lastFailedAt: number;
  expiresAt: number;
}

export type AddonHealthInvoke = <T>(command: string, args?: Record<string, unknown>) => Promise<T>;
export type AddonHealthListen = (
  event: string,
  handler: (event: { payload: unknown }) => void,
) => Promise<UnlistenFn>;

export interface AddonHealthDeps {
  invoke?: AddonHealthInvoke;
  listen?: AddonHealthListen;
}

function numberOr(value: unknown, fallback = 0): number {
  const numeric = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(numeric) ? numeric : fallback;
}

function normalizeEntry(raw: unknown): AddonHealthEntry | null {
  if (raw === null || typeof raw !== 'object') return null;
  const record = raw as Record<string, unknown>;
  if (typeof record.addonId !== 'string' || record.addonId.length === 0) return null;
  if (record.status !== 'degraded') return null;
  const entry: AddonHealthEntry = {
    addonId: record.addonId,
    status: 'degraded',
    failureCount: Math.max(0, Math.trunc(numberOr(record.failureCount))),
    lastFailedAt: numberOr(record.lastFailedAt),
    expiresAt: numberOr(record.expiresAt),
  };
  if (typeof record.reasonCode === 'string' && record.reasonCode.length > 0) {
    entry.reasonCode = record.reasonCode;
  }
  return entry;
}

export function normalizeAddonHealthList(raw: unknown): AddonHealthEntry[] {
  if (!Array.isArray(raw)) return [];
  return raw.map(normalizeEntry).filter((entry): entry is AddonHealthEntry => entry !== null);
}

/** Map addon id -> torrent failure reason code for degraded entries. */
export function degradedReasonByAddon(
  entries: readonly AddonHealthEntry[],
): Record<string, string> {
  const byAddon: Record<string, string> = {};
  for (const entry of entries) {
    byAddon[entry.addonId] = entry.reasonCode ?? '';
  }
  return byAddon;
}

/** A torrent issue says nothing to a reader who has not allowed that addon's torrents. */
export function torrentIssuesToShow(
  reasonByAddon: Record<string, string>,
  torrentAllowedById: Record<string, boolean>,
): Record<string, string> {
  return Object.fromEntries(
    Object.entries(reasonByAddon).filter(([addonId]) => torrentAllowedById[addonId] === true),
  );
}

export class AddonHealthStore {
  entries = $state<AddonHealthEntry[]>([]);
  private started = false;
  private unlisten: UnlistenFn | null = null;
  private readonly runInvoke: AddonHealthInvoke;
  private readonly listenFn: AddonHealthListen;

  constructor(deps: AddonHealthDeps = {}) {
    this.runInvoke = deps.invoke ?? (invoke as AddonHealthInvoke);
    this.listenFn = deps.listen ?? (listen as unknown as AddonHealthListen);
  }

  get reasonByAddon(): Record<string, string> {
    return degradedReasonByAddon(this.entries);
  }

  async init(): Promise<void> {
    if (this.started) return;
    this.started = true;
    await this.refresh();
    try {
      this.unlisten = await this.listenFn(ADDON_HEALTH_EVENT, (event) => {
        this.apply(event.payload);
      });
    } catch {
      this.unlisten = null;
    }
  }

  async refresh(): Promise<void> {
    try {
      const raw = await this.runInvoke<unknown>('getAddonHealth');
      this.apply(raw);
    } catch {
      // A health read failure must never break the addons screen.
    }
  }

  apply(raw: unknown): void {
    this.entries = normalizeAddonHealthList(raw);
  }

  dispose(): void {
    this.unlisten?.();
    this.unlisten = null;
    this.started = false;
    this.entries = [];
  }
}

export const addonHealthStore = new AddonHealthStore();
