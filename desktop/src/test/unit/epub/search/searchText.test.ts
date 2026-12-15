import { describe, expect, it } from 'vitest';
import { foldForSearch, foldQuery } from '$lib/features/reader/viewer-epub/search/searchText';

describe('foldForSearch', () => {
  it('drops accents and case', () => {
    expect(foldForSearch('Canción ÁRBOL Pingüino').text).toBe('cancion arbol pinguino');
  });

  it('folds decomposed accents the same as precomposed ones', () => {
    expect(foldForSearch('canción').text).toBe(foldForSearch('canción').text);
  });

  it('folds ñ to n (the tilde is a combining mark)', () => {
    expect(foldForSearch('Año').text).toBe('ano');
  });

  it('collapses whitespace runs to one space', () => {
    expect(foldForSearch('a \n\t  b').text).toBe('a b');
  });

  it('maps every folded char back to its source span', () => {
    const source = 'xÉ  y';
    const f = foldForSearch(source);
    expect(f.text).toBe('xe y');
    expect(f.starts).toEqual([0, 1, 2, 4]);
    expect(f.ends).toEqual([1, 2, 4, 5]);
  });

  it('maps a decomposed char to the whole base+mark span', () => {
    const f = foldForSearch('éx');
    expect(f.text).toBe('ex');
    expect(f.starts).toEqual([0, 2]);
    expect(f.ends).toEqual([2, 3]);
  });
});

describe('foldQuery', () => {
  it('trims and folds', () => {
    expect(foldQuery('  CANCIÓN  ')).toBe('cancion');
  });

  it('is empty for whitespace', () => {
    expect(foldQuery('   ')).toBe('');
  });
});
