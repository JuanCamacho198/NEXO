/**
 * Global toast queue (REQ-04/05/06) — Svelte 5 runes store.
 *
 * Module-level `$state` queue so any module (SettingsPanel, AppState) can push
 * toasts that survive navigation: ToastHost renders the queue from AppModals,
 * which lives outside AppRouter (it stays mounted across route changes,
 * including the welcome branch).
 */
import type { NotificationTarget } from '$lib/shared/types/notification';
import { isBenignBrowserError, isRawTechnicalErrorText } from '$lib/shared/utils/errorHygiene';

export type ToastType = 'success' | 'info' | 'error';

/**
 * The button a toast carries: either a notification deep link (NOTIF-04) or a
 * plain callback (e.g. "Undo").
 */
export type ToastAction =
  | { label: string; notificationId: string; target?: NotificationTarget; run?: never }
  | { label: string; run: () => void; notificationId?: never; target?: never };

export interface ToastItem {
  id: number;
  type: ToastType;
  message: string;
  action?: ToastAction;
}

/** Identical toasts within this window update their timestamp instead of stacking. */
export const TOAST_DEDUP_WINDOW_MS = 30_000;

// ─── Reactive State ───────────────────────────────────────────────────

let queue: ToastItem[] = $state([]);
let nextId = 1;
const recentToasts = new Map<string, { id: number; timestamp: number }>();

function toastKey(type: ToastType, message: string): string {
  return `${type}::${message.trim()}`;
}

function pruneRecentToasts(now: number): void {
  for (const [key, entry] of recentToasts) {
    if (now - entry.timestamp >= TOAST_DEDUP_WINDOW_MS) {
      recentToasts.delete(key);
    }
  }
}

// ─── Public API ───────────────────────────────────────────────────────

export function pushToast(
  type: ToastType,
  message: string,
  action?: ToastAction,
  now: number = Date.now(),
): void {
  const trimmed = message.trim();
  if (trimmed === '') return;
  if (isBenignBrowserError(trimmed) || (type === 'error' && isRawTechnicalErrorText(trimmed))) {
    return;
  }

  pruneRecentToasts(now);
  const key = toastKey(type, trimmed);
  const recent = recentToasts.get(key);
  if (recent && now - recent.timestamp < TOAST_DEDUP_WINDOW_MS) {
    recent.timestamp = now;
    const existing = queue.find((item) => item.id === recent.id);
    if (existing && action) {
      existing.action = action;
    }
    return;
  }

  const id = nextId++;
  recentToasts.set(key, { id, timestamp: now });
  queue.push(action ? { id, type, message, action } : { id, type, message });
}

export function dismiss(id: number, options: { preserveCooldown?: boolean } = {}): void {
  const index = queue.findIndex((item) => item.id === id);
  if (index >= 0) {
    const [removed] = queue.splice(index, 1);
    if (removed && !options.preserveCooldown) {
      const key = toastKey(removed.type, removed.message);
      if (recentToasts.get(key)?.id === id) {
        recentToasts.delete(key);
      }
    }
  }
}

export function clearToasts(): void {
  queue.splice(0, queue.length);
  recentToasts.clear();
}

export const toastQueue = {
  get items(): ToastItem[] {
    return queue;
  },
};
