import type { CbzReadingDirection, CbzViewMode } from './cbzLayout';

export type CbzFitMode = 'page' | 'width';

export type CbzBookPrefs = {
  mode: CbzViewMode;
  direction: CbzReadingDirection;
  coverAlone: boolean;
  fitMode: CbzFitMode;
};

export const DEFAULT_CBZ_PREFS: CbzBookPrefs = {
  mode: 'single',
  direction: 'ltr',
  coverAlone: true,
  fitMode: 'page',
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

export function sanitizeCbzPrefs(input?: Partial<CbzBookPrefs> | null): CbzBookPrefs {
  return {
    mode: isValidMode(input?.mode) ? input.mode : DEFAULT_CBZ_PREFS.mode,
    direction: isValidDirection(input?.direction) ? input.direction : DEFAULT_CBZ_PREFS.direction,
    coverAlone:
      typeof input?.coverAlone === 'boolean' ? input.coverAlone : DEFAULT_CBZ_PREFS.coverAlone,
    fitMode: isValidFitMode(input?.fitMode) ? input.fitMode : DEFAULT_CBZ_PREFS.fitMode,
  };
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
