import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { startCatchUpTriggers } from '$lib/shared/sync/catchUpTriggers';

function setup(opts: { canRun?: () => boolean } = {}) {
  const win = new EventTarget();
  const doc = Object.assign(new EventTarget(), { visibilityState: 'visible' });
  let release: () => void = () => {};
  const run = vi.fn(
    () =>
      new Promise<void>((r) => {
        release = r;
      }),
  );
  const stop = startCatchUpTriggers({
    run,
    canRun: opts.canRun ?? (() => true),
    win,
    doc,
    intervalMs: 60_000,
    minGapMs: 5_000,
  });
  return { win, doc, run, stop, release: () => release() };
}

describe('startCatchUpTriggers', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(1_000_000);
  });
  afterEach(() => vi.useRealTimers());

  it('runs on focus, online and becoming visible', async () => {
    const t = setup();
    t.win.dispatchEvent(new Event('focus'));
    expect(t.run).toHaveBeenCalledTimes(1);
    t.release();
    await vi.advanceTimersByTimeAsync(6_000);
    t.win.dispatchEvent(new Event('online'));
    expect(t.run).toHaveBeenCalledTimes(2);
    t.release();
    await vi.advanceTimersByTimeAsync(6_000);
    t.doc.dispatchEvent(new Event('visibilitychange'));
    expect(t.run).toHaveBeenCalledTimes(3);
    t.stop();
  });

  it('never overlaps runs and respects the minimum gap', async () => {
    const t = setup();
    t.win.dispatchEvent(new Event('focus'));
    await vi.advanceTimersByTimeAsync(10_000);
    t.win.dispatchEvent(new Event('focus'));
    expect(t.run).toHaveBeenCalledTimes(1);
    t.release();
    await vi.advanceTimersByTimeAsync(1_000);
    t.win.dispatchEvent(new Event('focus'));
    expect(t.run).toHaveBeenCalledTimes(2);
    t.release();
    await vi.advanceTimersByTimeAsync(1_000);
    t.win.dispatchEvent(new Event('focus'));
    expect(t.run).toHaveBeenCalledTimes(2);
    t.stop();
  });

  it('polls every 60 s only while visible and stops cleanly', async () => {
    const t = setup();
    await vi.advanceTimersByTimeAsync(60_000);
    expect(t.run).toHaveBeenCalledTimes(1);
    t.release();
    t.doc.visibilityState = 'hidden';
    await vi.advanceTimersByTimeAsync(120_000);
    expect(t.run).toHaveBeenCalledTimes(1);
    t.doc.visibilityState = 'visible';
    t.stop();
    await vi.advanceTimersByTimeAsync(120_000);
    t.win.dispatchEvent(new Event('focus'));
    expect(t.run).toHaveBeenCalledTimes(1);
  });

  it('skips when the gate is closed', () => {
    const t = setup({ canRun: () => false });
    t.win.dispatchEvent(new Event('focus'));
    expect(t.run).not.toHaveBeenCalled();
    t.stop();
  });
});
