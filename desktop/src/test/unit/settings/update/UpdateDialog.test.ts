import { render, screen } from '@testing-library/svelte';
import { afterEach, describe, expect, it, vi } from 'vitest';

vi.mock('@tauri-apps/plugin-opener', () => ({ openUrl: vi.fn() }));
vi.mock('@tauri-apps/plugin-updater', () => ({ check: vi.fn() }));
vi.mock('@tauri-apps/plugin-process', () => ({ relaunch: vi.fn() }));

import UpdateDialog from '$lib/features/settings/update/UpdateDialog.svelte';
import { updatePrompt } from '$lib/features/settings/update/updatePrompt.svelte';
import { messagesEn } from '$lib/shared/i18n/messages.en';

const t = (key: string, params?: Record<string, string | number>): string =>
  ((messagesEn as Record<string, string>)[key] ?? key).replace(
    /\{\{\s*([\w.-]+)\s*\}\}/g,
    (_m, token: string) => String(params?.[token] ?? ''),
  );

describe('update dialog', () => {
  afterEach(() => {
    updatePrompt.offer = null;
    updatePrompt.open = false;
  });

  it('lists what changed for the reader, not the raw GitHub notes', async () => {
    updatePrompt.present(
      {
        status: 'available',
        installedVersion: '0.8.2',
        feedVersion: '0.9.0',
        notes:
          "## What's Changed\n* feat(reader): faster PDFs by @a in https://x/pull/1\n* chore: bump\n\n**Full Changelog**: https://x",
      },
      { show: true },
    );
    render(UpdateDialog, { props: { t } });

    const dialog = await screen.findByTestId('update-dialog');
    expect(dialog).toHaveTextContent('Faster PDFs');
    expect(dialog).not.toHaveTextContent('Full Changelog');
    expect(dialog).not.toHaveTextContent('@a');
    expect(dialog).toHaveTextContent('Version 0.9.0');
  });

  it('says improvements and fixes when the notes list nothing to show', async () => {
    updatePrompt.present(
      {
        status: 'available',
        installedVersion: '0.8.2',
        feedVersion: '0.9.0',
        notes: 'Desktop version 0.9.0 is available.',
      },
      { show: true },
    );
    render(UpdateDialog, { props: { t } });

    expect(await screen.findByTestId('update-dialog')).toHaveTextContent('Improvements and fixes.');
  });
});

describe('update dialog details', () => {
  it('"Details" closes the dialog and opens Settings → About', async () => {
    const { navigationState } = await import('$lib/shared/stores/NavigationDomainState.svelte');
    const { default: userEvent } = await import('@testing-library/user-event');
    updatePrompt.present(
      { status: 'available', installedVersion: '0.8.2', feedVersion: '0.9.0', notes: '* feat: x' },
      { show: true },
    );
    render(UpdateDialog, { props: { t } });
    await userEvent.setup().click(await screen.findByRole('button', { name: 'Details' }));
    expect(navigationState.route).toBe('settings');
    expect(navigationState.settingsTab).toBe('acerca');
    expect(updatePrompt.open).toBe(false);
    updatePrompt.offer = null;
  });
});
