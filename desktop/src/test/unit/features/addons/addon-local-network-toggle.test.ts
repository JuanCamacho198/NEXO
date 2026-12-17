import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';

import AddonLocalNetworkToggle from '$lib/features/addons/components/AddonLocalNetworkToggle.svelte';
import { createAddonLocalNetworkState } from '$lib/features/addons/useAddonLocalNetworkState.svelte';
import type { MessageKey } from '$lib/shared/i18n';

const here = dirname(fileURLToPath(import.meta.url));
const readSource = (rel: string): string => readFileSync(resolve(here, rel), 'utf8');
const t = (key: MessageKey): string => key;

describe('addon local network state', () => {
  it('refresh reflects the persisted value', async () => {
    const state = createAddonLocalNetworkState({
      get: vi.fn(async () => true),
      set: vi.fn(async () => undefined),
      pushToast: vi.fn(),
      t,
    });
    await state.refresh();
    expect(state.enabled).toBe(true);
    expect(state.isLoading).toBe(false);
  });

  it('handleToggle writes the new value', async () => {
    const set = vi.fn(async () => undefined);
    const state = createAddonLocalNetworkState({
      get: vi.fn(async () => false),
      set,
      pushToast: vi.fn(),
      t,
    });
    await state.refresh();
    await state.handleToggle(true);
    expect(set).toHaveBeenCalledWith(true);
    expect(state.enabled).toBe(true);
  });

  it('failed write reverts the visual state and notifies', async () => {
    const pushToast = vi.fn();
    const state = createAddonLocalNetworkState({
      get: vi.fn(async () => false),
      set: vi.fn(async () => {
        throw new Error('disk full');
      }),
      pushToast,
      t,
    });
    await state.refresh();
    await state.handleToggle(true);
    expect(state.enabled).toBe(false);
    expect(pushToast).toHaveBeenCalledWith('error', 'disk full');
  });

  it('failed write without an Error notifies with the translated fallback', async () => {
    const pushToast = vi.fn();
    const state = createAddonLocalNetworkState({
      get: vi.fn(async () => false),
      set: vi.fn(async () => {
        throw 'offline';
      }),
      pushToast,
      t,
    });
    await state.refresh();
    await state.handleToggle(true);
    expect(state.enabled).toBe(false);
    expect(pushToast).toHaveBeenCalledWith('error', 'addons.localNetwork.saveFailed');
  });
});

describe('AddonLocalNetworkToggle component', () => {
  it('renders the persisted switch state and emits the toggled value', async () => {
    const user = userEvent.setup();
    const onToggle = vi.fn();
    render(AddonLocalNetworkToggle, {
      t,
      enabled: false,
      disabled: false,
      onToggle,
    });

    const toggle = screen.getByRole('switch', { name: 'addons.localNetwork.label' });
    expect(toggle.getAttribute('aria-checked')).toBe('false');
    expect(toggle.classList.contains('inline-flex')).toBe(true);
    expect(screen.getByText('addons.localNetwork.description')).toBeTruthy();
    expect(screen.queryByText('addons.localNetwork.warning')).toBeNull();
    expect(toggle.getAttribute('aria-describedby')).not.toContain('warning');

    await user.click(toggle);
    expect(onToggle).toHaveBeenCalledWith(true);
  });

  it('reflects enabled=true and disables while busy', () => {
    render(AddonLocalNetworkToggle, {
      t,
      enabled: true,
      disabled: true,
      onToggle: vi.fn(),
    });
    const toggle = screen.getByRole('switch', { name: 'addons.localNetwork.label' });
    expect(toggle.getAttribute('aria-checked')).toBe('true');
    expect(screen.getByText('addons.localNetwork.warning')).toBeTruthy();
    expect(toggle.getAttribute('aria-describedby')).toContain('addon-local-network-warning');
    expect((toggle as HTMLButtonElement).disabled).toBe(true);
  });
});

describe('addons screen local network wiring', () => {
  it('mounts the toggle bound to the persisted state', () => {
    const screenSource = readSource('../../../../lib/features/addons/AddonsScreen.svelte');
    expect(screenSource).toContain('createAddonLocalNetworkState');
    expect(screenSource).toContain('localNetworkState.refresh');
    expect(screenSource).toContain('<AddonLocalNetworkToggle');
    expect(screenSource).toContain('localNetworkState.handleToggle');
  });
});
