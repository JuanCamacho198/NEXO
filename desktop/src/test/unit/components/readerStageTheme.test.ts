import { describe, expect, it } from 'vitest';
import { getReaderStageTheme } from '$lib/features/reader/chrome/readerStageTheme';

describe('readerStageTheme', () => {
  it('maps paper, sepia, night, and oled to harmonized stage and card surfaces', () => {
    expect(getReaderStageTheme('paper')).toMatchObject({
      stageBg: '#efece6',
      cardBg: '#faf8f5',
      cardBorder: 'rgba(0, 0, 0, 0.06)',
    });
    expect(getReaderStageTheme('sepia')).toMatchObject({
      stageBg: '#e8dec8',
      cardBg: '#f5eedd',
    });
    expect(getReaderStageTheme('night')).toMatchObject({
      stageBg: '#0f1424',
      cardBg: '#151b2e',
    });
    expect(getReaderStageTheme('oled')).toMatchObject({
      stageBg: '#000000',
      cardBg: '#000000',
      cardBorder: 'rgba(255, 255, 255, 0.06)',
      cardShadow: 'none',
    });
  });

  it('falls back to paper for undefined or unknown themeMode', () => {
    expect(getReaderStageTheme(undefined)).toEqual(getReaderStageTheme('paper'));
    expect(getReaderStageTheme('unknown-theme')).toEqual(getReaderStageTheme('paper'));
  });
});
