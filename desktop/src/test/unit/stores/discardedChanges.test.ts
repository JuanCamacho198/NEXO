import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  discardedCount,
  discardedKey,
  recordDiscarded,
  resetDiscardedCountsForTest,
} from '$lib/shared/stores/discardedChanges.svelte';

function memoryStorage(): Storage {
  const data = new Map<string, string>();
  return {
    get length() {
      return data.size;
    },
    clear: () => data.clear(),
    getItem: (key) => data.get(key) ?? null,
    key: (index) => [...data.keys()][index] ?? null,
    removeItem: (key) => void data.delete(key),
    setItem: (key, value) => void data.set(key, String(value)),
  };
}

describe('discarded changes count', () => {
  beforeEach(() => {
    vi.stubGlobal('localStorage', memoryStorage());
    resetDiscardedCountsForTest();
  });

  it('is zero for an account that never lost a change, and for no account', () => {
    expect(discardedCount('user-a')).toBe(0);
    expect(discardedCount(null)).toBe(0);
  });

  it('adds up drops per account without mixing accounts', () => {
    recordDiscarded('user-a', 2);
    recordDiscarded('user-a', 1);
    recordDiscarded('user-b', 4);

    expect(discardedCount('user-a')).toBe(3);
    expect(discardedCount('user-b')).toBe(4);
  });

  it('survives a restart', () => {
    recordDiscarded('user-a', 2);
    resetDiscardedCountsForTest();

    expect(localStorage.getItem(discardedKey('user-a'))).toBe('2');
    expect(discardedCount('user-a')).toBe(2);
  });

  it('ignores empty records and unreadable stored values', () => {
    recordDiscarded('user-a', 0);
    expect(localStorage.getItem(discardedKey('user-a'))).toBeNull();

    localStorage.setItem(discardedKey('user-b'), 'garbage');
    expect(discardedCount('user-b')).toBe(0);
  });
});
