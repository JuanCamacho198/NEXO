export const QUOTE_MAX_CHARS = 600;

export type QuoteFormat = 'post' | 'story';
export type QuotePaperId = 'ivory' | 'white' | 'kraft' | 'parchment' | 'lined' | 'night';

export const QUOTE_FORMATS: Record<
  QuoteFormat,
  { width: number; height: number; maxCardRatio: number; upwardBias: number }
> = {
  post: { width: 1080, height: 1350, maxCardRatio: 0.8, upwardBias: 0.04 },
  story: { width: 1080, height: 1920, maxCardRatio: 0.7, upwardBias: 0 },
};

export type QuotePaper = {
  id: QuotePaperId;
  base: string;
  ink: string;
};

export const QUOTE_PAPERS: readonly QuotePaper[] = [
  { id: 'ivory', base: '#F6F0E1', ink: '#2B2620' },
  { id: 'white', base: '#FFFFFF', ink: '#1B1B1F' },
  { id: 'kraft', base: '#C9A87C', ink: '#3A2A18' },
  { id: 'parchment', base: '#EADBB8', ink: '#3B2F1E' },
  { id: 'lined', base: '#FFFDF7', ink: '#22252B' },
  { id: 'night', base: '#16181D', ink: '#EDE6D6' },
];

export const DEFAULT_PAPER: QuotePaperId = 'ivory';
export const DEFAULT_FORMAT: QuoteFormat = 'post';

export const CARD_WIDTH_RATIO = 0.84;
export const CARD_PADDING = 72;
export const CARD_RADIUS = 28;
export const QUOTE_START_SIZE = 60;
export const QUOTE_MIN_SIZE = 34;
export const QUOTE_LINE_HEIGHT = 1.4;
export const DIVIDER_GAP = 40;
export const DIVIDER_HEIGHT = 2;
export const THUMB_WIDTH = 56;
export const THUMB_HEIGHT = 84;
export const ATTRIBUTION_TEXT_HEIGHT = 76;
export const FOOTER_BOTTOM_OFFSET = 48;

export type Measure = (text: string, size: number) => number;

export function normalizeQuote(raw: string): string {
  return raw.replace(/\s+/g, ' ').trim();
}

export function isQuoteTooLong(raw: string): boolean {
  return normalizeQuote(raw).length > QUOTE_MAX_CHARS;
}

