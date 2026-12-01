/**
 * The account reading streak, shared with Android
 * (`core/model/.../streak/ReadingStreakRule.kt`). Both clients run the same
 * cases from `packages/streak-fixtures/streak-fixtures.json`; the rule itself is
 * written down in that folder's `CONTRACT.md`.
 */

export type StreakStatus = 'NONE' | 'AT_RISK' | 'DONE_TODAY';

export interface ReadingStreak {
  /** Consecutive counting days in the live run (0 when `status` is NONE). */
  days: number;
  status: StreakStatus;
  /** Longest run of counting days in the history that was available. */
  best: number;
  /** Minutes read today across every device of the account. */
  todayMinutes: number;
  /** The daily goal a day had to reach to count. */
  goalMinutes: number;
}

/** `YYYY-MM-DD` of the day before `day`, on the calendar (no zone involved). */
function previousDay(day: string): string {
  const [year, month, date] = day.split('-').map(Number);
  const previous = new Date(Date.UTC(year!, month! - 1, date! - 1));
  return previous.toISOString().slice(0, 10);
}

function runEndingAt(end: string, counting: ReadonlySet<string>): number {
  let cursor = end;
  let days = 0;
  while (counting.has(cursor)) {
    days += 1;
    cursor = previousDay(cursor);
  }
  return days;
}

function longestRun(counting: ReadonlySet<string>): number {
  let best = 0;
  for (const day of counting) {
    // Only walk back from the last day of each run, so each run is counted once.
    const next = new Date(`${day}T00:00:00Z`);
    next.setUTCDate(next.getUTCDate() + 1);
    if (counting.has(next.toISOString().slice(0, 10))) continue;
    best = Math.max(best, runEndingAt(day, counting));
  }
  return best;
}

/**
 * @param minutesByDay Minutes read per reading day (`YYYY-MM-DD`), already
 *   summed over every device of the account.
 * @param goalMinutes Daily goal; zero or less counts any reading.
 * @param today The viewer's current reading day, `YYYY-MM-DD`.
 */
export function computeReadingStreak(
  minutesByDay: Readonly<Record<string, number>>,
  goalMinutes: number,
  today: string,
): ReadingStreak {
  const threshold = Math.max(1, goalMinutes);
  // ISO dates compare correctly as strings.
  const counting = new Set(
    Object.entries(minutesByDay)
      .filter(([day, minutes]) => day <= today && minutes >= threshold)
      .map(([day]) => day),
  );
  const todayCounts = counting.has(today);
  const days = runEndingAt(todayCounts ? today : previousDay(today), counting);
  const status: StreakStatus = todayCounts ? 'DONE_TODAY' : days > 0 ? 'AT_RISK' : 'NONE';
  return {
    days,
    status,
    best: Math.max(days, longestRun(counting)),
    todayMinutes: minutesByDay[today] ?? 0,
    goalMinutes: Math.max(0, goalMinutes),
  };
}

/**
 * Whether each of the last `count` days reached the goal, oldest first and today
 * last, for the streak calendars.
 */
export function recentStreakDays(
  minutesByDay: Readonly<Record<string, number>>,
  goalMinutes: number,
  today: string,
  count: number,
): { day: string; met: boolean }[] {
  const threshold = Math.max(1, goalMinutes);
  const days: string[] = [today];
  while (days.length < count) days.unshift(previousDay(days[0]!));
  return days.map((day) => ({ day, met: (minutesByDay[day] ?? 0) >= threshold }));
}

/** Minutes still missing for today to count; 0 once it does. */
export function minutesLeftToday(streak: ReadingStreak): number {
  return Math.max(0, streak.goalMinutes - streak.todayMinutes);
}

/** One reading session reduced to what the streak needs. */
export interface SessionDay {
  id: string;
  /** Reading day, `YYYY-MM-DD`. */
  day: string;
  minutes: number;
}

/**
 * Minutes per reading day over this device's sessions and the cloud's, with
 * each session id counted once. A session on both sides is taken from the
 * local copy, which is never older than what this device pushed.
 */
export function mergeSessionDays(
  local: readonly SessionDay[],
  remote: readonly SessionDay[],
): Record<string, number> {
  const localIds = new Set(local.map((session) => session.id));
  const minutesByDay: Record<string, number> = {};
  for (const session of [...local, ...remote.filter((s) => !localIds.has(s.id))]) {
    minutesByDay[session.day] = (minutesByDay[session.day] ?? 0) + session.minutes;
  }
  return minutesByDay;
}
