import {
  CARD_RADIUS,
  QUOTE_FORMATS,
  QUOTE_PAPERS,
  THUMB_HEIGHT,
  THUMB_WIDTH,
  computeLayout,
  cardTextWidth,
  fitQuote,
  maxQuoteHeight,
  mulberry32,
  normalizeQuote,
  seedFor,
  type CardLayout,
  type QuoteFormat,
  type QuotePaper,
  type QuotePaperId,
} from './quoteCardLayout';

export type QuoteCardInput = {
  text: string;
  title: string;
  author: string;
  cover: CanvasImageSource | null;
  paper: QuotePaperId;
  format: QuoteFormat;
  coverBackground: boolean;
};

type Ctx = CanvasRenderingContext2D | OffscreenCanvasRenderingContext2D;
type Surface = HTMLCanvasElement | OffscreenCanvas;

const SERIF = '"Literata", Georgia, serif';
const SANS = '"Manrope", "Segoe UI", system-ui, sans-serif';
const BLUR_RADIUS = 48;
const FALLBACK_TOP = '#1B2333';
const FALLBACK_BOTTOM = '#0B0F17';

const FONT_FILES: ReadonlyArray<{ family: string; file: string; weight: string }> = [
  { family: 'Literata', file: 'literata-latin-wght-normal.woff2', weight: '200 900' },
  { family: 'Manrope', file: 'manrope-latin-400-normal.woff2', weight: '400' },
  { family: 'Manrope', file: 'manrope-latin-600-normal.woff2', weight: '600' },
  { family: 'Manrope', file: 'manrope-latin-700-normal.woff2', weight: '700' },
];

let fontsReady: Promise<void> | null = null;

export function ensureQuoteFonts(): Promise<void> {
  fontsReady ??= (async () => {
    if (typeof document === 'undefined' || !document.fonts) return;
    await Promise.all(
      FONT_FILES.map(async ({ family, file, weight }) => {
        const url = new URL(`./fonts/${file}`, window.location.href).href;
        const face = new FontFace(family, `url(${url}) format('woff2')`, { weight });
        try {
          document.fonts.add(await face.load());
        } catch {
          // The CSS stack falls back to Georgia / system sans.
        }
      }),
    );
  })();
  return fontsReady;
}

function createSurface(width: number, height: number): Surface {
  if (typeof OffscreenCanvas !== 'undefined') return new OffscreenCanvas(width, height);
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  return canvas;
}

function context(surface: Surface): Ctx {
  const ctx = surface.getContext('2d') as Ctx | null;
  if (!ctx) throw new Error('Canvas 2D context unavailable');
  return ctx;
}

function surfaceToBlob(surface: Surface): Promise<Blob> {
  if ('convertToBlob' in surface) return surface.convertToBlob({ type: 'image/png' });
  return new Promise((resolve, reject) =>
    surface.toBlob((b) => (b ? resolve(b) : reject(new Error('PNG encode failed'))), 'image/png'),
  );
}

function sourceSize(source: CanvasImageSource): { w: number; h: number } {
  const s = source as {
    width?: number;
    height?: number;
    naturalWidth?: number;
    naturalHeight?: number;
  };
  return { w: s.naturalWidth || s.width || 1, h: s.naturalHeight || s.height || 1 };
}

function coverRect(
  source: CanvasImageSource,
  dest: { x: number; y: number; w: number; h: number },
): { x: number; y: number; w: number; h: number } {
  const { w, h } = sourceSize(source);
  const scale = Math.max(dest.w / w, dest.h / h);
  const dw = w * scale;
  const dh = h * scale;
  return { x: dest.x + (dest.w - dw) / 2, y: dest.y + (dest.h - dh) / 2, w: dw, h: dh };
}

function averageColor(source: CanvasImageSource): [number, number, number] {
  const size = 16;
  const ctx = context(createSurface(size, size));
  ctx.drawImage(source, 0, 0, size, size);
  const { data } = ctx.getImageData(0, 0, size, size);
  let r = 0;
  let g = 0;
  let b = 0;
  for (let i = 0; i < data.length; i += 4) {
    r += data[i];
    g += data[i + 1];
    b += data[i + 2];
  }
  const n = data.length / 4;
  return [r / n, g / n, b / n];
}

function darken([r, g, b]: [number, number, number], amount: number): string {
  const k = 1 - amount;
  return `rgb(${Math.round(r * k)} ${Math.round(g * k)} ${Math.round(b * k)})`;
}

