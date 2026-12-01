import { afterEach, describe, expect, it, vi } from 'vitest';

vi.mock('@tauri-apps/plugin-updater', () => ({ check: vi.fn() }));
vi.mock('@tauri-apps/plugin-process', () => ({ relaunch: vi.fn() }));

import {
  UpdatePromptState,
  megabytes,
  startUpdateChecks,
} from '$lib/features/settings/update/updatePrompt.svelte';
import type {
  PluginUpdatePorts,
  UpdateCheckDeps,
} from '$lib/features/settings/update/updateChecker';
import type { SuppressionStorage } from '$lib/features/settings/update/updateSuppression';

const available = (
  feedVersion = '0.9.0',
  notes = '* feat: faster sync by @a in https://x/pull/1',
) => ({ status: 'available', installedVersion: '0.8.2', feedVersion, notes }) as const;

function memoryStorage(): SuppressionStorage & { raw: string | null } {
  const storage = {
    raw: null as string | null,
    read: (): string | null => storage.raw,
    write: (value: string): void => {
      storage.raw = value;
    },
    remove: (): void => {
      storage.raw = null;
    },
  };
  return storage;
}

function ports(overrides: Partial<PluginUpdatePorts> = {}): PluginUpdatePorts {
  return {
    checkForPluginUpdate: async () => ({ version: '0.9.0', notes: null }),
    downloadAndInstall: async (onProgress) => {
      onProgress(5 * 1024 * 1024, 20 * 1024 * 1024);
    },
    relaunchApp: async () => {},
    ...overrides,
  };
}

describe('update prompt', () => {
  it('turns GitHub notes into highlights the dialog can list', () => {
    const prompt = new UpdatePromptState();
    prompt.present(available());
    expect(prompt.offer?.highlights).toEqual(['Faster sync']);
    expect(prompt.open).toBe(false);
  });

  it('announces a version once, then stays quiet about it', () => {
    const prompt = new UpdatePromptState();
    expect(prompt.claimAnnouncement('0.9.0')).toBe(true);
    expect(prompt.claimAnnouncement('0.9.0')).toBe(false);
    expect(prompt.claimAnnouncement('0.9.1')).toBe(true);
  });

  it('remind me later records the version and closes the dialog', () => {
    const prompt = new UpdatePromptState();
    const storage = memoryStorage();
    prompt.present(available(), { show: true });
    prompt.remindLater(storage, 1000);
    expect(prompt.open).toBe(false);
    expect(storage.raw).toContain('0.9.0');
  });

  it('reports download progress in percent and reaches the relaunch step', async () => {
    const prompt = new UpdatePromptState();
    prompt.present(available(), { show: true });
    expect(await prompt.install(ports())).toBe('installed');
    expect(prompt.percent).toBe(25);
    expect(megabytes(prompt.downloadedBytes)).toBe('5.0');
    expect(prompt.phase).toBe('installed');
  });

  it('a failed download offers a retry instead of a false success', async () => {
    const prompt = new UpdatePromptState();
    prompt.present(available(), { show: true });
    const failing = ports({
      downloadAndInstall: async () => {
        throw new Error('offline');
      },
    });
    expect(await prompt.install(failing)).toBe('failed');
    expect(prompt.phase).toBe('failed');
  });

  it('drops the offer when the updater no longer advertises it', async () => {
    const prompt = new UpdatePromptState();
    prompt.present(available(), { show: true });
    expect(await prompt.install(ports({ checkForPluginUpdate: async () => null }))).toBe(
      'noUpdateAnymore',
    );
    expect(prompt.offer).toBeNull();
    expect(prompt.open).toBe(false);
  });
});

describe('background update checks', () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  it('checks at once and again on every interval while the app stays open', async () => {
    vi.useFakeTimers();
    const fetchFeed = vi.fn(async () => ({
      version: '0.9.0',
      notes: '* fix: crash',
      pub_date: '2026-12-01T00:00:00Z',
      platforms: { 'windows-x86_64': { url: 'https://x/a.exe', signature: 's' } },
    }));
    const deps = (): UpdateCheckDeps => ({
      feedUrl: 'https://feed',
      getInstalledVersion: async () => '0.8.2',
      fetchFeed,
      isOnline: () => true,
      storage: memoryStorage(),
      nowEpochMs: () => 0,
    });
    const onAvailable = vi.fn();

    const stop = startUpdateChecks(deps, onAvailable, { intervalMs: 1000 });
    await vi.advanceTimersByTimeAsync(0);
    expect(onAvailable).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1000);
    expect(onAvailable).toHaveBeenCalledTimes(2);

    stop();
    await vi.advanceTimersByTimeAsync(5000);
    expect(onAvailable).toHaveBeenCalledTimes(2);
  });
});
