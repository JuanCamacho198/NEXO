/**
 * Where the reader is on an EPUB page, for the saved reading position and for
 * bookmarks.
 *
 *   - The position is the FIRST VISIBLE CHARACTER, not the start of the first
 *     visible text node. A paragraph that began on the previous page starts
 *     there, so its node-start CFI put "continue reading" (and a bookmark) one
 *     page early.
 *   - Whether a saved CFI is on the page being read shows the bookmark ribbon.
 *
 * The previous measure compared viewport-relative rects with a band in
 * document coordinates. Scrolling (the iframe never scrolls itself) the
 * two agree; paginated, the chapter root scrolls and they do not, so on the
 * k-th page of a document the "visible" node was the one on page 2k — measured:
 * left on page 11, reopened on page 18.
 *
 * Everything is measured in the chapter frame's own viewport coordinates, with
 * the reader's visible area mapped into them. That holds whichever element
 * scrolls (the parent container when scrolling, the chapter root when
 * paginated) and under the reader's zoom transform.
 */
import { collectVisibleTextNodes, type NodeRect } from './epubVisibleText';
import { isInlineColumnLayout } from './readerPagination';
import { locatorFromCfi, normalizeHref } from '$lib/shared/sync/LocatorCodec';

type CfiBridge = {
  rangeToCFI: (range: Range, href: string, doc: Document) => string | null;
  cfiToRange: (cfi: string, href: string, doc: Document) => Range | null;
};

export type Region = { left: number; top: number; right: number; bottom: number };
export type ReadingAxis = 'inline' | 'vertical';

export function intersects(rect: NodeRect, region: Region): boolean {
  return (
    rect.right > region.left &&
    rect.left < region.right &&
    rect.bottom > region.top &&
    rect.top < region.bottom
  );
}

/** A rect that comes entirely before the region in reading order. */
function isBefore(rect: NodeRect, region: Region, axis: ReadingAxis): boolean {
  return axis === 'inline' ? rect.right <= region.left : rect.bottom <= region.top;
}

/** A rect that comes entirely after the region in reading order. */
function isAfter(rect: NodeRect, region: Region, axis: ReadingAxis): boolean {
  return axis === 'inline' ? rect.left >= region.right : rect.top >= region.bottom;
}

/**
 * First character of a text node that is not before the visible region.
 * Characters run before → on screen → after, so a binary search finds it.
 */
export function firstVisibleCharOffset(
  length: number,
  rectOf: (offset: number) => NodeRect,
  region: Region,
  axis: ReadingAxis,
): number {
  let lo = 0;
  let hi = length - 1;
  let found = length - 1;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    if (isBefore(rectOf(mid), region, axis)) lo = mid + 1;
    else {
      found = mid;
      hi = mid - 1;
    }
  }
  return Math.max(0, found);
}

const asRect = (r: DOMRect): NodeRect => ({
  top: r.top,
  bottom: r.bottom,
  left: r.left,
  right: r.right,
});

/** The part of the chapter frame the reader can see, in the frame's viewport coordinates. */
export function visibleRegionOf(
  iframe: HTMLIFrameElement,
  container: HTMLElement | null,
): Region | null {
  const box = iframe.getBoundingClientRect();
  const scale = iframe.offsetWidth > 0 ? box.width / iframe.offsetWidth : 1;
  let region: Region = { left: 0, top: 0, right: iframe.clientWidth, bottom: iframe.clientHeight };
  if (container && scale > 0) {
    const c = container.getBoundingClientRect();
    region = {
      left: Math.max(region.left, (c.left - box.left) / scale),
      top: Math.max(region.top, (c.top - box.top) / scale),
      right: Math.min(region.right, (c.right - box.left) / scale),
      bottom: Math.min(region.bottom, (c.bottom - box.top) / scale),
    };
  }
  return region.right > region.left && region.bottom > region.top ? region : null;
}

export const readingAxisOf = (doc: Document): ReadingAxis =>
  isInlineColumnLayout(doc) ? 'inline' : 'vertical';

