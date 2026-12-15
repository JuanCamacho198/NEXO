/**
 * PR1 signal — iframe error forward mapping (tasks 1.1–1.2). Covers
 * `truncateIframeMsg` / `basename` + `mapIframeMessageToError` (the thin
 * `handleIframeMessage` branch delegates to it), and asserts the injected
 * chapter script captures `onerror` AND `unhandledrejection` with `kind`.
 */
import { describe, expect, it, vi } from 'vitest';

vi.mock('@tauri-apps/api/core', () => ({
  invoke: vi.fn(),
  convertFileSrc: vi.fn((path: string) => `asset://localhost/${String(path).replace(/\\/g, '/')}`),
}));

import {
  truncateIframeMsg,
  basename,
  mapIframeMessageToError,
} from '$lib/features/reader/viewer-epub/useEpubBridge.svelte';
import { buildChapterSrcdoc } from '$lib/features/reader/viewer-epub/useEpubRender.svelte';
import {
  attachIframeErrorForwarding,
  type ChapterFrameWindow,
} from '$lib/features/reader/viewer-epub/epubChapterRuntime';

describe('truncateIframeMsg / basename', () => {
  it('passes short messages through, truncates 500-char to 200', () => {
    expect(truncateIframeMsg('boom', 200)).toBe('boom');
    expect(truncateIframeMsg('x'.repeat(500), 200)).toHaveLength(200);
  });

  it('strips POSIX/Windows dirs, passes bare names', () => {
    expect(basename('/Users/juan/Library/OEBPS/Text/ch1.xhtml')).toBe('ch1.xhtml');
    expect(basename('C:\\Books\\lib\\ch2.xhtml')).toBe('ch2.xhtml');
    expect(basename('ch3.xhtml')).toBe('ch3.xhtml');
  });
});

describe('mapIframeMessageToError', () => {
  it('maps a JS error to ReaderError epub/iframe_error + book context', () => {
    const err = mapIframeMessageToError(
      {
        msg: 'Uncaught TypeError: x is null',
        url: 'OEBPS/Text/ch1.xhtml',
        line: 12,
        col: 3,
        kind: 'js',
      },
      'book-1',
      4,
    );
    expect(err.code).toBe('READER_IFRAME_ERROR');
    expect(err.context).toMatchObject({
      format: 'epub',
      action: 'iframe_error',
      kind: 'js',
      iframeSource: 'ch1.xhtml',
      line: 12,
      col: 3,
      bookId: 'book-1',
      chapterIndex: 4,
    });
  });

  it('maps rejections, truncates, basenames, defaults missing fields (fixed keys)', () => {
    const err = mapIframeMessageToError(
      { msg: 'y'.repeat(500), url: '/data/user/0/books/OEBPS/Text/ch9.xhtml', kind: 'rejection' },
      'book-3',
      0,
    );
    expect(err.message.length).toBeLessThanOrEqual(200);
    expect(err.context).toMatchObject({
      kind: 'rejection',
      iframeSource: 'ch9.xhtml',
      line: 0,
      col: 0,
    });
    expect(Object.keys(err.context).sort()).toEqual(
      ['action', 'bookId', 'chapterIndex', 'col', 'format', 'iframeSource', 'kind', 'line'].sort(),
    );
  });
});

describe('parent-mounted iframe error forwarding (task 1.1)', () => {
  it('emits zero inline <script> tags in srcdoc and forwards onerror + unhandledrejection with kind discriminator', () => {
    const srcdoc = buildChapterSrcdoc(
      {
        index: 0,
        html: '<html><head></head><body><p>hi</p></body></html>',
        mime: 'application/xhtml+xml',
        chapterBasePath: '',
        chapterPath: 'OEBPS/Text/ch1.xhtml',
      },
      '/tmp/resources',
      ['OEBPS/Text/ch1.xhtml'],
      'OEBPS/Text/ch1.xhtml',
      0,
    );
    expect(srcdoc).not.toMatch(/<script\b/i);

    const posted: unknown[] = [];
    const listeners: Record<string, Array<(e: unknown) => void>> = {};
    const fakeWin = {
      onerror: null,
      location: { href: 'about:srcdoc' },
      parent: { postMessage: (msg: unknown) => posted.push(msg) },
      addEventListener: (type: string, fn: (e: unknown) => void) => {
        (listeners[type] ??= []).push(fn);
      },
      removeEventListener: (type: string, fn: (e: unknown) => void) => {
        listeners[type] = (listeners[type] ?? []).filter((f) => f !== fn);
      },
    } as unknown as ChapterFrameWindow;

    const detach = attachIframeErrorForwarding(fakeWin);
    fakeWin.onerror?.('Boom', 'OEBPS/Text/ch1.xhtml', 12, 3);
    for (const fn of listeners['unhandledrejection'] ?? []) {
      fn({ reason: new Error('Async boom') });
    }
    detach();

    expect(posted).toEqual([
      {
        type: 'epub-srcdoc-error',
        kind: 'js',
        msg: 'Boom',
        line: 12,
        col: 3,
        url: 'OEBPS/Text/ch1.xhtml',
      },
      {
        type: 'epub-srcdoc-error',
        kind: 'rejection',
        msg: 'Async boom',
        line: 0,
        col: 0,
        url: 'about:srcdoc',
      },
    ]);
  });
});
