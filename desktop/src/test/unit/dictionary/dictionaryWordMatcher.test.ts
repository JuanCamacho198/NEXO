import { describe, expect, it } from 'vitest';
import {
  buildDictionaryWordRegex,
  buildDictionaryWordSource,
  findWordMatches,
} from '$lib/shared/dictionary/dictionaryWordMatcher';

const texts = (text: string, words: string[], limit?: number): string[] => {
  const regex = buildDictionaryWordRegex(words)!;
  return findWordMatches(text, regex, limit).map((m) => text.slice(m.start, m.end));
};

describe('dictionaryWordMatcher', () => {
  it('matches a whole word case-insensitively next to punctuation', () => {
    expect(texts('Word, said he.', ['word'])).toEqual(['Word']);
  });

  it('does not match inside longer words', () => {
    expect(texts('words and swordfish', ['word'])).toEqual([]);
  });

  it('handles accented and Spanish words', () => {
    expect(texts('La canción más lenta; canciones no.', ['canción', 'más'])).toEqual([
      'canción',
      'más',
    ]);
    expect(texts('añoranza y añoranzas', ['añoranza'])).toEqual(['añoranza']);
  });

  it('prefers the longest saved form first', () => {
    expect(texts('ice cream and ice', ['ice', 'ice cream'])).toEqual(['ice cream', 'ice']);
  });

  it('escapes regex specials and dedupes', () => {
    expect(texts('a c++ b', ['c++', 'c++'])).toEqual(['c++']);
    expect(buildDictionaryWordSource(['x', 'x', ' x '])!.match(/x/g)).toHaveLength(1);
  });

  it('keeps the backslash of the property classes in the source', () => {
    expect(buildDictionaryWordSource(['a'])).toContain('\\p{L}');
  });

  it('returns null with no usable words', () => {
    expect(buildDictionaryWordRegex([])).toBeNull();
    expect(buildDictionaryWordRegex(['  ', ''])).toBeNull();
  });

  it('caps the number of matches', () => {
    expect(texts('a a a a a', ['a'], 3)).toHaveLength(3);
  });
});
