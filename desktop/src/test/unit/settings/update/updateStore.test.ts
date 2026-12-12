import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('@tauri-apps/plugin-updater', () => ({ check: vi.fn() }));
vi.mock('@tauri-apps/plugin-process', () => ({ relaunch: vi.fn() }));

import type {
  PluginUpdatePorts,
  UpdateCheckDeps,
} from '$lib/features/settings/update/updateChecker';
import {
  describeInstallError,
  formatMegabytes,
  startUpdateChecks,
  UpdatePromptState,
} from '$lib/features/settings/update/updatePrompt.svelte';

const MB = 1024 * 1024;

const memoryKv = () => {
  const data = new Map<string, string>();
  return {
    data,
    getItem: (k: string): string | null => data.get(k) ?? null,
    setItem: (k: string, v: string): void => void data.set(k, v),
  };
};

const feed = (version: string) => ({
  version,
  notes: '* feat: faster',
  pub_date: '2026-12-01T00:00:00Z',
  platforms: { 'windows-x86_64': { url: 'https://x/a.exe', signature: 'sig' } },
});

const deps = (over: Partial<UpdateCheckDeps> = {}): UpdateCheckDeps => ({
  feedUrl: 'https://feed',
  getInstalledVersion: async () => '0.8.2',
  fetchFeed: async () => feed('0.9.0'),
  isOnline: () => true,
  storage: { read: () => null, write: () => {}, remove: () => {} },
  nowEpochMs: () => 5_000,
  ...over,
});

const ports = (over: Partial<PluginUpdatePorts> = {}): PluginUpdatePorts => ({
  checkForPluginUpdate: async () => ({ version: '0.9.0', notes: null }),
  downloadAndInstall: async (onProgress) => onProgress(1 * MB, 4 * MB),
  relaunchApp: async () => {},
  ...over,
});

const available = {
  status: 'available',
  installedVersion: '0.8.2',
  feedVersion: '0.9.0',
  notes: '* feat: faster',
} as const;

describe('update store', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('goes checking -> available and persists the check time', async () => {
    const kv = memoryKv();
    const store = new UpdatePromptState(kv);
    const pending = store.runCheck(deps(), { manual: true });
    expect(store.status).toBe('checking');
    await pending;
    expect(store.status).toBe('available');
    expect(store.offer?.feedVersion).toBe('0.9.0');
    expect(store.lastCheckedAt).toBe(5_000);
    expect(new UpdatePromptState(kv).lastCheckedAt).toBe(5_000);
  });

  it('reports up to date when the feed has nothing newer', async () => {
    const store = new UpdatePromptState(memoryKv());
    await store.runCheck(deps({ fetchFeed: async () => feed('0.8.2') }), { manual: true });
    expect(store.status).toBe('upToDate');
  });

  it('maps offline and feed failures to their own states', async () => {
    const store = new UpdatePromptState(memoryKv());
    await store.runCheck(deps({ isOnline: () => false }), { manual: true });
    expect(store.status).toBe('offline');
    await store.runCheck(
      deps({
        fetchFeed: async () => {
          throw new Error('boom');
        },
      }),
      { manual: true },
    );
    expect(store.status).toBe('error');
    expect(store.errorKey).toBe('update.errorUnreachable');
    expect(store.lastCheckedAt).toBeNull();
  });

  it('computes MB and percent from download events', async () => {
    const store = new UpdatePromptState(memoryKv());
    store.present(available);
    await store.install(
      ports({
        downloadAndInstall: async (onProgress) => {
          onProgress(12.4 * MB, 38 * MB);
          expect(store.status).toBe('downloading');
          expect(store.percent).toBe(33);
        },
      }),
    );
    expect(formatMegabytes(12.4 * MB, 'es')).toBe('12,4');
    expect(formatMegabytes(12.4 * MB, 'en')).toBe('12.4');
    expect(store.status).toBe('ready');
    expect(store.phase).toBe('installed');
  });

  it('flags a stall after 15 s without bytes and retry resumes', async () => {
    const store = new UpdatePromptState(memoryKv());
    store.present(available);
    const never = new Promise<void>(() => {});
    void store.install(ports({ downloadAndInstall: () => never }));
    await vi.advanceTimersByTimeAsync(14_000);
    expect(store.stalled).toBe(false);
    await vi.advanceTimersByTimeAsync(1_500);
    expect(store.stalled).toBe(true);
    expect(await store.install(ports())).toBe('installed');
    expect(store.stalled).toBe(false);
    expect(store.status).toBe('ready');
  });

  it('a failed download gets a human message, then retry works', async () => {
    const store = new UpdatePromptState(memoryKv());
    store.present(available);
    await store.install(
      ports({
        downloadAndInstall: async () => {
          throw new Error('No space left on device');
        },
      }),
    );
    expect(store.phase).toBe('failed');
    expect(store.errorKey).toBe('update.errorDisk');
    expect(await store.install(ports())).toBe('installed');
  });

  it('describes install errors', () => {
    expect(describeInstallError(new Error('signature mismatch'))).toBe('update.errorCorrupt');
    expect(describeInstallError('error sending request')).toBe('update.errorOffline');
    expect(describeInstallError(new Error('500'))).toBe('update.errorServer');
  });

  it('restart relaunches only when ready', async () => {
    const store = new UpdatePromptState(memoryKv());
    const relaunchApp = vi.fn(async () => {});
    store.present(available);
    await store.restart(ports({ relaunchApp }));
    expect(relaunchApp).not.toHaveBeenCalled();
    await store.install(ports());
    await store.restart(ports({ relaunchApp }));
    expect(relaunchApp).toHaveBeenCalledTimes(1);
    expect(store.status).toBe('restarting');
  });

  it('persists the automatic-check choice (default on)', () => {
    const kv = memoryKv();
    const store = new UpdatePromptState(kv);
    expect(store.autoCheck).toBe(true);
    store.setAutoCheck(false);
    expect(new UpdatePromptState(kv).autoCheck).toBe(false);
  });

  it('periodic checks skip while the switch is off', async () => {
    const store = new UpdatePromptState(memoryKv());
    const onAvailable = vi.fn();
    store.setAutoCheck(false);
    const stop = startUpdateChecks(() => deps(), onAvailable, {
      intervalMs: 1000,
      prompt: store,
      isEnabled: () => store.autoCheck,
    });
    await vi.advanceTimersByTimeAsync(2500);
    expect(onAvailable).not.toHaveBeenCalled();
    store.setAutoCheck(true);
    await vi.advanceTimersByTimeAsync(1000);
    expect(onAvailable).toHaveBeenCalledTimes(1);
    stop();
  });
});
