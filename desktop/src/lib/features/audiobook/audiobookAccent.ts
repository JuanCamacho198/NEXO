export type AudiobookAccent = {
  accent: string;
  ink: string;
  glow: string;
};

export const DEFAULT_AUDIOBOOK_ACCENT: AudiobookAccent = {
  accent: '#f7781a',
  ink: '#1f0d02',
  glow: 'rgba(247, 120, 26, 0.45)',
};

type Rgb = { r: number; g: number; b: number };
type Hsl = { h: number; s: number; l: number };

const DARK_INK = '#1f0d02';
const LIGHT_INK = '#fff8ef';
const MIN_CONTRAST = 4.5;

function parseHex(value: string): Rgb | null {
  const match = /^#?([0-9a-f]{6})$/i.exec(value.trim());
  if (!match) return null;
  const numeric = Number.parseInt(match[1]!, 16);
  return {
    r: (numeric >> 16) & 255,
    g: (numeric >> 8) & 255,
    b: numeric & 255,
  };
}

function toHex({ r, g, b }: Rgb): string {
  const channel = (value: number): string =>
    Math.round(Math.min(255, Math.max(0, value)))
      .toString(16)
      .padStart(2, '0');
  return `#${channel(r)}${channel(g)}${channel(b)}`;
}

function rgbToHsl({ r, g, b }: Rgb): Hsl {
  const red = r / 255;
  const green = g / 255;
  const blue = b / 255;
  const max = Math.max(red, green, blue);
  const min = Math.min(red, green, blue);
  const delta = max - min;
  let hue = 0;
  if (delta > 0) {
    if (max === red) hue = ((green - blue) / delta) % 6;
    else if (max === green) hue = (blue - red) / delta + 2;
    else hue = (red - green) / delta + 4;
    hue *= 60;
    if (hue < 0) hue += 360;
  }
  const lightness = (max + min) / 2;
  const saturation = delta === 0 ? 0 : delta / (1 - Math.abs(2 * lightness - 1));
  return { h: hue, s: saturation, l: lightness };
}

function hslToRgb({ h, s, l }: Hsl): Rgb {
  const chroma = (1 - Math.abs(2 * l - 1)) * s;
  const hueSection = (((h % 360) + 360) % 360) / 60;
  const secondary = chroma * (1 - Math.abs((hueSection % 2) - 1));
  let red = 0;
  let green = 0;
  let blue = 0;
  if (hueSection < 1) [red, green, blue] = [chroma, secondary, 0];
  else if (hueSection < 2) [red, green, blue] = [secondary, chroma, 0];
  else if (hueSection < 3) [red, green, blue] = [0, chroma, secondary];
  else if (hueSection < 4) [red, green, blue] = [0, secondary, chroma];
  else if (hueSection < 5) [red, green, blue] = [secondary, 0, chroma];
  else [red, green, blue] = [chroma, 0, secondary];
  const match = l - chroma / 2;
  return {
    r: (red + match) * 255,
    g: (green + match) * 255,
    b: (blue + match) * 255,
  };
}

export function relativeLuminance(hex: string): number {
  const rgb = parseHex(hex);
  if (!rgb) return 0;
  const linear = (value: number): number => {
    const channel = value / 255;
    return channel <= 0.03928 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4;
  };
  return 0.2126 * linear(rgb.r) + 0.7152 * linear(rgb.g) + 0.0722 * linear(rgb.b);
}

export function contrastRatio(first: string, second: string): number {
  const firstLuminance = relativeLuminance(first);
  const secondLuminance = relativeLuminance(second);
  const lighter = Math.max(firstLuminance, secondLuminance);
  const darker = Math.min(firstLuminance, secondLuminance);
  return (lighter + 0.05) / (darker + 0.05);
}

