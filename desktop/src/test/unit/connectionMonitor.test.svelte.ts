import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { flushSync } from 'svelte';
import { createConnectionMonitor } from '$lib/stores/connectionMonitor.svelte';

function setup(probeResult = true) {
  const sources = $state({ down: false });
  const events = new EventTarget();
  const probe = vi.fn().mockResolvedValue(probeResult);
  const clearSources = vi.fn(() => {
    sources.down = false;
  });
  const onReconnected = vi.fn();
  const monitor = createConnectionMonitor({
    sourcesOffline: () => sources.down,
    probe,
    clearSources,
    fastIntervalMs: 5_000,
    fastWindowMs: 120_000,
    intervalMs: 15_000,
    events: events as unknown as Window,
  });
  const stop = monitor.start(onReconnected);
  flushSync();
  const goOffline = (): void => {
    sources.down = true;
    flushSync();
  };
  return { sources, events, probe, clearSources, onReconnected, monitor, stop, goOffline };
}

describe('createConnectionMonitor', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('never probes while online', async () => {
    const { probe, stop } = setup();

    await vi.advanceTimersByTimeAsync(60_000);

    expect(probe).not.toHaveBeenCalled();
    stop();
  });

  it('probes 5 s after going offline and flips online on the first answer', async () => {
    const { probe, clearSources, onReconnected, monitor, goOffline, stop } = setup();
    goOffline();
    expect(monitor.offline).toBe(true);

    await vi.advanceTimersByTimeAsync(4_999);
    expect(probe).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);

    expect(probe).toHaveBeenCalledTimes(1);
    expect(clearSources).toHaveBeenCalledTimes(1);
    expect(onReconnected).toHaveBeenCalledTimes(1);
    expect(monitor.offline).toBe(false);
    stop();
  });

  it('probes every 5 s for the first 2 minutes offline, then backs off to 15 s', async () => {
    const { probe, monitor, goOffline, stop } = setup(false);
    goOffline();

    await vi.advanceTimersByTimeAsync(120_000);
    expect(probe).toHaveBeenCalledTimes(24);

    await vi.advanceTimersByTimeAsync(14_999);
    expect(probe).toHaveBeenCalledTimes(24);
    await vi.advanceTimersByTimeAsync(1);
    expect(probe).toHaveBeenCalledTimes(25);
    await vi.advanceTimersByTimeAsync(15_000);
    expect(probe).toHaveBeenCalledTimes(26);
    expect(monitor.offline).toBe(true);
    stop();
  });

  it('a new offline spell starts again with the fast probe', async () => {
    const { probe, sources, goOffline, stop } = setup(false);
    goOffline();
    await vi.advanceTimersByTimeAsync(180_000);
    sources.down = false;
    flushSync();
    probe.mockClear();

    goOffline();
    await vi.advanceTimersByTimeAsync(5_000);
    expect(probe).toHaveBeenCalledTimes(1);
    stop();
  });

  it('keeps probing while the backend stays unreachable, and stops once back online', async () => {
    const { probe, sources, onReconnected, monitor, goOffline, stop } = setup(false);
    goOffline();

    await vi.advanceTimersByTimeAsync(15_000);
    expect(probe).toHaveBeenCalledTimes(3);
    expect(onReconnected).not.toHaveBeenCalled();
    expect(monitor.offline).toBe(true);

    sources.down = false;
    flushSync();
    await vi.advanceTimersByTimeAsync(60_000);
    expect(probe).toHaveBeenCalledTimes(3);
    stop();
  });

  it('a rejected probe counts as still offline', async () => {
    const { probe, monitor, goOffline, stop } = setup();
    probe.mockRejectedValue(new TypeError('Failed to fetch'));
    goOffline();

    await vi.advanceTimersByTimeAsync(5_000);

    expect(monitor.offline).toBe(true);
    stop();
  });

  it('the window online event probes at once while offline', async () => {
    const { probe, events, onReconnected, goOffline, stop } = setup();
    goOffline();

    events.dispatchEvent(new Event('online'));
    await vi.advanceTimersByTimeAsync(0);

    expect(probe).toHaveBeenCalledTimes(1);
    expect(onReconnected).toHaveBeenCalledTimes(1);
    stop();
  });

  it('the window online event does nothing while already online', async () => {
    const { probe, events, stop } = setup();

    events.dispatchEvent(new Event('online'));
    await vi.advanceTimersByTimeAsync(0);

    expect(probe).not.toHaveBeenCalled();
    stop();
  });

  it('the window offline event flips offline and arms the probe', async () => {
    const { probe, events, monitor, onReconnected, stop } = setup();

    events.dispatchEvent(new Event('offline'));
    flushSync();
    expect(monitor.offline).toBe(true);

    await vi.advanceTimersByTimeAsync(15_000);
    expect(probe).toHaveBeenCalledTimes(1);
    expect(monitor.offline).toBe(false);
    expect(onReconnected).toHaveBeenCalledTimes(1);
    stop();
  });

  it('a lookup that could not reach its service flips offline and arms the probe', async () => {
    const { probe, monitor, stop } = setup();

    monitor.reportUnreachable();
    flushSync();
    expect(monitor.offline).toBe(true);

    await vi.advanceTimersByTimeAsync(15_000);
    expect(probe).toHaveBeenCalledTimes(1);
    expect(monitor.offline).toBe(false);
    stop();
  });

  it('stop clears the probe timer and the window listeners', async () => {
    const { probe, events, goOffline, stop } = setup();
    goOffline();

    stop();
    events.dispatchEvent(new Event('online'));
    await vi.advanceTimersByTimeAsync(60_000);

    expect(probe).not.toHaveBeenCalled();
    expect(vi.getTimerCount()).toBe(0);
  });
});
