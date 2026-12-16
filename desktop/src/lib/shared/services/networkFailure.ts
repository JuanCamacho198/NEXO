/**
 * One answer to "did this fail because the device cannot reach the network?".
 *
 * Offline failures are the ordinary state of a laptop on a train, not a fault:
 * callers use this to stay quiet (no toast, no tray entry, no raw red banner)
 * and show the calm "offline" state instead. Anything not recognised here is a
 * real error and keeps its normal surfacing.
 */
const NETWORK_ERROR_CODES = new Set([
  'NETWORK_ERROR',
  'DRIVE_OFFLINE',
  'OFFLINE',
  'UPSTREAM_TIMEOUT',
  'TIMEOUT',
  'ENOTFOUND',
  'EAI_AGAIN',
  'ECONNREFUSED',
  'ECONNRESET',
  'ETIMEDOUT',
  'ENETUNREACH',
]);

// Browser fetch rejections (Chromium/WebView2, Firefox, WebKit), Chromium net
// error names, Node/Rust resolver and socket failures, and explicit timeouts.
const NETWORK_MESSAGE_RE =
  /failed to fetch|networkerror|network request failed|load failed|net::err_|err_internet_disconnected|err_name_not_resolved|err_network|err_connection|dns error|getaddrinfo|enotfound|eai_again|econnrefused|econnreset|etimedout|enetunreach|error sending request|timed out|connection (refused|reset|closed)/i;

const MAX_CAUSE_DEPTH = 3;

function isBrowserOffline(): boolean {
  return typeof navigator !== 'undefined' && navigator.onLine === false;
}

function matchesNetworkShape(error: unknown, depth: number): boolean {
  if (error == null || depth > MAX_CAUSE_DEPTH) return false;
  if (typeof error === 'string') return NETWORK_MESSAGE_RE.test(error);
  if (typeof error !== 'object') return false;
  const { code, name, message, cause } = error as {
    code?: unknown;
    name?: unknown;
    message?: unknown;
    cause?: unknown;
  };
  if (typeof code === 'string' && NETWORK_ERROR_CODES.has(code)) return true;
  if (name === 'TimeoutError') return true;
  if (typeof message === 'string' && NETWORK_MESSAGE_RE.test(message)) return true;
  return matchesNetworkShape(cause, depth + 1);
}

export function isNetworkFailure(error: unknown): boolean {
  return isBrowserOffline() || matchesNetworkShape(error, 0);
}
