import type { CbzReadingDirection, CbzViewMode } from './cbzLayout';

export type CbzFitMode = 'page' | 'width';

export type CbzColorFilter = 'none' | 'soft-ink' | 'night-dim' | 'invert-bw';

export const CBZ_COLOR_FILTERS: readonly CbzColorFilter[] = [
  'none',
  'soft-ink',
  'night-dim',
  'invert-bw',
];

export const CBZ_CONTRAST_MIN = 100;
export const CBZ_CONTRAST_MAX = 150;

export type CbzBookPrefs = {
  mode: CbzViewMode;
  direction: CbzReadingDirection;
  coverAlone: boolean;
  fitMode: CbzFitMode;
  autoSplitSpreads: boolean;
  autoCrop: boolean;
  colorFilter: CbzColorFilter;
  contrastBoost: number;
};

export const DEFAULT_CBZ_PREFS: CbzBookPrefs = {
  mode: 'single',
  direction: 'ltr',
  coverAlone: true,
  fitMode: 'page',
  autoSplitSpreads: false,
  autoCrop: false,
  colorFilter: 'none',
  contrastBoost: 100,
};

const STORAGE_KEY_PREFIX = 'nexo.cbz.prefs.';

function isValidMode(value: unknown): value is CbzViewMode {
  return value === 'single' || value === 'double' || value === 'webtoon';
}

function isValidDirection(value: unknown): value is CbzReadingDirection {
  return value === 'ltr' || value === 'rtl';
}

function isValidFitMode(value: unknown): value is CbzFitMode {
  return value === 'page' || value === 'width';
}

export function isValidColorFilter(value: unknown): value is CbzColorFilter {
  return value === 'none' || value === 'soft-ink' || value === 'night-dim' || value === 'invert-bw';
}

export function clampContrastBoost(value: unknown): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    return DEFAULT_CBZ_PREFS.contrastBoost;
  }
  return Math.max(CBZ_CONTRAST_MIN, Math.min(CBZ_CONTRAST_MAX, Math.round(value)));
}

export function sanitizeCbzPrefs(input?: Partial<CbzBookPrefs> | null): CbzBookPrefs {
  return {
    mode: isValidMode(input?.mode) ? input.mode : DEFAULT_CBZ_PREFS.mode,
    direction: isValidDirection(input?.direction) ? input.direction : DEFAULT_CBZ_PREFS.direction,
    coverAlone:
      typeof input?.coverAlone === 'boolean' ? input.coverAlone : DEFAULT_CBZ_PREFS.coverAlone,
    fitMode: isValidFitMode(input?.fitMode) ? input.fitMode : DEFAULT_CBZ_PREFS.fitMode,
    autoSplitSpreads:
      typeof input?.autoSplitSpreads === 'boolean'
        ? input.autoSplitSpreads
        : DEFAULT_CBZ_PREFS.autoSplitSpreads,
    autoCrop: typeof input?.autoCrop === 'boolean' ? input.autoCrop : DEFAULT_CBZ_PREFS.autoCrop,
    colorFilter: isValidColorFilter(input?.colorFilter)
      ? input.colorFilter
      : DEFAULT_CBZ_PREFS.colorFilter,
    contrastBoost: clampContrastBoost(input?.contrastBoost),
  };
}

export type CbzImageFilterOptions = {
  colorFilter: CbzColorFilter;
  contrastBoost: number;
  readerBrightness?: number;
  readerContrast?: number;
};

/**
 * Composes the comic night-reading color preset, contrast boost (`100–150%`),
 * and global reader brightness/contrast into a single CSS `filter:` declaration.
 * Returns `''` when all parameters are at neutral defaults.
 */
export function buildCbzImageFilterCss(options: CbzImageFilterOptions): string {
  const brightness =
    typeof options.readerBrightness === 'number' && Number.isFinite(options.readerBrightness)
      ? options.readerBrightness
      : 100;
  const baseContrast =
    typeof options.readerContrast === 'number' && Number.isFinite(options.readerContrast)
      ? options.readerContrast
      : 100;
  const boost = clampContrastBoost(options.contrastBoost);
  const combinedContrast = Math.round((baseContrast * boost) / 100);

  const parts: string[] = [];

  switch (options.colorFilter) {
    case 'soft-ink': {
      const effectiveBrightness = Math.round(brightness * 0.96);
      parts.push('sepia(22%)');
      parts.push(`brightness(${effectiveBrightness}%)`);
      parts.push(`contrast(${combinedContrast}%)`);
      break;
    }
    case 'night-dim': {
      const effectiveBrightness = Math.round(brightness * 0.78);
      parts.push('sepia(8%)');
      parts.push(`brightness(${effectiveBrightness}%)`);
      parts.push(`contrast(${combinedContrast}%)`);
      break;
    }
    case 'invert-bw': {
      parts.push('invert(92%)');
      parts.push('hue-rotate(180deg)');
      if (brightness !== 100) parts.push(`brightness(${Math.round(brightness)}%)`);
      if (combinedContrast !== 100) parts.push(`contrast(${combinedContrast}%)`);
      break;
    }
    case 'none':
    default: {
      if (brightness !== 100) parts.push(`brightness(${Math.round(brightness)}%)`);
      if (combinedContrast !== 100) parts.push(`contrast(${combinedContrast}%)`);
      break;
    }
  }

  return parts.length > 0 ? `filter: ${parts.join(' ')};` : '';
}

export function hasSavedCbzPrefs(bookId: string): boolean {
  if (!bookId || typeof globalThis.localStorage === 'undefined') return false;
  try {
    return globalThis.localStorage.getItem(`${STORAGE_KEY_PREFIX}${bookId}`) !== null;
  } catch {
    return false;
  }
}

export function loadCbzPrefs(bookId: string): CbzBookPrefs {
  if (!bookId || typeof globalThis.localStorage === 'undefined') {
    return { ...DEFAULT_CBZ_PREFS };
  }
  try {
    const raw = globalThis.localStorage.getItem(`${STORAGE_KEY_PREFIX}${bookId}`);
    if (!raw) return { ...DEFAULT_CBZ_PREFS };
    return sanitizeCbzPrefs(JSON.parse(raw) as Partial<CbzBookPrefs>);
  } catch {
    return { ...DEFAULT_CBZ_PREFS };
  }
}

export function saveCbzPrefs(bookId: string, prefs: CbzBookPrefs): void {
  if (!bookId || typeof globalThis.localStorage === 'undefined') return;
  try {
    globalThis.localStorage.setItem(
      `${STORAGE_KEY_PREFIX}${bookId}`,
      JSON.stringify(sanitizeCbzPrefs(prefs)),
    );
  } catch {
    // Ignore storage quota / privacy mode errors.
  }
}
