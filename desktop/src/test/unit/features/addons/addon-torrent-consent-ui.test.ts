/**
 * Torrent consent control (T8 UI): a separate per-addon checkbox with a
 * visible legal/responsibility warning, informed-consent disclosure on grant,
 * immediate withdrawal through the real state hook, and the independence from
 * the stream / library_meta scopes. The screen wiring is pinned by source-read
 * assertions (the screen itself refreshes the Tauri-backed singleton).
 */
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import AddonConsentToggle from '$lib/features/addons/components/AddonConsentToggle.svelte';
import { createAddonConsentState } from '$lib/features/addons/useAddonConsentState.svelte';
import {
  AddonConsentService,
  InMemoryAddonConsentStore,
} from '$lib/shared/services/addons/AddonConsent';
import type { MessageKey } from '$lib/shared/i18n';

const here = dirname(fileURLToPath(import.meta.url));
const readSource = (rel: string): string => readFileSync(resolve(here, rel), 'utf8');
const t = (key: MessageKey): string => key;
const ADDON_ID = 'a1b2c3d4e5f60718';
const ADDON_NAME = 'Space Books';

function harness(): {
  service: AddonConsentService;
  state: ReturnType<typeof createAddonConsentState>;
  onRevoked: ReturnType<typeof vi.fn>;
  props: (granted: boolean) => Record<string, unknown>;
} {
  const onRevoked = vi.fn();
  const service = new AddonConsentService(new InMemoryAddonConsentStore(), undefined, onRevoked);
  const state = createAddonConsentState({ consent: service });
  const props = (granted: boolean): Record<string, unknown> => ({
    t,
    scope: 'torrent',
    addonId: ADDON_ID,
    addonName: ADDON_NAME,
    granted,
    onToggle: (id: string, next: boolean) => void state.handleTorrentToggle(id, next),
  });
  return { service, state, onRevoked, props };
}

describe('torrent consent toggle (real component + real state)', () => {
  it('renders unchecked, off copy, and the always-visible legal warning', () => {
    const { props } = harness();
    const { container } = render(AddonConsentToggle, props(false));
    const box = container.querySelector('input[type="checkbox"]') as HTMLInputElement;
    expect(box.checked).toBe(false);
    expect(box.getAttribute('aria-label')).toBe('addons.torrent.label');
    expect(container.textContent).toContain('addons.torrent.label');
    expect(container.textContent).toContain('addons.torrent.warning');
    const describedBy = box.getAttribute('aria-describedby');
    expect(describedBy).toBeTruthy();
    expect(container.querySelector(`#${describedBy}`)?.textContent).toContain(
      'addons.torrent.warning',
    );
    expect(container.querySelector('[role="dialog"]')).toBeNull();
  });

  it('granting shows the disclosure first, then persists only the torrent scope', async () => {
    const user = userEvent.setup();
    const { service, state, props } = harness();
    const { container } = render(AddonConsentToggle, props(false));
    await user.click(container.querySelector('input[type="checkbox"]') as HTMLInputElement);
    expect(container.querySelector('[role="dialog"]')?.textContent).toContain(
      'addons.torrent.title',
    );
    expect(service.hasTorrentConsent(ADDON_ID)).toBe(false);
    await user.click(screen.getByRole('button', { name: 'addons.consent.allow' }));
    await vi.waitFor(() => expect(service.hasTorrentConsent(ADDON_ID)).toBe(true));
    expect(service.hasConsent(ADDON_ID)).toBe(false);
    expect(service.hasLibraryMetaConsent(ADDON_ID)).toBe(false);
    await state.refresh([ADDON_ID]);
    expect(state.torrentById[ADDON_ID]).toBe(true);
    expect(state.consentById[ADDON_ID]).toBe(false);
  });

  it('Deny closes the disclosure without granting torrent consent', async () => {
    const user = userEvent.setup();
    const { service, props } = harness();
    const { container } = render(AddonConsentToggle, props(false));
    await user.click(container.querySelector('input[type="checkbox"]') as HTMLInputElement);
    await user.click(screen.getByRole('button', { name: 'addons.consent.deny' }));
    expect(container.querySelector('[role="dialog"]')).toBeNull();
    expect(service.hasTorrentConsent(ADDON_ID)).toBe(false);
  });

  it('withdrawal persists the denial and invokes the transfer withdrawal hook', async () => {
    const user = userEvent.setup();
    const { service, state, onRevoked, props } = harness();
    await service.grant(ADDON_ID);
    await service.grantLibraryMeta(ADDON_ID);
    await state.handleTorrentToggle(ADDON_ID, true);
    expect(service.hasTorrentConsent(ADDON_ID)).toBe(true);
    const { container } = render(AddonConsentToggle, props(true));
    expect(container.textContent).toContain('addons.torrent.granted');
    expect((container.querySelector('input[type="checkbox"]') as HTMLInputElement).checked).toBe(
      true,
    );
    await user.click(container.querySelector('input[type="checkbox"]') as HTMLInputElement);
    await vi.waitFor(() => expect(service.hasTorrentConsent(ADDON_ID)).toBe(false));
    expect(onRevoked).toHaveBeenCalledWith(ADDON_ID);
    await state.refresh([ADDON_ID]);
    expect(state.torrentById[ADDON_ID]).toBe(false);
    // Independent scopes remain what they were.
    expect(service.hasConsent(ADDON_ID)).toBe(true);
    expect(service.hasLibraryMetaConsent(ADDON_ID)).toBe(true);
  });

  it('the persisted torrent grant survives a restart and renders as checked', async () => {
    const store = new InMemoryAddonConsentStore();
    const before = createAddonConsentState({ consent: new AddonConsentService(store) });
    await before.handleTorrentToggle(ADDON_ID, true);
    const after = createAddonConsentState({ consent: new AddonConsentService(store) });
    await after.refresh([ADDON_ID]);
    expect(after.torrentById[ADDON_ID]).toBe(true);
    expect(after.consentById[ADDON_ID]).toBe(false);
    const { container } = render(AddonConsentToggle, {
      t,
      scope: 'torrent',
      addonId: ADDON_ID,
      addonName: ADDON_NAME,
      granted: after.torrentById[ADDON_ID] ?? false,
      onToggle: (id: string, next: boolean) => void after.handleTorrentToggle(id, next),
    });
    expect((container.querySelector('input[type="checkbox"]') as HTMLInputElement).checked).toBe(
      true,
    );
  });
});

describe('addons screen torrent wiring (composition)', () => {
  it('renders the independent torrent scope control bound to the torrent snapshot', () => {
    const screenSource = readSource('../../../../lib/features/addons/AddonsScreen.svelte');
    expect(screenSource).toContain('scope="torrent"');
    expect(screenSource).toContain('consentState.torrentById');
    expect(screenSource).toContain('handleTorrentToggle');
    const hook = readSource('../../../../lib/features/addons/useAddonConsentState.svelte.ts');
    expect(hook).toContain('grantTorrent');
    expect(hook).toContain('revokeTorrent');
    expect(hook).toContain('hasTorrentConsent');
    expect(hook).not.toContain('invoke(');
    const toggle = readSource(
      '../../../../lib/features/addons/components/AddonConsentToggle.svelte',
    );
    expect(toggle).toContain('addons.torrent.warning');
    const en = readSource('../../../../lib/shared/i18n/messages.en.ts');
    expect(en).toContain("'addons.torrent.warning'");
    expect(en).toContain('legal right');
    expect(en).toContain('never your library or your files');
  });
});
