/**
 * T13 addon health UI: installed addons show the degraded torrent reason badge
 * and torrent options from a degraded addon are marked and listed after healthy
 * options.
 */
import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/svelte';
import AddonsInstalledList from '$lib/features/addons/components/AddonsInstalledList.svelte';
import AddonReadSheet from '$lib/features/addons/components/AddonReadSheet.svelte';
import type { AddonManifest } from '@nexo/manifest-validator';
import { torrentIssuesToShow } from '$lib/shared/services/addons/addonHealthStore.svelte';
import type { AddonReadState } from '$lib/features/addons/useAddonReadSheet.svelte';
import type { TorrentAccessOption } from '$lib/shared/services/catalog/CatalogProvider';
import type { MessageKey } from '$lib/shared/i18n';

const t = (key: MessageKey, params?: Record<string, string | number>): string =>
  params?.reason !== undefined ? `${key}:${params.reason}` : key;

const ADDON_BAD = 'aaaaaaaaaaaaaaaa';
const ADDON_GOOD = 'bbbbbbbbbbbbbbbb';
const MANIFEST: AddonManifest = {
  id: 'space-books',
  name: 'Space Books',
  version: '1.0.0',
  catalogs: [{ type: 'book', id: 'main', name: 'Main catalog' }],
  resources: ['catalog'],
};

function option(addonId: string, infoHash: string, title: string): TorrentAccessOption {
  return {
    source: 'torrent',
    addonId,
    infoHash,
    title,
    accessType: 'public-domain',
    format: 'epub',
    formatHint: 'epub',
    sources: ['https://tracker-a.example/announce'],
    contributors: [addonId],
  };
}

describe('addon health UI', () => {
  it('hides the torrent issue of an addon whose torrents are not allowed', () => {
    const issues = { [ADDON_BAD]: 'TORRENT_CLIENT_TIMEOUT', [ADDON_GOOD]: '' };
    expect(torrentIssuesToShow(issues, { [ADDON_BAD]: false, [ADDON_GOOD]: true })).toEqual({
      [ADDON_GOOD]: '',
    });
    expect(torrentIssuesToShow(issues, {})).toEqual({});
  });

  it('shows a degraded torrent reason badge on the installed addon row', () => {
    const { container } = render(AddonsInstalledList, {
      t,
      url: '',
      installed: [
        {
          id: ADDON_BAD,
          url: 'https://space.example/manifest.json',
          manifest: MANIFEST,
          enabled: true,
          addedAt: 1,
          position: 0,
          updatedAt: 1,
        },
      ],
      isBusy: false,
      installOutcome: { kind: 'idle' as const },
      degradedByAddon: { [ADDON_BAD]: 'TORRENT_CLIENT_CONNECTION_REFUSED' },
      onUrlChange: vi.fn(),
      onInstall: vi.fn(),
      onToggle: vi.fn(),
      onUninstall: vi.fn(),
    });
    const statuses = screen.getAllByRole('status').map((node) => node.textContent ?? '');
    expect(statuses.some((text) => text.includes('addons.health.torrentReason'))).toBe(true);
    expect(container.textContent).toContain('addons.torrentTransfers.error.connectionRefused');
  });

  it('marks torrent options from a degraded addon and lists them last', () => {
    const state: AddonReadState = {
      kind: 'Loaded',
      addonName: 'Space Books',
      access: {
        canDownloadInApp: false,
        downloadUrl: null,
        options: [],
        torrentOptions: [
          option(ADDON_BAD, '8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70', 'Degraded option'),
          option(ADDON_GOOD, '1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b', 'Healthy option'),
        ],
      },
    };
    const { container } = render(AddonReadSheet, {
      t,
      state,
      degradedByAddon: { [ADDON_BAD]: 'TORRENT_CLIENT_DISK_FULL' },
      onClose: vi.fn(),
      onRetry: vi.fn(),
      onAllow: vi.fn(),
      onDeny: vi.fn(),
      onCancel: vi.fn(),
    });
    const text = container.textContent ?? '';
    const healthyIndex = text.indexOf('Healthy option');
    const degradedIndex = text.indexOf('Degraded option');
    expect(healthyIndex).toBeGreaterThan(-1);
    expect(degradedIndex).toBeGreaterThan(healthyIndex);
    expect(screen.getByRole('status').textContent).toContain('addons.readSheet.torrent.degraded');
    expect(text).toContain('addons.torrentTransfers.error.diskFull');
    expect(text).toContain('addons.readSheet.torrent.degradedHint');
  });
});
