export interface ReaderStageTheme {
  /** Surrounding stage canvas behind the EPUB page card. */
  stageBg: string;
  /** Page card surface, matching the active reading theme. */
  cardBg: string;
  /** Delicate hairline border around the windowed page card. */
  cardBorder: string;
  /** Soft elevation shadow around the windowed page card. */
  cardShadow: string;
}

const READER_STAGE_THEMES: Record<string, ReaderStageTheme> = {
  paper: {
    stageBg: '#efece6',
    cardBg: '#faf8f5',
    cardBorder: 'rgba(0, 0, 0, 0.06)',
    cardShadow: '0 8px 28px rgba(24, 20, 14, 0.08), 0 1px 3px rgba(24, 20, 14, 0.05)',
  },
  sepia: {
    stageBg: '#e8dec8',
    cardBg: '#f5eedd',
    cardBorder: 'rgba(91, 70, 54, 0.1)',
    cardShadow: '0 8px 28px rgba(58, 42, 24, 0.09), 0 1px 3px rgba(58, 42, 24, 0.06)',
  },
  night: {
    stageBg: '#0f1424',
    cardBg: '#151b2e',
    cardBorder: 'rgba(200, 204, 216, 0.08)',
    cardShadow: '0 10px 30px rgba(0, 0, 0, 0.38), 0 1px 3px rgba(0, 0, 0, 0.24)',
  },
  oled: {
    stageBg: '#000000',
    cardBg: '#000000',
    cardBorder: 'rgba(255, 255, 255, 0.06)',
    cardShadow: 'none',
  },
};

export function getReaderStageTheme(themeMode: string | undefined): ReaderStageTheme {
  if (!themeMode) return READER_STAGE_THEMES.paper;
  return READER_STAGE_THEMES[themeMode] ?? READER_STAGE_THEMES.paper;
}
