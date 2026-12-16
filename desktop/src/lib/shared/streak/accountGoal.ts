import { getSessionClient } from '$lib/services/supabase';

/**
 * The account's daily reading goal in `user_preferences.daily_goal_minutes`,
 * the row Android already reads and writes. A day counts toward the streak
 * only when it reaches this goal, so every device must judge it by the same one.
 */
export interface AccountGoalRemote {
  /** The account's goal, or null when none was ever stored (or it cannot be read). */
  fetch(userId: string): Promise<number | null>;
  save(userId: string, minutes: number): Promise<void>;
}

export const supabaseAccountGoal: AccountGoalRemote = {
  async fetch(userId) {
    const { data, error } = await getSessionClient()
      .from('user_preferences')
      .select('daily_goal_minutes')
      .eq('user_id', userId)
      .limit(1)
      .maybeSingle();
    if (error) throw error;
    const minutes = (data as { daily_goal_minutes?: unknown } | null)?.daily_goal_minutes;
    return typeof minutes === 'number' ? minutes : null;
  },
  async save(userId, minutes) {
    const { error } = await getSessionClient()
      .from('user_preferences')
      .upsert(
        { user_id: userId, daily_goal_minutes: minutes, updated_at: new Date().toISOString() },
        { onConflict: 'user_id' },
      );
    if (error) throw error;
  },
};
