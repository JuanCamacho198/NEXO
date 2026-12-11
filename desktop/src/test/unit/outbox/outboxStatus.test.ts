import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createOutboxStatus } from '$lib/shared/outbox/outboxStatus.svelte';

describe('createOutboxStatus', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('reads the active account pending count on refresh', async () => {
    const countPending = vi.fn().mockResolvedValue(3);
    const status = createOutboxStatus({ countPending, currentUserId: () => 'user-a' });

    await status.refresh();

    expect(countPending).toHaveBeenCalledWith('user-a');
    expect(status.pending).toBe(3);
  });

  it('reports zero without querying when no account is active', async () => {
    const countPending = vi.fn().mockResolvedValue(5);
    const status = createOutboxStatus({ countPending, currentUserId: () => null });

    await status.refresh();

    expect(countPending).not.toHaveBeenCalled();
    expect(status.pending).toBe(0);
  });

  it('coalesces a burst of change events into one count query', async () => {
    const countPending = vi.fn().mockResolvedValue(2);
    const status = createOutboxStatus({
      countPending,
      currentUserId: () => 'user-a',
      debounceMs: 300,
    });

    for (let i = 0; i < 10; i++) status.scheduleRefresh();
    expect(countPending).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(300);

    expect(countPending).toHaveBeenCalledTimes(1);
    expect(status.pending).toBe(2);
  });

  it('never polls on its own', async () => {
    const countPending = vi.fn().mockResolvedValue(1);
    createOutboxStatus({ countPending, currentUserId: () => 'user-a' });

    await vi.advanceTimersByTimeAsync(120_000);

    expect(countPending).not.toHaveBeenCalled();
  });

  it('keeps the last count when the query fails', async () => {
    const countPending = vi.fn().mockResolvedValueOnce(4).mockRejectedValueOnce(new Error('ipc'));
    const status = createOutboxStatus({ countPending, currentUserId: () => 'user-a' });

    await status.refresh();
    await status.refresh();

    expect(status.pending).toBe(4);
  });

  it('tracks network reachability and clears it once nothing is left to send', async () => {
    const countPending = vi.fn().mockResolvedValueOnce(2).mockResolvedValueOnce(0);
    const status = createOutboxStatus({ countPending, currentUserId: () => 'user-a' });

    status.reportReachable(false);
    await status.refresh();
    expect(status.networkDown).toBe(true);

    await status.refresh();
    expect(status.networkDown).toBe(false);

    status.reportReachable(false);
    status.reportReachable(true);
    expect(status.networkDown).toBe(false);
  });

  it('exposes the flushing flag', () => {
    const status = createOutboxStatus({
      countPending: vi.fn().mockResolvedValue(0),
      currentUserId: () => 'user-a',
    });

    status.setFlushing(true);
    expect(status.flushing).toBe(true);
    status.setFlushing(false);
    expect(status.flushing).toBe(false);
  });
});
