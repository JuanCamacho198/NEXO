import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest';

vi.mock('$lib/shared/stores/ReaderDomainState.svelte', () => ({
  readerState: { isFullscreen: false, locatorJson: '' },
}));

vi.mock('@tauri-apps/api/webviewWindow', () => ({
  getCurrentWebviewWindow: () => ({
    isFullscreen: vi.fn().mockResolvedValue(false),
    setFullscreen: vi.fn().mockResolvedValue(undefined),
  }),
}));

vi.mock('$lib/features/reader/viewer-epub/keyboardNav', () => ({
  hasEditableContext: vi.fn().mockReturnValue(false),
}));

import {
  BOTTOM_BAND,
  createImmersiveChrome,
  TOP_BAND,
} from '$lib/features/reader/chrome/useImmersiveChrome.svelte';
import { FULLSCREEN_SETTLE_MS, toggleAppFullscreen } from '$lib/shared/shortcuts/fullscreen';
import { readerState } from '$lib/shared/stores/ReaderDomainState.svelte';

describe('useImmersiveChrome', () => {
  let rafSpy: ReturnType<typeof vi.spyOn>;
  let cancelSpy: ReturnType<typeof vi.spyOn>;

  beforeEach(() => {
    vi.useFakeTimers();
    rafSpy = vi
      .spyOn(window, 'requestAnimationFrame')
      .mockImplementation((cb: FrameRequestCallback) => {
        return setTimeout(() => cb(0), 16) as unknown as number;
      });
    cancelSpy = vi.spyOn(window, 'cancelAnimationFrame').mockImplementation((id: number) => {
      clearTimeout(id as unknown as NodeJS.Timeout);
    });
    // reset readerState
    (readerState as unknown as { isFullscreen: boolean }).isFullscreen = false;
    Object.defineProperty(window, 'innerWidth', { configurable: true, value: 1024 });
    // hoverBottom reads window.innerHeight, so pin it beside innerWidth.
    Object.defineProperty(window, 'innerHeight', { configurable: true, value: 768 });
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it('idle 2500 hides header when isFullscreen && !hoverTop && !panelOpen', () => {
    let panelOpen = false;
    const chrome = createImmersiveChrome({ getPanelOpen: () => panelOpen });
    expect(chrome.headerVisible).toBe(true);
    chrome.toggleFullscreen();
    expect(chrome.isFullscreen).toBe(true);
    expect((readerState as unknown as { isFullscreen: boolean }).isFullscreen).toBe(true);
    // mouseY default 0 => hoverTop true (y<72) => idle timer should keep header visible
    // move mouse to y=200 via rAF to make hoverTop false
    chrome.handleWorkspaceMouseMove({ clientX: 500, clientY: 200 } as MouseEvent);
    // rAF pending
    expect(chrome._pendingFrame).not.toBeNull();
    vi.advanceTimersByTime(16);
    expect(chrome._pendingFrame).toBeNull();
    // now hoverTop false, panelOpen false, isFullscreen true => idle timer armed
    expect(chrome._idleTimer).not.toBeNull();
    expect(chrome.headerVisible).toBe(true);
    vi.advanceTimersByTime(2500);
    expect(chrome.headerVisible).toBe(false);
    chrome.cleanup();
  });

  it('idle timer not armed when panelOpen true', () => {
    let panelOpen = true;
    const chrome = createImmersiveChrome({ getPanelOpen: () => panelOpen });
    chrome.toggleFullscreen();
    chrome.handleWorkspaceMouseMove({ clientX: 500, clientY: 200 } as MouseEvent);
    vi.advanceTimersByTime(16);
    expect(chrome.headerVisible).toBe(true);
    expect(chrome._idleTimer).toBeNull();
    vi.advanceTimersByTime(2500);
    expect(chrome.headerVisible).toBe(true);
    chrome.cleanup();
  });

  it('coalesces mousemove rAF pendingFrame', () => {
    const chrome = createImmersiveChrome({ getPanelOpen: () => false });
    chrome.toggleFullscreen();
    chrome.handleWorkspaceMouseMove({ clientX: 100, clientY: 10 } as MouseEvent);
    expect(rafSpy).toHaveBeenCalledTimes(1);
    // second call while pendingFrame not null should be ignored
    chrome.handleWorkspaceMouseMove({ clientX: 200, clientY: 200 } as MouseEvent);
    expect(rafSpy).toHaveBeenCalledTimes(1);
    vi.advanceTimersByTime(16);
    expect(chrome.mouseX).toBe(100);
    // after frame cleared, next move triggers new rAF
    chrome.handleWorkspaceMouseMove({ clientX: 300, clientY: 300 } as MouseEvent);
    expect(rafSpy).toHaveBeenCalledTimes(2);
    vi.advanceTimersByTime(16);
    expect(chrome.mouseX).toBe(300);
    chrome.cleanup();
  });

  it('edge 120px shows edgeNavVisible near edges, hides in center', () => {
    const chrome = createImmersiveChrome({ getPanelOpen: () => false });
    chrome.toggleFullscreen();
    // left edge
    chrome.handleWorkspaceMouseMove({ clientX: 10, clientY: 100 } as MouseEvent);
    vi.advanceTimersByTime(16);
    expect(chrome.edgeNavVisible).toBe(true);
    // 100px is inside the widened 120px zone (was center under 80px)
    chrome.handleWorkspaceMouseMove({ clientX: 100, clientY: 100 } as MouseEvent);
    vi.advanceTimersByTime(16);
    expect(chrome.edgeNavVisible).toBe(true);
    // center
    chrome.handleWorkspaceMouseMove({ clientX: 500, clientY: 100 } as MouseEvent);
    vi.advanceTimersByTime(16);
    expect(chrome.edgeNavVisible).toBe(false);
    // right edge
    chrome.handleWorkspaceMouseMove({ clientX: 1010, clientY: 100 } as MouseEvent);
    vi.advanceTimersByTime(16);
    expect(chrome.edgeNavVisible).toBe(true);
    // non-fullscreen always false
    chrome.toggleFullscreen();
    expect(chrome.edgeNavVisible).toBe(false);
    chrome.cleanup();
  });

  it('toggleFullscreen dual sync local + readerState and resets header', () => {
    const chrome = createImmersiveChrome({ getPanelOpen: () => false });
    expect(chrome.isFullscreen).toBe(false);
    chrome.toggleFullscreen();
    expect(chrome.isFullscreen).toBe(true);
    expect((readerState as unknown as { isFullscreen: boolean }).isFullscreen).toBe(true);
    // U6: entry always opens visible for discoverability, then idle fades
    expect(chrome.headerVisible).toBe(true);
    expect(chrome.edgeNavVisible).toBe(true);
    chrome.toggleFullscreen();
    expect(chrome.isFullscreen).toBe(false);
    expect((readerState as unknown as { isFullscreen: boolean }).isFullscreen).toBe(false);
    expect(chrome.headerVisible).toBe(true);
    expect(chrome.edgeNavVisible).toBe(false);
    chrome.cleanup();
  });

  it('cleanup clears idleTimer and pendingFrame', () => {
    const chrome = createImmersiveChrome({ getPanelOpen: () => false });
    chrome.toggleFullscreen();
    // pendingFrame path: cleanup before rAF flush
    chrome.handleWorkspaceMouseMove({ clientX: 10, clientY: 10 } as MouseEvent);
    expect(chrome._pendingFrame).not.toBeNull();
    chrome.cleanup();
    expect(chrome._pendingFrame).toBeNull();
    expect(cancelSpy).toHaveBeenCalled();
    // idleTimer path: after rAF, idle armed, then cleanup (fresh instance)
    const chrome2 = createImmersiveChrome({ getPanelOpen: () => false });
    chrome2.toggleFullscreen();
    expect(chrome2.isFullscreen).toBe(true);
    chrome2.handleWorkspaceMouseMove({ clientX: 500, clientY: 200 } as MouseEvent);
    vi.advanceTimersByTime(16);
    expect(chrome2._idleTimer).not.toBeNull();
    chrome2.cleanup();
    expect(chrome2._idleTimer).toBeNull();
    expect(chrome2._pendingFrame).toBeNull();
  });

  it('handleWorkspaceMouseLeave clears pendingFrame and hides edgeNav', () => {
    const chrome = createImmersiveChrome({ getPanelOpen: () => false });
    chrome.toggleFullscreen();
    chrome.handleWorkspaceMouseMove({ clientX: 10, clientY: 100 } as MouseEvent);
    expect(chrome._pendingFrame).not.toBeNull();
    chrome.handleWorkspaceMouseLeave();
    expect(chrome._pendingFrame).toBeNull();
    expect(chrome.edgeNavVisible).toBe(false);
    chrome.cleanup();
  });

  it('handleForwardedMouse drives the same clock as workspace mousemove (iframe fix)', () => {
    const chrome = createImmersiveChrome({ getPanelOpen: () => false });
    chrome.toggleFullscreen();
    chrome.handleForwardedMouse(10, 100);
    expect(chrome._pendingFrame).not.toBeNull();
    vi.advanceTimersByTime(16);
    expect(chrome.mouseX).toBe(10);
    expect(chrome.edgeNavVisible).toBe(true);
    chrome.handleForwardedMouse(500, 200);
    vi.advanceTimersByTime(16);
    expect(chrome.mouseX).toBe(500);
    expect(chrome.edgeNavVisible).toBe(false);
    chrome.cleanup();
  });

  it('top-strip coords rescue a hidden header (U2)', () => {
    const chrome = createImmersiveChrome({ getPanelOpen: () => false });
    chrome.toggleFullscreen();
    chrome.handleForwardedMouse(500, 200);
    vi.advanceTimersByTime(16);
    vi.advanceTimersByTime(2500);
    expect(chrome.headerVisible).toBe(false);
    chrome.handleForwardedMouse(500, 4);
    vi.advanceTimersByTime(16);
    expect(chrome.headerVisible).toBe(true);
    chrome.cleanup();
  });

  it('cursorHidden only at true rest, reshows on first move (U3)', () => {
    const chrome = createImmersiveChrome({ getPanelOpen: () => false });
    expect(chrome.cursorHidden).toBe(false);
    chrome.toggleFullscreen();
    chrome.handleForwardedMouse(500, 200);
    vi.advanceTimersByTime(16);
    vi.advanceTimersByTime(2500);
    expect(chrome.headerVisible).toBe(false);
    expect(chrome.cursorHidden).toBe(true);
    chrome.handleForwardedMouse(501, 200);
    vi.advanceTimersByTime(16);
    expect(chrome.cursorHidden).toBe(false);
    chrome.cleanup();
  });

  it('takes the window fullscreen on the way in and gives it back on the way out', async () => {
    const setFullscreen = vi.fn().mockResolvedValue(undefined);
    const chrome = createImmersiveChrome({
      getPanelOpen: () => false,
      appWindow: { isFullscreen: vi.fn().mockResolvedValue(false), setFullscreen },
    });
    chrome.toggleFullscreen();
    await vi.advanceTimersByTimeAsync(0);
    expect(setFullscreen).toHaveBeenLastCalledWith(true);
    chrome.toggleFullscreen();
    await vi.advanceTimersByTimeAsync(0);
    expect(setFullscreen).toHaveBeenLastCalledWith(false);
    chrome.cleanup();
  });

  it('leaves a window that was already fullscreen (F11) as it found it', async () => {
    const setFullscreen = vi.fn().mockResolvedValue(undefined);
    const chrome = createImmersiveChrome({
      getPanelOpen: () => false,
      appWindow: { isFullscreen: vi.fn().mockResolvedValue(true), setFullscreen },
    });
    chrome.toggleFullscreen();
    chrome.toggleFullscreen();
    await vi.advanceTimersByTimeAsync(0);
    expect(setFullscreen).not.toHaveBeenCalled();
    chrome.cleanup();
  });

  it('exitFullscreen releases everything, and is a no-op when windowed', async () => {
    const setFullscreen = vi.fn().mockResolvedValue(undefined);
    const chrome = createImmersiveChrome({
      getPanelOpen: () => false,
      appWindow: { isFullscreen: vi.fn().mockResolvedValue(false), setFullscreen },
    });
    chrome.exitFullscreen();
    await vi.advanceTimersByTimeAsync(0);
    expect(setFullscreen).not.toHaveBeenCalled();
    chrome.toggleFullscreen();
    chrome.exitFullscreen();
    await vi.advanceTimersByTimeAsync(0);
    expect(chrome.isFullscreen).toBe(false);
    expect((readerState as unknown as { isFullscreen: boolean }).isFullscreen).toBe(false);
    expect(setFullscreen).toHaveBeenLastCalledWith(false);
    chrome.cleanup();
  });

  it('one meaning per key: F immersive, Ctrl+Shift+F window, Esc exits (U5)', async () => {
    const setFullscreen = vi.fn().mockResolvedValue(undefined);
    const chrome = createImmersiveChrome({
      getPanelOpen: () => false,
      appWindow: {
        isFullscreen: vi.fn().mockResolvedValue(false),
        setFullscreen,
      },
    });
    chrome.handleGlobalKeydown({
      key: 'f',
      ctrlKey: false,
      metaKey: false,
      altKey: false,
      shiftKey: false,
      preventDefault: vi.fn(),
      target: document.body,
    } as unknown as KeyboardEvent);
    expect(chrome.isFullscreen).toBe(true);
    chrome.handleGlobalKeydown({
      key: 'Escape',
      preventDefault: vi.fn(),
      target: document.body,
    } as unknown as KeyboardEvent);
    expect(chrome.isFullscreen).toBe(false);
    chrome.handleGlobalKeydown({
      key: 'F',
      ctrlKey: true,
      metaKey: false,
      altKey: false,
      shiftKey: true,
      preventDefault: vi.fn(),
      target: document.body,
    } as unknown as KeyboardEvent);
    await vi.advanceTimersByTimeAsync(0);
    expect(setFullscreen).toHaveBeenCalledWith(true);
    chrome.cleanup();
  });

  it('bottom-band coords rescue a hidden chrome (twin of the top-strip test)', () => {
    const chrome = createImmersiveChrome({ getPanelOpen: () => false });
    chrome.toggleFullscreen();
    chrome.handleForwardedMouse(500, 200);
    vi.advanceTimersByTime(16);
    vi.advanceTimersByTime(2500);
    expect(chrome.chromeVisible).toBe(false);
    // Enter the bottom 72px band.
    chrome.handleForwardedMouse(500, window.innerHeight - BOTTOM_BAND + 1);
    vi.advanceTimersByTime(16);
    expect(chrome.chromeVisible).toBe(true);
    chrome.cleanup();
  });

  it('top and bottom band thresholds are symmetric', () => {
    expect(TOP_BAND).toBe(BOTTOM_BAND);
    const chrome = createImmersiveChrome({ getPanelOpen: () => false });
    chrome.toggleFullscreen();
    // Just inside the top band.
    chrome.handleForwardedMouse(500, TOP_BAND - 1);
    vi.advanceTimersByTime(16);
    expect(chrome.hoverTop).toBe(true);
    expect(chrome.hoverBottom).toBe(false);
    // Just inside the bottom band, mirrored distance from the bottom edge.
    chrome.handleForwardedMouse(500, window.innerHeight - (BOTTOM_BAND - 1));
    vi.advanceTimersByTime(16);
    expect(chrome.hoverBottom).toBe(true);
    expect(chrome.hoverTop).toBe(false);
    chrome.cleanup();
  });

  it('header and footer visibility stay equal at every step', () => {
    let panelOpen = false;
    const chrome = createImmersiveChrome({ getPanelOpen: () => panelOpen });
    chrome.toggleFullscreen();
    // On fullscreen entry both bars enter visible.
    expect(chrome.chromeVisible).toBe(chrome.headerVisible);
    expect(chrome.chromeVisible).toBe(true);
    // After idle both hide.
    chrome.handleForwardedMouse(500, 200);
    vi.advanceTimersByTime(16);
    vi.advanceTimersByTime(2500);
    expect(chrome.chromeVisible).toBe(chrome.headerVisible);
    expect(chrome.chromeVisible).toBe(false);
    // Top-band entry rescues both.
    chrome.handleForwardedMouse(500, 4);
    vi.advanceTimersByTime(16);
    expect(chrome.chromeVisible).toBe(chrome.headerVisible);
    expect(chrome.chromeVisible).toBe(true);
    // Idle again, then bottom-band entry rescues both.
    chrome.handleForwardedMouse(500, 200);
    vi.advanceTimersByTime(16);
    vi.advanceTimersByTime(2500);
    expect(chrome.chromeVisible).toBe(chrome.headerVisible);
    expect(chrome.chromeVisible).toBe(false);
    chrome.handleForwardedMouse(500, window.innerHeight - 4);
    vi.advanceTimersByTime(16);
    expect(chrome.chromeVisible).toBe(chrome.headerVisible);
    expect(chrome.chromeVisible).toBe(true);
    // Panel open forces both visible and keeps them equal.
    chrome.handleForwardedMouse(500, 200);
    vi.advanceTimersByTime(16);
    vi.advanceTimersByTime(2500);
    expect(chrome.chromeVisible).toBe(chrome.headerVisible);
    panelOpen = true;
    chrome.resetIdleTimer();
    expect(chrome.chromeVisible).toBe(chrome.headerVisible);
    expect(chrome.chromeVisible).toBe(true);
    chrome.cleanup();
  });

  it('headerVisible alias is not writable and footerVisible does not exist (ADR-002)', () => {
    const chrome = createImmersiveChrome({ getPanelOpen: () => false });
    // The alias must read the shared value and expose no setter: having no
    // setter is the type-level guarantee that the header and footer cannot be
    // written to diverge.
    expect(Object.getOwnPropertyDescriptor(chrome, 'headerVisible')?.set).toBeUndefined();
    expect(Object.getOwnPropertyDescriptor(chrome, 'chromeVisible')?.set).toBeUndefined();
    expect('footerVisible' in chrome).toBe(false);
    expect(chrome.headerVisible).toBe(chrome.chromeVisible);
    chrome.cleanup();
  });

  it('windowed mode never hides the chrome', () => {
    const chrome = createImmersiveChrome({ getPanelOpen: () => false });
    expect(chrome.isFullscreen).toBe(false);
    chrome.handleForwardedMouse(500, 200);
    vi.advanceTimersByTime(16);
    vi.advanceTimersByTime(2500);
    expect(chrome.chromeVisible).toBe(true);
    expect(chrome.headerVisible).toBe(true);
    chrome.cleanup();
  });

  it('unmaximizes before setFullscreen(true) and restores maximize after setFullscreen(false) when window was maximized', async () => {
    const calls: string[] = [];
    const isMaximized = vi.fn().mockResolvedValue(true);
    const unmaximize = vi.fn().mockImplementation(async () => {
      calls.push('unmaximize');
    });
    const maximize = vi.fn().mockImplementation(async () => {
      calls.push('maximize');
    });
    const setFullscreen = vi.fn().mockImplementation(async (v: boolean) => {
      calls.push(`setFullscreen(${v})`);
    });

    const chrome = createImmersiveChrome({
      getPanelOpen: () => false,
      appWindow: {
        isFullscreen: vi.fn().mockResolvedValue(false),
        setFullscreen,
        isMaximized,
        unmaximize,
        maximize,
      },
    });

    chrome.toggleFullscreen();
    await vi.advanceTimersByTimeAsync(FULLSCREEN_SETTLE_MS + 10);
    expect(calls).toEqual(['unmaximize', 'setFullscreen(true)']);

    chrome.toggleFullscreen();
    await vi.advanceTimersByTimeAsync(FULLSCREEN_SETTLE_MS + 10);
    expect(calls).toEqual([
      'unmaximize',
      'setFullscreen(true)',
      'setFullscreen(false)',
      'maximize',
    ]);
    chrome.cleanup();
  });

  it('does not call unmaximize or maximize when window is not maximized', async () => {
    const isMaximized = vi.fn().mockResolvedValue(false);
    const unmaximize = vi.fn().mockResolvedValue(undefined);
    const maximize = vi.fn().mockResolvedValue(undefined);
    const setFullscreen = vi.fn().mockResolvedValue(undefined);

    const chrome = createImmersiveChrome({
      getPanelOpen: () => false,
      appWindow: {
        isFullscreen: vi.fn().mockResolvedValue(false),
        setFullscreen,
        isMaximized,
        unmaximize,
        maximize,
      },
    });

    chrome.toggleFullscreen();
    await vi.advanceTimersByTimeAsync(0);
    expect(setFullscreen).toHaveBeenLastCalledWith(true);
    expect(unmaximize).not.toHaveBeenCalled();

    chrome.toggleFullscreen();
    await vi.advanceTimersByTimeAsync(0);
    expect(setFullscreen).toHaveBeenLastCalledWith(false);
    expect(maximize).not.toHaveBeenCalled();
    chrome.cleanup();
  });

  it('toggleWindowFullscreen and toggleAppFullscreen unmaximize before entering and restore maximize on exit', async () => {
    const calls: string[] = [];
    let fs = false;
    const mockWin = {
      isFullscreen: vi.fn().mockImplementation(async () => fs),
      setFullscreen: vi.fn().mockImplementation(async (v: boolean) => {
        fs = v;
        calls.push(`setFullscreen(${v})`);
      }),
      isMaximized: vi.fn().mockResolvedValue(true),
      unmaximize: vi.fn().mockImplementation(async () => {
        calls.push('unmaximize');
      }),
      maximize: vi.fn().mockImplementation(async () => {
        calls.push('maximize');
      }),
    };

    const settle = vi.fn().mockResolvedValue(undefined);
    const chrome = createImmersiveChrome({
      getPanelOpen: () => false,
      appWindow: mockWin,
      settleWindow: settle,
    });

    await chrome.toggleWindowFullscreen();
    await chrome.toggleWindowFullscreen();
    expect(calls).toEqual([
      'unmaximize',
      'setFullscreen(true)',
      'setFullscreen(false)',
      'maximize',
    ]);

    calls.length = 0;
    await toggleAppFullscreen(mockWin, settle);
    await toggleAppFullscreen(mockWin, settle);
    expect(calls).toEqual([
      'unmaximize',
      'setFullscreen(true)',
      'setFullscreen(false)',
      'maximize',
    ]);
    chrome.cleanup();
  });
});
