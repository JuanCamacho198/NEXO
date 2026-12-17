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
