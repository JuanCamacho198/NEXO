import type { SettingsPort } from '$lib/shared/ports/SettingsPort';
import { TauriSettingsAdapter } from '$lib/shared/ports/adapters/tauri/TauriSettingsAdapter';
import type { ReaderSettings, UiLocale } from '$lib/shared/types';
import { DEFAULT_DAILY_GOAL, DAILY_GOAL_OPTIONS } from '$lib/shared/types/settings';
import { supabaseAccountGoal, type AccountGoalRemote } from '$lib/shared/streak/accountGoal';

const FALLBACK_READER_SETTINGS: ReaderSettings = {
  themeMode: 'paper',
  brightness: 100,
  contrast: 100,
  selectionColor: '#3388ff',
  epub: { fontSize: 100, fontFamily: 'serif' },
  publisherStyles: true,
  lineHeight: 1.8,
  letterSpacing: 0,
  paragraphSpacing: 0.5,
  textAlign: 'left',
  direction: 'ltr',
  hyphenation: true,
  verticalScrolling: false,
  paginated: false,
  pageTurnAnimation: 'none',
  pageTurnSound: false,
  columns: 'one',
  margins: { top: 2.5, bottom: 2.5, left: 2, right: 2 },
  showHeader: true,
  showFooter: true,
  showPageNumbers: true,
  progressIndicator: 'percentage',
};

const sanitizeDailyGoalFallback = (value: number): number => {
  const n = Math.min(60, Math.max(10, Math.round(value)));
  if (n === 60) return 45;
  const allowed = DAILY_GOAL_OPTIONS as readonly number[];
  if ((allowed as number[]).includes(n)) return n;
  let best = allowed[0];
  let bestDist = Math.abs(n - best);
  for (const opt of allowed) {
    const dist = Math.abs(n - opt);
    if (dist < bestDist) {
      best = opt;
      bestDist = dist;
    }
  }
  return best;
};

class SettingsDomainState {
  private readonly settingsPort: SettingsPort;
  private readonly goalRemote: AccountGoalRemote;

  constructor(deps: { settingsPort?: SettingsPort; goalRemote?: AccountGoalRemote } = {}) {
    this.settingsPort = deps.settingsPort ?? new TauriSettingsAdapter();
    this.goalRemote = deps.goalRemote ?? supabaseAccountGoal;
  }

  // ─── State ───
  locale = $state<UiLocale>('es');
  readerSettings = $state<ReaderSettings>(FALLBACK_READER_SETTINGS);
  dailyGoalMinutes = $state<number>(DEFAULT_DAILY_GOAL as number);

  // ─── Methods ───

  async loadReaderSettings(): Promise<void> {
    try {
      this.readerSettings = await this.settingsPort.getReaderSettings();
    } catch {
      this.readerSettings = FALLBACK_READER_SETTINGS;
    }
  }

  // Deliberately bound arrow fields. Both handlers are forwarded verbatim onto
  // component props (`onLocaleChange={settingsState.handleLocaleChange}`), and
  // Svelte invokes such props as `$$props.onLocaleChange?.(...)`, which rebinds
  // `this` to the props object. A prototype method would then write
  // `this.locale = ...` onto the props accessors instead of onto this store —
  // and when the parent passes `locale={settingsState.locale}` without `bind:`,
  // that accessor is getter-only, so the write throws
  // "Cannot set property locale of #<Object> which has only a getter".
  handleReaderSettingsChange = (nextSettings: ReaderSettings): void => {
    this.readerSettings = nextSettings;
  };

  handleLocaleChange = (nextLocale: UiLocale): void => {
    this.locale = nextLocale;
  };

  /**
   * Loads the goal, then lines it up with the account's (`user_preferences`,
   * shared with Android): the account's goal wins, and a device that holds the
   * only goal publishes it. Offline, the local goal stands.
   */
  async loadDailyGoalMinutes(userId?: string): Promise<void> {
    try {
      const minutes = await this.settingsPort.getDailyGoal(userId);
      this.dailyGoalMinutes = minutes;
    } catch {
      this.dailyGoalMinutes = DEFAULT_DAILY_GOAL as number;
    }
    if (!userId?.trim()) return;
    try {
      const remote = await this.goalRemote.fetch(userId);
      if (remote === null) {
        await this.goalRemote.save(userId, this.dailyGoalMinutes);
        return;
      }
      const accountGoal = sanitizeDailyGoalFallback(remote) as number;
      if (accountGoal !== this.dailyGoalMinutes) {
        await this.settingsPort.saveDailyGoal(accountGoal, userId);
        this.dailyGoalMinutes = accountGoal;
      }
    } catch {
      // Offline or signed out: the local goal stands.
    }
  }

  async saveDailyGoalMinutes(minutes: number, userId?: string): Promise<void> {
    // Persist for both cases: with a user id the backend writes the per-user
    // key; without one it writes the global key. Either way the port is called
    // so a local (session-less) goal is actually stored.
    await this.settingsPort.saveDailyGoal(minutes, userId);
    // reflect sanitized value (normalize 60→45 etc.)
    try {
      const refreshed = await this.settingsPort.getDailyGoal(userId);
      this.dailyGoalMinutes = refreshed;
    } catch {
      this.dailyGoalMinutes = sanitizeDailyGoalFallback(minutes) as number;
    }
    if (!userId?.trim()) return;
    try {
      await this.goalRemote.save(userId, this.dailyGoalMinutes);
    } catch {
      // Offline: the change stays on this device, and the account's goal wins at
      // the next load. Rare enough (a goal changed while offline) to accept.
    }
  }

  clearDailyGoal(): void {
    this.dailyGoalMinutes = DEFAULT_DAILY_GOAL as number;
  }
}

export const settingsState = new SettingsDomainState();
export { SettingsDomainState };
