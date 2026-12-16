import { describe, expect, it, vi } from 'vitest';

vi.mock('$lib/services/supabase', () => ({ getSessionClient: vi.fn() }));

import { SettingsDomainState } from '$lib/shared/stores/SettingsDomainState.svelte';
import type { SettingsPort } from '$lib/shared/ports/SettingsPort';

function portWith(goal: number) {
  let stored = goal;
  return {
    getDailyGoal: vi.fn(async () => stored),
    saveDailyGoal: vi.fn(async (minutes: number) => {
      stored = minutes;
    }),
  } as unknown as SettingsPort & { saveDailyGoal: ReturnType<typeof vi.fn> };
}

describe('desktop daily goal follows the account', () => {
  it("adopts the account's goal over this device's", async () => {
    const settingsPort = portWith(20);
    const goalRemote = { fetch: vi.fn(async () => 45), save: vi.fn() };
    const state = new SettingsDomainState({ settingsPort, goalRemote });

    await state.loadDailyGoalMinutes('u1');

    expect(state.dailyGoalMinutes).toBe(45);
    expect(settingsPort.saveDailyGoal).toHaveBeenCalledWith(45, 'u1');
    expect(goalRemote.save).not.toHaveBeenCalled();
  });

  it('publishes the goal when the account has none yet', async () => {
    const goalRemote = { fetch: vi.fn(async () => null), save: vi.fn(async () => {}) };
    const state = new SettingsDomainState({ settingsPort: portWith(30), goalRemote });

    await state.loadDailyGoalMinutes('u1');

    expect(goalRemote.save).toHaveBeenCalledWith('u1', 30);
  });

  it('keeps the local goal when the account cannot be reached', async () => {
    const goalRemote = {
      fetch: vi.fn(async () => {
        throw new Error('offline');
      }),
      save: vi.fn(),
    };
    const state = new SettingsDomainState({ settingsPort: portWith(10), goalRemote });

    await state.loadDailyGoalMinutes('u1');

    expect(state.dailyGoalMinutes).toBe(10);
  });

  it('writes a new goal to the account', async () => {
    const goalRemote = { fetch: vi.fn(), save: vi.fn(async () => {}) };
    const state = new SettingsDomainState({ settingsPort: portWith(20), goalRemote });

    await state.saveDailyGoalMinutes(30, 'u1');

    expect(goalRemote.save).toHaveBeenCalledWith('u1', 30);
  });
});
