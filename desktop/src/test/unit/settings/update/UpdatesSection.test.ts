import { render, screen } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('@tauri-apps/plugin-opener', () => ({ openUrl: vi.fn() }));
vi.mock('@tauri-apps/plugin-updater', () => ({ check: vi.fn() }));
vi.mock('@tauri-apps/plugin-process', () => ({ relaunch: vi.fn() }));

import { openUrl } from '@tauri-apps/plugin-opener';
import UpdatesSection from '$lib/features/settings/update/UpdatesSection.svelte';
import { UpdatePromptState } from '$lib/features/settings/update/updatePrompt.svelte';
import type {
  PluginUpdatePorts,
  UpdateCheckDeps,
} from '$lib/features/settings/update/updateChecker';
import { messagesEn } from '$lib/shared/i18n/messages.en';

const t = (key: string, params?: Record<string, string | number>): string =>
  ((messagesEn as Record<string, string>)[key] ?? key).replace(
    /\{\{\s*([\w.-]+)\s*\}\}/g,
    (_m, token: string) => String(params?.[token] ?? ''),
  );

const kv = () => {
  const data = new Map<string, string>();
  return {
    getItem: (k: string): string | null => data.get(k) ?? null,
    setItem: (k: string, v: string): void => void data.set(k, v),
  };
};

const deps = (): UpdateCheckDeps => ({
  feedUrl: 'https://feed',
  getInstalledVersion: async () => '0.8.2',
  fetchFeed: async () => ({
    version: '0.9.0',
    notes: '* feat: one\n* feat: two\n* feat: three\n* feat: four\n* feat: five',
    pub_date: '2026-12-01T00:00:00Z',
    platforms: { w: { url: 'https://x', signature: 's' } },
  }),
  isOnline: () => true,
  storage: { read: () => null, write: () => {}, remove: () => {} },
  nowEpochMs: () => Date.now(),
});

const MB = 1024 * 1024;
const ports = (over: Partial<PluginUpdatePorts> = {}): PluginUpdatePorts => ({
  checkForPluginUpdate: async () => ({ version: '0.9.0', notes: null }),
  downloadAndInstall: async (p) => p(MB, 4 * MB),
  relaunchApp: vi.fn(async () => {}),
  ...over,
});

const available = {
  status: 'available',
  installedVersion: '0.8.2',
  feedVersion: '0.9.0',
  notes: '* feat: one\n* feat: two\n* feat: three\n* feat: four\n* feat: five',
} as const;

describe('UpdatesSection', () => {
  beforeEach(() => vi.mocked(openUrl).mockClear());

  const mount = (prompt: UpdatePromptState, p?: PluginUpdatePorts) =>
    render(UpdatesSection, { props: { t, locale: 'en', deps, prompt, ports: p } });

  it('checks on demand and shows the available card', async () => {
    const prompt = new UpdatePromptState(kv());
    mount(prompt);
    await userEvent.setup().click(screen.getByRole('button', { name: 'Check for updates' }));
    expect(await screen.findByText('Version 0.9.0 is available')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Download and install' })).toBeEnabled();
  });

  it('shows up to date with the last-checked time', () => {
    const prompt = new UpdatePromptState(kv());
    prompt.status = 'upToDate';
    prompt.lastCheckedAt = Date.now() - 5 * 60_000;
    mount(prompt);
    expect(screen.getByText("You're up to date")).toBeInTheDocument();
    expect(screen.getByText('Checked 5 min ago')).toBeInTheDocument();
  });

  it('renders offline and error states', () => {
    const offline = new UpdatePromptState(kv());
    offline.status = 'offline';
    const { unmount } = mount(offline);
    expect(screen.getByText("You're offline. Try again later.")).toBeInTheDocument();
    unmount();
    const failed = new UpdatePromptState(kv());
    failed.status = 'error';
    failed.errorKey = 'update.errorUnreachable';
    mount(failed);
    expect(screen.getByText("Couldn't check for updates")).toBeInTheDocument();
  });

  it('collapses long notes behind Show more', async () => {
    const prompt = new UpdatePromptState(kv());
    prompt.present(available);
    mount(prompt);
    const user = userEvent.setup();
    expect(screen.queryByText('Five')).toBeNull();
    await user.click(screen.getByRole('button', { name: 'Show more' }));
    expect(screen.getByText('Five')).toBeInTheDocument();
  });

  it('shows progress, then Restart to update calls the relaunch path', async () => {
    const prompt = new UpdatePromptState(kv());
    prompt.present(available);
    const p = ports();
    mount(prompt, p);
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: 'Download and install' }));
    expect(await screen.findByText('Ready to install')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Restart to update' }));
    expect(p.relaunchApp).toHaveBeenCalledTimes(1);
  });

  it('shows the progress numbers and a stalled retry', async () => {
    const prompt = new UpdatePromptState(kv(), 10);
    prompt.present(available);
    const p = ports({
      downloadAndInstall: (progress) => {
        progress(MB, 4 * MB);
        return new Promise<void>(() => {});
      },
    });
    mount(prompt, p);
    await userEvent.setup().click(screen.getByRole('button', { name: 'Download and install' }));
    expect(await screen.findByText('1.0 of 4.0 MB (25%)')).toBeInTheDocument();
    expect(await screen.findByText("The download isn't progressing")).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Try again' })).toBeEnabled();
  });

  it('toggles automatic checks and opens all releases', async () => {
    const prompt = new UpdatePromptState(kv());
    mount(prompt);
    const user = userEvent.setup();
    const sw = screen.getByRole('switch', { name: /Check for updates automatically/ });
    expect(sw).toHaveAttribute('aria-checked', 'true');
    await user.click(sw);
    expect(prompt.autoCheck).toBe(false);
    await user.click(screen.getByRole('button', { name: 'See all releases' }));
    expect(openUrl).toHaveBeenCalledWith('https://github.com/JuanCamacho198/NEXO/releases');
  });
});