/** The first character on screen: its text node, that node's index among `nodes`, offset, and char totals. */
export function firstVisibleChar(
  doc: Document,
  region: Region,
  axis: ReadingAxis,
): {
  nodes: Text[];
  index: number;
  offset: number;
  chapterChars: number;
  charOffset: number;
} | null {
  const nodes = collectVisibleTextNodes(doc);
  if (nodes.length === 0) return null;
  const range = doc.createRange();

  // Binary search for the first text node that is not before the visible region.
  let lo = 0;
  let hi = nodes.length - 1;
  let firstNotBefore = nodes.length;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    range.selectNodeContents(nodes[mid]!);
    const rect = asRect(range.getBoundingClientRect());
    if (isBefore(rect, region, axis)) {
      lo = mid + 1;
    } else {
      firstNotBefore = mid;
      hi = mid - 1;
    }
  }

  for (let index = firstNotBefore; index < nodes.length; index += 1) {
    const node = nodes[index]!;
    range.selectNodeContents(node);
    const rect = asRect(range.getBoundingClientRect());
    if (intersects(rect, region)) {
      const offset = firstVisibleCharOffset(
        node.data.length,
        (i) => {
          range.setStart(node, i);
          range.setEnd(node, Math.min(i + 1, node.data.length));
          return asRect(range.getBoundingClientRect());
        },
        region,
        axis,
      );
      let chapterChars = 0;
      let prefixChars = 0;
      for (let i = 0; i < nodes.length; i += 1) {
        const len = nodes[i]!.data?.length ?? 0;
        if (i < index) prefixChars += len;
        chapterChars += len;
      }
      return { nodes, index, offset, chapterChars, charOffset: prefixChars + offset };
    }
    if (isAfter(rect, region, axis)) break;
  }
  return null;
}

/** A CFI's range widened to one character, so a caret position still has a box. */
export function measurableRange(range: Range): Range {
  if (range.collapsed && range.startContainer.nodeType === Node.TEXT_NODE) {
    const text = range.startContainer as Text;
    range.setEnd(text, Math.min(range.startOffset + 1, text.data.length));
  }
  return range;
}

export function createEpubBookmarkProbe(deps: {
  getIframeEl: () => HTMLIFrameElement | null;
  getScrollContainerEl: () => HTMLElement | null;
  getSpineHrefs: () => string[];
  getChapterHref: () => string;
}): {
  /** CFI of the first character on screen, or null when no chapter is showing. */
  cfiAtPageTop(): string | null;
  /** True when the bookmark's CFI is in the chapter on screen and visible. */
  isCfiOnScreen(cfi: string | null | undefined): boolean;
} {
  function frame(): {
    doc: Document;
    bridge: CfiBridge;
    href: string;
    region: Region;
    axis: ReadingAxis;
  } | null {
    const iframe = deps.getIframeEl();
    const doc = iframe?.contentDocument;
    const bridge = (iframe?.contentWindow as (Window & { __cfiBridge?: CfiBridge }) | null)
      ?.__cfiBridge;
    const href = normalizeHref(deps.getChapterHref());
    if (!iframe || !doc || !bridge || !href) return null;
    const region = visibleRegionOf(iframe, deps.getScrollContainerEl());
    return region ? { doc, bridge, href, region, axis: readingAxisOf(doc) } : null;
  }

  function cfiAtPageTop(): string | null {
    const f = frame();
    if (!f) return null;
    const hit = firstVisibleChar(f.doc, f.region, f.axis);
    if (!hit) return null;
    const node = hit.nodes[hit.index]!;
    const range = f.doc.createRange();
    range.setStart(node, hit.offset);
    range.setEnd(node, Math.min(hit.offset + 1, node.data.length));
    return f.bridge.rangeToCFI(range, f.href, f.doc);
  }

  function isCfiOnScreen(cfi: string | null | undefined): boolean {
    if (!cfi || !cfi.startsWith('epubcfi(')) return false;
    const f = frame();
    if (!f) return false;
    // A CFI from another chapter would resolve against this document's tree.
    const cfiHref = locatorFromCfi(deps.getSpineHrefs(), cfi, null)?.href;
    if (!cfiHref || normalizeHref(cfiHref) !== f.href) return false;
    const range = f.bridge.cfiToRange(cfi, f.href, f.doc);
    if (!range) return false;
    return intersects(asRect(measurableRange(range).getBoundingClientRect()), f.region);
  }

  return { cfiAtPageTop, isCfiOnScreen };
}