function accentFromRgb(rgb: Rgb): AudiobookAccent | null {
  const accent = toHex(rgb);
  const parsed = parseHex(accent);
  if (!parsed) return null;
  const darkContrast = contrastRatio(accent, DARK_INK);
  const lightContrast = contrastRatio(accent, LIGHT_INK);
  const ink = darkContrast >= lightContrast ? DARK_INK : LIGHT_INK;
  const bestContrast = Math.max(darkContrast, lightContrast);
  if (bestContrast < MIN_CONTRAST) return null;
  return {
    accent,
    ink,
    glow: `rgba(${Math.round(parsed.r)}, ${Math.round(parsed.g)}, ${Math.round(parsed.b)}, 0.45)`,
  };
}

export function accessibleAccentFromHex(hex: string): AudiobookAccent | null {
  const rgb = parseHex(hex);
  if (!rgb) return null;
  const hsl = rgbToHsl(rgb);
  const saturation = Math.min(0.86, Math.max(0.48, hsl.s));
  const baseLightness = Math.min(0.62, Math.max(0.52, hsl.l));
  const candidates = [
    baseLightness,
    0.56,
    0.6,
    0.5,
    0.64,
    0.46,
    0.68,
    0.42,
    0.72,
    0.38,
    0.76,
    0.34,
    0.8,
    0.3,
    0.84,
    0.26,
    0.88,
    0.22,
  ];
  for (const lightness of candidates) {
    const candidate = accentFromRgb(hslToRgb({ h: hsl.h, s: saturation, l: lightness }));
    if (candidate) return candidate;
  }
  return null;
}

function dominantAccentFromPixels(data: Uint8ClampedArray): AudiobookAccent | null {
  const buckets = Array.from({ length: 12 }, () => ({
    score: 0,
    red: 0,
    green: 0,
    blue: 0,
  }));
  for (let index = 0; index < data.length; index += 4) {
    const alpha = data[index + 3] ?? 255;
    if (alpha < 128) continue;
    const r = data[index] ?? 0;
    const g = data[index + 1] ?? 0;
    const b = data[index + 2] ?? 0;
    const hsl = rgbToHsl({ r, g, b });
    if (hsl.l < 0.08 || hsl.l > 0.94 || hsl.s < 0.12) continue;
    const weight = hsl.s * (1 - Math.abs(hsl.l - 0.5));
    const bucket = buckets[Math.floor(hsl.h / 30) % buckets.length]!;
    bucket.score += weight;
    bucket.red += r * weight;
    bucket.green += g * weight;
    bucket.blue += b * weight;
  }
  const winner = buckets.reduce((best, current) => (current.score > best.score ? current : best));
  if (winner.score <= 0) return null;
  return accessibleAccentFromHex(
    toHex({
      r: winner.red / winner.score,
      g: winner.green / winner.score,
      b: winner.blue / winner.score,
    }),
  );
}

export async function extractAccentFromCover(src: string): Promise<AudiobookAccent | null> {
  if (!src || typeof document === 'undefined' || typeof Image === 'undefined') return null;
  if (typeof navigator !== 'undefined' && /jsdom/i.test(navigator.userAgent)) return null;
  return new Promise((resolve) => {
    let settled = false;
    let timeout: ReturnType<typeof setTimeout> | null = null;
    const finish = (value: AudiobookAccent | null): void => {
      if (settled) return;
      settled = true;
      if (timeout) clearTimeout(timeout);
      resolve(value);
    };
    timeout = setTimeout(() => finish(null), 3000);
    const image = new Image();
    image.onload = () => {
      try {
        const size = 32;
        const canvas = document.createElement('canvas');
        canvas.width = size;
        canvas.height = size;
        const context = canvas.getContext('2d', { willReadFrequently: true });
        if (!context) {
          finish(null);
          return;
        }
        context.drawImage(image, 0, 0, size, size);
        const pixels = context.getImageData(0, 0, size, size);
        finish(dominantAccentFromPixels(pixels.data));
      } catch {
        finish(null);
      }
    };
    image.onerror = () => finish(null);
    image.src = src;
  });
}
