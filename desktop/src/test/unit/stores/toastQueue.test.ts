/**
 * Unit tests for the toastQueue store — T-08 (Batch 3 / PR 3).
 *
 * Covers `pushToast` (append with unique ids) and `dismiss` (remove by id,
 * no-op for unknown ids).
 */
import { describe, it, expect, beforeEach } from 'vitest';
import {
  toastQueue,
  pushToast,
  dismiss,
  clearToasts,
  TOAST_DEDUP_WINDOW_MS,
} from '$lib/shared/stores/ToastQueue.svelte';

describe('toastQueue', () => {
  beforeEach(() => {
    clearToasts();
  });

  it('pushToast appends a toast with type and message', () => {
    pushToast('success', 'Cache cleared');

    expect(toastQueue.items).toEqual([
      { id: expect.any(Number), type: 'success', message: 'Cache cleared' },
    ]);
  });

  it('assigns a unique id to each toast', () => {
    pushToast('info', 'one');
    pushToast('error', 'two');

    const ids = toastQueue.items.map((t) => t.id);
    expect(new Set(ids).size).toBe(2);
  });

  it('dismiss removes the toast by id', () => {
    pushToast('success', 'one');
    pushToast('info', 'two');
    const [first] = toastQueue.items;

    dismiss(first.id);

    expect(toastQueue.items).toEqual([{ id: expect.any(Number), type: 'info', message: 'two' }]);
  });

  it('dismiss is a no-op for an unknown id', () => {
    pushToast('success', 'one');

    dismiss(9999);

    expect(toastQueue.items).toHaveLength(1);
  });

  it('deduplicates identical toasts within the 30s window and allows them again after expiry', () => {
    const t0 = 1_700_000_000_000;
    pushToast('error', 'Sync failed', undefined, t0);
    pushToast('error', 'Sync failed', undefined, t0 + 5_000);
    expect(toastQueue.items).toHaveLength(1);

    // Dismissing with cooldown (as ToastHost does) still suppresses repeats within 30s.
    dismiss(toastQueue.items[0]!.id, { preserveCooldown: true });
    pushToast('error', 'Sync failed', undefined, t0 + 10_000);
    expect(toastQueue.items).toHaveLength(0);

    // Past the 30s dedup window, the same message can appear again.
    pushToast('error', 'Sync failed', undefined, t0 + 10_000 + TOAST_DEDUP_WINDOW_MS);
    expect(toastQueue.items).toHaveLength(1);
  });

  it('drops benign browser warnings and raw JS runtime errors from error toasts', () => {
    pushToast('error', 'ResizeObserver loop completed with undelivered notifications.');
    pushToast('error', 'ResizeObserver loop limit exceeded');
    pushToast('error', 'AbortError: The user aborted a request.');
    pushToast('error', "TypeError: Cannot read properties of undefined (reading 'id')");
    pushToast('error', 'Unhandled Promise rejection');
    expect(toastQueue.items).toHaveLength(0);

    pushToast('error', 'No se pudo descargar el libro.');
    expect(toastQueue.items).toHaveLength(1);
  });
});
