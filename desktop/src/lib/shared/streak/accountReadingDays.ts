import { getSessionClient } from '$lib/services/supabase';
import { TauriViewerAdapter } from '$lib/shared/ports/adapters/tauri/TauriViewerAdapter';
import { mergeSessionDays, type SessionDay } from './readingStreak';

/** A year and a bit: enough for any streak worth showing, small enough to fetch. */
const LOOKBACK_DAYS = 400;
const CACHE_TTL_MS = 5 * 60_000;

/** `YYYY-MM-DD` of the local calendar day of `date`. */
export function localDay(date: Date = new Date()): string {
  const month = String(date.getMonth() + 1).padStart(2, '0');
  const day = String(date.getDate()).padStart(2, '0');
  return `${date.getFullYear()}-${month}-${day}`;
}

function sinceDay(now: Date): string {
  const since = new Date(now);
  since.setDate(since.getDate() - LOOKBACK_DAYS);
  return localDay(since);
}

/**
 * The account's sessions in the cloud, every device's included. `date` holds
 * 00:00 UTC of the writer's local day (the reading-day contract), so its date
 * part is the reading day whatever the writer's zone.
 */
async function fetchRemoteSessionDays(userId: string, since: string): Promise<SessionDay[]> {
  const { data, error } = await getSessionClient()
    .from('reading_sessions')
    .select('id,date,duration_minutes')
    .eq('user_id', userId)
    .gte('date', since);
  if (error) throw error;
  return (data ?? []).flatMap((row) => {
    const day = String(row.date ?? '').slice(0, 10);
    if (!/^\d{4}-\d{2}-\d{2}$/.test(day)) return [];
    return [{ id: String(row.id), day, minutes: Number(row.duration_minutes ?? 0) }];
  });
}

export interface AccountReadingDaysDeps {
  listLocal?: (userId: string, since: string) => Promise<SessionDay[]>;
  fetchRemote?: (userId: string, since: string) => Promise<SessionDay[]>;
  now?: () => Date;
}

/**
 * Minutes per reading day for the account: this device's sessions plus the
 * cloud's, each session counted once. A device's own table is not enough: a
 * session from another device is only stored here when its book is here too.
 *
 * The cloud answer is kept for five minutes per account; offline or signed
 * out, the last good answer (or none) is used, so the streak degrades to what
 * this device knows instead of failing.
 */
export function createAccountReadingDays(deps: AccountReadingDaysDeps = {}) {
  // Built at call time, so a module that mocks the Tauri client still loads.
  const listLocal =
    deps.listLocal ??
    ((userId: string, since: string) =>
      new TauriViewerAdapter().listReadingSessionDays(userId, since));
  const fetchRemote = deps.fetchRemote ?? fetchRemoteSessionDays;
  const now = deps.now ?? (() => new Date());
  let cache: { userId: string; at: number; rows: SessionDay[] } | null = null;

  async function remoteRows(userId: string, since: string): Promise<SessionDay[]> {
    const at = now().getTime();
    if (cache?.userId === userId && at - cache.at < CACHE_TTL_MS) return cache.rows;
    const lastGood = cache?.userId === userId ? cache.rows : [];
    try {
      const rows = await fetchRemote(userId, since);
      cache = { userId, at, rows };
      return rows;
    } catch {
      return lastGood;
    }
  }

  return async function minutesByDay(userId: string): Promise<Record<string, number>> {
    if (!userId.trim()) return {};
    const since = sinceDay(now());
    const [local, remote] = await Promise.all([
      listLocal(userId, since),
      remoteRows(userId, since),
    ]);
    return mergeSessionDays(local, remote);
  };
}

export const accountMinutesByDay = createAccountReadingDays();
