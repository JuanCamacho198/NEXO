/**
 * Pure EPUB link classification & spine resolution.
 *
 * Every `<a href>` click inside the chapter `about:srcdoc` iframe is intercepted
 * so the browser never navigates natively to `asset.localhost` (which would
 * break cross-origin access to `contentWindow` / `__cfiBridge`).
 */

import {
  extractFragment,
  normalizeHref,
  stripFragment,
} from '$lib/features/reader/viewer-epub/epubViewerHelpers';

export type ResolvedEpubLink =
  | {
      kind: 'same-chapter';
      href: string;
      fragment: string;
    }
  | {
      kind: 'cross-chapter';
      href: string;
      targetPath: string;
      targetSpineIndex: number;
      fragment: string | null;
    }
  | {
      kind: 'external';
      href: string;
      url: string;
    }
  | {
      kind: 'unresolved';
      href: string;
    };

const EXTERNAL_SCHEME_RE = /^(https?:|mailto:|tel:)/i;
const UNSAFE_SCHEME_RE = /^[a-z][a-z0-9+.-]*:/i;
const EPUB_OPS_NS = 'http://www.idpf.org/2007/ops';

function hasAttributeToken(value: string | null | undefined, token: string): boolean {
  if (!value) return false;
  return value.trim().toLowerCase().split(/\s+/).includes(token);
}

/**
 * True when an anchor carries EPUB 3 (`epub:type~="noteref"`) or DPUB-ARIA
 * (`role~="doc-noteref"`) footnote reference semantics.
 *
 * Checks both the literal HTML5 attribute name (`epub:type`, produced by
 * `DOMParser.parseFromString(..., 'text/html')`) and the XML namespace
 * (`http://www.idpf.org/2007/ops`, produced by XHTML parsers).
 */
export function isFootnoteReference(anchor: Element | null | undefined): boolean {
  if (!anchor) return false;
  if (hasAttributeToken(anchor.getAttribute('epub:type'), 'noteref')) return true;
  if (
    typeof anchor.getAttributeNS === 'function' &&
    hasAttributeToken(anchor.getAttributeNS(EPUB_OPS_NS, 'type'), 'noteref')
  ) {
    return true;
  }
  return hasAttributeToken(anchor.getAttribute('role'), 'doc-noteref');
}

function safeDecode(value: string): string {
  try {
    return decodeURIComponent(value);
  } catch {
    return value;
  }
}

function cleanPath(path: string): string {
  return normalizeHref(stripFragment(path))
    .replace(/^\.\/+/, '')
    .replace(/^\/+/, '');
}

function pathBasename(path: string): string {
  const idx = path.lastIndexOf('/');
  return idx >= 0 ? path.slice(idx + 1) : path;
}

/**
 * Resolve a relative EPUB href against the current chapter's path.
 * Mirrors `resolveResourcePath` in `useEpubRender.svelte.ts` without pulling
 * Svelte runes into pure link resolution.
 */
export function resolveRelativeEpubPath(chapterPath: string, hrefPath: string): string {
  const normalizedChapter = normalizeHref(stripFragment(chapterPath));
  const normalizedHref = normalizeHref(stripFragment(hrefPath));
  const chapterDir = normalizedChapter.includes('/')
    ? normalizedChapter.slice(0, normalizedChapter.lastIndexOf('/') + 1)
    : '';
  const raw = normalizedHref.startsWith('/')
    ? normalizedHref.slice(1)
    : `${chapterDir}${normalizedHref}`;
  const resolved: string[] = [];
  for (const part of raw.split('/')) {
    if (part === '..') resolved.pop();
    else if (part !== '.' && part !== '') resolved.push(part);
  }
  return resolved.join('/');
}

/**
 * Locate the 0-based spine index matching `targetPath` in `spineHrefs`.
 * Strategy: exact -> decoded exact -> suffix (OEBPS/Text prefix variance) ->
 * basename -> case-insensitive fallback. Returns `-1` when not found.
 */
