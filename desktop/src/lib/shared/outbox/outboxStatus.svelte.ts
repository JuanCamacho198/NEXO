import { SyncOutboxDao } from './SyncOutboxDao';
import { onOutboxChanged } from './outboxEvents';
import { authState } from '$lib/shared/stores/AuthState.svelte';

type OutboxStatusDeps = {
  countPending: (userId: string) => Promise<number>;
  currentUserId: () => string | null;
  /** Coalesces bursts (a progress write per page turn) into one count query. */
  debounceMs?: number;
};

export type OutboxStatus = {
  readonly pending: number;
  readonly flushing: boolean;
  readonly networkDown: boolean;
  refresh(): Promise<void>;
  scheduleRefresh(): void;
  setFlushing(value: boolean): void;
  /** A send reached the server (true) or failed on the network (false). */
  reportReachable(reachable: boolean): void;
};

/**
 * Reactive view of the active account's outbox: how many changes are still
 * unsent, whether a flush is sending right now, and whether the last send
 * attempt failed because the network is unreachable. The count is re-read on
 * enqueue/delete events and at the end of each flush, never on a timer.
 */
export function createOutboxStatus({
  countPending,
  currentUserId,
  debounceMs = 300,
}: OutboxStatusDeps): OutboxStatus {
  let pending = $state(0);
  let flushing = $state(false);
  let networkDown = $state(false);
  let timer: ReturnType<typeof setTimeout> | null = null;
  let generation = 0;

  async function refresh(): Promise<void> {
    if (timer !== null) {
      clearTimeout(timer);
      timer = null;
    }
    const userId = currentUserId();
    const run = ++generation;
    if (!userId) {
      pending = 0;
      return;
    }
    let next: number;
    try {
      next = await countPending(userId);
    } catch {
      return;
    }
    if (run !== generation) return;
    pending = next;
    // Nothing left to send means nothing is stuck behind the network either.
    if (next === 0) networkDown = false;
  }

  function scheduleRefresh(): void {
    if (timer !== null) clearTimeout(timer);
    timer = setTimeout(() => {
      timer = null;
      void refresh();
    }, debounceMs);
  }

  return {
    get pending(): number {
      return pending;
    },
    get flushing(): boolean {
      return flushing;
    },
    get networkDown(): boolean {
      return networkDown;
    },
    refresh,
    scheduleRefresh,
    setFlushing(value: boolean): void {
      flushing = value;
    },
    reportReachable(reachable: boolean): void {
      networkDown = !reachable;
    },
  };
}

const statusDao = new SyncOutboxDao();

export const outboxStatus = createOutboxStatus({
  countPending: (userId) => statusDao.countPending(userId),
  currentUserId: () => authState.userId,
});

onOutboxChanged(() => outboxStatus.scheduleRefresh());
