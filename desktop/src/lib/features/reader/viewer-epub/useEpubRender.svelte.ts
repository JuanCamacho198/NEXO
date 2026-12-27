/**
 * useEpubRender — isolated EPUB render pipeline (PR4).
 * Extracts srcdoc construction, asset rewriting, font-face probing,
 * theme/override CSS, iframe height sync, and epoch-guarded chapter render
 * from EpubNativeViewer while preserving byte-identical behavior.
 *
 * Design: plain vars `renderEpoch/currentRenderIndex` NOT $state (epoch guard),
 * injected deps for testability (`invoke`, `iframeEl`, `getToc`, `getSpineHrefs`).
 * Pure helpers are exported for golden testing.
 */
import { untrack } from 'svelte';
import { invoke, convertFileSrc } from '@tauri-apps/api/core';
import { createChapterCache, createFontProbeMemo } from './epubChapterCache';
import { mountEpubChapterRuntime } from '$lib/features/reader/viewer-epub/epubChapterRuntime';
import { buildReaderFontFaceCss } from '$lib/features/reader/viewer-epub/readerFontFaces';
import {
  buildReaderOverrideCss,
  getThemeStyles,
  getThemeBgColor,
  getThemeScrollbarColor,
  type ReaderCssOptions,
} from '$lib/features/reader/viewer-epub/readerCssBuilder';
import {
  applyImagePlateZoomToDocument,
  isImageOnlyDocument,
  markChapterImages,
} from '$lib/features/reader/viewer-epub/epubImageFit';
import {
  HIGHLIGHT_COLORS,
  highlightFillRgba,
  nearestHighlightHex,
} from '$lib/features/reader/highlight/highlightColors';
import { normalizeHref } from '$lib/shared/sync/LocatorCodec';
import type { EpubChapterMeta } from '$lib/features/reader/viewer-epub/epubViewerHelpers';
import {
  sanitizeEpubHtml,
  stripFragment,
  extractFragment,
} from '$lib/features/reader/viewer-epub/epubViewerHelpers';
import { setReaderError } from '$lib/stores/readerErrorState.svelte';
import { logger } from '$lib/shared/logger/Logger';
import { createCoalescingRenderer } from '$lib/features/reader/viewer-epub/epubRenderCoalescer';
import { extractPageText } from '$lib/features/reader/viewer-epub/epubPageText';
import type { ReaderColumns } from '$lib/shared/types/settings';

// ─── Types ─────────────────────────────────────────────────────
export interface EpubChapterContent {
  index: number;
  html: string;
  mime: string;
  chapterBasePath: string;
  chapterPath: string;
}

export interface EpubMetadataExtract {
  title: string;
  author: string;
  language: string | null;
  publisher: string | null;
  toc: Array<{ index: number; id: string; label: string; href: string; depth?: number }>;
  spineHrefs: string[];
  chapters?: Array<{ index: number; id: string; label: string; href: string; depth?: number }>;
  spine_hrefs?: string[];
  totalChapters: number;
  total_chapters?: number;
  resourcesPath: string;
  resources_path?: string;
}

// ─── Reader CSS surface, re-exported ───────────────────────────
// The tables and the builder now live in `readerCssBuilder.ts`; this re-export
// keeps the existing import paths (the viewer barrel, `useEpubZoomTheme`, the
// tests) resolving without a second copy that could drift.
export { buildReaderOverrideCss, getThemeStyles, getThemeBgColor, getThemeScrollbarColor };
export type { ReaderCssOptions };

// ─── Pure helpers — exported for golden tests ──────────────────
export function resolveResourcePath(chapterPath: string, href: string): string {
  const chapterDir = chapterPath.includes('/')
    ? chapterPath.slice(0, chapterPath.lastIndexOf('/') + 1)
    : '';
  const parts = `${chapterDir}${href}`.split('/');
  const resolved: string[] = [];
  for (const part of parts) {
    if (part === '..') resolved.pop();
    else if (part !== '.' && part !== '') resolved.push(part);
  }
  return resolved.join('/');
}

export function toAssetUrl(resourcesPath: string, resourcePath: string): string {
  const normalized = resourcePath.replace(/\\/g, '/');
  const base = resourcesPath.replace(/\\/g, '/').replace(/\/$/, '');
  return `${convertFileSrc(`${base}/${normalized}`)}`;
}

/**
 * Scan the chapter HTML for `@font-face` rules whose `src:` points to a
 * local font file. Returns resolved `asset://` URLs for HEAD probing.
 */
