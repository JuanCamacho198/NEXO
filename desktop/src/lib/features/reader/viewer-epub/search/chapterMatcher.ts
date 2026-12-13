import { foldForSearch } from './searchText';

export type ChapterMatch = {
  range: Range;
  before: string;
  match: string;
  after: string;
};

/** Characters of context on each side of a hit in its snippet. */
export const SNIPPET_CONTEXT = 40;

const SKIPPED = new Set(['script', 'style', 'noscript', 'template', 'head', 'title']);
const BLOCKS = new Set([
  'address',
  'article',
  'aside',
  'blockquote',
  'body',
  'caption',
  'dd',
  'div',
  'dl',
  'dt',
  'figcaption',
  'figure',
  'footer',
  'h1',
  'h2',
  'h3',
  'h4',
  'h5',
  'h6',
  'header',
  'hr',
  'li',
  'main',
  'nav',
  'ol',
  'p',
  'pre',
  'section',
  'table',
  'td',
  'th',
  'tr',
  'ul',
]);

type Piece = { node: Text | null; start: number; length: number };
type Segment = { pieces: Piece[]; source: string };

function blockOf(el: Element | null): Element | null {
  let cur = el;
  while (cur && !BLOCKS.has(cur.localName)) cur = cur.parentElement;
  return cur;
}

/**
 * The chapter's text in runs that a match may span: one run per block, so a
 * hit can cross inline tags (`<em>`, `<span>`) but never a paragraph break.
 * A `<br>` reads as a space.
 */
function collectSegments(doc: Document): Segment[] {
  const root = doc.body ?? doc.documentElement;
  if (!root) return [];
  const segments: Segment[] = [];
  let current: Segment | null = null;
  let currentBlock: Element | null = null;
  const walker = doc.createTreeWalker(root, 0x1 | 0x4, {
    acceptNode: (node) => (node.nodeType === 1 && SKIPPED.has((node as Element).localName) ? 2 : 1),
  });
  const append = (block: Element | null, piece: Omit<Piece, 'start'>, text: string): void => {
    if (!current || block !== currentBlock) {
      current = { pieces: [], source: '' };
      currentBlock = block;
      segments.push(current);
    }
    current.pieces.push({ ...piece, start: current.source.length });
    current.source += text;
  };
  for (let node = walker.nextNode(); node; node = walker.nextNode()) {
    if (node.nodeType === 3) {
      const text = (node as Text).data;
      if (text.length === 0) continue;
      append(blockOf(node.parentElement), { node: node as Text, length: text.length }, text);
    } else if ((node as Element).localName === 'br') {
      append(blockOf(node.parentElement), { node: null, length: 1 }, ' ');
    }
  }
  return segments;
}

function locate(
  pieces: Piece[],
  offset: number,
  atEnd: boolean,
): { node: Text; offset: number } | null {
  for (const p of pieces) {
    if (!p.node) continue;
    const inside = atEnd
      ? offset > p.start && offset <= p.start + p.length
      : offset >= p.start && offset < p.start + p.length;
    if (inside) return { node: p.node, offset: offset - p.start };
  }
  return null;
}

const collapse = (s: string): string => s.replace(/\s+/g, ' ');

function snippetAround(source: string, start: number, end: number): Omit<ChapterMatch, 'range'> {
  let before = collapse(source.slice(Math.max(0, start - SNIPPET_CONTEXT), start)).trimStart();
  if (start > SNIPPET_CONTEXT) {
    const cut = before.indexOf(' ');
    before = `…${cut >= 0 && cut < before.length - 1 ? before.slice(cut + 1) : before}`;
  }
  let after = collapse(source.slice(end, end + SNIPPET_CONTEXT)).trimEnd();
  if (end + SNIPPET_CONTEXT < source.length) {
    const cut = after.lastIndexOf(' ');
    after = `${cut > 0 ? after.slice(0, cut) : after}…`;
  }
  return { before, match: collapse(source.slice(start, end)), after };
}

/** Every hit of an already folded query in the document, in reading order. */
export function findChapterMatches(doc: Document, foldedQuery: string): ChapterMatch[] {
  if (!foldedQuery) return [];
  const matches: ChapterMatch[] = [];
  for (const segment of collectSegments(doc)) {
    const folded = foldForSearch(segment.source);
    let at = folded.text.indexOf(foldedQuery);
    while (at !== -1) {
      const last = at + foldedQuery.length - 1;
      const start = folded.starts[at]!;
      const end = folded.ends[last]!;
      const from = locate(segment.pieces, start, false);
      const to = locate(segment.pieces, end, true);
      if (from && to) {
        const range = doc.createRange();
        range.setStart(from.node, from.offset);
        range.setEnd(to.node, to.offset);
        matches.push({ range, ...snippetAround(segment.source, start, end) });
      }
      at = folded.text.indexOf(foldedQuery, last + 1);
    }
  }
  return matches;
}
