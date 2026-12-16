import { describe, expect, it, vi } from 'vitest';

import {
  AddonConsentService,
  InMemoryAddonConsentStore,
} from '$lib/shared/services/addons/AddonConsent';
import {
  addonOutboxPayload,
  enqueueAddonEvent,
  OUTBOX_ADDON,
  type AddonSyncEvent,
} from '$lib/shared/services/addons/AddonSyncQueue';

const event: AddonSyncEvent = {
  addonId: 'addon-1',
  url: 'https://example.com/manifest.json',
  manifestJson: '{"id":"my-addon"}',
  enabled: true,
  position: 2,
  updatedAt: 1_700_000_000_000,
  deletedAt: null,
  streamConsent: true,
  libraryMetaConsent: false,
};

describe('AddonSyncQueue', () => {
  it('enqueues a coalesced ADDON upsert with the full row payload', async () => {
    const addCoalesced = vi.fn(
      async (_entityType: string, _entityId: string, _operation: 'UPSERT', _payload: string) =>
        'outbox-id',
    );
    const add = vi.fn(
      async (
        _entityType: string,
        _entityId: string | null,
        _operation: 'UPSERT' | 'DELETE',
        _payload: string,
      ) => 'outbox-id',
    );
    await enqueueAddonEvent(event, {
      dao: { addCoalesced, add },
      userId: () => 'user-1',
    });
    expect(addCoalesced).toHaveBeenCalledTimes(1);
    expect(addCoalesced.mock.calls[0].slice(0, 3)).toEqual([OUTBOX_ADDON, 'addon-1', 'UPSERT']);
    expect(JSON.parse(String(addCoalesced.mock.calls[0][3]))).toEqual({
      userId: 'user-1',
      addonId: 'addon-1',
      url: 'https://example.com/manifest.json',
      manifestJson: '{"id":"my-addon"}',
      enabled: true,
      position: 2,
      streamConsent: true,
      libraryMetaConsent: false,
      updatedAt: new Date(1_700_000_000_000).toISOString(),
      deletedAt: null,
    });
    expect(add).not.toHaveBeenCalled();
  });

  it('serializes tombstones with deletedAt and skips when signed out', async () => {
    const payload = JSON.parse(
      addonOutboxPayload('user-1', { ...event, deletedAt: 1_700_000_005_000 }),
    );
    expect(payload.deletedAt).toBe(new Date(1_700_000_005_000).toISOString());

    const addCoalesced = vi.fn(
      async (_entityType: string, _entityId: string, _operation: 'UPSERT', _payload: string) =>
        'id',
    );
    const add = vi.fn(
      async (
        _entityType: string,
        _entityId: string | null,
        _operation: 'UPSERT' | 'DELETE',
        _payload: string,
      ) => 'id',
    );
    await enqueueAddonEvent(event, { dao: { addCoalesced, add }, userId: () => null });
    expect(addCoalesced).not.toHaveBeenCalled();
    expect(add).not.toHaveBeenCalled();
  });

  it('AddonConsentService reports both consent booleans on every mutation', async () => {
    const onChanged = vi.fn(async () => undefined);
    const consent = new AddonConsentService(new InMemoryAddonConsentStore(), onChanged);
    await consent.grant('addon-1');
    expect(onChanged).toHaveBeenLastCalledWith('addon-1', true, false);
    await consent.grantLibraryMeta('addon-1');
    expect(onChanged).toHaveBeenLastCalledWith('addon-1', true, true);
    await consent.revoke('addon-1');
    expect(onChanged).toHaveBeenLastCalledWith('addon-1', false, true);
  });
});