export function mulberry32(seed: number): () => number {
  let state = seed >>> 0;
  return () => {
    state = (state + 0x6d2b79f5) >>> 0;
    let t = state;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

export function seedFor(id: string): number {
  let hash = 2166136261;
  for (let i = 0; i < id.length; i += 1) {
    hash = Math.imul(hash ^ id.charCodeAt(i), 16777619);
  }
  return hash >>> 0;
}

export function wrapText(text: string, maxWidth: number, size: number, measure: Measure): string[] {
  const words = text.split(' ').filter(Boolean);
  const lines: string[] = [];
  let current = '';
  for (const word of words) {
    const candidate = current ? `${current} ${word}` : word;
    if (current && measure(candidate, size) > maxWidth) {
      lines.push(current);
      current = word;
    } else {
      current = candidate;
    }
  }
  if (current) lines.push(current);
  return lines;
}

export type QuoteFit = {
  size: number;
  lineHeight: number;
  lines: string[];
  height: number;
  truncated: boolean;
};

function fitsAt(lines: string[], size: number, maxHeight: number): boolean {
  return lines.length * size * QUOTE_LINE_HEIGHT <= maxHeight;
}

export function fitQuote(
  text: string,
  maxWidth: number,
  maxHeight: number,
  measure: Measure,
): QuoteFit {
  for (let size = QUOTE_START_SIZE; size >= QUOTE_MIN_SIZE; size -= 2) {
    const lines = wrapText(text, maxWidth, size, measure);
    if (fitsAt(lines, size, maxHeight)) return build(lines, size, false);
  }
  const size = QUOTE_MIN_SIZE;
  const words = text.split(' ').filter(Boolean);
  let count = words.length;
  while (count > 1) {
    count -= 1;
    const lines = wrapText(`${words.slice(0, count).join(' ')}…`, maxWidth, size, measure);
    if (fitsAt(lines, size, maxHeight)) return build(lines, size, true);
  }
  return build([`${words[0] ?? ''}…`], size, true);
}

function build(lines: string[], size: number, truncated: boolean): QuoteFit {
  const lineHeight = size * QUOTE_LINE_HEIGHT;
  return { size, lineHeight, lines, height: lines.length * lineHeight, truncated };
}

export type Rect = { x: number; y: number; w: number; h: number };

export type CardLayout = {
  width: number;
  height: number;
  card: Rect;
  textX: number;
  textWidth: number;
  quoteTop: number;
  dividerY: number;
  attributionTop: number;
  attributionHeight: number;
  footerBaseline: number;
};

export function attributionHeight(hasCover: boolean): number {
  return hasCover ? THUMB_HEIGHT : ATTRIBUTION_TEXT_HEIGHT;
}

function cardOverhead(hasCover: boolean): number {
  return CARD_PADDING * 2 + DIVIDER_GAP * 2 + DIVIDER_HEIGHT + attributionHeight(hasCover);
}

export function cardTextWidth(format: QuoteFormat): number {
  const { width } = QUOTE_FORMATS[format];
  return Math.round(width * CARD_WIDTH_RATIO) - CARD_PADDING * 2;
}

export function maxQuoteHeight(format: QuoteFormat, hasCover: boolean): number {
  const { height, maxCardRatio } = QUOTE_FORMATS[format];
  return height * maxCardRatio - cardOverhead(hasCover);
}

export function computeLayout(
  format: QuoteFormat,
  hasCover: boolean,
  quoteHeight: number,
): CardLayout {
  const { width, height, upwardBias } = QUOTE_FORMATS[format];
  const cardW = Math.round(width * CARD_WIDTH_RATIO);
  const cardH = Math.round(quoteHeight + cardOverhead(hasCover));
  const cardX = Math.round((width - cardW) / 2);
  const cardY = Math.round((height - cardH) / 2 - height * upwardBias);
  const quoteTop = cardY + CARD_PADDING;
  const dividerY = quoteTop + quoteHeight + DIVIDER_GAP;
  return {
    width,
    height,
    card: { x: cardX, y: cardY, w: cardW, h: cardH },
    textX: cardX + CARD_PADDING,
    textWidth: cardW - CARD_PADDING * 2,
    quoteTop,
    dividerY,
    attributionTop: dividerY + DIVIDER_HEIGHT + DIVIDER_GAP,
    attributionHeight: attributionHeight(hasCover),
    footerBaseline: height - FOOTER_BOTTOM_OFFSET,
  };
}

const PREFS_KEY = 'nexo.quoteCard.prefs';

export type QuotePrefs = { paper: QuotePaperId; format: QuoteFormat };

export function loadQuotePrefs(): QuotePrefs {
  const fallback: QuotePrefs = { paper: DEFAULT_PAPER, format: DEFAULT_FORMAT };
  try {
    const parsed = JSON.parse(globalThis.localStorage?.getItem(PREFS_KEY) ?? 'null') as Partial<
      Record<keyof QuotePrefs, string>
    > | null;
    const paper = QUOTE_PAPERS.find((p) => p.id === parsed?.paper)?.id ?? fallback.paper;
    const format =
      parsed?.format === 'post' || parsed?.format === 'story' ? parsed.format : fallback.format;
    return { paper, format };
  } catch {
    return fallback;
  }
}

export function saveQuotePrefs(prefs: QuotePrefs): void {
  try {
    globalThis.localStorage?.setItem(PREFS_KEY, JSON.stringify(prefs));
  } catch {
    // Preference is best-effort; losing it only resets the picker.
  }
}
