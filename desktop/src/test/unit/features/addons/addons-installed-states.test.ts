/**
 * Addons installed list — ADD-01 / ADD-02 state coverage.
 *
 * Loading (`isLoading`) means the initial registry read is in flight: the list
 * renders in-shape skeletons and never the empty copy. The empty copy appears
 * only once loading has finished. The install-by-URL form is the secondary
 * affordance the Addons screen moves to the end (`showInstallForm={false}`)
 * while Settings keeps it in-list. Uninstall now requires an explicit
 * confirmation that names the addon before `onUninstall` can fire.
 */
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';

import AddonInstallForm from '$lib/features/addons/components/AddonInstallForm.svelte';
import AddonsInstalledList from '$lib/features/addons/components/AddonsInstalledList.svelte';
import type { InstalledAddonRow } from '$lib/shared/services/addons/AddonRegistry';
import type { MessageKey } from '$lib/shared/i18n';

const here = dirname(fileURLToPath(import.meta.url));
const readSource = (rel: string): string => readFileSync(resolve(here, rel), 'utf8');

const t = (key: MessageKey): string => key;

const INSTALL_URL = 'https://space.example/manifest.json';

const ROW: InstalledAddonRow = {
  id: 'addon-1',
  url: INSTALL_URL,
  manifest: {
    id: 'space-books',
    name: 'Space Books',
    version: '1.0.0',
    catalogs: [{ type: 'book', id: 'main', name: 'Main catalog' }],
    resources: ['catalog'],
  },
  enabled: true,
  addedAt: 1,
  position: 0,
  updatedAt: 1,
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

describe('AddonsInstalledList loading vs empty (ADD-02 G)', () => {
  it('shows skeletons and no false empty copy while the initial refresh is in flight', () => {
    const { container } = render(AddonsInstalledList, listProps({ isLoading: true }));
    expect(container.querySelector('[aria-busy="true"]')).not.toBeNull();
    expect(container.textContent).not.toContain('settings.addons.empty');
  });

  it('shows the empty copy only once loading has finished', () => {
    const { container } = render(AddonsInstalledList, listProps({ isLoading: false }));
    expect(container.querySelector('[aria-busy="true"]')).toBeNull();
    expect(container.textContent).toContain('settings.addons.empty');
  });

  it('never hides existing rows behind the loading state', () => {
    const { container } = render(
      AddonsInstalledList,
      listProps({ installed: [ROW], isLoading: true }),
    );
    expect(container.textContent).toContain('Space Books');
    expect(container.querySelector('[aria-busy="true"]')).not.toBeNull();
  });
});

describe('AddonsInstalledList form placement (ADD-01 A)', () => {
  it('renders the install-by-URL form by default (Settings contract)', () => {
    const { container } = render(AddonsInstalledList, listProps());
    expect(container.querySelector('input[type="url"]')).not.toBeNull();
  });

  it('defers the form when showInstallForm is false (Addons screen contract)', () => {
    const { container } = render(
      AddonsInstalledList,
      listProps({ installed: [ROW], showInstallForm: false }),
    );
    expect(container.textContent).toContain('Space Books');
    expect(container.querySelector('input[type="url"]')).toBeNull();
  });
});

describe('AddonsInstalledList uninstall confirmation (ADD-01 B / C)', () => {
  it('does not uninstall on the first click and names the addon in the prompt', async () => {
    const user = userEvent.setup();
    const onUninstall = vi.fn();
    const { container } = render(AddonsInstalledList, listProps({ installed: [ROW], onUninstall }));

    await user.click(screen.getByRole('button', { name: 'addons.uninstall.aria' }));
    expect(onUninstall).not.toHaveBeenCalled();
    expect(container.textContent).toContain('addons.uninstall.confirm');
    expect(container.textContent).toContain('Space Books');

    await user.click(screen.getByRole('button', { name: 'addons.uninstall.confirmAction' }));
    expect(onUninstall).toHaveBeenCalledWith('addon-1');
  });

  it('cancelling closes the confirmation without uninstalling', async () => {
    const user = userEvent.setup();
    const onUninstall = vi.fn();
    render(AddonsInstalledList, listProps({ installed: [ROW], onUninstall }));

    await user.click(screen.getByRole('button', { name: 'addons.uninstall.aria' }));
    await user.click(screen.getByRole('button', { name: 'addons.uninstall.cancel' }));

    expect(onUninstall).not.toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: 'addons.uninstall.confirmAction' })).toBeNull();
  });

  it('keeps the enable switch and the uninstall button named in every row', () => {
    render(AddonsInstalledList, listProps({ installed: [ROW] }));
    expect(screen.getByRole('switch', { name: 'addons.enabledAria' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'addons.uninstall.aria' })).toBeTruthy();
  });
});

