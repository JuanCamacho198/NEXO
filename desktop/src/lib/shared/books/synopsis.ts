export type SynopsisSpan = { text: string; em: boolean; strong: boolean };
export type SynopsisBlock = SynopsisSpan[];

const NAMED_ENTITIES: Record<string, string> = {
  amp: '&',
  lt: '<',
  gt: '>',
  quot: '"',
  apos: "'",
  nbsp: ' ',
  mdash: '—',
  ndash: '–',
  hellip: '…',
  lsquo: '‘',
  rsquo: '’',
  sbquo: '‚',
  ldquo: '“',
  rdquo: '”',
  bdquo: '„',
  laquo: '«',
  raquo: '»',
  lsaquo: '‹',
  rsaquo: '›',
  copy: '©',
  reg: '®',
  trade: '™',
  deg: '°',
  middot: '·',
  bull: '•',
  shy: '',
  zwj: '',
  zwnj: '',
  thinsp: ' ',
  ensp: ' ',
  emsp: ' ',
  iexcl: '¡',
  iquest: '¿',
  aacute: 'á',
  eacute: 'é',
  iacute: 'í',
  oacute: 'ó',
  uacute: 'ú',
  Aacute: 'Á',
  Eacute: 'É',
  Iacute: 'Í',
  Oacute: 'Ó',
  Uacute: 'Ú',
  ntilde: 'ñ',
  Ntilde: 'Ñ',
  uuml: 'ü',
  Uuml: 'Ü',
  auml: 'ä',
  ouml: 'ö',
  Auml: 'Ä',
  Ouml: 'Ö',
  euml: 'ë',
  iuml: 'ï',
  agrave: 'à',
  egrave: 'è',
  igrave: 'ì',
  ograve: 'ò',
  ugrave: 'ù',
  acirc: 'â',
  ecirc: 'ê',
  icirc: 'î',
  ocirc: 'ô',
  ucirc: 'û',
  ccedil: 'ç',
  Ccedil: 'Ç',
  szlig: 'ß',
  aelig: 'æ',
  oelig: 'œ',
  oslash: 'ø',
  aring: 'å',
};

const BLOCK_TAGS = new Set([
  'p',
  'br',
  'div',
  'li',
  'ul',
  'ol',
  'blockquote',
  'section',
  'article',
  'header',
  'footer',
  'h1',
  'h2',
  'h3',
  'h4',
  'h5',
  'h6',
  'hr',
  'tr',
  'table',
  'dd',
  'dt',
  'pre',
]);
const EM_TAGS = new Set(['em', 'i']);
const STRONG_TAGS = new Set(['strong', 'b']);

const TAG_PATTERN = /<(\/?)([a-zA-Z][a-zA-Z0-9-]*)\b[^>]*>/g;
const PARAGRAPH_BREAK = /\n[^\S\n]*\n/;

function decodeEntities(text: string): string {
  return text.replace(
    /&(#[xX][0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]*);/g,
    (whole, body: string) => {
      if (body.startsWith('#')) {
        const hex = body[1] === 'x' || body[1] === 'X';
        const code = Number.parseInt(body.slice(hex ? 2 : 1), hex ? 16 : 10);
        if (!Number.isFinite(code) || code <= 0 || code > 0x10ffff) return whole;
        return String.fromCodePoint(code);
      }
      return NAMED_ENTITIES[body] ?? whole;
    },
  );
}

/**
 * Undoes the escaping some catalogs apply on top of HTML: `&amp;mdash;` and
 * entity-escaped markup (`&lt;p&gt;`) become plain entities and real tags, so
 * one decoding pass and the tag scan below can treat them like the rest.
 */
function unescapeLayers(raw: string): string {
  let text = raw;
  for (let pass = 0; pass < 3; pass++) {
    const next = text.replace(/&amp;(?=#?[a-zA-Z0-9]+;)/g, '&');
    if (next === text) break;
    text = next;
  }
  return text.replace(/&lt;(\/?[a-zA-Z][^<>]*?)&gt;/g, '<$1>');
}

function stripNonContent(text: string): string {
  return text
    .replace(/<!--[\s\S]*?(-->|$)/g, ' ')
    .replace(/<(script|style|template|noscript)\b[\s\S]*?(<\/\1\s*>|$)/gi, ' ')
    .replace(/<[a-zA-Z/][^>]*$/, ' ');
}

function finishBlock(spans: SynopsisSpan[]): SynopsisBlock | null {
  const merged: SynopsisSpan[] = [];
  let endsWithSpace = true;
  for (const span of spans) {
    let text = span.text.replace(/\s+/g, ' ');
    if (endsWithSpace) text = text.trimStart();
    if (text === '') continue;
    endsWithSpace = text.endsWith(' ');
    const last = merged[merged.length - 1];
    if (last && last.em === span.em && last.strong === span.strong) last.text += text;
    else merged.push({ ...span, text });
  }
  while (merged.length > 0) {
    const end = merged[merged.length - 1];
    end.text = end.text.trimEnd();
    if (end.text !== '') break;
    merged.pop();
  }
  return merged.length > 0 ? merged : null;
}

/**
 * Turns a stored synopsis (catalog HTML, OPF metadata or plain text) into
 * paragraphs of plain-text spans. Only emphasis survives; every other tag,
 * attribute and script is dropped, and the result is safe to render as text.
 */
export function synopsisToBlocks(raw: string | null | undefined): SynopsisBlock[] {
  if (raw === null || raw === undefined || raw.trim() === '') return [];
  const source = stripNonContent(unescapeLayers(raw));

  const blocks: SynopsisBlock[] = [];
  let current: SynopsisSpan[] = [];
  let emDepth = 0;
  let strongDepth = 0;

  const breakBlock = (): void => {
    const block = finishBlock(current);
    if (block) blocks.push(block);
    current = [];
  };
  const pushText = (chunk: string): void => {
    const pieces = chunk.split(PARAGRAPH_BREAK);
    pieces.forEach((piece, index) => {
      if (index > 0) breakBlock();
      const text = decodeEntities(piece);
      if (text !== '') current.push({ text, em: emDepth > 0, strong: strongDepth > 0 });
    });
  };

  let cursor = 0;
  for (const match of source.matchAll(TAG_PATTERN)) {
    pushText(source.slice(cursor, match.index));
    cursor = match.index + match[0].length;
    const closing = match[1] === '/';
    const name = match[2].toLowerCase();
    if (BLOCK_TAGS.has(name)) breakBlock();
    else if (EM_TAGS.has(name)) emDepth = Math.max(0, emDepth + (closing ? -1 : 1));
    else if (STRONG_TAGS.has(name)) strongDepth = Math.max(0, strongDepth + (closing ? -1 : 1));
  }
  pushText(source.slice(cursor));
  breakBlock();
  return blocks;
}
