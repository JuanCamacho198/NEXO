const LAUNCH_KEY = 'nexo.deepLink.launchHandled';

/**
 * The link the app was started with, the first time it is asked for in this
 * window session. Session storage survives a webview reload but not a new
 * launch, so a reload never reopens the dialog and the next launch still can.
 */
export function takeLaunchUrls(
  urls: readonly string[] | null,
  storage: Pick<Storage, 'getItem' | 'setItem'> | undefined,
): string[] {
  if (!urls || urls.length === 0) return [];
  const key = urls.join('\n');
  try {
    if (storage?.getItem(LAUNCH_KEY) === key) return [];
    storage?.setItem(LAUNCH_KEY, key);
  } catch {
    // Storage unavailable: deliver anyway, a reload may show the dialog again.
  }
  return [...urls];
}

/** How long after start a link event may still be the launch link's duplicate. */
const LAUNCH_ECHO_WINDOW_MS = 10_000;

export interface LaunchLinkGate {
  fromLaunch(urls: readonly string[] | null): string[];
  fromOpenUrl(urls: readonly string[]): string[];
}

/**
 * At a cold start the launch link can arrive twice: read back from the plugin
 * and as an open-url event, in either order. Only that first pair is
 * deduplicated; any later event is a new click and always goes through, even
 * when it repeats the same link.
 */
export function createLaunchLinkGate(
  storage: Pick<Storage, 'getItem' | 'setItem'> | undefined,
  now: () => number = Date.now,
): LaunchLinkGate {
  const startedAt = now();
  let launchRead = false;
  let pendingTwin: string | null = null;
  const isTwin = (urls: readonly string[]): boolean => {
    const twin = pendingTwin !== null && pendingTwin === urls.join('\n');
    pendingTwin = null;
    return twin;
  };
  return {
    fromLaunch(urls) {
      launchRead = true;
      if (!urls || urls.length === 0) return [];
      if (isTwin(urls)) return [];
      pendingTwin = urls.join('\n');
      return takeLaunchUrls(urls, storage);
    },
    fromOpenUrl(urls) {
      if (urls.length === 0) return [];
      if (now() - startedAt > LAUNCH_ECHO_WINDOW_MS) {
        pendingTwin = null;
        return [...urls];
      }
      if (!launchRead) {
        pendingTwin = urls.join('\n');
        return takeLaunchUrls(urls, storage);
      }
      return isTwin(urls) ? [] : [...urls];
    },
  };
}
