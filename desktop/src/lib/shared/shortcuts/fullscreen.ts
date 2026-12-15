import { getCurrentWebviewWindow } from '@tauri-apps/api/webviewWindow';

export interface FullscreenAppWindow {
  isFullscreen: () => Promise<boolean>;
  setFullscreen: (v: boolean) => Promise<void>;
  isMaximized?: () => Promise<boolean>;
  unmaximize?: () => Promise<void>;
  maximize?: () => Promise<void>;
}

/**
 * Short settle delay between `unmaximize()` -> `setFullscreen(true)` and
 * `setFullscreen(false)` -> `maximize()`. On Windows frameless Tauri v2 windows
 * (`decorations: false`), entering fullscreen while `WS_MAXIMIZE` is set leaves
 * WebView2 clamped to the maximized work-area height, producing a ~48px black
 * taskbar strip at the bottom. Unmaximizing and letting Windows settle clears
 * `WS_MAXIMIZE` cleanly before the fullscreen transition.
 */
export const FULLSCREEN_SETTLE_MS = 40;

export function defaultSettleWindow(): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, FULLSCREEN_SETTLE_MS));
}

/**
 * Enter OS fullscreen safely on Windows frameless windows.
 * Returns `true` if the window was maximized and unmaximized before entering
 * fullscreen so the caller can restore maximize on exit.
 */
export async function enterWindowFullscreenSafe(
  appWindow: FullscreenAppWindow,
  settle: () => Promise<void> = defaultSettleWindow,
): Promise<boolean> {
  const wasMaximized = (await appWindow.isMaximized?.()) ?? false;
  if (wasMaximized && appWindow.unmaximize) {
    await appWindow.unmaximize();
    await settle();
  }
  await appWindow.setFullscreen(true);
  return wasMaximized && Boolean(appWindow.unmaximize);
}

/**
 * Exit OS fullscreen and optionally restore a previously maximized window.
 */
export async function exitWindowFullscreenSafe(
  appWindow: FullscreenAppWindow,
  restoreMaximized: boolean,
  settle: () => Promise<void> = defaultSettleWindow,
): Promise<void> {
  await appWindow.setFullscreen(false);
  if (restoreMaximized && appWindow.maximize) {
    await settle();
    await appWindow.maximize();
  }
}

let wasMaximizedBeforeAppFullscreen = false;

/**
 * Toggle the real OS/window fullscreen through the Tauri webview API — the same
 * mechanism the reader used for Ctrl+Shift+F. Outside Tauri (or on an engine
 * without the API) this is a no-op: the app has no other fullscreen channel, so
 * we do not fake one.
 */
export async function toggleAppFullscreen(
  appWindowOverride?: FullscreenAppWindow,
  settle: () => Promise<void> = defaultSettleWindow,
): Promise<void> {
  try {
    const appWindow =
      appWindowOverride ?? (getCurrentWebviewWindow() as unknown as FullscreenAppWindow);
    const current = await appWindow.isFullscreen();
    if (!current) {
      wasMaximizedBeforeAppFullscreen = await enterWindowFullscreenSafe(appWindow, settle);
    } else {
      const restoreMaximized = wasMaximizedBeforeAppFullscreen;
      wasMaximizedBeforeAppFullscreen = false;
      await exitWindowFullscreenSafe(appWindow, restoreMaximized, settle);
    }
  } catch {
    // Not running inside Tauri, or the webview does not expose fullscreen.
  }
}
