/**
 * AddonInstallConfirmDialog tests (sdd/addon-deeplink-v1 Work Unit A).
 * Mirrors FeedbackDialog.test.ts render patterns: role=dialog, manifest
 * fields render, confirm/cancel buttons, i18n keys, busy + error states.
 */
import { describe, expect, it, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/svelte';

import AddonInstallConfirmDialog from '$lib/shared/ui/addons/AddonInstallConfirmDialog.svelte';
import AddonCollectionConfirmDialog from '$lib/shared/ui/addons/AddonCollectionConfirmDialog.svelte';
import { i18n, type MessageKey } from '$lib/shared/i18n';
import { AddonFetchErrorCode, type AddonManifest } from '@nexo/manifest-validator';

const MANIFEST: AddonManifest = {
  id: 'my-addon',
  name: 'My Addon',
  version: '1.0.0',
  catalogs: [{ type: 'book', id: 'main', name: 'Main catalog' }],
  resources: ['catalog'],
};

const t = (key: MessageKey): string => i18n.t('en', key);

function renderDialog(
  overrides: {
    open?: boolean;
    manifest?: AddonManifest | null;
    busy?: boolean;
    error?: string | null;
    configureUrl?: string | null;
    alreadyInstalled?: boolean;
    onconfirm?: () => void;
    onconfigure?: () => void;
    oncancel?: () => void;
  } = {},
) {
  return render(AddonInstallConfirmDialog, {
    t,
    open: overrides.open ?? true,
    manifest: overrides.manifest !== undefined ? overrides.manifest : MANIFEST,
    busy: overrides.busy ?? false,
    error: overrides.error ?? null,
    configureUrl: overrides.configureUrl ?? null,
    alreadyInstalled: overrides.alreadyInstalled ?? false,
    onconfirm: overrides.onconfirm ?? vi.fn(),
    onconfigure: overrides.onconfigure,
    oncancel: overrides.oncancel ?? vi.fn(),
  });
}

describe('AddonInstallConfirmDialog', () => {
  it('renders the dialog with title and manifest fields', () => {
    renderDialog();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(screen.getByText(t('addons.installDialog.title'))).toBeInTheDocument();
    expect(screen.getByText('My Addon')).toBeInTheDocument();
    expect(screen.getByText('1.0.0')).toBeInTheDocument();
    expect(screen.getByText('my-addon')).toBeInTheDocument();
  });

  it('explains the install consequence through the linked description', () => {
    renderDialog();
    const content = document.querySelector('[data-dialog-content]') as HTMLElement;
    const describedBy = content.getAttribute('aria-describedby');
    expect(describedBy).toBeTruthy();
    expect(document.getElementById(describedBy as string)?.textContent).toContain(
      t('addons.installDialog.description'),
    );
  });

  it('labels version and publisher with i18n keys', () => {
    renderDialog();
    expect(screen.getByText(t('addons.installDialog.version'))).toBeInTheDocument();
    expect(screen.getByText(t('addons.installDialog.id'))).toBeInTheDocument();
  });

  it('renders confirm (primary Install) and Cancel buttons', () => {
    renderDialog();
    expect(screen.getByRole('button', { name: t('settings.addons.install') })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: t('addons.uninstall.cancel') })).toBeInTheDocument();
  });

  it('confirm click invokes onconfirm once', async () => {
    const onconfirm = vi.fn();
    renderDialog({ onconfirm });
    await fireEvent.click(screen.getByRole('button', { name: t('settings.addons.install') }));
    expect(onconfirm).toHaveBeenCalledTimes(1);
  });

  it('cancel click invokes oncancel once', async () => {
    const oncancel = vi.fn();
    renderDialog({ oncancel });
    await fireEvent.click(screen.getByRole('button', { name: t('addons.uninstall.cancel') }));
    expect(oncancel).toHaveBeenCalledTimes(1);
  });

  it('does not render when open is false', () => {
    renderDialog({ open: false });
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('busy state disables buttons and shows installing label', () => {
    renderDialog({ busy: true });
    const install = screen.getByRole('button', {
      name: t('settings.addons.installing'),
    });
    expect(install).toBeDisabled();
    expect(screen.getByRole('button', { name: t('addons.uninstall.cancel') })).toBeDisabled();
  });

  it('error text renders from mapped code', () => {
    renderDialog({ error: AddonFetchErrorCode.NETWORK });
    expect(screen.getByRole('alert')).toHaveTextContent(t('addons.install.offline'));
  });

  it('shows already-installed note when flagged', () => {
    renderDialog({ alreadyInstalled: true });
    expect(screen.getByText(t('addons.installDialog.alreadyInstalled'))).toBeInTheDocument();
  });

  it('configuration-required error offers Configure instead of Install', async () => {
    const onconfigure = vi.fn();
    renderDialog({
      error: AddonFetchErrorCode.CONFIGURATION_REQUIRED,
      configureUrl: 'https://example.com/configure',
      onconfigure,
    });
    expect(screen.getByText(t('addons.configureRequired'))).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: t('settings.addons.install') })).toBeNull();
    await fireEvent.click(screen.getByRole('button', { name: t('addons.configure') }));
    expect(onconfigure).toHaveBeenCalledTimes(1);
  });

  it('shows an error that came before the manifest, with a single close button', async () => {
    const oncancel = vi.fn();
    renderDialog({ manifest: null, error: AddonFetchErrorCode.INVALID_MANIFEST, oncancel });

    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(screen.getByRole('alert')).toHaveTextContent(t('addons.install.errorNotAddon'));
    const buttons = screen.getAllByRole('button');
    expect(buttons).toHaveLength(1);
    await fireEvent.click(buttons[0]);
    expect(oncancel).toHaveBeenCalledTimes(1);
  });
});

describe('AddonCollectionConfirmDialog', () => {
  it('shows an error that came before any entry, with a single close button', async () => {
    const oncancel = vi.fn();
    render(AddonCollectionConfirmDialog, {
      t,
      open: true,
      entries: [],
      error: AddonFetchErrorCode.NETWORK,
      onconfirm: vi.fn(),
      oncancel,
    });

    expect(screen.getByRole('alert')).toHaveTextContent(t('addons.install.offline'));
    const buttons = screen.getAllByRole('button');
    expect(buttons).toHaveLength(1);
    await fireEvent.click(buttons[0]);
    expect(oncancel).toHaveBeenCalledTimes(1);
  });
});