function paintBackground(ctx: Ctx, layout: CardLayout, input: QuoteCardInput): void {
  const { width, height } = layout;
  const gradient = ctx.createLinearGradient(0, 0, 0, height);
  if (input.cover && input.coverBackground) {
    ctx.fillStyle = '#000';
    ctx.fillRect(0, 0, width, height);
    // Drawn oversized so the blur kernel never samples transparent edges.
    const bleed = BLUR_RADIUS * 3;
    const rect = coverRect(input.cover, {
      x: -bleed,
      y: -bleed,
      w: width + bleed * 2,
      h: height + bleed * 2,
    });
    ctx.filter = `blur(${BLUR_RADIUS}px)`;
    ctx.drawImage(input.cover, rect.x, rect.y, rect.w, rect.h);
    ctx.filter = 'none';
    gradient.addColorStop(0, 'rgba(0,0,0,0.3)');
    gradient.addColorStop(1, 'rgba(0,0,0,0.6)');
  } else if (input.cover) {
    const color = averageColor(input.cover);
    gradient.addColorStop(0, darken(color, 0.4));
    gradient.addColorStop(1, darken(color, 0.7));
  } else {
    gradient.addColorStop(0, FALLBACK_TOP);
    gradient.addColorStop(1, FALLBACK_BOTTOM);
  }
  ctx.fillStyle = gradient;
  ctx.fillRect(0, 0, width, height);
}

function roundedRect(ctx: Ctx, x: number, y: number, w: number, h: number, r: number): void {
  ctx.beginPath();
  ctx.roundRect(x, y, w, h, r);
}

function dots(
  ctx: Ctx,
  rect: CardLayout['card'],
  rand: () => number,
  density: number,
  color: string,
): void {
  ctx.fillStyle = color;
  const count = Math.round(rect.w * rect.h * density);
  for (let i = 0; i < count; i += 1) {
    ctx.fillRect(Math.floor(rect.x + rand() * rect.w), Math.floor(rect.y + rand() * rect.h), 1, 1);
  }
}

function paintTexture(
  ctx: Ctx,
  paper: QuotePaper,
  layout: CardLayout,
  lineHeight: number,
  firstBaseline: number,
): void {
  const { card } = layout;
  const rand = mulberry32(seedFor(paper.id));
  ctx.save();
  roundedRect(ctx, card.x, card.y, card.w, card.h, CARD_RADIUS);
  ctx.clip();
  switch (paper.id) {
    case 'ivory':
      dots(ctx, card, rand, 0.015, 'rgba(43,38,32,0.06)');
      break;
    case 'night':
      dots(ctx, card, rand, 0.015, 'rgba(255,255,255,0.05)');
      break;
    case 'kraft': {
      const count = Math.round((card.w * card.h) / 90);
      ctx.lineWidth = 1;
      for (let i = 0; i < count; i += 1) {
        const x = card.x + rand() * card.w;
        const y = card.y + rand() * card.h;
        const length = 6 + rand() * 12;
        const angle = rand() * Math.PI * 2;
        ctx.strokeStyle = rand() < 0.5 ? 'rgba(58,42,24,0.08)' : 'rgba(255,240,210,0.08)';
        ctx.beginPath();
        ctx.moveTo(x, y);
        ctx.lineTo(x + Math.cos(angle) * length, y + Math.sin(angle) * length);
        ctx.stroke();
      }
      break;
    }
    case 'parchment': {
      dots(ctx, card, rand, 0.015, 'rgba(59,47,30,0.06)');
      const cx = card.x + card.w / 2;
      const cy = card.y + card.h / 2;
      const vignette = ctx.createRadialGradient(
        cx,
        cy,
        Math.min(card.w, card.h) * 0.35,
        cx,
        cy,
        Math.hypot(card.w, card.h) / 2,
      );
      vignette.addColorStop(0, 'rgba(59,47,30,0)');
      vignette.addColorStop(1, 'rgba(59,47,30,0.14)');
      ctx.fillStyle = vignette;
      ctx.fillRect(card.x, card.y, card.w, card.h);
      break;
    }
    case 'lined': {
      ctx.lineWidth = 2;
      ctx.strokeStyle = 'rgba(157,183,213,0.45)';
      const underline = firstBaseline + lineHeight * 0.12;
      const start = underline - Math.floor((underline - card.y) / lineHeight) * lineHeight;
      for (let y = start; y < layout.dividerY; y += lineHeight) {
        ctx.beginPath();
        ctx.moveTo(card.x, y);
        ctx.lineTo(card.x + card.w, y);
        ctx.stroke();
      }
      ctx.strokeStyle = 'rgba(224,138,138,0.6)';
      ctx.beginPath();
      ctx.moveTo(card.x + 56, card.y);
      ctx.lineTo(card.x + 56, card.y + card.h);
      ctx.stroke();
      break;
    }
    default:
      break;
  }
  ctx.restore();
}

