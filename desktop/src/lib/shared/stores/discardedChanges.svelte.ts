/**
 * Changes the outbox gave up on, counted per account and kept across restarts.
 *
 * A change the server keeps refusing is eventually pruned from the outbox
 * (10 failed attempts, older than 7 days). Without this count that loss is
 * silent; the sync screen states it when it is above zero.
 */

export function discardedKey(userId: string): string {
  return `sync.discarded.${userId}`;
}

function readStored(userId: string): number {
  try {
    const value = Number(localStorage.getItem(discardedKey(userId)) ?? 0);
    return Number.isFinite(value) && value > 0 ? Math.floor(value) : 0;
  } catch {
    return 0;
  }
}

let counts = $state<Record<string, number>>({});

export function discardedCount(userId: string | null | undefined): number {
  if (!userId) return 0;
  return counts[userId] ?? readStored(userId);
}

export function recordDiscarded(userId: string, howMany: number): void {
  if (!userId || howMany <= 0) return;
  const next = discardedCount(userId) + howMany;
  counts = { ...counts, [userId]: next };
  try {
    localStorage.setItem(discardedKey(userId), String(next));
  } catch {
    // best-effort: the in-memory count still shows for this session
  }
}

/** Tests only: forget the in-memory mirror so the next read goes to storage. */
export function resetDiscardedCountsForTest(): void {
  counts = {};
}