export function collectFontFaceAssetUrls(
  html: string,
  chapterPath: string,
  resourcesPath: string,
): string[] {
  if (!/font-face/i.test(html)) return [];
  const urls = new Set<string>();
  const fontExt = /\.(ttf|otf|woff2?|eot)(\?|$|#)/i;
  const urlPattern = /url\(\s*(['"]?)([^'")]+)\1\s*\)/gi;
  const styleBlockPattern = /<style\b[^>]*>([\s\S]*?)<\/style>/gi;
  const normalizedChapter = chapterPath.replace(/\\/g, '/');

  const collectFromCss = (cssText: string): void => {
    if (!/font-face/i.test(cssText)) return;
    let match: RegExpExecArray | null;
    urlPattern.lastIndex = 0;
    while ((match = urlPattern.exec(cssText)) !== null) {
      const rawUrl = match[2];
      if (
        !rawUrl ||
        rawUrl.startsWith('http') ||
        rawUrl.startsWith('data:') ||
        rawUrl.startsWith('asset:') ||
        rawUrl.startsWith('#') ||
        rawUrl.startsWith('local(')
      )
        continue;
      if (!fontExt.test(rawUrl)) continue;
      const resourcePath = resolveResourcePath(normalizedChapter, rawUrl);
      urls.add(toAssetUrl(resourcesPath, resourcePath));
    }
  };

  let styleMatch: RegExpExecArray | null;
  while ((styleMatch = styleBlockPattern.exec(html)) !== null) {
    collectFromCss(styleMatch[1] ?? '');
  }
  return Array.from(urls);
}

/**
 * HEAD-probe a batch of asset URLs and return the set that didn't respond OK.
 * Any error (network, 4xx, 5xx) is treated as "missing".
 */
export async function probeMissingFontUrls(urls: string[]): Promise<Set<string>> {
  const missing = new Set<string>();
  if (urls.length === 0) return missing;
  const results = await Promise.allSettled(
    urls.map(async (url) => {
      try {
        const res = await fetch(url, { method: 'HEAD' });
        if (!res.ok) throw new Error(`status ${res.status}`);
      } catch {
        throw new Error('missing');
      }
    }),
  );
  urls.forEach((url, i) => {
    if (results[i].status === 'rejected') missing.add(url);
  });
  return missing;
}

/**
 * Drop `@font-face` rules from a CSS string whose rewritten `src:` URL
 * appears in `missingFonts`.
 */
export function stripMissingFontFaces(cssText: string, missingFonts: Set<string>): string {
  if (missingFonts.size === 0) return cssText;
  return cssText.replace(/@font-face\s*\{[^{}]*\}/gi, (rule) => {
    const urlMatch = rule.match(/url\(\s*(['"]?)([^'")]+)\1\s*\)/i);
    if (!urlMatch) return rule;
    if (missingFonts.has(urlMatch[2])) return '';
    return rule;
  });
}

const HTML_VOID_ELEMENTS = new Set([
  'area',
  'base',
  'br',
  'col',
  'embed',
  'hr',
  'img',
  'input',
  'link',
  'meta',
  'param',
  'source',
  'track',
  'wbr',
]);

const PROTECTED_OR_SELF_CLOSING_TAG =
  /<!--[\s\S]*?-->|<(svg|math|script|style)\b(?:"[^"]*"|'[^']*'|[^'">/]|\/(?!>))*>[\s\S]*?<\/\1\s*>|<([a-zA-Z][a-zA-Z0-9:-]*)((?:\s(?:"[^"]*"|'[^']*'|[^'">/]|\/(?!>))*)?)\s*\/>/gi;

/**
 * Expand XHTML self-closing non-void tags (e.g. `<a id="ch1"/>`, `<div/>`) into
 * explicit open/close pairs before parsing as `text/html`. HTML5 ignores the
 * trailing `/` on non-void elements, which otherwise causes `<a id="..."/>` or
 * `<div/>` to swallow the rest of the chapter and corrupt geometry and CFIs.
 * Preserves HTML5 void elements, comments, and `<svg>`/`<math>`/`<script>`/`<style>` blocks.
 */
export function expandSelfClosingNonVoidTags(html: string): string {
  if (!html.includes('/>')) return html;
  return html.replace(
    PROTECTED_OR_SELF_CLOSING_TAG,
    (
      match,
      _protectedTag: string | undefined,
      tag: string | undefined,
      attrs: string | undefined,
    ) => {
      if (!tag) return match;
      if (HTML_VOID_ELEMENTS.has(tag.toLowerCase())) return match;
      const cleanedAttrs = attrs ? attrs.trimEnd() : '';
      return `<${tag}${cleanedAttrs}></${tag}>`;
    },
  );
}

// Theme tables and the override builder moved to `readerCssBuilder.ts` (U2 of
// `epub-css-followups`) — a pure move, hash-verified against
// `scripts/u1-css-fixture.json`. They are re-exported below so existing
// importers (`useEpubZoomTheme`, view tests, the barrel) keep resolving.

export function buildChapterSrcdoc(
  chapterData: EpubChapterContent,
  resourcesPath: string,
  spineHrefs: string[],
  currentChapterHref: string,
  chapterIndex: number,
  missingFonts: Set<string> = new Set(),
  readerCssOpts?: ReaderCssOptions,
  chapterTitle?: string | null,
  bookLanguage?: string | null,
): string {
  logger.debug('build srcdoc CHAPTER_INDEX', { chapterIndex, href: currentChapterHref }, 'reader');
  const sanitizedHtml = expandSelfClosingNonVoidTags(sanitizeEpubHtml(chapterData.html));
  const parser = new DOMParser();
  const doc = parser.parseFromString(sanitizedHtml, 'text/html');
  // U1: hyphens:auto needs a language. Chapters usually carry their own
  // lang; fall back to the OPF language so justification never hyphenates blind.
  if (!doc.documentElement.getAttribute('lang') && bookLanguage) {
    doc.documentElement.setAttribute('lang', bookLanguage);
  }
  for (const el of doc.querySelectorAll('[id="floatBarImgId"]')) el.remove();
  for (const el of doc.querySelectorAll('[src^="chrome-extension://"]')) el.remove();
  const chapterPath = chapterData.chapterPath.replace(/\\/g, '/');

  const baseUrl = chapterData.chapterBasePath
    ? toAssetUrl(resourcesPath, `${chapterData.chapterBasePath}/`)
    : toAssetUrl(resourcesPath, '');

  let baseEl = doc.querySelector('base');
  if (!baseEl) {
    baseEl = doc.createElement('base');
    doc.head.prepend(baseEl);
  }
  baseEl.setAttribute('href', baseUrl.endsWith('/') ? baseUrl : `${baseUrl}/`);

  for (const link of doc.querySelectorAll('link[rel="stylesheet"]')) {
    const href = link.getAttribute('href');
    if (!href || href.startsWith('http') || href.startsWith('data:')) continue;
    const resourcePath = resolveResourcePath(chapterPath, href);
    link.setAttribute('href', toAssetUrl(resourcesPath, resourcePath));
  }

  for (const el of doc.querySelectorAll('img, image, video, audio, source, object')) {
    const isSvgImage = el.tagName.toLowerCase() === 'image';
    const attrs = isSvgImage
      ? [el.getAttribute('href'), el.getAttribute('xlink:href')]
      : [el.getAttribute('src')];
    const src = attrs.find(
      (s) =>
        s &&
        !s.startsWith('http') &&
        !s.startsWith('data:') &&
        !s.startsWith('asset:') &&
        !s.startsWith('chrome-extension:') &&
        !s.startsWith('blob:') &&
        !s.startsWith('chrome:'),
    );
    if (!src) continue;
    const resourcePath = resolveResourcePath(chapterPath, src);
    const assetUrl = toAssetUrl(resourcesPath, resourcePath);
    if (isSvgImage) {
      if (el.getAttribute('href') === src) el.setAttribute('href', assetUrl);
      else el.setAttribute('xlink:href', assetUrl);
    } else {
      el.setAttribute('src', assetUrl);
    }
  }

  for (const styleEl of doc.querySelectorAll('style')) {
    let cssText = styleEl.textContent ?? '';
    if (!cssText.includes('url(')) continue;
    cssText = cssText.replace(
      /url\(\s*(['"]?)([^'")]+)\1\s*\)/gi,
      (_match, quote: string, rawUrl: string) => {
        if (
          rawUrl.startsWith('http') ||
          rawUrl.startsWith('data:') ||
          rawUrl.startsWith('asset:') ||
          rawUrl.startsWith('#')
        ) {
          return `url(${quote}${rawUrl}${quote})`;
        }
        const resourcePath = resolveResourcePath(chapterPath, rawUrl);
        return `url(${quote}${toAssetUrl(resourcesPath, resourcePath)}${quote})`;
      },
    );
    if (missingFonts.size > 0) {
      cssText = stripMissingFontFaces(cssText, missingFonts);
    }
    styleEl.textContent = cssText;
  }

  // An image-only spine document (a plate, a cover, a two-map spread) must not
  // be laid out inside the prose measure — see `epubImageFit.ts` for the
  // measurement behind this. Decided from the parsed DOM so the stylesheet is
  // written once, before the srcdoc is handed to the frame.
  const imageOnly = isImageOnlyDocument(doc);
  markChapterImages(doc);
  // Tag empty/whitespace-only Calibre spacer paragraphs without removing DOM
  // nodes so every CFI index stays byte-identical.
  if (doc.body) {
    for (const p of doc.body.querySelectorAll('p')) {
      if (p.querySelector('img, svg, video, audio, object, iframe, hr, table, canvas')) continue;
      if (/^[\s\u00A0]*$/.test(p.textContent ?? '')) {
        p.setAttribute('data-nexo-spacer', 'true');
      }
    }
  }
  // Reader overrides — use provided opts or fall back to defaults (for golden tests)
  const cssOpts = readerCssOpts ?? {
    fontSize: 100,
    zoomLevel: 100,
    themeMode: 'paper',
    publisherStyles: true,
    lineHeight: 1.8,
    letterSpacing: 0,
    paragraphSpacing: 0.5,
    textAlign: 'left',
    direction: 'ltr',
    hyphenation: true,
    margins: { top: 2.5, bottom: 2.5, left: 2, right: 2 },
    fontFamily: 'serif',
    columns: 'one',
  };
  let readerCss = buildReaderOverrideCss(
    imageOnly ? { ...cssOpts, layout: 'image-only' } : cssOpts,
  );
  // Inject the self-hosted faces first: without them a pick like "Literata"
  // resolves to nothing inside this document and silently falls back to serif.
  readerCss = `${buildReaderFontFaceCss()}\n${readerCss}`;
  // The book's own face is `''`; only an explicit pick emits an override, so
  // "Predeterminada" truly means "do not touch the book". The old check
  // (`!== 'serif'`) skipped every curated serif and also swallowed the empty
  // value once the viewer coerced it to 'serif'.
  const userFont = (cssOpts.fontFamily ?? '').trim();
  if (userFont) {
    readerCss += `
        body, body p, body div, body span, body li, body h1, body h2, body h3, body h4, body h5, body h6 {
          font-family: ${userFont}, serif !important;
        }
      `;
  }

  let readerStyle = doc.getElementById('nexo-reader-overrides');
  if (!readerStyle) {
    readerStyle = doc.createElement('style');
    readerStyle.id = 'nexo-reader-overrides';
    doc.head.appendChild(readerStyle);
  }
  readerStyle.textContent = readerCss;

  const highlightStyle = doc.createElement('style');
  highlightStyle.id = 'nexo-highlight-styles';
  highlightStyle.textContent = HIGHLIGHT_COLORS.map(
    (color) =>
      `::highlight(epub-hl-${color.label}) { background-color: ${highlightFillRgba(nearestHighlightHex(color.hex), 0.4)}; }`,
  ).join('\n');
  doc.head.appendChild(highlightStyle);

  // Strip all <script> tags from the EPUB chapter HTML and emit ZERO inline
  // executable <script> tags in `about:srcdoc`. Under Tauri's strict production
  // CSP (`default-src 'self'`), any inline script in `about:srcdoc` is blocked,
  // and off-screen page measurement (`sandbox="allow-same-origin"`) logs
  // script-blocked errors for every <script> tag present. The chapter runtime
  // (CFI bridge, quote, highlight overlay, dictionary marks, resize, selection,
  // pagination keys, error forwarding) is mounted directly from the parent ES
  // module on `iframe.onload` via `mountEpubChapterRuntime`.
  void spineHrefs;
  void chapterTitle;
  for (const script of doc.querySelectorAll('script')) {
    script.remove();
  }

  return `<!DOCTYPE html>\n${doc.documentElement.outerHTML}`;
}

// ─── Stateful composable ───────────────────────────────────────
export type EpubRenderDeps = {
  getIframeEl: () => HTMLIFrameElement | null;
  getZoomContainerEl: () => HTMLDivElement | null;
  getMetadata: () => EpubMetadataExtract | null;
  getSpineHrefs: () => string[];
  getToc: () => EpubChapterMeta[];
  /** Spine document for a reading-order position (see `epubReadingOrder.ts`). */
  spineIndexForOrder: (orderIndex: number) => number;
  getBookId: () => string;
  getResourcesPath: () => string;
  getZoomLevel: () => number;
  getFontSize: () => number;
  getFontFamily: () => string;
  getThemeMode: () => string;
  getPublisherStyles?: () => boolean;
  getLineHeight: () => number;
  getLetterSpacing: () => number;
  getParagraphSpacing: () => number;
  getTextAlign: () => string;
  getDirection: () => string;
  getHyphenation: () => boolean;
  getMargins: () => { top: number; bottom: number; left: number; right: number };
  /**
   * The page box when paginated mode is active, `null` in scrolling mode. The
   * override builder takes it directly, so the stylesheet and the pinned iframe
   * height can never disagree about what a page is.
   */
  getPageBox?: () => { width: number; height: number } | null;
  getColumns?: () => ReaderColumns;
  getCurrentChapterIndex: () => number;
  setCurrentChapterIndex: (v: number) => void;
  getCurrentSpineIndex: () => number;
  getPendingFragment: () => string | null;
  setPendingFragment: (v: string | null) => void;
  getPendingCfiScroll: () => string | null;
  setPendingCfiScroll: (v: string | null) => void;
  getLastRenderedChapter: () => number;
  setLastRenderedChapter: (v: number) => void;
  getTotalChapters: () => number;
  getIframeContentHeight: () => number;
  setIframeContentHeight: (v: number) => void;
  /**
   * The plain text of the chapter currently on screen, for the translation
   * language fallback. Written once per committed chapter render (see
   * `runChapterRender`) and REPLACED, never appended, so it always describes one
   * chapter. `''` means "no page text" — an image-only plate, or no chapter yet.
   */
  getPageText: () => string;
  setPageText: (v: string) => void;
  scrollToCfi: (cfi: string) => void;
  scrollToFragment: (fragment: string) => void;
  emitPreciseLocation: () => void;
  setError: (msg: string) => void;
};

export function createEpubRender(deps: EpubRenderDeps): {
  iframeContentHeight: number;
  getEpoch(): number;
  getCurrentRenderIndex(): number | null;
  syncIframeHeight(): void;
  iframeContentHeightValue(): number;
  buildReaderOverrideCss(): string;
  refreshReaderStyles(): void;
  renderChapter(index: number): Promise<void>;
  buildMeasureSrcdoc(index: number): Promise<string | null>;
  cleanup(): void;
  pageText(): string;
  resolveResourcePath: typeof resolveResourcePath;
  toAssetUrl: typeof toAssetUrl;
  collectFontFaceAssetUrls: typeof collectFontFaceAssetUrls;
  probeMissingFontUrls: typeof probeMissingFontUrls;
  stripMissingFontFaces: typeof stripMissingFontFaces;
  getThemeStyles: typeof getThemeStyles;
  getThemeBgColor: typeof getThemeBgColor;
  getThemeScrollbarColor: typeof getThemeScrollbarColor;
  buildChapterSrcdoc: typeof buildChapterSrcdoc;
  buildReaderOverrideCssPure: typeof buildReaderOverrideCss;
} {
  // The index the *latest* request asked for. A render that is in flight when a
  // newer request arrives is superseded: its result must not be committed, or
  // the page field jumps forward to the newest destination and then back to
  // the older one as the stale render finishes. `currentRenderIndex` tracks
  // "started"; `requestedIndex` tracks "wanted", and a commit needs both to
  // agree.
  let requestedIndex: number | null = null;

  // Epoch guard — plain vars NOT $state (prevents ping-pong BUILD v4)
  let renderEpoch = 0;
  let detachChapterRuntime: (() => void) | null = null;
  let markReadyTimer: ReturnType<typeof setTimeout> | null = null;
  const chapterCache = createChapterCache((bookId, chapterIndex) =>
    invoke<EpubChapterContent>('get_epub_chapter', { bookId, chapterIndex }),
  );
  const probeFonts = createFontProbeMemo(probeMissingFontUrls);
  let currentRenderIndex: number | null = null;
  // iframeContentHeight is owned externally (viewer $state) to keep template reactive
  let internalHeight = $state(deps.getIframeContentHeight());
  // Keep internal in sync if external changes outside render (e.g. reset)
  $effect(() => {
    void deps.getIframeContentHeight();
    internalHeight = deps.getIframeContentHeight();
  });

  function getEpoch(): number {
    return renderEpoch;
  }

  function getCurrentRenderIndex(): number | null {
    return currentRenderIndex;
  }

  function syncIframeHeight(): void {
    // Paginated mode pins the iframe to the page box; measuring the content
    // height here would unbind the column box and collapse the chapter back to
    // a single tall column. The viewer owns the height in that mode.
    if (currentPageBox()) return;
    const iframeEl = deps.getIframeEl();
    if (!iframeEl?.contentDocument) return;
    const doc = iframeEl.contentDocument;
    const docEl = doc.documentElement;
    const body = doc.body;
    if (!docEl || !body) return;
    const height = Math.max(docEl.scrollHeight, body.scrollHeight);
    const next = height > 0 ? height : 0;
    internalHeight = next;
    deps.setIframeContentHeight(next);
  }

  function iframeContentHeightValue(): number {
    return internalHeight;
  }

  /**
   * The plain text of the chapter on screen, as published by the last committed
   * render. Empty until a chapter with prose has rendered.
   */
  function pageText(): string {
    return deps.getPageText();
  }

  /** The page box in paginated mode, `null` in scrolling mode. */
  function currentPageBox(): { width: number; height: number } | null {
    // `untrack`: the box is layout state, not a reactive input to the render
    // pipeline. Reading it as a tracked dependency inside the viewer's style
    // effect closes a loop with the effect that publishes a freshly measured
    // box, and Svelte aborts with `effect_update_depth_exceeded` (reproduced
    // live before this guard). The pipeline only needs the value at the moment
    // it builds the stylesheet.
    return untrack(() => deps.getPageBox?.() ?? null);
  }

  function buildReaderOverrideCssLocal(): string {
    const iframeDoc = deps.getIframeEl()?.contentDocument ?? null;
    return buildReaderOverrideCss({
      fontSize: deps.getFontSize(),
      zoomLevel: deps.getZoomLevel(),
      themeMode: deps.getThemeMode(),
      publisherStyles: deps.getPublisherStyles?.() ?? true,
      lineHeight: deps.getLineHeight(),
      letterSpacing: deps.getLetterSpacing(),
      paragraphSpacing: deps.getParagraphSpacing(),
      textAlign: deps.getTextAlign(),
      direction: deps.getDirection(),
      hyphenation: deps.getHyphenation(),
      margins: deps.getMargins(),
      fontFamily: deps.getFontFamily(),
      pagination: currentPageBox(),
      columns: deps.getColumns?.() ?? 'one',
      // Derived from the live document, not from render-time state: this builder
      // runs again on every settings, zoom and theme change, and it REPLACES
      // the whole `<style>` text. Omitting the layout there measured as the
      // image-only release being undone the moment the reader touched a
      // control — the prose measure came back and the two-map spread shrank
      // again. The document on screen is the authority on whether it is a plate.
      layout: isImageOnlyDocument(iframeDoc) ? 'image-only' : 'prose',
    });
  }

  /**
   * Overrides plus the self-hosted `@font-face` set, for the refresh path.
   * The faces must ride every write: this function replaces the whole
   * `<style>` text, so omitting them would drop the fonts on any setting change.
   */
  function buildReaderOverridesWithFontFaces(): string {
    return `${buildReaderFontFaceCss()}\n${buildReaderOverrideCssLocal()}`;
  }

  function refreshReaderStyles(): void {
    const iframeEl = deps.getIframeEl();
    if (!iframeEl?.contentDocument) return;
    const doc = iframeEl.contentDocument;
    const head = doc.head;
    if (!head) return;
    let readerStyle = doc.getElementById('nexo-reader-overrides');
    if (!readerStyle) {
      readerStyle = doc.createElement('style');
      readerStyle.id = 'nexo-reader-overrides';
      head.appendChild(readerStyle);
    }
    let css = buildReaderOverridesWithFontFaces();
    // Same contract as the srcdoc path: `''` leaves the book's face alone.
    const userFont = deps.getFontFamily().trim();
    if (userFont) {
      css += `
        body, body p, body div, body span, body li, body h1, body h2, body h3, body h4, body h5, body h6 {
          font-family: ${userFont}, serif !important;
        }
      `;
    }
    readerStyle.textContent = css;
    applyImagePlateZoom(doc);
    syncIframeHeight();
  }

  /**
   * Applies the reader's zoom to an image-only chapter's plates as a pixel width
   * per image, and clears it everywhere else.
   *
   * ## Why pixels and not a stylesheet percentage
   *
   * The zoom is a multiple of each plate's OWN `naturalWidth`; a percentage in
   * the stylesheet is a multiple of the publisher's wrapper instead, so it is
   * wrong by the wrapper/source ratio — measured on the two-map spread as
   * `width: 75%` rendering 729px for a 504px plate. `naturalWidth` is only
   * known once the image has loaded, so the value has to be written into the
   * live document rather than generated with the rest of the CSS. The CSS half
   * of this contract is `buildImagePlateZoomCss` (it removes every percentage
   * bound that would otherwise clamp the stated width).
   *
   * ## Why it runs on EVERY rebuild
   *
   * `refreshReaderStyles()` REPLACES the whole `<style>` text on every settings,
   * zoom and theme change, and a chapter re-render replaces the document
   * outright. The exact bug happened one change ago with `layout`: a value
   * captured at render time vanished on the first control touch. So this is
   * recomputed here, from the same live zoom the prose path reads, and at 100%
   * it REMOVES the inline width instead of writing one — the natural-size render
   * must be reachable again, not stale.
   *
   * `isImageOnlyDocument` is asked of the live document for the same reason
   * {@link buildReaderOverrideCssLocal} asks it: the document on screen is the
   * authority on whether it is a plate.
   */
  function applyImagePlateZoom(doc: Document): void {
    // `getFontSize()` is a percentage (`100`), so the product is percent-of-
    // percent: multiplying by `zoomLevel` and dividing by 100 yields the
    // reader's zoom in percent, which is what the pure helper takes.
    applyImagePlateZoomToDocument(doc, (deps.getFontSize() * deps.getZoomLevel()) / 100);
  }

  /** The stylesheet inputs as they stand, for a render or a measurement. */
  function readerCssOptsNow(): ReaderCssOptions {
    return {
      fontSize: deps.getFontSize(),
      zoomLevel: deps.getZoomLevel(),
      themeMode: deps.getThemeMode(),
      publisherStyles: deps.getPublisherStyles?.() ?? true,
      lineHeight: deps.getLineHeight(),
      letterSpacing: deps.getLetterSpacing(),
      paragraphSpacing: deps.getParagraphSpacing(),
      textAlign: deps.getTextAlign(),
      direction: deps.getDirection(),
      hyphenation: deps.getHyphenation(),
      margins: deps.getMargins(),
      fontFamily: deps.getFontFamily(),
      pagination: currentPageBox(),
      columns: deps.getColumns?.() ?? 'one',
    };
  }

  /**
   * The document for reading-order `index` exactly as a render would build it —
   * same HTML, same stylesheet, same page box — without touching the frame on
   * screen or any render state. Used to count the pages of a chapter's other
   * documents off-screen. Null when the position is out of range or the book is
   * not open.
   */
  async function buildMeasureSrcdoc(index: number): Promise<string | null> {
    const metadata = deps.getMetadata();
    if (!metadata) return null;
    const spineIndex = deps.spineIndexForOrder(index);
    const spineHrefs = deps.getSpineHrefs();
    if (index < 0 || spineIndex < 0 || (spineHrefs.length > 0 && spineIndex >= spineHrefs.length)) {
      return null;
    }
    const tocEntry = deps.getToc().find((candidate) => candidate.index === spineIndex);
    const chapterData = await chapterCache.get(deps.getBookId(), spineIndex);
    const chapterHref = normalizeHref(
      stripFragment(tocEntry?.href ?? '') || spineHrefs[spineIndex] || '',
    );
    const missingFonts = await probeFonts(
      collectFontFaceAssetUrls(chapterData.html, chapterData.chapterPath, metadata.resourcesPath),
    );
    return buildChapterSrcdoc(
      chapterData,
      metadata.resourcesPath,
      spineHrefs,
      chapterHref,
      spineIndex,
      missingFonts,
      readerCssOptsNow(),
      tocEntry?.label ?? null,
      metadata.language ?? null,
    );
  }

  function prefetchChapter(spineIndex: number, resourcesPath: string): void {
    if (spineIndex < 0 || spineIndex >= deps.getSpineHrefs().length) return;
    chapterCache
      .get(deps.getBookId(), spineIndex)
      .then((next) =>
        probeFonts(collectFontFaceAssetUrls(next.html, next.chapterPath, resourcesPath)),
      )
      .catch(() => {});
  }

  async function runChapterRender(index: number): Promise<void> {
    const metadata = deps.getMetadata();
    const iframeEl = deps.getIframeEl();
    if (!metadata || !iframeEl) return;
    const myEpoch = ++renderEpoch;
    // `index` is a position in the reading order, not an outline index: the
    // order is the only space the navigator hands out, and a chapter body the
    // NCX never names has no outline index at all. Convert once, here.
    const spineIndex = deps.spineIndexForOrder(index);
    const tocLength = deps.getToc().length;
    const spineHrefCount = deps.getSpineHrefs().length;
    // An order position can still arrive before the spine is readable (-1), and
    // a hand-driven position can be negative or past the end. What must NEVER
    // reach Rust is a negative spine index or one outside the spine range.
    if (index < 0 || spineIndex < 0 || (spineHrefCount > 0 && spineIndex >= spineHrefCount)) {
      logger.warn(
        'epub-hl: renderChapter index out of range',
        { index, spineIndex, tocLen: tocLength, spineHrefCount },
        'reader',
      );
      return;
    }
    currentRenderIndex = index;
    const tocEntry = deps.getToc().find((candidate) => candidate.index === spineIndex);
    const tocHrefForLog = tocEntry?.href ?? '';
    const spineHrefForLog = deps.getSpineHrefs()[spineIndex] ?? `(spine ${spineIndex})`;
    const frag = deps.getPendingFragment() ?? extractFragment(tocHrefForLog);
    logger.debug(
      'epub-hl: renderChapter called',
      {
        orderIndex: index,
        spineIndex,
        epoch: myEpoch,
        spineHrefCount: deps.getSpineHrefs().length,
        chapterHref: tocHrefForLog,
        spineHref: spineHrefForLog,
        fragment: frag ?? '(none)',
      },
      'reader',
    );
    if (spineIndex !== index) {
      logger.debug(
        'epub-toc: renderChapter toc -> spine',
        { tocIndex: index, spineIndex, href: tocHrefForLog },
        'reader',
      );
    }

    try {
      const chapterData = await chapterCache.get(deps.getBookId(), spineIndex);

      if (myEpoch !== renderEpoch || currentRenderIndex !== index || requestedIndex !== index) {
        logger.debug(
          'epub-hl: renderChapter stale abort before srcdoc',
          { index, epoch: myEpoch, current: renderEpoch, requested: requestedIndex },
          'reader',
        );
        return;
      }

      deps.setCurrentChapterIndex(index);
      internalHeight = 0;
      deps.setIframeContentHeight(0);
      // The page text for the translation fallback, extracted from the HTML
      // already fetched above — not from the live document, which does not exist
      // until the iframe loads and may by then belong to a chapter the reader has
      // left. Written here, past the stale guard, so it is replaced exactly when
      // a chapter truly commits and never appended.
      deps.setPageText(extractPageText(chapterData.html));

      const spineHrefs = deps.getSpineHrefs();
      const tocHrefRaw = tocEntry?.href ?? '';
      const chapterHref = normalizeHref(stripFragment(tocHrefRaw) || spineHrefs[spineIndex] || '');
      const fontUrls = collectFontFaceAssetUrls(
        chapterData.html,
        chapterData.chapterPath,
        metadata.resourcesPath,
      );
      const missingFonts = await probeFonts(fontUrls);
      const readerCssOpts = readerCssOptsNow();
      const srcdoc = buildChapterSrcdoc(
        chapterData,
        metadata.resourcesPath,
        spineHrefs,
        chapterHref,
        spineIndex,
        missingFonts,
        readerCssOpts,
        tocEntry?.label ?? null,
        metadata.language ?? null,
      );

      if (markReadyTimer) {
        clearTimeout(markReadyTimer);
        markReadyTimer = null;
      }
      detachChapterRuntime?.();
      detachChapterRuntime = null;

      iframeEl.onload = () => {
        detachChapterRuntime?.();
        detachChapterRuntime = mountEpubChapterRuntime(iframeEl, {
          spineHrefs,
          chapterHref,
          chapterIndex: spineIndex,
          chapterTitle: tocEntry?.label ?? null,
        });
        syncIframeHeight();
        const zoomContainerEl = deps.getZoomContainerEl();
        if (zoomContainerEl) zoomContainerEl.scrollTop = 0;
        const maxRetries = 25;
        const interval = 20;
        let attempt = 0;
        function markReady(): void {
          if (myEpoch !== renderEpoch || currentRenderIndex !== index || requestedIndex !== index) {
            logger.debug(
              'epub-hl: markReady stale epoch',
              {
                epoch: myEpoch,
                current: renderEpoch,
                index,
                currentRenderIndex,
                requestedIndex,
              },
              'reader',
            );
            return;
          }
          const win = iframeEl?.contentWindow as
            | (Window & {
                __cfiBridge?: { setSpine: (h: string[]) => void };
                __epubHighlightOverlay?: {
                  render: (h: unknown[], chapterHref: string, idx: number) => void;
                  isReady?: () => boolean;
                };
              })
            | null;
          const bridgeReady = !!win?.__cfiBridge && typeof win.__cfiBridge.setSpine === 'function';
          const overlayReady = !!win?.__epubHighlightOverlay;
          if (bridgeReady && overlayReady) {
            try {
              win!.__cfiBridge!.setSpine(spineHrefs);
            } catch (e) {
              logger.warn(
                'epub-cfi: failed to re-init iframe on load',
                { error: e instanceof Error ? e.message : String(e) },
                'reader',
              );
            }
            deps.setLastRenderedChapter(index);
            // Restore BEFORE publishing the location. Publishing first saved the
            // top of the freshly loaded document as the reading position, so a
            // restore that then failed lost the reader's place for good.
            // A CFI restore takes precedence over any queued fragment so
            // `scrollToFragment`'s nested rAFs never pull `scrollLeft` back to
            // the start of a multi-chapter spine file.
            const pendingCfi = deps.getPendingCfiScroll();
            const pendingFrag = deps.getPendingFragment();
            if (pendingCfi) {
              if (pendingFrag) deps.setPendingFragment(null);
              requestAnimationFrame(() => {
                deps.scrollToCfi(pendingCfi);
                requestAnimationFrame(deps.emitPreciseLocation);
              });
            } else if (pendingFrag) {
              requestAnimationFrame(() => deps.scrollToFragment(pendingFrag));
            } else {
              requestAnimationFrame(() => {
                requestAnimationFrame(deps.emitPreciseLocation);
              });
            }
            return;
          }
          if (attempt++ < maxRetries) {
            markReadyTimer = setTimeout(markReady, interval);
          } else {
            logger.warn(
              'epub-hl: onload markReady timed out',
              { bridgeReady, overlayReady },
              'reader',
            );
            try {
              if (bridgeReady) win!.__cfiBridge!.setSpine(spineHrefs);
            } catch {}
            deps.setLastRenderedChapter(index);
            const pendingCfi2 = deps.getPendingCfiScroll();
            const pendingFrag2 = deps.getPendingFragment();
            if (pendingCfi2) {
              if (pendingFrag2) deps.setPendingFragment(null);
              requestAnimationFrame(() => {
                deps.scrollToCfi(pendingCfi2);
                requestAnimationFrame(deps.emitPreciseLocation);
              });
            } else if (pendingFrag2) {
              requestAnimationFrame(() => deps.scrollToFragment(pendingFrag2));
            } else {
              requestAnimationFrame(() => {
                requestAnimationFrame(deps.emitPreciseLocation);
              });
            }
          }
        }
        markReady();
      };
      iframeEl.srcdoc = srcdoc;
      prefetchChapter(spineIndex + 1, metadata.resourcesPath);
      prefetchChapter(spineIndex - 1, metadata.resourcesPath);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      deps.setError(msg);
      setReaderError(msg);
    }
  }

  // Single-flight, latest-wins: a burst of navigation requests collapses to one
  // render of the destination, while the first request still runs immediately.
  // See `epubRenderCoalescer.ts` for the contract; `runChapterRender` is the
  // unit of work it schedules.
  const coalescer = createCoalescingRenderer(runChapterRender, (err) => {
    logger.warn(
      'epub-hl: coalesced render failed',
      { error: err instanceof Error ? err.message : String(err) },
      'reader',
    );
  });

  /**
   * Schedules a render of `index`. Resolves once the render pipeline for this
   * request has settled (including any coalesced follow-up that superseded it),
   * so an awaiting caller never observes a half-scheduled burst.
   */
  async function renderChapter(index: number): Promise<void> {
    // Record the wanted destination *before* scheduling: a render already in
    // flight now sees `requestedIndex !== index` and discards its result instead
    // of committing a chapter the reader has already moved past.
    requestedIndex = index;
    coalescer.request(index);
    await coalescer.idle();
  }

  function cleanup(): void {
    renderEpoch += 1;
    if (markReadyTimer) {
      clearTimeout(markReadyTimer);
      markReadyTimer = null;
    }
    detachChapterRuntime?.();
    detachChapterRuntime = null;
    const iframeEl = deps.getIframeEl();
    if (iframeEl) {
      iframeEl.onload = null;
    }
  }

  return {
    get iframeContentHeight(): number {
      return internalHeight;
    },
    set iframeContentHeight(v: number) {
      internalHeight = v;
      deps.setIframeContentHeight(v);
    },
    getEpoch,
    getCurrentRenderIndex,
    syncIframeHeight,
    iframeContentHeightValue,
    buildReaderOverrideCss: buildReaderOverrideCssLocal,
    refreshReaderStyles,
    renderChapter,
    buildMeasureSrcdoc,
    cleanup,
    pageText,
    // Re-export pure helpers for direct testing without composable
    resolveResourcePath,
    toAssetUrl,
    collectFontFaceAssetUrls,
    probeMissingFontUrls,
    stripMissingFontFaces,
    getThemeStyles,
    getThemeBgColor,
    getThemeScrollbarColor,
    buildChapterSrcdoc,
    buildReaderOverrideCssPure: buildReaderOverrideCss,
  };
}

export type EpubRenderState = ReturnType<typeof createEpubRender>;
