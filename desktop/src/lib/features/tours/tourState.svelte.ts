import { getSessionClient } from '$lib/services/supabase';
import { logger } from '$lib/shared/logger/Logger';

/**
 * Account-level "already seen" set for guided tours (docs/guided-tours.md).
 * Writes go ONLY through the RPCs: the row's LWW guard would drop or clobber a
 * table upsert of the array from another device.
 */
export interface TourRemote {
  fetch(userId: string): Promise<string[]>;
  mark(tourId: string): Promise<string[]>;
  reset(): Promise<void>;
}

export type PendingTourOp = { kind: 'mark'; tourId: string } | { kind: 'reset' };

type TourStorage = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;

export type TourStateDeps = {
  remote?: TourRemote;
  storage?: TourStorage | null;
  warn?: (message: string, context?: Record<string, unknown>) => void;
};

export const LOCAL_TOUR_USER = 'local';
const COMPLETED_PREFIX = 'nexo.tours.completed.';
const PENDING_PREFIX = 'nexo.tours.pending.';

export const supabaseTourRemote: TourRemote = {
  async fetch(userId) {
    const { data, error } = await getSessionClient()
      .from('user_preferences')
      .select('completed_tours')
      .eq('user_id', userId)
      .limit(1)
      .maybeSingle();
    if (error) throw error;
    return toTourIds((data as { completed_tours?: unknown } | null)?.completed_tours);
  },
  async mark(tourId) {
    const { data, error } = await getSessionClient().rpc('mark_tour_completed', {
      p_tour_id: tourId,
    });
    if (error) throw error;
    return toTourIds(data);
  },
  async reset() {
    const { error } = await getSessionClient().rpc('reset_completed_tours');
    if (error) throw error;
  },
};

export function toTourIds(value: unknown): string[] {
  if (!Array.isArray(value)) return [];
  return value.filter((id): id is string => typeof id === 'string' && id.length > 0);
}

export function unionTourIds(a: readonly string[], b: readonly string[]): string[] {
  return [...new Set([...a, ...b])];
}

function defaultStorage(): TourStorage | null {
  try {
    return globalThis.localStorage ?? null;
  } catch {
    return null;
  }
}

function defaultWarn(message: string, context?: Record<string, unknown>): void {
  logger.warn(message, context, 'sync');
}

function errorText(error: unknown): string {
  if (error instanceof Error) return error.message;
  if (error && typeof error === 'object' && 'message' in error) {
    return String((error as { message: unknown }).message);
  }
  return String(error);
}

export class TourState {
  completed = $state<string[]>([]);
  userKey = $state<string>(LOCAL_TOUR_USER);
  /** True once the local cache for the current user has been read. */
  loaded = $state(false);

  private remoteEnabled = false;
  private flushChain: Promise<void> = Promise.resolve();
  private readonly remote: TourRemote;
  private readonly storage: TourStorage | null;
  private readonly warn: (message: string, context?: Record<string, unknown>) => void;

  constructor(deps: TourStateDeps = {}) {
    this.remote = deps.remote ?? supabaseTourRemote;
    this.storage = deps.storage === undefined ? defaultStorage() : deps.storage;
    this.warn = deps.warn ?? defaultWarn;
  }

  isCompleted(tourId: string): boolean {
    return this.completed.includes(tourId);
  }

  /**
   * Switch to `userId`'s cache and, for a real account, reconcile with the
   * server. Never rejects: offline or before the migration lands, the local
   * cache stands.
   */
  async activate(userId: string | null, accountSession: boolean): Promise<void> {
    const remote = accountSession && !!userId?.trim();
    this.remoteEnabled = remote;
    this.userKey = remote ? (userId as string) : LOCAL_TOUR_USER;
    this.completed = this.readList(COMPLETED_PREFIX);
    this.loaded = true;
    if (remote) await this.syncRemote();
  }

