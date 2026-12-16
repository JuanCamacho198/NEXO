/**
 * Addon configure UI: configurable installed addons expose a Configurar action
 * that opens the configure page through the Tauri opener, and a
 * configurationRequired install error offers the same external action without
 * persisting anything or touching the registry/consent/outbox plumbing.
 */
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import { invoke } from '@tauri-apps/api/core';
import { openUrl } from '@tauri-apps/plugin-opener';

import AddonsInstalledList from '$lib/features/addons/components/AddonsInstalledList.svelte';
import AddonInstallForm from '$lib/features/addons/components/AddonInstallForm.svelte';
import type { InstalledAddonRow } from '$lib/shared/services/addons/AddonRegistry';
import type { AddonManifestV3 } from '@nexo/addon-protocol';
import type { MessageKey } from '$lib/shared/i18n';

vi.mock('@tauri-apps/plugin-opener', () => ({ openUrl: vi.fn(async () => {}) }));

const DICTIONARY: Partial<Record<MessageKey, string>> = {
  'addons.configure': 'Configurar',
  'addons.configureAria': 'Configurar {{name}}',
  'addons.configureRequired': 'Este addon requiere configuración antes de instalarlo.',
  'addons.install.retry': 'Reintentar',
  'addons.install.description': 'Instala un catálogo',
  'settings.addons.urlLabel': 'URL del manifiesto',
  'settings.addons.urlPlaceholder': 'https://ejemplo.com/manifest.json',
  'settings.addons.install': 'Instalar',
  'settings.addons.installing': 'Instalando…',
  'settings.addons.enable': 'Activar',
  'settings.addons.disable': 'Desactivar',
  'settings.addons.uninstall': 'Desinstalar',
  'settings.addons.empty': 'No hay complementos instalados',
  'addons.reorder.up': 'Subir {{name}}',
  'addons.reorder.down': 'Bajar {{name}}',
};

const t = (key: MessageKey, params: Record<string, string | number> = {}): string =>
  (DICTIONARY[key] ?? key).replace(/\{\{(\w+)\}\}/g, (_match, name: string) =>
    String(params[name] ?? ''),
  );

const CONFIGURED_MANIFEST: AddonManifestV3 = {
  id: 'configured-books',
  version: '3.0.0',
  name: 'Configured Books',
  types: ['book'],
  catalogs: [{ type: 'book', id: 'popular', name: 'Popular' }],
  resources: [{ name: 'catalog' }],
  behaviorHints: { configurable: true, configurationRequired: false },
  nexo: { configure: 'https://settings.example.org/configured-books' },
};

const PLAIN_MANIFEST: AddonManifestV3 = {
  id: 'plain-books',
  version: '3.0.0',
  name: 'Plain Books',
  types: ['book'],
  catalogs: [{ type: 'book', id: 'popular', name: 'Popular' }],
  resources: [{ name: 'catalog' }],
  behaviorHints: { configurable: false, configurationRequired: false },
};

const ROW: InstalledAddonRow = {
  id: 'addon-1',
  url: 'https://addons.example.org/addons/x/config123/manifest.json',
  manifest: CONFIGURED_MANIFEST,
  enabled: true,
  addedAt: 1,
  position: 0,
  updatedAt: 1,
};

const PLAIN_ROW: InstalledAddonRow = {
  ...ROW,
  id: 'addon-2',
  url: 'https://addons.example.org/plain/manifest.json',
  manifest: PLAIN_MANIFEST,
  position: 1,
};

function listProps(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    t,
    url: '',
    installed: [],
    isBusy: false,
    installOutcome: { kind: 'idle' as const },
    onUrlChange: vi.fn(),
    onInstall: vi.fn(),
    onToggle: vi.fn(),
    onUninstall: vi.fn(),
    ...overrides,
  };
}

describe('AddonsInstalledList configure action', () => {
  beforeEach(() => {
    vi.mocked(openUrl).mockClear();
    vi.mocked(invoke).mockClear();
  });

  it('shows Configurar only for configurable addons and opens nexo.configure externally', async () => {
    const user = userEvent.setup();
    const onToggle = vi.fn();
    const onUninstall = vi.fn();
    const openSpy = vi.spyOn(window, 'open').mockImplementation(() => null);
    render(AddonsInstalledList, listProps({ installed: [ROW, PLAIN_ROW], onToggle, onUninstall }));

    expect(screen.getByRole('button', { name: 'Configurar Configured Books' })).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: /^Configurar/ })).toHaveLength(1);

    await user.click(screen.getByRole('button', { name: 'Configurar Configured Books' }));

    expect(openUrl).toHaveBeenCalledWith('https://settings.example.org/configured-books');
    expect(openSpy).not.toHaveBeenCalled();
    expect(invoke).not.toHaveBeenCalled();
    expect(onToggle).not.toHaveBeenCalled();
    expect(onUninstall).not.toHaveBeenCalled();
    openSpy.mockRestore();
  });

  it('falls back to {base}/configure keeping the configured path prefix', async () => {
    const user = userEvent.setup();
    const row: InstalledAddonRow = {
      ...ROW,
      manifest: {
        ...CONFIGURED_MANIFEST,
        nexo: undefined,
      },
    };
    render(AddonsInstalledList, listProps({ installed: [row] }));

    await user.click(screen.getByRole('button', { name: 'Configurar Configured Books' }));

    expect(openUrl).toHaveBeenCalledWith('https://addons.example.org/addons/x/config123/configure');
    expect(invoke).not.toHaveBeenCalled();
  });
});

describe('AddonInstallForm configurationRequired error', () => {
  beforeEach(() => {
    vi.mocked(openUrl).mockClear();
    vi.mocked(invoke).mockClear();
  });

  it('shows the configuration message and opens the configure URL from Configurar', async () => {
    const user = userEvent.setup();
    const onInstall = vi.fn();
    const openSpy = vi.spyOn(window, 'open').mockImplementation(() => null);
    const { container } = render(AddonInstallForm, {
      t,
      url: 'https://addons.example.org/addons/x/config123/manifest.json',
      isBusy: false,
      installOutcome: {
        kind: 'error' as const,
        code: 'ADDON_FETCH_CONFIGURATION_REQUIRED' as const,
        configureUrl: 'https://addons.example.org/addons/x/config123/configure',
      },
      onUrlChange: vi.fn(),
      onInstall,
    });

    const alert = container.querySelector('[role="alert"]');
    expect(alert?.textContent).toContain('Este addon requiere configuración antes de instalarlo.');

    await user.click(screen.getByRole('button', { name: 'Configurar' }));

    expect(openUrl).toHaveBeenCalledWith('https://addons.example.org/addons/x/config123/configure');
    expect(openSpy).not.toHaveBeenCalled();
    expect(invoke).not.toHaveBeenCalled();
    expect(onInstall).not.toHaveBeenCalled();
    openSpy.mockRestore();
  });
});
