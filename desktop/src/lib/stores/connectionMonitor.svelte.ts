type WindowEvents = Pick<Window, 'addEventListener' | 'removeEventListener'>;

export type ConnectionMonitorDeps = {
  /** Offline as learned from real request outcomes (shelf listing, outbox sends). */
  sourcesOffline: () => boolean;
  /** Resolves true when the backend answered at all, false on a network failure. */
  probe: () => Promise<boolean>;
  /** Resets the request-outcome flags once the probe reaches the backend. */
  clearSources: () => void;
  intervalMs?: number;
  events?: WindowEvents | null;
};

export type ConnectionMonitor = {
  readonly offline: boolean;
  /** A request just failed on the network: show offline and start probing. */
  reportUnreachable(): void;
  /** Returns the matching stop; `onReconnected` runs after each offline → online flip. */
  start(onReconnected?: () => void): () => void;
  stop(): void;
};

export const RECONNECT_PROBE_INTERVAL_MS = 15_000;

/**
 * "Offline" from the outcome of real requests, classified by
 * `isNetworkFailure`, the window `offline` event, and lookups that could not
 * reach their service (`reportUnreachable`). Not `navigator.onLine`
 * alone: the webview can report online while requests cannot get out.
 *
 * Only while offline, a cheap reachability probe runs every 15 s and on the
 * window `online` event; the first answer flips back to online at once
 * instead of waiting for the next queued change to upload.
 */
export function createConnectionMonitor({
  sourcesOffline,
  probe,
  clearSources,
  intervalMs = RECONNECT_PROBE_INTERVAL_MS,
  events = typeof window !== 'undefined' ? window : null,
}: ConnectionMonitorDeps): ConnectionMonitor {
  let knownOffline = $state(false);
  let timer: ReturnType<typeof setInterval> | null = null;
  let probing = false;
  let started = false;
  let stopEffect: (() => void) | null = null;
  let reconnected: (() => void) | undefined;

  const isOffline = (): boolean => knownOffline || sourcesOffline();

  async function probeNow(): Promise<void> {
    if (probing || !isOffline()) return;
    probing = true;
    let reachable = false;
    try {
      reachable = await probe();
    } catch {
      reachable = false;
    } finally {
      probing = false;
    }
    if (!reachable || !started || !isOffline()) return;
    knownOffline = false;
    clearSources();
    reconnected?.();
  }

  function armProbe(): void {
    if (timer === null) timer = setInterval(() => void probeNow(), intervalMs);
  }

  function disarmProbe(): void {
    if (timer !== null) clearInterval(timer);
    timer = null;
  }

  const onOnline = (): void => void probeNow();
  const onOffline = (): void => {
    knownOffline = true;
  };

  function stop(): void {
    if (!started) return;
    started = false;
    events?.removeEventListener('online', onOnline);
    events?.removeEventListener('offline', onOffline);
    stopEffect?.();
    stopEffect = null;
    disarmProbe();
    reconnected = undefined;
  }

  return {
    get offline(): boolean {
      return isOffline();
    },
    reportUnreachable(): void {
      knownOffline = true;
    },
    start(onReconnected?: () => void): () => void {
      reconnected = onReconnected;
      if (started) return stop;
      started = true;
      events?.addEventListener('online', onOnline);
      events?.addEventListener('offline', onOffline);
      stopEffect = $effect.root(() => {
        $effect(() => {
          if (isOffline()) armProbe();
          else disarmProbe();
        });
      });
      return stop;
    },
    stop,
  };
}
