import { describe, expect, it } from 'vitest';
import { isBenignBrowserError, isRawTechnicalErrorText } from '$lib/shared/utils/errorHygiene';

describe('errorHygiene', () => {
  it('detects benign browser layout and abort notices', () => {
    expect(
      isBenignBrowserError('ResizeObserver loop completed with undelivered notifications.'),
    ).toBe(true);
    expect(isBenignBrowserError('ResizeObserver loop limit exceeded')).toBe(true);
    expect(isBenignBrowserError('The user aborted a request.')).toBe(true);
    expect(isBenignBrowserError('Request cancelled', 'AbortError')).toBe(true);
    expect(isBenignBrowserError('signal is aborted without reason')).toBe(true);

    expect(isBenignBrowserError('Network request failed')).toBe(false);
    expect(isBenignBrowserError('')).toBe(false);
  });

  it('flags raw JS/browser technical error text while allowing human-readable copy', () => {
    expect(
      isRawTechnicalErrorText('ResizeObserver loop completed with undelivered notifications.'),
    ).toBe(true);
    expect(
      isRawTechnicalErrorText("TypeError: Cannot read properties of undefined (reading 'x')"),
    ).toBe(true);
    expect(isRawTechnicalErrorText('ReferenceError: bar is not defined')).toBe(true);
    expect(isRawTechnicalErrorText('Unhandled Promise rejection')).toBe(true);
    expect(isRawTechnicalErrorText('Script error.')).toBe(true);

    expect(isRawTechnicalErrorText('No se pudo conectar con Google Drive.')).toBe(false);
    expect(isRawTechnicalErrorText('Unsupported format')).toBe(false);
    expect(isRawTechnicalErrorText('Offline')).toBe(false);
  });
});
