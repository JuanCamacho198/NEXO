import { afterEach, describe, expect, it, vi } from 'vitest';
import { isNetworkFailure } from '$lib/shared/services/networkFailure';

describe('isNetworkFailure', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it.each([
    ['WebView2 fetch rejection', new TypeError('Failed to fetch')],
    ['wrapped Drive refresh', new Error('Drive token refresh failed: Failed to fetch')],
    ['Firefox', new TypeError('NetworkError when attempting to fetch resource.')],
    ['WebKit', new TypeError('Load failed')],
    ['Chromium net error', new Error('net::ERR_INTERNET_DISCONNECTED')],
    ['DNS', new Error('error sending request for url: dns error: No such host is known')],
    ['resolver', new Error('getaddrinfo ENOTFOUND www.googleapis.com')],
    ['timeout', new Error('The operation timed out.')],
    ['TimeoutError name', Object.assign(new Error('signal'), { name: 'TimeoutError' })],
    [
      'typed catalog code',
      Object.assign(new Error('catalog request failed'), { code: 'NETWORK_ERROR' }),
    ],
    ['Drive offline code', { code: 'DRIVE_OFFLINE', message: 'Connect to the internet' }],
    ['PostgREST plain object', { message: 'TypeError: Failed to fetch', details: '' }],
    [
      'nested cause',
      Object.assign(new Error('sync failed'), { cause: new TypeError('Failed to fetch') }),
    ],
  ])('classifies %s as a network failure', (_label, error) => {
    expect(isNetworkFailure(error)).toBe(true);
  });

  it.each([
    ['HTTP status from refresh', new Error('Drive token refresh failed: 500')],
    ['auth', Object.assign(new Error('Google Drive access expired.'), { code: 'AUTH_REQUIRED' })],
    ['permission', new Error('list: Google Drive permission denied.')],
    ['db timeout wording', new Error('canceling statement due to statement timeout')],
    ['plain bug', new Error('Cannot read properties of undefined')],
    ['null', null],
  ])('keeps %s as a real error', (_label, error) => {
    expect(isNetworkFailure(error)).toBe(false);
  });

  it('treats any failure as network while the browser reports offline', () => {
    vi.stubGlobal('navigator', { onLine: false });
    expect(isNetworkFailure(new Error('Drive token refresh failed: 500'))).toBe(true);
  });
});
