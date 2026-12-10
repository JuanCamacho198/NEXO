type Target = Pick<EventTarget, 'addEventListener' | 'removeEventListener'>;

export type CatchUpTriggerDeps = {
  run: () => Promise<void>;
  canRun: () => boolean;
  intervalMs?: number;
  minGapMs?: number;
  win?: Target | null;
  doc?: (Target & { visibilityState: string }) | null;
  now?: () => number;
};

export const CATCH_UP_INTERVAL_MS = 60_000;
export const CATCH_UP_MIN_GAP_MS = 5_000;

/**
 * Runs the catch-up pull on window focus, when the page becomes visible, when the network
 * returns and on a timer while visible. Runs never overlap and never start closer than `minGapMs`.
 */
export function startCatchUpTriggers({
  run,
  canRun,
  intervalMs = CATCH_UP_INTERVAL_MS,
  minGapMs = CATCH_UP_MIN_GAP_MS,
  win = typeof window !== 'undefined' ? window : null,
  doc = typeof document !== 'undefined' ? document : null,
  now = Date.now,
}: CatchUpTriggerDeps): () => void {
  let inFlight = false;
  let lastStartAt = Number.NEGATIVE_INFINITY;

  const trigger = (): void => {
    if (inFlight || !canRun()) return;
    if (now() - lastStartAt < minGapMs) return;
    lastStartAt = now();
    inFlight = true;
    void run()
      .catch(() => undefined)
      .finally(() => {
        inFlight = false;
      });
  };
  const onVisibility = (): void => {
    if (doc?.visibilityState === 'visible') trigger();
  };
  const onTick = (): void => {
    if (!doc || doc.visibilityState === 'visible') trigger();
  };

  win?.addEventListener('focus', trigger);
  win?.addEventListener('online', trigger);
  doc?.addEventListener('visibilitychange', onVisibility);
  const timer = setInterval(onTick, intervalMs);

  return () => {
    win?.removeEventListener('focus', trigger);
    win?.removeEventListener('online', trigger);
    doc?.removeEventListener('visibilitychange', onVisibility);
    clearInterval(timer);
  };
}
