// @ts-check
//
// Outline resolution for the PDF.js viewer.
//
// Pure apart from the injected `doc`: no `document`, no `window`, no bridge. A
// document's outline is a tree of destinations; each entry resolves to a 1-based
// page or is dropped alone, because a parent that cannot be resolved must not
// take its children with it.
//
// `NexoPdfDocumentProxy` and friends come from
// `android/tools/viewer/types/vendored-pdfjs.d.ts` — the members of the vendored
// pdf.js 6.2.108 that this module is allowed to touch.

// One outline entry's destination as a 1-based page number, or null when there is
// nothing to jump to: a named destination the file does not define, an entry that
// points at a URL instead of a page, or a page reference that will not resolve.
/**
 * @param {NexoPdfDocumentProxy} doc
 * @param {string | unknown[] | null} dest
 * @returns {Promise<number | null>}
 */
export const outlinePageOf = async (doc, dest) => {
  try {
    const explicit = typeof dest === 'string' ? await doc.getDestination(dest) : dest;
    if (!Array.isArray(explicit) || explicit.length === 0) return null;
    const ref = explicit[0];
    let pageIndex;
    if (Number.isInteger(ref)) pageIndex = ref;
    else if (ref && typeof ref === 'object') pageIndex = await doc.getPageIndex(ref);
    else return null;
    return Number.isInteger(pageIndex) && pageIndex >= 0 ? pageIndex + 1 : null;
  } catch (e) {
    return null;
  }
};

// Bounded concurrency for resolving outline destinations: keeps large outlines
// fast without flooding the single PDF.js worker queue.
const OUTLINE_BATCH_SIZE = 16;

/**
 * Flattens an outline tree depth-first without resolving destinations yet.
 *
 * @param {NexoPdfRawOutlineItem[]} items
 * @param {number} depth
 * @param {Array<{ item: NexoPdfRawOutlineItem, depth: number }>} flat
 */
const flattenOutline = (items, depth, flat) => {
  for (const item of items) {
    flat.push({ item, depth });
    if (Array.isArray(item.items) && item.items.length) {
      flattenOutline(item.items, depth + 1, flat);
    }
  }
};

// Depth is the entry's own nesting level in the outline, not how many ancestors
// survived: a parent whose destination cannot be resolved is skipped alone and its
// children stay one level deeper than it was.
/**
 * @param {NexoPdfDocumentProxy} doc
 * @param {NexoPdfRawOutlineItem[]} items
 * @param {number} depth
 * @param {NexoPdfOutlineItem[]} out
 * @returns {Promise<void>}
 */
export const collectOutline = async (doc, items, depth, out) => {
  /** @type {Array<{ item: NexoPdfRawOutlineItem, depth: number }>} */
  const flat = [];
  flattenOutline(items, depth, flat);
  for (let i = 0; i < flat.length; i += OUTLINE_BATCH_SIZE) {
    const chunk = flat.slice(i, i + OUTLINE_BATCH_SIZE);
    const pages = await Promise.all(chunk.map(({ item }) => outlinePageOf(doc, item.dest)));
    for (let j = 0; j < chunk.length; j++) {
      const page = pages[j];
      if (page !== null) {
        const { item, depth: entryDepth } = chunk[j];
        out.push({ title: typeof item.title === 'string' ? item.title : '', depth: entryDepth, page });
      }
    }
  }
};

// The flattened outline, depth-first in the order the sheet shows it. An empty
// list is a real answer — Kotlin turns it into the "Page N" list — and a failed
// outline produces it too instead of throwing into the caller.
/**
 * @param {NexoPdfDocumentProxy | null} doc
 * @returns {Promise<NexoPdfOutlineItem[]>}
 */
export const resolveOutline = async (doc) => {
  const items = [];
  if (!doc) return items;
  try {
    const outline = await doc.getOutline();
    if (Array.isArray(outline)) await collectOutline(doc, outline, 0, items);
  } catch (e) {}
  return items;
};
