import { describe, expect, it } from 'vitest';
import {
  isBlockedArticleHost,
  mapWebArticleError,
  validateWebArticleUrl,
  validationReasonToMessage,
} from '$lib/shared/validation/webArticleUrl';

describe('validateWebArticleUrl', () => {
  it('accepts public HTTPS URLs and trims surrounding whitespace', () => {
    const res = validateWebArticleUrl('  https://example.com/articles/read-later?ref=1  ');
    expect(res).toEqual({
      ok: true,
      url: 'https://example.com/articles/read-later?ref=1',
    });
  });

  it('rejects empty or malformed URLs', () => {
    expect(validateWebArticleUrl('')).toEqual({ ok: false, reason: 'empty' });
    expect(validateWebArticleUrl('   ')).toEqual({ ok: false, reason: 'empty' });
    expect(validateWebArticleUrl('not-a-url')).toEqual({ ok: false, reason: 'invalid_url' });
    expect(validateWebArticleUrl('example.com/post')).toEqual({ ok: false, reason: 'invalid_url' });
  });

  it('requires HTTPS scheme', () => {
    expect(validateWebArticleUrl('http://example.com/post')).toEqual({
      ok: false,
      reason: 'https_required',
    });
    expect(validateWebArticleUrl('ftp://example.com/post')).toEqual({
      ok: false,
      reason: 'https_required',
    });
    expect(validateWebArticleUrl('file:///etc/passwd')).toEqual({
      ok: false,
      reason: 'https_required',
    });
  });

  it('blocks localhost, private IPv4/IPv6, link-local, and cloud metadata addresses', () => {
    const blockedUrls = [
      'https://localhost/article',
      'https://sub.localhost/article',
      'https://127.0.0.1/article',
      'https://10.0.0.1/internal',
      'https://172.16.0.5/internal',
      'https://192.168.1.10/router',
      'https://100.64.0.1/cgnat',
      'https://169.254.169.254/latest/meta-data',
      'https://0.0.0.0/article',
      'https://2130706433/article',
      'https://[::1]/article',
      'https://[fd00:ec2::254]/latest/meta-data',
      'https://[fe80::1]/article',
      'https://[::ffff:127.0.0.1]/article',
      'https://[::ffff:169.254.169.254]/latest/meta-data',
    ];

    for (const url of blockedUrls) {
      expect(validateWebArticleUrl(url), url).toEqual({
        ok: false,
        reason: 'blocked_address',
      });
    }
  });

  it('allows public IP literals and public domains', () => {
    expect(isBlockedArticleHost('example.com')).toBe(false);
    expect(isBlockedArticleHost('8.8.8.8')).toBe(false);
    expect(isBlockedArticleHost('[2606:4700:4700::1111]')).toBe(false);
    expect(validateWebArticleUrl('https://8.8.8.8/article').ok).toBe(true);
    expect(validateWebArticleUrl('https://[2606:4700:4700::1111]/article').ok).toBe(true);
  });
});

describe('mapWebArticleError & validationReasonToMessage', () => {
  it('maps client validation reasons to localized i18n keys', () => {
    expect(validationReasonToMessage('empty')).toEqual({ key: 'library.webArticle.error.empty' });
    expect(validationReasonToMessage('invalid_url')).toEqual({
      key: 'library.webArticle.error.invalidUrl',
    });
    expect(validationReasonToMessage('https_required')).toEqual({
      key: 'library.webArticle.error.httpsRequired',
    });
    expect(validationReasonToMessage('blocked_address')).toEqual({
      key: 'library.webArticle.error.blockedAddress',
    });
  });

  it('maps backend typed error codes to localized i18n keys', () => {
    const makeErr = (code: string) => {
      const e = new Error(code) as Error & {
        commandError?: { code: string; message: string; recoverable: boolean };
      };
      e.commandError = { code, message: code, recoverable: false };
      return e;
    };

    expect(mapWebArticleError(makeErr('ARTICLE_INVALID_URL'))).toEqual({
      key: 'library.webArticle.error.invalidUrl',
    });
    expect(mapWebArticleError(makeErr('ARTICLE_HTTPS_REQUIRED'))).toEqual({
      key: 'library.webArticle.error.httpsRequired',
    });
    expect(mapWebArticleError(makeErr('ARTICLE_BLOCKED_ADDRESS'))).toEqual({
      key: 'library.webArticle.error.blockedAddress',
    });
    expect(mapWebArticleError(makeErr('ARTICLE_TOO_LARGE'))).toEqual({
      key: 'library.webArticle.error.tooLarge',
    });
    expect(mapWebArticleError(makeErr('ARTICLE_UNSUPPORTED_CONTENT_TYPE'))).toEqual({
      key: 'library.webArticle.error.unsupportedContentType',
    });
    expect(mapWebArticleError(makeErr('ARTICLE_EMPTY_CONTENT'))).toEqual({
      key: 'library.webArticle.error.emptyContent',
    });
    expect(mapWebArticleError(makeErr('ARTICLE_HTTP_404'))).toEqual({
      key: 'library.webArticle.error.httpStatus',
      params: { status: '404' },
    });
    expect(mapWebArticleError(makeErr('ARTICLE_NETWORK'))).toEqual({
      key: 'library.webArticle.error.network',
    });
    expect(mapWebArticleError(new Error('unexpected'))).toEqual({
      key: 'library.webArticle.error.generic',
    });
  });
});
