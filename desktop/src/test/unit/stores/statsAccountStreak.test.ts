import { describe, expect, it, vi } from 'vitest';

vi.mock('$lib/shared/api/tauriClient', () => ({
  getReadingStreak: vi.fn().mockResolvedValue(99),
}));
vi.mock('$lib/services/supabase', () => ({ getSessionClient: vi.fn() }));

import { StatsDomainState } from '$lib/shared/stores/StatsDomainState.svelte';
import { createAccountReadingDays, localDay } from '$lib/shared/streak/accountReadingDays';
import type { ViewerPort } from '$lib/shared/ports/ViewerPort';

function daysAgo(n: number): string {
  const date = new Date();
  date.setDate(date.getDate() - n);
  return localDay(date);
}

const viewerPort = { getReadingStreak: vi.fn().mockResolvedValue(99) } as unknown as ViewerPort;

describe('desktop account streak', () => {
  it('counts goal days from every device and keeps today alive until midnight', async () => {
    const state = new StatsDomainState({
      viewerPort,
      accountDays: async () => ({ [daysAgo(1)]: 25, [daysAgo(2)]: 20, [daysAgo(3)]: 5 }),
    });
    state.syncDailyGoal(20);

    await state.loadStreak(undefined, 'u1');

    expect(state.streakDays).toBe(2);
    expect(state.streakStatus).toBe('AT_RISK');
  });

  it('re-counts with a new goal without fetching again', async () => {
    const accountDays = vi.fn().mockResolvedValue({ [localDay()]: 15 });
    const state = new StatsDomainState({ viewerPort, accountDays });
    state.syncDailyGoal(20);
    await state.loadStreak(undefined, 'u1');
    expect(state.streakStatus).toBe('NONE');

    state.syncDailyGoal(10);

    expect(state.streakDays).toBe(1);
    expect(state.streakStatus).toBe('DONE_TODAY');
    expect(accountDays).toHaveBeenCalledTimes(1);
  });

  it('keeps the local count for a single book', async () => {
    const accountDays = vi.fn();
    const state = new StatsDomainState({ viewerPort, accountDays });

    await state.loadStreak('book-1', 'u1');

    expect(state.streakDays).toBe(99);
    expect(accountDays).not.toHaveBeenCalled();
  });
});

describe('account reading days', () => {
  it('serves the last good cloud answer when the cloud fails', async () => {
    let fail = false;
    let clock = 0;
    const minutesByDay = createAccountReadingDays({
      listLocal: async () => [],
      fetchRemote: async () => {
        if (fail) throw new Error('offline');
        return [{ id: 'phone-1', day: '2026-12-01', minutes: 12 }];
      },
      now: () => new Date(2026, 11, 1, 12, 0, 0, clock),
    });
    await minutesByDay('u1');
    fail = true;
    clock = 10 * 60_000;

    expect(await minutesByDay('u1')).toEqual({ '2026-12-01': 12 });
  });

  it("never serves one account's sessions to another", async () => {
    const minutesByDay = createAccountReadingDays({
      listLocal: async () => [],
      fetchRemote: async (userId) => [{ id: userId, day: '2026-12-01', minutes: userId.length }],
      now: () => new Date(2026, 11, 1),
    });
    await minutesByDay('alice');

    expect(await minutesByDay('bob')).toEqual({ '2026-12-01': 3 });
  });
});
