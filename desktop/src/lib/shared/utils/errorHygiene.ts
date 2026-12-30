/**
 * Pure error-hygiene classifiers shared by the global window error boundary,
 * toast queue, and notification center so benign browser layout notices and
 * raw JS runtime exceptions stay in developer logs without spamming the UI.
 */

const BENIGN_BROWSER_ERROR_PATTERNS: readonly RegExp[] = [
  /ResizeObserver loop completed with undelivered notifications/i,
  /ResizeObserver loop limit exceeded/i,
  /\bAbortError\b/i,
  /The user aborted a request/i,
  /signal is aborted without reason/i,
];

const RAW_TECHNICAL_ERROR_PATTERNS: readonly RegExp[] = [
  ...BENIGN_BROWSER_ERROR_PATTERNS,
  /\bResizeObserver\b/i,
  /\b(?:TypeError|ReferenceError|SyntaxError|RangeError|URIError|EvalError)\s*:/,
  /\bUnhandled Promise\b/i,
  /^Script error\.?$/i,
  /\bChunkLoadError\b/i,
  /\bLoading chunk \S+ failed\b/i,
  /\bCannot (?:read|set) propert(?:y|ies) of (?:null|undefined)\b/i,
  /\bis not a function\b/i,
  /\bis not defined\b/i,
];

/**
 * Benign browser warnings that fire during normal layout or cancelled fetches
 * and must be ignored before logging or notifying.
 */
export function isBenignBrowserError(
  message: string | null | undefined,
  errorName?: string | null,
): boolean {
  if (typeof errorName === 'string' && /^AbortError$/i.test(errorName.trim())) {
    return true;
  }
  const trimmed = (message ?? '').trim();
  if (trimmed === '') return false;
  return BENIGN_BROWSER_ERROR_PATTERNS.some((pattern) => pattern.test(trimmed));
}

/**
 * Raw technical JS/browser error strings that belong in debug logs / Sentry,
 * never in user-facing toasts or the Notification Center bell.
 */
export function isRawTechnicalErrorText(text: string | null | undefined): boolean {
  const trimmed = (text ?? '').trim();
  if (trimmed === '') return false;
  return RAW_TECHNICAL_ERROR_PATTERNS.some((pattern) => pattern.test(trimmed));
}