describe('AddonsInstalledList priority reorder controls', () => {
  const ROW_B: InstalledAddonRow = {
    ...ROW,
    id: 'addon-2',
    manifest: { ...ROW.manifest, id: 'other-books', name: 'Other Books' },
    position: 1,
  };

  it('renders accessible up/down buttons disabled at the list bounds', () => {
    render(AddonsInstalledList, listProps({ installed: [ROW, ROW_B] }));
    const ups = screen.getAllByRole('button', { name: 'addons.reorder.up' });
    const downs = screen.getAllByRole('button', { name: 'addons.reorder.down' });
    expect(ups).toHaveLength(2);
    expect(downs).toHaveLength(2);
    expect((ups[0] as HTMLButtonElement).disabled).toBe(true);
    expect((ups[1] as HTMLButtonElement).disabled).toBe(false);
    expect((downs[0] as HTMLButtonElement).disabled).toBe(false);
    expect((downs[1] as HTMLButtonElement).disabled).toBe(true);
  });

  it('calls onReorder with the row id and direction', async () => {
    const user = userEvent.setup();
    const onReorder = vi.fn();
    render(AddonsInstalledList, listProps({ installed: [ROW, ROW_B], onReorder }));
    const ups = screen.getAllByRole('button', { name: 'addons.reorder.up' });
    const downs = screen.getAllByRole('button', { name: 'addons.reorder.down' });
    await user.click(ups[1]);
    expect(onReorder).toHaveBeenLastCalledWith('addon-2', 'up');
    await user.click(downs[0]);
    expect(onReorder).toHaveBeenLastCalledWith('addon-1', 'down');
  });
});

describe('AddonsInstalledList row contract', () => {
  it('shows the disabled chip even with a recent success', () => {
    const disabled: InstalledAddonRow = { ...ROW, enabled: false, lastOkAt: 100, lastErrorAt: 0 };
    const { container } = render(AddonsInstalledList, listProps({ installed: [disabled] }));
    const chip = container.querySelector('[role="status"]');
    expect(chip?.textContent).toContain('addons.health.disabled');
    expect(chip?.textContent).not.toContain('addons.health.active');
  });

  it('renders no reorder buttons for a single addon', () => {
    render(AddonsInstalledList, listProps({ installed: [ROW] }));
    expect(screen.queryByRole('button', { name: 'addons.reorder.up' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'addons.reorder.down' })).toBeNull();
  });

  it('installs on Enter in the URL field and disables Install when empty', async () => {
    const user = userEvent.setup();
    const onInstall = vi.fn();
    const { rerender } = render(AddonInstallForm, {
      t,
      url: '',
      isBusy: false,
      installOutcome: { kind: 'idle' as const },
      onUrlChange: vi.fn(),
      onInstall,
    });
    expect(
      (screen.getByRole('button', { name: 'settings.addons.install' }) as HTMLButtonElement)
        .disabled,
    ).toBe(true);
    await rerender({ url: INSTALL_URL });
    await user.type(screen.getByRole('textbox'), '{Enter}');
    expect(onInstall).toHaveBeenCalledTimes(1);
  });
});

