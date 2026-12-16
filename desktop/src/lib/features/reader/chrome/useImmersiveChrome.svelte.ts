import { readerState } from '$lib/shared/stores/ReaderDomainState.svelte';
import { getCurrentWebviewWindow } from '@tauri-apps/api/webviewWindow';
import { hasEditableContext } from '$lib/features/reader/viewer-epub/keyboardNav';
import { logger } from '$lib/shared/logger/Logger';
import {
  defaultSettleWindow,
  enterWindowFullscreenSafe,
  exitWindowFullscreenSafe,
  type FullscreenAppWindow,
} from '$lib/shared/shortcuts/fullscreen';

// Symmetric edge bands: the top band clears the titlebar / traffic-light region
// and the bottom band clears the revealed bar. Both are 72 so the same distance
// from either edge feels the same and there is no second magic number.
export const TOP_BAND = 72;
export const BOTTOM_BAND = 72;
export const BAR_HIDE_MS = 700;
export const ENTER_PEEK_MS = 1200;
export const CURSOR_HIDE_MS = 1500;

export type ImmersiveChromeDeps = {
  getPanelOpen: () => boolean;
  appWindow?: FullscreenAppWindow;
  settleWindow?: () => Promise<void>;
};

export function createImmersiveChrome(deps: ImmersiveChromeDeps): {
  isFullscreen: boolean;
  readonly topBarVisible: boolean;
  readonly bottomBarVisible: boolean;
  readonly chromeVisible: boolean;
  readonly headerVisible: boolean;
  readonly edgeNavVisible: boolean;
  readonly hoverTop: boolean;
  readonly hoverBottom: boolean;
  readonly cursorHidden: boolean;
  readonly mouseX: number;
  readonly mouseY: number;
  readonly _idleTimer: ReturnType<typeof setTimeout> | null;
  readonly _barHideTimer: ReturnType<typeof setTimeout> | null;
  readonly _cursorTimer: ReturnType<typeof setTimeout> | null;
  readonly _pendingFrame: number | null;
  resetIdleTimer(): void;
  updateEdgeNav(x: number): void;
  handleWorkspaceMouseMove(e: MouseEvent): void;
  handleForwardedMouse(x: number, y: number): void;
  handleWorkspaceMouseLeave(): void;
  handleGlobalKeydown(e: KeyboardEvent): void;
  toggleFullscreen(): void;
  exitFullscreen(): void;
  toggleWindowFullscreen(): Promise<void>;
  cleanup(): void;
} {
  const appWindow =
    deps.appWindow ?? (getCurrentWebviewWindow() as unknown as ImmersiveChromeDeps['appWindow']);
  const settleWindow = deps.settleWindow ?? defaultSettleWindow;

  let isFullscreen = $state(false);
  // Independent visibility per bar: hovering the top edge reveals only the top
  // bar, hovering the bottom edge reveals only the bottom bar, and panels or
  // entering fullscreen briefly reveal both.
  let topBarVisible = $state(true);
  let bottomBarVisible = $state(true);
  const chromeVisible = $derived(topBarVisible || bottomBarVisible);
  let edgeNavVisible = $state(false);
  let barHideTimer: ReturnType<typeof setTimeout> | null = null;
  let barHideMode: 'none' | 'peek' | 'leave' = 'none';
  let cursorTimer: ReturnType<typeof setTimeout> | null = null;
  let pendingFrame: number | null = null;
  let pointerSeen = $state(false);
  let mouseX = $state(0);
  let mouseY = $state(0);
  const hoverTop = $derived(pointerSeen && mouseY < TOP_BAND);
  const hoverBottom = $derived(pointerSeen && mouseY > window.innerHeight - BOTTOM_BAND);
  // U3 trick: cursor is visible on every move, hidden only by its own idle
  // clock so moving in the center keeps the pointer visible while letting the
  // bars disappear on their faster 700ms countdown.
  let cursorHidden = $state(false);

  function isNearEdge(x: number): boolean {
    const w = typeof window !== 'undefined' ? window.innerWidth : 9999;
    return x < 120 || x > w - 120;
  }

  function clearBarHideTimer(): void {
    if (barHideTimer) clearTimeout(barHideTimer);
    barHideTimer = null;
    barHideMode = 'none';
  }

  function clearCursorTimer(): void {
    if (cursorTimer) clearTimeout(cursorTimer);
    cursorTimer = null;
  }

  function armBarHideTimer(delay: number, mode: 'peek' | 'leave'): void {
    clearBarHideTimer();
    barHideMode = mode;
    barHideTimer = setTimeout(() => {
      barHideTimer = null;
      barHideMode = 'none';
      if (!isFullscreen || deps.getPanelOpen()) return;
      if (!hoverTop) topBarVisible = false;
      if (!hoverBottom) bottomBarVisible = false;
      if (!pointerSeen || !isNearEdge(mouseX)) edgeNavVisible = false;
    }, delay);
  }

  function armCursorTimer(): void {
    clearCursorTimer();
    cursorHidden = false;
    if (!isFullscreen || hoverTop || hoverBottom || deps.getPanelOpen()) return;
    cursorTimer = setTimeout(() => {
      cursorTimer = null;
      if (isFullscreen && !hoverTop && !hoverBottom && !edgeNavVisible && !deps.getPanelOpen()) {
        cursorHidden = true;
      }
    }, CURSOR_HIDE_MS);
  }

  function syncBarHideTimer(fromCenterMove = false): void {
    if (!isFullscreen || deps.getPanelOpen()) {
      clearBarHideTimer();
      topBarVisible = true;
      bottomBarVisible = true;
      return;
    }
    const hasUnhoveredVisibleBar =
      (topBarVisible && !hoverTop) || (bottomBarVisible && !hoverBottom);
    if (!hasUnhoveredVisibleBar) {
      clearBarHideTimer();
      return;
    }
    if (barHideTimer === null) {
      armBarHideTimer(BAR_HIDE_MS, 'leave');
      return;
    }
    // Moving into the center reading area shortens the 1200ms enter-peek to
    // the 700ms leave hide, but once in 'leave' mode further mouse moves in
    // the center MUST NOT reset or extend the countdown.
    if (fromCenterMove && barHideMode === 'peek') {
      armBarHideTimer(BAR_HIDE_MS, 'leave');
    }
  }

  function resetIdleTimer(): void {
    if (!isFullscreen || deps.getPanelOpen()) {
      clearBarHideTimer();
      clearCursorTimer();
      cursorHidden = false;
      topBarVisible = true;
      bottomBarVisible = true;
      return;
    }
    if (hoverTop) topBarVisible = true;
    if (hoverBottom) bottomBarVisible = true;
    syncBarHideTimer(false);
    armCursorTimer();
  }

  function updateEdgeNav(x: number): void {
    if (!isFullscreen) {
      edgeNavVisible = false;
      return;
    }
    edgeNavVisible = isNearEdge(x);
  }

  function queueMove(x: number, y: number): void {
    if (pendingFrame !== null) return;
    pendingFrame = requestAnimationFrame(() => {
      pendingFrame = null;
      pointerSeen = true;
      mouseX = x;
      mouseY = y;
      updateEdgeNav(x);
      if (isFullscreen) {
        const inTop = y < TOP_BAND;
        const inBottom = y > window.innerHeight - BOTTOM_BAND;
        if (inTop) topBarVisible = true;
        if (inBottom) bottomBarVisible = true;
        syncBarHideTimer(!inTop && !inBottom);
        armCursorTimer();
      } else {
        resetIdleTimer();
      }
    });
  }

  function handleWorkspaceMouseMove(e: MouseEvent): void {
    queueMove(e.clientX, e.clientY);
  }

  function handleForwardedMouse(x: number, y: number): void {
    queueMove(x, y);
  }

  function handleWorkspaceMouseLeave(): void {
    if (pendingFrame !== null) {
      cancelAnimationFrame(pendingFrame);
      pendingFrame = null;
    }
    edgeNavVisible = false;
    pointerSeen = false;
    if (isFullscreen && !deps.getPanelOpen()) {
      syncBarHideTimer(false);
    }
  }

  // "Full screen" means the screen, not the window: entering also takes the
  // window fullscreen, over the taskbar. Leaving gives back only what entering
  // took, so a window that was already fullscreen (F11) stays that way. The
  // calls are queued because a quick in-and-out must land in order.
  let windowQueue: Promise<void> = Promise.resolve();
  let ownsWindowFullscreen = false;
  let wasMaximizedBeforeFullscreen = false;

  function syncWindowFullscreen(enter: boolean): void {
    windowQueue = windowQueue.then(async () => {
      try {
        if (enter) {
          if (ownsWindowFullscreen || (await appWindow!.isFullscreen())) return;
          wasMaximizedBeforeFullscreen = await enterWindowFullscreenSafe(appWindow!, settleWindow);
          ownsWindowFullscreen = true;
        } else if (ownsWindowFullscreen) {
          ownsWindowFullscreen = false;
          const restoreMaximized = wasMaximizedBeforeFullscreen;
          wasMaximizedBeforeFullscreen = false;
          await exitWindowFullscreenSafe(appWindow!, restoreMaximized, settleWindow);
        }
      } catch {
        logger.warn('Tauri window fullscreen API not available', {}, 'reader');
      }
    });
  }

  function toggleFullscreen(): void {
    const next = !isFullscreen;
    isFullscreen = next;
    readerState.isFullscreen = next;
    cursorHidden = false;
    syncWindowFullscreen(next);
    if (next) {
      // U6 discoverability: open both bars briefly (1200ms) on fullscreen
      // entry, then hide them smoothly unless hovered or a panel is open.
      topBarVisible = true;
      bottomBarVisible = true;
      edgeNavVisible = true;
      if (deps.getPanelOpen()) {
        clearBarHideTimer();
        clearCursorTimer();
      } else {
        armBarHideTimer(ENTER_PEEK_MS, 'peek');
        armCursorTimer();
      }
    } else {
      topBarVisible = true;
      bottomBarVisible = true;
      edgeNavVisible = false;
      clearBarHideTimer();
      clearCursorTimer();
    }
  }

  /** Leaving the reader must never strand the app in fullscreen. */
  function exitFullscreen(): void {
    if (isFullscreen) toggleFullscreen();
  }

  let wasMaximizedBeforeWindowFullscreen = false;

  async function toggleWindowFullscreen(): Promise<void> {
    try {
      const cur = await appWindow!.isFullscreen();
      if (!cur) {
        wasMaximizedBeforeWindowFullscreen = await enterWindowFullscreenSafe(
          appWindow!,
          settleWindow,
        );
      } else {
        const restoreMaximized = wasMaximizedBeforeWindowFullscreen;
        wasMaximizedBeforeWindowFullscreen = false;
        await exitWindowFullscreenSafe(appWindow!, restoreMaximized, settleWindow);
      }
    } catch {
      logger.warn('Tauri window fullscreen API not available', {}, 'reader');
    }
  }

  function handleGlobalKeydown(e: KeyboardEvent): void {
    if (e.key === 'Escape' && isFullscreen) {
      if (!deps.getPanelOpen()) {
        e.preventDefault();
        toggleFullscreen();
        return;
      }
    }
    if (
      e.key.toLowerCase() === 'f' &&
      (e.ctrlKey || e.metaKey) &&
      e.shiftKey &&
      !hasEditableContext(e.target as Element | null)
    ) {
      e.preventDefault();
      void toggleWindowFullscreen();
      return;
    }
    if (e.key.toLowerCase() === 'f' && !hasEditableContext(e.target as Element | null)) {
      if (e.ctrlKey || e.metaKey || e.altKey || e.shiftKey) return;
      e.preventDefault();
      toggleFullscreen();
    }
  }

  function cleanup(): void {
    clearBarHideTimer();
    clearCursorTimer();
    if (pendingFrame !== null) {
      cancelAnimationFrame(pendingFrame);
      pendingFrame = null;
    }
  }

  return {
    get isFullscreen() {
      return isFullscreen;
    },
    set isFullscreen(v: boolean) {
      isFullscreen = v;
    },
    get topBarVisible() {
      return topBarVisible;
    },
    get bottomBarVisible() {
      return bottomBarVisible;
    },
    get chromeVisible() {
      return chromeVisible;
    },
    get headerVisible() {
      return topBarVisible;
    },
    get edgeNavVisible() {
      return edgeNavVisible;
    },
    get hoverTop() {
      return hoverTop;
    },
    get hoverBottom() {
      return hoverBottom;
    },
    get cursorHidden() {
      return cursorHidden;
    },
    get mouseX() {
      return mouseX;
    },
    get mouseY() {
      return mouseY;
    },
    get _idleTimer() {
      return barHideTimer ?? cursorTimer;
    },
    get _barHideTimer() {
      return barHideTimer;
    },
    get _cursorTimer() {
      return cursorTimer;
    },
    get _pendingFrame() {
      return pendingFrame;
    },
    resetIdleTimer,
    updateEdgeNav,
    handleWorkspaceMouseMove,
    handleForwardedMouse,
    handleWorkspaceMouseLeave,
    handleGlobalKeydown,
    toggleFullscreen,
    exitFullscreen,
    toggleWindowFullscreen,
    cleanup,
  };
}

export type ImmersiveChromeState = ReturnType<typeof createImmersiveChrome>;
