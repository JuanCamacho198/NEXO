import { describe, expect, it } from 'vitest';
import { deriveSyncChipState } from '$lib/features/library/syncStatusChip';

describe('deriveSyncChipState', () => {
  it('shows plain offline when nothing is pending', () => {
    expect(deriveSyncChipState({ offline: true, pending: 0, flushing: false })).toEqual({
      kind: 'offline',
      labelKey: 'discover.offlineLabel',
    });
  });

  it('counts pending changes while offline, singular and plural', () => {
    expect(deriveSyncChipState({ offline: true, pending: 1, flushing: false })).toEqual({
      kind: 'offline',
      labelKey: 'sync.chip.offlinePending.one',
      count: 1,
    });
    expect(deriveSyncChipState({ offline: true, pending: 3, flushing: false })).toEqual({
      kind: 'offline',
      labelKey: 'sync.chip.offlinePending.other',
      count: 3,
    });
  });

  it('stays offline even if a flush is marked running', () => {
    expect(deriveSyncChipState({ offline: true, pending: 2, flushing: true })?.kind).toBe(
      'offline',
    );
  });

  it('shows syncing only while online, flushing and something is pending', () => {
    expect(deriveSyncChipState({ offline: false, pending: 3, flushing: true })).toEqual({
      kind: 'syncing',
      labelKey: 'sync.status.syncing',
    });
    expect(deriveSyncChipState({ offline: false, pending: 0, flushing: true })).toBeNull();
  });

  it('shows nothing online and idle, with or without pending changes', () => {
    expect(deriveSyncChipState({ offline: false, pending: 0, flushing: false })).toBeNull();
    expect(deriveSyncChipState({ offline: false, pending: 4, flushing: false })).toBeNull();
  });
});
