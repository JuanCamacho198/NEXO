import { describe, expect, it, vi, beforeEach } from 'vitest';

vi.mock('@tauri-apps/api/core', () => ({
  invoke: vi.fn(),
  convertFileSrc: vi.fn((path: string) => `asset://localhost/${String(path).replace(/\\/g, '/')}`),
}));

import {
  resolveResourcePath,
  toAssetUrl,
  collectFontFaceAssetUrls,
  probeMissingFontUrls,
  stripMissingFontFaces,
  getThemeStyles,
  getThemeBgColor,
  buildReaderOverrideCss,
  buildChapterSrcdoc,
  expandSelfClosingNonVoidTags,
} from '$lib/features/reader/viewer-epub/useEpubRender.svelte';
import { sanitizeEpubHtml } from '$lib/features/reader/viewer-epub/epubViewerHelpers';

const RESOURCES = '/tmp/resources';
const CHAPTER_PATH = 'OEBPS/Text/chapter1.xhtml';

describe('useEpubRender — pure helpers', () => {
  describe('resolveResourcePath', () => {
    it('resolves relative href against chapter dir', () => {
      expect(resolveResourcePath('OEBPS/Text/chap.xhtml', '../Images/cover.jpg')).toBe(
        'OEBPS/Images/cover.jpg',
      );
      expect(resolveResourcePath('OEBPS/Text/chap.xhtml', 'style.css')).toBe(
        'OEBPS/Text/style.css',
      );
      expect(resolveResourcePath('chap.xhtml', 'a/b.css')).toBe('a/b.css');
    });
    it('handles dot segments', () => {
      expect(resolveResourcePath('OEBPS/Text/chap.xhtml', './style.css')).toBe(
        'OEBPS/Text/style.css',
      );
    });
  });

  describe('toAssetUrl', () => {
    it('converts to asset:// via convertFileSrc', () => {
      const url = toAssetUrl('/tmp/resources', 'OEBPS/Images/cover.jpg');
      expect(url).toContain('OEBPS/Images/cover.jpg');
      expect(url).toContain('asset://');
    });
  });

  describe('sanitizeEpubHtml (re-export parity)', () => {
    it('strips chrome-extension:// and floatBarImgId', () => {
      const raw = `<div><img id="floatBarImgId" src="x"><img src="chrome-extension://abc/img.png"><p>hi</p></div>`;
      const out = sanitizeEpubHtml(raw);
      expect(out).not.toContain('chrome-extension://');
      expect(out).not.toContain('floatBarImgId');
      expect(out).toContain('<p>hi</p>');
    });
  });

  describe('collectFontFaceAssetUrls', () => {
    it('collects only @font-face urls with font extensions', () => {
      const html = `<!DOCTYPE html><html><head><style>
        @font-face { font-family:'Neutra'; src: url("fonts/Neutraface.ttf"); }
        @font-face { font-family:'Other'; src: url('fonts/other.woff2'); }
        .bg { background: url("bg.png"); }
      </style></head><body><p>hi</p></body></html>`;
      const urls = collectFontFaceAssetUrls(html, CHAPTER_PATH, RESOURCES);
      expect(urls.length).toBe(2);
      expect(urls.join(',')).toContain('Neutraface.ttf');
      expect(urls.join(',')).toContain('other.woff2');
      expect(urls.join(',')).not.toContain('bg.png');
    });

    it('ignores http/data urls and non-font extensions', () => {
      const html = `<html><head><style>@font-face{src:url("http://cdn/font.ttf")} @font-face{src:url("data:font/woff2;base64,abc")}</style></head></html>`;
      const urls = collectFontFaceAssetUrls(html, CHAPTER_PATH, RESOURCES);
      expect(urls.length).toBe(0);
    });

    it('returns empty when no @font-face', () => {
      const html = `<html><head><style>.a{color:red}</style></head></html>`;
      expect(collectFontFaceAssetUrls(html, CHAPTER_PATH, RESOURCES)).toEqual([]);
    });
  });

  describe('probeMissingFontUrls', () => {
    beforeEach(() => vi.restoreAllMocks());

    it('returns set of URLs that HEAD 403/throw', async () => {
      const urls = ['asset://localhost/a.ttf', 'asset://localhost/b.ttf'];
      // @ts-expect-error global fetch mock
      global.fetch = vi.fn((url: string) => {
        if (String(url).includes('a.ttf'))
          return Promise.resolve({ ok: false, status: 403 } as Response);
        return Promise.resolve({ ok: true, status: 200 } as Response);
      });
      const missing = await probeMissingFontUrls(urls);
      expect(missing.has('asset://localhost/a.ttf')).toBe(true);
      expect(missing.has('asset://localhost/b.ttf')).toBe(false);
    });

    it('returns empty for empty input', async () => {
      const missing = await probeMissingFontUrls([]);
      expect(missing.size).toBe(0);
    });
  });

  describe('stripMissingFontFaces', () => {
    it('removes @font-face rules whose url is in missing set', () => {
      const css = `@font-face{src:url("asset://localhost/a.ttf")} body{color:red} @font-face{src:url("asset://localhost/b.ttf")}`;
      const missing = new Set(['asset://localhost/a.ttf']);
      const out = stripMissingFontFaces(css, missing);
      expect(out).not.toContain('a.ttf');
      expect(out).toContain('b.ttf');
      expect(out).toContain('body');
    });
    it('is no-op when missing empty', () => {
      const css = `@font-face{src:url("a.ttf")}`;
      expect(stripMissingFontFaces(css, new Set())).toBe(css);
    });
  });

  describe('getThemeStyles / getThemeBgColor', () => {
    it('returns paper theme by default for unknown', () => {
      expect(getThemeStyles('unknown')).toContain('#faf8f5');
      expect(getThemeBgColor('unknown')).toBe('#faf8f5');
    });
    it('returns distinct css per theme', () => {
      expect(getThemeStyles('night')).toContain('#151b2e');
      expect(getThemeBgColor('sepia')).toBe('#f5eedd');
      expect(getThemeStyles('oled')).toContain('#000000');
      expect(getThemeBgColor('oled')).toBe('#000000');
      expect(getThemeBgColor('night')).not.toBe('#000000');
    });
    it('covers the full element set in every theme (U3)', () => {
      for (const theme of ['paper', 'sepia', 'night', 'oled']) {
        const css = getThemeStyles(theme);
        for (const sel of ['h1', 'blockquote', 'code', 'pre', 'hr', 'th', 'figcaption']) {
          expect(css).toContain(sel);
        }
      }
    });
  });

  describe('buildReaderOverrideCss', () => {
    it('computes effectiveFontSize 150%', () => {
      const css = buildReaderOverrideCss({
        fontSize: 100,
        zoomLevel: 150,
        themeMode: 'paper',
        lineHeight: 1.8,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: false,
        margins: { top: 1.5, bottom: 1.5, left: 2, right: 2 },
      });
      expect(css).toContain('font-size: 150%');
      expect(css).toContain('background: #faf8f5');
      expect(css).toContain('hyphens: none');
    });
    it('zoom affects CSS', () => {
      const css = buildReaderOverrideCss({
        fontSize: 100,
        zoomLevel: 200,
        themeMode: 'sepia',
        lineHeight: 1.8,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: true,
        margins: { top: 1, bottom: 1, left: 1, right: 1 },
      });
      expect(css).toContain('font-size: 200%');
      expect(css).toContain('hyphens: auto');
    });
    it('disables hyphenation on justified text when the setting is off', () => {
      const css = buildReaderOverrideCss({
        fontSize: 100,
        zoomLevel: 100,
        themeMode: 'paper',
        lineHeight: 1.7,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'justify',
        direction: 'ltr',
        hyphenation: false,
        margins: { top: 1, bottom: 1, left: 1, right: 1 },
      });
      expect(css).toContain('hyphens: none !important;');
      expect(css).not.toContain('hyphens: auto');
      expect(css).toContain('text-wrap: pretty');
    });
    it('enables hyphenation on justified text when the setting is on', () => {
      const css = buildReaderOverrideCss({
        fontSize: 100,
        zoomLevel: 100,
        themeMode: 'paper',
        lineHeight: 1.7,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'justify',
        direction: 'ltr',
        hyphenation: true,
        margins: { top: 1, bottom: 1, left: 1, right: 1 },
      });
      expect(css).toContain('hyphens: auto !important;');
      expect(css).toContain('text-wrap: pretty');
    });
    it('left path keeps explicit hyphenation control (U1)', () => {
      const css = buildReaderOverrideCss({
        fontSize: 100,
        zoomLevel: 100,
        themeMode: 'paper',
        lineHeight: 1.7,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: false,
        margins: { top: 1, bottom: 1, left: 1, right: 1 },
      });
      expect(css).toContain('hyphens: none');
    });
    it('measure is ch-based and size-agnostic (U2)', () => {
      const base = {
        themeMode: 'paper',
        lineHeight: 1.7,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: false,
        margins: { top: 1, bottom: 1, left: 1, right: 1 },
      };
      for (const fontSize of [80, 100, 150, 200]) {
        const css = buildReaderOverrideCss({ ...base, fontSize, zoomLevel: 100 });
        expect(css).toContain('max-width: min(65ch, 100%)');
        expect(css).not.toContain('38rem');
      }
    });
    it('figures, covers and tables have intent (U4)', () => {
      const css = buildReaderOverrideCss({
        fontSize: 100,
        zoomLevel: 100,
        themeMode: 'paper',
        lineHeight: 1.7,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: false,
        margins: { top: 1, bottom: 1, left: 1, right: 1 },
      });
      expect(css).toContain('body figure');
      expect(css).toContain('body figcaption');
      expect(css).toContain('max-height: 85vh');
      expect(css).toContain('overflow-x: auto');
    });

    // ── Effect guard (wiring ODD) ──
    // These assert the rule actually emitted for each control. The panel tests
    // only proved the stored value changed, which is how a broken override
    // shipped unnoticed: the setting moved and the page never did.
    describe('every control emits the rule that changes the book', () => {
      const base = {
        fontSize: 100,
        zoomLevel: 100,
        themeMode: 'paper',
        lineHeight: 1.7,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: false,
        margins: { top: 1, bottom: 1, left: 1, right: 1 },
      };

      it('alignment reaches prose blocks without overriding headings', () => {
        const css = buildReaderOverrideCss({ ...base, textAlign: 'center' });
        // A body-only rule loses to any EPUB stylesheet that sets it on p/li,
        // while headings (h1..h6) must keep their natural/publisher alignment.
        const alignBlock =
          css.match(/body p:where[^{]*\{[^}]*text-align: center !important[^}]*\}/)?.[0] ?? '';
        expect(alignBlock).not.toBe('');
        expect(alignBlock).not.toContain('h1');
      });

      it('paragraph spacing carries !important or the book stylesheet wins', () => {
        const css = buildReaderOverrideCss({ ...base, paragraphSpacing: 2 });
        expect(css).toMatch(/margin-bottom: 2em !important/);
      });

      it('paragraph spacing of 0 still emits !important and skips the indent reset', () => {
        const css = buildReaderOverrideCss({ ...base, paragraphSpacing: 0 });
        expect(css).toMatch(/margin-bottom: 0em !important/);
        expect(css).not.toContain('body p, body div { text-indent: 0 !important; }');
      });

      it('margins feed both axes independently into the padding', () => {
        const css = buildReaderOverrideCss({
          ...base,
          margins: { top: 3, bottom: 3, left: 1, right: 1 },
        });
        expect(css).toContain('padding: 3rem 1rem 3rem 1rem !important');
      });

      it('line height and letter spacing land on the body', () => {
        const css = buildReaderOverrideCss({ ...base, lineHeight: 2.2, letterSpacing: 3 });
        expect(css).toContain('line-height: 2.2 !important');
        expect(css).toContain('letter-spacing: 3px !important');
      });
    });
    it('type details: orphans, wrapping, spacing-xor-indent (U6)', () => {
      const spaced = buildReaderOverrideCss({
        fontSize: 100,
        zoomLevel: 100,
        themeMode: 'paper',
        lineHeight: 1.7,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: false,
        margins: { top: 1, bottom: 1, left: 1, right: 1 },
      });
      expect(spaced).toContain('orphans: 3');
      expect(spaced).toContain('widows: 3');
      expect(spaced).toContain('overflow-wrap: break-word');
      expect(spaced).toContain('text-indent: 0');
      expect(spaced).toContain('white-space: pre-wrap');
      const tight = buildReaderOverrideCss({
        fontSize: 100,
        zoomLevel: 100,
        themeMode: 'paper',
        lineHeight: 1.7,
        letterSpacing: 0,
        paragraphSpacing: 0,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: false,
        margins: { top: 1, bottom: 1, left: 1, right: 1 },
      });
      expect(tight).not.toContain('body p, body div { text-indent: 0 !important; }');
    });

    // ── CSS polish: fragmentation / hyphenation / i18n (S1-S3) ──
    // HONESTY: jsdom has no layout engine, so nothing here proves a rule
    // *renders*. These tests only assert the rules are present in the injected
    // string. Whether break-inside/break-after, the hyphenation limits and the
    // ruby/CJK/math rules actually take effect is verified against the real app
    // in e2e/tauri/reader.spec.ts (CDP), which reads computed styles inside the
    // chapter iframe.
    describe('CSS polish rules are emitted', () => {
      const base = {
        fontSize: 100,
        zoomLevel: 100,
        themeMode: 'paper',
        lineHeight: 1.7,
        letterSpacing: 0,
        paragraphSpacing: 1,
        textAlign: 'left',
        direction: 'ltr',
        hyphenation: false,
        margins: { top: 1, bottom: 1, left: 1, right: 1 },
      };
      const css = buildReaderOverrideCss(base);

      it('S1: fragmentation -- break-inside on atomic elements, break-after on headings', () => {
        // Every atomic element must be named in the break-inside selector list.
        const breakInsideBlock =
          css.match(/body h1[^]*?\{[^}]*break-inside: avoid[^}]*\}/)?.[0] ?? '';
        expect(breakInsideBlock).toContain('break-inside: avoid !important');
        for (const sel of ['h1', 'h6', 'figure', 'table', 'pre', 'img', 'svg', 'tr']) {
          expect(breakInsideBlock).toContain(sel);
        }
        const breakAfterBlock =
          css.match(/body h1[^]*?\{[^}]*break-after: avoid[^}]*\}/)?.[0] ?? '';
        expect(breakAfterBlock).toContain('break-after: avoid !important');
      });

      it('S2: hyphenation limits land on body', () => {
        expect(css).toContain("hyphenate-character: '-' !important");
        expect(css).toMatch(/hyphenate-limit-chars:\s*\d+/);
        expect(css).toContain('hyphenate-limit-lines: 3 !important');
      });

      it('S2: hyphens:none is re-asserted on elements that must not hyphenate', () => {
        const optOut = css.match(/body code[^]*?\{[^}]*hyphens: none[^}]*\}/)?.[0] ?? '';
        expect(optOut).toContain('hyphens: none !important');
        for (const sel of ['h1', 'h6', 'code', 'pre', 'figcaption', 'caption', 'var']) {
          expect(optOut).toContain(sel);
        }
      });

      it('S3: ruby sizing and east-asian variant', () => {
        expect(css).toContain('font-variant-east-asian: ruby !important');
        expect(css).toMatch(/body rt,\s*body rp\s*\{/);
        expect(css).toContain('font-size: 0.5em !important');
      });

      it('S3: CJK line-breaking and font stacks', () => {
        expect(css).toContain(':lang(ja)');
        expect(css).toContain(':lang(zh)');
        expect(css).toContain(':lang(ko)');
        expect(css).toContain('line-break: strict !important');
        // CJK-capable families named (no @import / no network).
        expect(css).toContain('Noto Serif CJK JP');
        expect(css).toContain('Noto Serif CJK SC');
        expect(css).toContain('Noto Serif CJK KR');
        expect(css).not.toContain('@import');
      });

      it('S3: math font stack for MathML', () => {
        expect(css).toMatch(/body math\s*\{[^}]*font-family/);
        expect(css).toContain('STIX Two Math');
      });

      it('S3: new rules carry no colour (themes are structural-safe)', () => {
        // The three new groups must not introduce colour tokens or hex values
        // that would fight the theme block.
        const newGroups = css.slice(css.indexOf('/* S1:'));
        expect(newGroups).not.toMatch(/#[0-9a-fA-F]{3,6}/);
      });
    });
  });

  describe('buildChapterSrcdoc — golden', () => {
    const fixtureHtml = `<!DOCTYPE html><html><head>
      <link rel="stylesheet" href="style.css">
      <link rel="stylesheet" href="http://cdn/external.css">
      <style>
        @font-face { font-family:'Neutra'; src: url("fonts/Neutraface.ttf"); }
        @font-face { font-family:'Ok'; src: url("fonts/ok.woff"); }
        .hero { background: url("images/bg.png"); }
      </style>
      <style>p.title{font-weight:700}</style>
    </head><body>
      <p>Chapter content</p>
      <img src="images/cover.jpg" alt="cover">
      <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"><image height="900" width="600" xlink:href="../Images/svg-cover.jpg"/></svg>
      <video src="video/intro.mp4"></video>
      <div id="floatBarImgId">injected</div>
      <img src="chrome-extension://abc/injected.png">
    </body></html>`;

    const chapterData = {
      index: 2,
      html: fixtureHtml,
      mime: 'application/xhtml+xml',
      chapterBasePath: 'OEBPS/Text',
      chapterPath: 'OEBPS/Text/chapter1.xhtml',
    };

    it('strips chrome-extension:// and floatBarImgId before rewrite', () => {
      const srcdoc = buildChapterSrcdoc(
        chapterData as any,
        RESOURCES,
        ['OEBPS/Text/chapter1.xhtml'],
        'OEBPS/Text/chapter1.xhtml',
        2,
      );
      expect(srcdoc).not.toContain('chrome-extension://');
      expect(srcdoc).not.toContain('floatBarImgId');
    });

    it('falls back to the book language when the chapter has no lang (U1)', () => {
      const srcdoc = buildChapterSrcdoc(
        chapterData as any,
        RESOURCES,
        ['OEBPS/Text/chapter1.xhtml'],
        'OEBPS/Text/chapter1.xhtml',
        2,
        new Set(),
        undefined,
        null,
        'es',
      );
      expect(srcdoc).toContain('lang="es"');
    });

    it('keeps the chapter lang over the book fallback (U1)', () => {
      const langChapter = {
        ...chapterData,
        html: fixtureHtml.replace('<html>', '<html lang="en">'),
      };
      const srcdoc = buildChapterSrcdoc(
        langChapter as any,
        RESOURCES,
        ['OEBPS/Text/chapter1.xhtml'],
        'OEBPS/Text/chapter1.xhtml',
        2,
        new Set(),
        undefined,
        null,
        'es',
      );
      expect(srcdoc).toContain('lang="en"');
      expect(srcdoc).not.toContain('lang="es"');
    });

    it('injects <base href> and rewrites asset URLs via convertFileSrc', () => {
      const srcdoc = buildChapterSrcdoc(
        chapterData as any,
        RESOURCES,
        ['OEBPS/Text/chapter1.xhtml'],
        'OEBPS/Text/chapter1.xhtml',
        2,
      );
      // base href
      expect(srcdoc).toContain('<base href="');
      expect(srcdoc).toContain('OEBPS/Text');
      // link href rewritten
      expect(srcdoc).not.toContain('href="style.css"');
      expect(srcdoc).toContain('OEBPS/Text/style.css');
      // http remains
      expect(srcdoc).toContain('http://cdn/external.css');
      // img src rewritten
      expect(srcdoc).not.toContain('src="images/cover.jpg"');
      expect(srcdoc).toContain('OEBPS/Text/images/cover.jpg');
      // svg xlink:href rewritten (../Images/svg-cover.jpg -> OEBPS/Images/svg-cover.jpg)
      expect(srcdoc).toContain('OEBPS/Images/svg-cover.jpg');
      expect(srcdoc).not.toContain('xlink:href="../Images/svg-cover.jpg"');
      // style url rewritten
      expect(srcdoc).toContain('OEBPS/Text/images/bg.png');
      // video src rewritten
      expect(srcdoc).toContain('OEBPS/Text/video/intro.mp4');
      // pasted srcdoc via convertFileSrc => asset://
      expect(srcdoc).toContain('asset://localhost');
    });

    it('injects separate nexo-reader-overrides and nexo-highlight-styles (::highlight)', () => {
      const srcdoc = buildChapterSrcdoc(
        chapterData as any,
        RESOURCES,
        ['OEBPS/Text/chapter1.xhtml'],
        'OEBPS/Text/chapter1.xhtml',
        2,
      );
      expect(srcdoc).toContain('id="nexo-reader-overrides"');
      expect(srcdoc).toContain('id="nexo-highlight-styles"');
      expect(srcdoc).toContain('::highlight(epub-hl-yellow)');
      // highlight rules must NOT be inside overrides
      const parser = new DOMParser();
      const doc = parser.parseFromString(srcdoc, 'text/html');
      const overrides = doc.getElementById('nexo-reader-overrides');
      expect(overrides?.textContent ?? '').not.toContain('::highlight(');
      const hl = doc.getElementById('nexo-highlight-styles');
      expect(hl?.textContent ?? '').toContain('::highlight(epub-hl-yellow)');
    });

    it('strips all <script> tags and emits zero inline scripts for strict production CSP', () => {
      const htmlWithScripts = fixtureHtml.replace(
        '<p>Chapter content</p>',
        '<script>alert("xss")</script><script src="evil.js"></script><p>Chapter content</p>',
      );
      const spine = ['OEBPS/Text/ch1.xhtml', 'OEBPS/Text/ch2.xhtml'];
      const srcdoc = buildChapterSrcdoc(
        { ...chapterData, html: htmlWithScripts } as any,
        RESOURCES,
        spine,
        'OEBPS/Text/chapter1.xhtml',
        0,
      );
      const parser = new DOMParser();
      const parsed = parser.parseFromString(srcdoc, 'text/html');
      expect(parsed.querySelectorAll('script')).toHaveLength(0);
      expect(srcdoc.toLowerCase()).not.toContain('<script');
      expect(srcdoc).not.toContain('alert("xss")');
      expect(srcdoc).toContain('Chapter content');
    });

    it('strips missing @font-face rules after probe (Neutraface 403 scenario)', () => {
      // Instead of guessing exact asset URL, build it via toAssetUrl to get exact missing key
      const neutraUrl = toAssetUrl(RESOURCES, 'OEBPS/Text/fonts/Neutraface.ttf');
      const miss2 = new Set([neutraUrl]);
      const srcdoc = buildChapterSrcdoc(
        chapterData as any,
        RESOURCES,
        ['OEBPS/Text/chapter1.xhtml'],
        'OEBPS/Text/chapter1.xhtml',
        2,
        miss2,
      );
      // The Neura @font-face rule should be stripped
      // The css after rewrite contains asset URL, so stripped rule disappears
      expect(srcdoc).not.toContain('Neutraface.ttf');
      // ok font remains
      expect(srcdoc).toContain('ok.woff');
    });

    it('returns complete <!DOCTYPE html> document with outerHTML serialization', () => {
      const srcdoc = buildChapterSrcdoc(
        chapterData as any,
        RESOURCES,
        [],
        'OEBPS/Text/chapter1.xhtml',
        0,
      );
      expect(srcdoc.startsWith('<!DOCTYPE html>')).toBe(true);
      expect(srcdoc).toContain('<html');
      expect(srcdoc).toContain('Chapter content');
    });

    it('preserves chapter content and overrides without injecting runtime scripts into srcdoc', () => {
      const srcdoc = buildChapterSrcdoc(
        chapterData as any,
        RESOURCES,
        [],
        'OEBPS/Text/chapter1.xhtml',
        5,
      );
      expect(srcdoc).toContain('id="nexo-reader-overrides"');
      expect(srcdoc).toContain('id="nexo-highlight-styles"');
      expect(srcdoc).not.toMatch(/<script\b/i);
    });

    it('tags empty/NBSP spacer paragraphs with data-nexo-spacer without removing DOM nodes or tagging media paragraphs', () => {
      const htmlWithSpacers = `<!DOCTYPE html><html><head></head><body>
        <p id="p0">Opening paragraph</p>
        <p id="p1" class="calibre2">&nbsp;</p>
        <p id="p2" class="calibre2">   </p>
        <p id="p3"><img src="images/plate.jpg" alt="plate" /></p>
        <p id="p4">Closing paragraph</p>
      </body></html>`;
      const srcdoc = buildChapterSrcdoc(
        { ...chapterData, html: htmlWithSpacers } as any,
        RESOURCES,
        ['OEBPS/Text/chapter1.xhtml'],
        'OEBPS/Text/chapter1.xhtml',
        0,
      );
      const doc = new DOMParser().parseFromString(srcdoc, 'text/html');
      const paragraphs = Array.from(doc.body.querySelectorAll('p'));
      // All 5 <p> nodes remain in the DOM at identical indices (CFI stability)
      expect(paragraphs.map((p) => p.id)).toEqual(['p0', 'p1', 'p2', 'p3', 'p4']);
      expect(paragraphs[0].getAttribute('data-nexo-spacer')).toBeNull();
      expect(paragraphs[1].getAttribute('data-nexo-spacer')).toBe('true');
      expect(paragraphs[2].getAttribute('data-nexo-spacer')).toBe('true');
      expect(paragraphs[3].getAttribute('data-nexo-spacer')).toBeNull();
      expect(paragraphs[4].getAttribute('data-nexo-spacer')).toBeNull();
    });

    it('expands XHTML self-closing non-void tags before HTML5 parsing so anchors and divs do not swallow siblings', () => {
      const xhtml = `<!DOCTYPE html><html><head></head><body>
        <a id="Chapter_I"/>
        <h2>Chapter I</h2>
        <div class="spacer"/>
        <p>First paragraph.<br/>Second line.</p>
        <hr class="chap"/>
        <img src="images/plate.jpg" alt="a/b"/>
        <a id="Chapter_II" title="a > b"/>
        <p>Second chapter paragraph.</p>
      </body></html>`;
      const srcdoc = buildChapterSrcdoc(
        { ...chapterData, html: xhtml } as any,
        RESOURCES,
        ['OEBPS/Text/chapter1.xhtml'],
        'OEBPS/Text/chapter1.xhtml',
        0,
      );
      const doc = new DOMParser().parseFromString(srcdoc, 'text/html');
      const a1 = doc.getElementById('Chapter_I');
      const a2 = doc.getElementById('Chapter_II');
      expect(a1?.tagName).toBe('A');
      expect(a1?.textContent).toBe('');
      expect(a1?.children.length).toBe(0);
      expect(a2?.tagName).toBe('A');
      expect(a2?.textContent).toBe('');
      expect(doc.querySelector('h2')?.parentElement).toBe(doc.body);
      expect(doc.querySelector('div.spacer')?.children.length).toBe(0);
      expect(doc.querySelectorAll('p').length).toBe(2);
      expect(doc.querySelector('br')).not.toBeNull();
      expect(doc.querySelector('hr.chap')).not.toBeNull();
      expect(doc.querySelector('img')).not.toBeNull();
    });
  });

  describe('expandSelfClosingNonVoidTags', () => {
    it('expands non-void self-closing tags and preserves HTML5 void elements', () => {
      const input =
        '<div/><a id="ch2" class="anchor" /><span data-x="1/2"/><p/><br/><img src="a.png" alt="x"/><hr /><meta charset="utf-8"/>';
      expect(expandSelfClosingNonVoidTags(input)).toBe(
        '<div></div><a id="ch2" class="anchor"></a><span data-x="1/2"></span><p></p><br/><img src="a.png" alt="x"/><hr /><meta charset="utf-8"/>',
      );
    });

    it('preserves self-closing tags inside svg, math, script, style, and comments', () => {
      const input =
        '<!-- <div/> --><svg viewBox="0 0 10 10"><path d="M0 0"/><rect width="5"/></svg><math><mspace width="1em"/></math><a id="ok"/>';
      expect(expandSelfClosingNonVoidTags(input)).toBe(
        '<!-- <div/> --><svg viewBox="0 0 10 10"><path d="M0 0"/><rect width="5"/></svg><math><mspace width="1em"/></math><a id="ok"></a>',
      );
    });

    it('handles quoted > and / inside attributes', () => {
      expect(expandSelfClosingNonVoidTags('<a id="x" title="a > b / c"/>')).toBe(
        '<a id="x" title="a > b / c"></a>',
      );
    });
  });
});