  /** Local first, then the RPC through the ordered queue (a queued reset must land before it). */
  async complete(tourId: string): Promise<void> {
    if (!this.isCompleted(tourId)) this.completed = [...this.completed, tourId];
    this.writeList(COMPLETED_PREFIX, this.completed);
    if (!this.remoteEnabled) return;
    this.enqueue(this.userKey, { kind: 'mark', tourId });
    await this.flushPending(this.userKey);
  }

  async reset(): Promise<void> {
    this.completed = [];
    this.writeList(COMPLETED_PREFIX, []);
    if (!this.remoteEnabled) return;
    // A reset supersedes every older pending mark.
    this.writePending(this.userKey, [{ kind: 'reset' }]);
    await this.flushPending(this.userKey);
  }

  pendingOps(): PendingTourOp[] {
    return this.readPending(this.userKey);
  }

  private async syncRemote(): Promise<void> {
    const key = this.userKey;
    if (!(await this.flushPending(key))) return;
    try {
      const serverIds = await this.remote.fetch(key);
      if (this.userKey !== key) return;
      const localOnly = this.completed.filter((id) => !serverIds.includes(id));
      this.completed = unionTourIds(this.completed, serverIds);
      this.writeList(COMPLETED_PREFIX, this.completed);
      for (const tourId of localOnly) this.enqueue(key, { kind: 'mark', tourId });
      await this.flushPending(key);
    } catch (error) {
      this.warn('tours: completed_tours read failed; using local cache', {
        error: errorText(error),
      });
    }
  }

  /**
   * Sends queued ops in order, one flush at a time; false when one failed (a
   * pending reset must land before any read). The queue is re-read per op so
   * ops enqueued mid-flush are sent too.
   */
  private flushPending(key: string): Promise<boolean> {
    const run = this.flushChain.then(() => this.drain(key));
    this.flushChain = run.then(
      () => undefined,
      () => undefined,
    );
    return run;
  }

  private async drain(key: string): Promise<boolean> {
    for (let ops = this.readPending(key); ops.length > 0; ops = this.readPending(key)) {
      const op = ops[0];
      try {
        if (op.kind === 'reset') await this.remote.reset();
        else await this.remote.mark(op.tourId);
      } catch (error) {
        this.warn('tours: remote write failed; kept locally, retry next launch', {
          op: op.kind,
          error: errorText(error),
        });
        return false;
      }
      const remaining = this.readPending(key);
      const sent = remaining.findIndex((o) => JSON.stringify(o) === JSON.stringify(op));
      if (sent >= 0) remaining.splice(sent, 1);
      this.writePending(key, remaining);
    }
    return true;
  }

  private enqueue(key: string, op: PendingTourOp): void {
    const ops = this.readPending(key);
    if (op.kind === 'mark' && ops.some((o) => o.kind === 'mark' && o.tourId === op.tourId)) return;
    this.writePending(key, [...ops, op]);
  }

  private readList(prefix: string): string[] {
    try {
      const raw = this.storage?.getItem(prefix + this.userKey);
      return raw ? toTourIds(JSON.parse(raw)) : [];
    } catch {
      return [];
    }
  }

  private writeList(prefix: string, ids: string[]): void {
    try {
      this.storage?.setItem(prefix + this.userKey, JSON.stringify(ids));
    } catch {
      // Storage blocked: the set lives in memory for this session.
    }
  }

  private readPending(key: string): PendingTourOp[] {
    try {
      const raw = this.storage?.getItem(PENDING_PREFIX + key);
      const parsed: unknown = raw ? JSON.parse(raw) : [];
      if (!Array.isArray(parsed)) return [];
      return parsed.filter(
        (op): op is PendingTourOp =>
          !!op &&
          typeof op === 'object' &&
          (op.kind === 'reset' || (op.kind === 'mark' && typeof op.tourId === 'string')),
      );
    } catch {
      return [];
    }
  }

  private writePending(key: string, ops: PendingTourOp[]): void {
    try {
      if (ops.length === 0) this.storage?.removeItem(PENDING_PREFIX + key);
      else this.storage?.setItem(PENDING_PREFIX + key, JSON.stringify(ops));
    } catch {
      // Storage blocked: the op is retried only within this session.
    }
  }
}

export const tourState = new TourState();
