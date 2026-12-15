import { describe, expect, it, vi } from 'vitest';

import {
  ADDON_ALLOW_LOCAL_NETWORK_KEY,
  getAddonAllowLocalNetwork,
  parseAddonAllowLocalNetwork,
  setAddonAllowLocalNetwork,
} from '$lib/shared/services/addons/addonNetworkPolicy';
import type { AppSettingDto } from '$lib/shared/types';

const settingRow = (valueJson: string): AppSettingDto => ({
  key: ADDON_ALLOW_LOCAL_NETWORK_KEY,
  valueJson,
  updatedAt: '2026-01-01T00:00:00.000Z',
});

describe('addonNetworkPolicy — reading', () => {
  it('missing row means local network access is off', async () => {
    const getSettings = vi.fn(async () => [] as AppSettingDto[]);
    await expect(getAddonAllowLocalNetwork({ getSettings })).resolves.toBe(false);
  });

  it('JSON-encoded "true" means on', async () => {
    const getSettings = vi.fn(async () => [settingRow('true')]);
    await expect(getAddonAllowLocalNetwork({ getSettings })).resolves.toBe(true);
  });

  it('JSON-encoded "false" means off', async () => {
    const getSettings = vi.fn(async () => [settingRow('false')]);
    await expect(getAddonAllowLocalNetwork({ getSettings })).resolves.toBe(false);
  });

  it('garbage or quoted strings fall back to off', async () => {
    expect(parseAddonAllowLocalNetwork([settingRow('not-json{{{')])).toBe(false);
    expect(parseAddonAllowLocalNetwork([settingRow('"true"')])).toBe(false);
    expect(parseAddonAllowLocalNetwork([settingRow('1')])).toBe(false);
    expect(parseAddonAllowLocalNetwork(null)).toBe(false);
  });

  it('a settings read failure falls back to off', async () => {
    const getSettings = vi.fn(async () => {
      throw new Error('db unavailable');
    });
    await expect(getAddonAllowLocalNetwork({ getSettings })).resolves.toBe(false);
  });
});

describe('addonNetworkPolicy — writing', () => {
  it('set(true) upserts the key with JSON true', async () => {
    const upsertSettings = vi.fn(async (_settings: AppSettingDto[]) => undefined);
    await setAddonAllowLocalNetwork(true, {
      upsertSettings,
      now: () => '2026-01-01T00:00:00.000Z',
    });

    expect(upsertSettings).toHaveBeenCalledTimes(1);
    expect(upsertSettings).toHaveBeenCalledWith([
      {
        key: ADDON_ALLOW_LOCAL_NETWORK_KEY,
        valueJson: 'true',
        updatedAt: '2026-01-01T00:00:00.000Z',
      },
    ]);
  });

  it('set(false) upserts the key with JSON false', async () => {
    const upsertSettings = vi.fn(async (_settings: AppSettingDto[]) => undefined);
    await setAddonAllowLocalNetwork(false, {
      upsertSettings,
      now: () => '2026-01-01T00:00:00.000Z',
    });

    expect(upsertSettings).toHaveBeenCalledWith([
      {
        key: 'addons.allowLocalNetwork',
        valueJson: 'false',
        updatedAt: '2026-01-01T00:00:00.000Z',
      },
    ]);
  });
});
