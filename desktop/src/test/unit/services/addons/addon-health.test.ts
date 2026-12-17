/**
 * T13 per-addon health store: mirrors the backend degraded addon rows over
 * IPC, normalizes malformed payloads, updates from the live event, and exposes
 * addon id -> torrent failure reason for the UI.
 */
import { describe, expect, it, vi } from 'vitest';
import {
  ADDON_HEALTH_EVENT,
  AddonHealthStore,
  degradedReasonByAddon,
  normalizeAddonHealthList,
  type AddonHealthInvoke,
  type AddonHealthListen,
} from '$lib/shared/services/addons/addonHealthStore.svelte';

const ADDON_A = 'aaaaaaaaaaaaaaaa';
const ADDON_B = 'bbbbbbbbbbbbbbbb';

function entry(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    addonId: ADDON_A,
    status: 'degraded',
    reasonCode: 'TORRENT_CLIENT_CONNECTION_REFUSED',
    failureCount: 1,
    lastFailedAt: 1000,
    expiresAt: 1600,
    ...overrides,
  };
}

describe('addon health normalization', () => {
  it('keeps degraded rows with a reason and drops malformed or healthy rows', () => {
    const list = normalizeAddonHealthList([
      entry(),
      entry({ addonId: ADDON_B, status: 'healthy' }),
      entry({ addonId: '', status: 'degraded' }),
      entry({ addonId: 'addon-c', status: 'degraded', reasonCode: '' }),
      'not-an-object',
    ]);
    expect(list).toHaveLength(2);
    expect(list[0]?.addonId).toBe(ADDON_A);
    expect(list[0]?.reasonCode).toBe('TORRENT_CLIENT_CONNECTION_REFUSED');
    expect(list[1]?.addonId).toBe('addon-c');
    expect(list[1]?.reasonCode).toBeUndefined();
    expect(degradedReasonByAddon(list)).toEqual({
      [ADDON_A]: 'TORRENT_CLIENT_CONNECTION_REFUSED',
      'addon-c': '',
    });
    expect(normalizeAddonHealthList('bogus')).toEqual([]);
  });
});

describe('addon health store', () => {
  it('loads the snapshot, follows the live event and clears on dispose', async () => {
    const invoke = vi.fn(async (command: string) => {
      expect(command).toBe('getAddonHealth');
      return [entry()];
    });
    const bridge: {
      handler: ((event: { payload: unknown }) => void) | null;
      unlistenCalls: number;
    } = { handler: null, unlistenCalls: 0 };
    const listenImpl: AddonHealthListen = async (event, nextHandler) => {
      expect(event).toBe(ADDON_HEALTH_EVENT);
      bridge.handler = nextHandler;
      return () => {
        bridge.unlistenCalls += 1;
      };
    };
    const store = new AddonHealthStore({
      invoke: invoke as unknown as AddonHealthInvoke,
      listen: listenImpl,
    });
    await store.init();
    expect(store.entries).toHaveLength(1);
    expect(store.reasonByAddon[ADDON_A]).toBe('TORRENT_CLIENT_CONNECTION_REFUSED');

    bridge.handler?.({
      payload: [
        entry({
          addonId: ADDON_B,
          reasonCode: 'TORRENT_CLIENT_DISK_FULL',
        }),
      ],
    });
    expect(store.reasonByAddon[ADDON_A]).toBeUndefined();
    expect(store.reasonByAddon[ADDON_B]).toBe('TORRENT_CLIENT_DISK_FULL');

    bridge.handler?.({ payload: [] });
    expect(store.entries).toEqual([]);
    store.dispose();
    expect(bridge.unlistenCalls).toBe(1);
    expect(store.entries).toEqual([]);
  });

  it('does not throw when the backend or event bridge is unavailable', async () => {
    const store = new AddonHealthStore({
      invoke: vi.fn(async () => {
        throw new Error('backend offline');
      }) as unknown as AddonHealthInvoke,
      listen: async () => {
        throw new Error('event bridge unavailable');
      },
    });
    await store.init();
    expect(store.entries).toEqual([]);
    expect(store.reasonByAddon).toEqual({});
  });
});