export function findSpineIndexForHref(targetPath: string, spineHrefs: readonly string[]): number {
  const cleanedTarget = cleanPath(targetPath);
  if (!cleanedTarget || spineHrefs.length === 0) return -1;

  const decodedTarget = safeDecode(cleanedTarget);
  const normalizedSpine = spineHrefs.map((h) => cleanPath(h));
  const decodedSpine = normalizedSpine.map((h) => safeDecode(h));

  // 1. Exact match (raw or decoded)
  for (let i = 0; i < normalizedSpine.length; i++) {
    if (normalizedSpine[i] === cleanedTarget || decodedSpine[i] === decodedTarget) {
      return i;
    }
  }

  // 2. Suffix match (handles OEBPS/ or OPS/ prefix differences)
  for (let i = 0; i < decodedSpine.length; i++) {
    const candidate = decodedSpine[i]!;
    if (!candidate) continue;
    if (candidate.endsWith(`/${decodedTarget}`) || decodedTarget.endsWith(`/${candidate}`)) {
      return i;
    }
  }

  // 3. Basename match
  const targetBase = pathBasename(decodedTarget);
  if (targetBase) {
    for (let i = 0; i < decodedSpine.length; i++) {
      if (pathBasename(decodedSpine[i]!) === targetBase) {
        return i;
      }
    }
  }

  // 4. Case-insensitive fallback (exact, suffix, basename)
  const lowerTarget = decodedTarget.toLowerCase();
  const lowerBase = targetBase.toLowerCase();
  for (let i = 0; i < decodedSpine.length; i++) {
    const lowerCandidate = decodedSpine[i]!.toLowerCase();
    if (
      lowerCandidate === lowerTarget ||
      lowerCandidate.endsWith(`/${lowerTarget}`) ||
      lowerTarget.endsWith(`/${lowerCandidate}`)
    ) {
      return i;
    }
  }
  if (lowerBase) {
    for (let i = 0; i < decodedSpine.length; i++) {
      if (pathBasename(decodedSpine[i]!).toLowerCase() === lowerBase) {
        return i;
      }
    }
  }

  return -1;
}

/**
 * Classify a raw `<a href>` attribute value from the current EPUB chapter and
 * resolve internal targets against `spineHrefs`.
 */
export function resolveEpubLink(
  rawHref: string | null | undefined,
  currentChapterHref: string,
  spineHrefs: readonly string[],
  currentSpineIndex?: number,
): ResolvedEpubLink {
  const trimmed = (rawHref ?? '').trim();
  if (!trimmed) return { kind: 'unresolved', href: '' };

  if (EXTERNAL_SCHEME_RE.test(trimmed)) {
    return { kind: 'external', href: trimmed, url: trimmed };
  }

  // Reject non-http schemes like javascript:, data:, blob:, file:
  if (UNSAFE_SCHEME_RE.test(trimmed)) {
    return { kind: 'unresolved', href: trimmed };
  }

  if (trimmed.startsWith('#')) {
    const fragment = safeDecode(trimmed.slice(1)).trim();
    if (!fragment) return { kind: 'unresolved', href: trimmed };
    return { kind: 'same-chapter', href: trimmed, fragment };
  }

  const rawFragment = extractFragment(trimmed);
  const fragment = rawFragment ? safeDecode(rawFragment).trim() || null : null;
  const pathPart = stripFragment(trimmed);
  if (!pathPart) {
    return fragment
      ? { kind: 'same-chapter', href: trimmed, fragment }
      : { kind: 'unresolved', href: trimmed };
  }

  const targetPath = resolveRelativeEpubPath(currentChapterHref, pathPart);
  const targetSpineIndex = findSpineIndexForHref(targetPath, spineHrefs);
  if (targetSpineIndex < 0) {
    return { kind: 'unresolved', href: trimmed };
  }

  // Self-link to the current chapter with a fragment (e.g. `ch1.xhtml#fn1` while on `ch1.xhtml`)
  const isSameChapter =
    (typeof currentSpineIndex === 'number' && targetSpineIndex === currentSpineIndex) ||
    (currentChapterHref !== '' && cleanPath(currentChapterHref) === cleanPath(targetPath));

  if (isSameChapter && fragment) {
    return { kind: 'same-chapter', href: trimmed, fragment };
  }

  return {
    kind: 'cross-chapter',
    href: trimmed,
    targetPath,
    targetSpineIndex,
    fragment,
  };
}