describe('AddonInstallForm validation', () => {
  it('opts out of native validation and still installs a malformed URL', async () => {
    const user = userEvent.setup();
    const onInstall = vi.fn();
    const { container } = render(AddonInstallForm, {
      t,
      url: 'foo',
      isBusy: false,
      installOutcome: { kind: 'idle' as const },
      onUrlChange: vi.fn(),
      onInstall,
    });
    expect((container.querySelector('form') as HTMLFormElement).noValidate).toBe(true);
    await user.click(screen.getByRole('button', { name: 'settings.addons.install' }));
    expect(onInstall).toHaveBeenCalledTimes(1);
  });
});

describe('AddonsScreen structure (ADD-01 D / ADD-02 H)', () => {
  it('gives the page a real h1 and binds the toast host', () => {
    const source = readSource('../../../../lib/features/addons/AddonsScreen.svelte');
    expect(source).toContain('<h1');
    expect(source).toContain('id="addons-heading"');
    expect(source).not.toContain('<h2 id="addons-heading"');
    expect(source).toContain('pushToast');
    expect(source).toContain('bindAddonsNotifier({ t, pushToast');
  });
});
describe('AddonsInstalledList local health badges', () => {
  const healthCopy = (key: MessageKey, params: Record<string, string | number> = {}): string => {
    switch (key) {
      case 'addons.health.active':
        return 'Active';
      case 'addons.health.error':
        return 'Error';
      case 'addons.health.unknown':
        return 'Unchecked';
      case 'addons.health.errorDetail':
        return `Last error: ${String(params.code)}`;
      case 'addons.manifestRefresh.action':
        return 'Refresh manifests';
      case 'addons.manifestRefresh.refreshing':
        return 'Refreshing…';
      case 'addons.manifestRefresh.retryAria':
        return `Retry ${String(params.name)}`;
      default:
        return key;
    }
  };
  it('shows the active badge for a recent success and a refresh-all control', async () => {
    const user = userEvent.setup();
    const onRefreshManifests = vi.fn();
    const healthy: InstalledAddonRow = { ...ROW, lastOkAt: 100, lastErrorAt: 0 };
    const { container } = render(
      AddonsInstalledList,
      listProps({ installed: [healthy], onRefreshManifests, t: healthCopy }),
    );
    expect(container.querySelector('[data-health="ok"]')).not.toBeNull();
    expect(screen.getByText('Active')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Refresh manifests' }));
    expect(onRefreshManifests).toHaveBeenCalledWith();
  });
  it('shows the error badge with last error code and a per-row retry', async () => {
    const user = userEvent.setup();
    const onRefreshManifests = vi.fn();
    const failing: InstalledAddonRow = {
      ...ROW,
      lastOkAt: 100,
      lastErrorAt: 200,
      lastErrorCode: 'HTTP_503',
    };
    const { container } = render(
      AddonsInstalledList,
      listProps({ installed: [failing], onRefreshManifests, t: healthCopy }),
    );
    const badge = container.querySelector('[data-health="error"]');
    expect(badge).not.toBeNull();
    expect(badge?.getAttribute('title')).toContain('HTTP_503');
    expect(screen.getByText('Error')).toBeInTheDocument();
    expect(screen.getByText('Last error: HTTP_503')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Retry Space Books' }));
    expect(onRefreshManifests).toHaveBeenCalledWith('addon-1');
  });
  it('shows an unknown badge when the addon was never checked', () => {
    const { container } = render(AddonsInstalledList, listProps({ installed: [ROW] }));
    expect(container.querySelector('[data-health="unknown"]')).not.toBeNull();
    expect(screen.getByText('addons.health.unknown')).toBeInTheDocument();
  });
  it('keeps refresh controls disabled while a refresh is in flight', () => {
    const row: InstalledAddonRow = {
      ...ROW,
      health: 'error',
      lastErrorCode: 'TIMEOUT',
      lastErrorAt: 1,
    };
    render(
      AddonsInstalledList,
      listProps({
        installed: [row],
        isRefreshingManifests: true,
        onRefreshManifests: vi.fn(),
        t: healthCopy,
      }),
    );
    const refreshAll = screen.getByRole('button', { name: 'Refreshing…' });
    expect((refreshAll as HTMLButtonElement).disabled).toBe(true);
  });
});