function ellipsize(ctx: Ctx, text: string, maxWidth: number): string {
  if (ctx.measureText(text).width <= maxWidth) return text;
  let end = text.length;
  while (end > 1 && ctx.measureText(`${text.slice(0, end).trimEnd()}…`).width > maxWidth) end -= 1;
  return `${text.slice(0, end).trimEnd()}…`;
}

function withAlpha(hex: string, alpha: number): string {
  const n = parseInt(hex.slice(1), 16);
  return `rgba(${n >> 16}, ${(n >> 8) & 255}, ${n & 255}, ${alpha})`;
}

export function drawQuoteCard(ctx: Ctx, input: QuoteCardInput): void {
  const paper = QUOTE_PAPERS.find((p) => p.id === input.paper) ?? QUOTE_PAPERS[0];
  const text = normalizeQuote(input.text);
  const hasCover = input.cover !== null;

  const measure = (s: string, size: number): number => {
    ctx.font = `400 ${size}px ${SERIF}`;
    return ctx.measureText(s).width;
  };
  const fit = fitQuote(
    text,
    cardTextWidth(input.format),
    maxQuoteHeight(input.format, hasCover),
    measure,
  );
  const layout = computeLayout(input.format, hasCover, fit.height);
  const { card } = layout;
  const firstBaseline = layout.quoteTop + fit.lineHeight / 2 + fit.size * 0.32;

  paintBackground(ctx, layout, input);

  ctx.save();
  ctx.shadowColor = 'rgba(0,0,0,0.35)';
  ctx.shadowBlur = 60;
  ctx.shadowOffsetY = 24;
  ctx.fillStyle = paper.base;
  roundedRect(ctx, card.x, card.y, card.w, card.h, CARD_RADIUS);
  ctx.fill();
  ctx.restore();

  paintTexture(ctx, paper, layout, fit.lineHeight, firstBaseline);

  ctx.textAlign = 'left';
  ctx.textBaseline = 'alphabetic';
  ctx.fillStyle = withAlpha(paper.ink, 0.18);
  ctx.font = `400 160px ${SERIF}`;
  ctx.fillText('“', card.x + 40, card.y + 150);

  ctx.fillStyle = paper.ink;
  ctx.font = `400 ${fit.size}px ${SERIF}`;
  fit.lines.forEach((line, i) => {
    ctx.fillText(line, layout.textX, firstBaseline + i * fit.lineHeight);
  });

  ctx.fillStyle = withAlpha(paper.ink, 0.35);
  ctx.fillRect(layout.textX, layout.dividerY, 48, 2);

  const rowTop = layout.attributionTop;
  let textLeft = layout.textX;
  if (input.cover) {
    ctx.save();
    roundedRect(ctx, layout.textX, rowTop, THUMB_WIDTH, THUMB_HEIGHT, 6);
    ctx.clip();
    const rect = coverRect(input.cover, {
      x: layout.textX,
      y: rowTop,
      w: THUMB_WIDTH,
      h: THUMB_HEIGHT,
    });
    ctx.drawImage(input.cover, rect.x, rect.y, rect.w, rect.h);
    ctx.restore();
    textLeft += THUMB_WIDTH + 20;
  }
  const textMax = layout.textX + layout.textWidth - textLeft;
  const author = input.author.trim();
  const title = input.title.trim();
  const blockHeight = (author ? 36 : 0) + (title ? 32 : 0);
  let y = rowTop + (layout.attributionHeight - blockHeight) / 2;
  ctx.fillStyle = withAlpha(paper.ink, 0.7);
  if (author) {
    ctx.font = `600 30px ${SANS}`;
    ctx.fillText(ellipsize(ctx, author, textMax), textLeft, y + 28);
    y += 36;
  }
  if (title) {
    ctx.font = `italic 400 26px ${SANS}`;
    ctx.fillText(ellipsize(ctx, title, textMax), textLeft, y + 25);
  }

  ctx.textAlign = 'center';
  ctx.fillStyle = 'rgba(255,255,255,0.7)';
  ctx.font = `700 26px ${SANS}`;
  (ctx as { letterSpacing: string }).letterSpacing = '4px';
  ctx.fillText('NEXO', layout.width / 2 + 2, layout.footerBaseline);
  (ctx as { letterSpacing: string }).letterSpacing = '0px';
}

export async function renderQuoteCard(input: QuoteCardInput): Promise<Blob> {
  await ensureQuoteFonts();
  const { width, height } = QUOTE_FORMATS[input.format];
  const surface = createSurface(width, height);
  drawQuoteCard(context(surface), input);
  return surfaceToBlob(surface);
}
