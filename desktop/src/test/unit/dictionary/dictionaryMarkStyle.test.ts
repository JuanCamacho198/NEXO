import { describe, expect, it } from 'vitest';
import {
  dictionaryMarkStyle,
  parseDictionaryMarkMode,
} from '$lib/shared/dictionary/dictionaryMarkStyle';

const rect = { left: 10, top: 20, width: 30, height: 12 };

describe('dictionaryMarkStyle', () => {
  it('defaults unknown values to box', () => {
    expect(parseDictionaryMarkMode(null)).toBe('box');
    expect(parseDictionaryMarkMode('nope')).toBe('box');
    expect(parseDictionaryMarkMode('off')).toBe('off');
  });

  it('paints nothing when off', () => {
    expect(dictionaryMarkStyle('off', rect)).toBeNull();
  });

  it('inflates a box by 1px horizontally and never takes pointer events', () => {
    const css = dictionaryMarkStyle('box', rect)!;
    expect(css).toContain('left:9px');
    expect(css).toContain('width:32px');
    expect(css).toContain('pointer-events:none');
    expect(css).toContain('border-radius:4px');
  });

  it('draws a dotted bottom border for underline', () => {
    const css = dictionaryMarkStyle('underline', rect)!;
    expect(css).toContain('border-bottom:2px dotted');
    expect(css).toContain('left:10px');
  });
});
