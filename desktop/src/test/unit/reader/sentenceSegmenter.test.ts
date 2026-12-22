import { describe, expect, it } from 'vitest';
import {
  MAX_SENTENCE_LENGTH,
  segmentBlocks,
  segmentText,
} from '$lib/features/reader/tts/sentenceSegmenter';

describe('sentenceSegmenter', () => {
  it('splits basic Spanish and English sentences with accurate char offsets', () => {
    const input = 'Hola mundo. ¿Cómo estás? ¡Todo muy bien! Seguimos leyendo…';
    const result = segmentText(input);

    expect(result.map((s) => s.text)).toEqual([
      'Hola mundo.',
      '¿Cómo estás?',
      '¡Todo muy bien!',
      'Seguimos leyendo…',
    ]);
    expect(result.map((s) => s.index)).toEqual([0, 1, 2, 3]);
    expect(result[0]!.charStart).toBe(0);
    expect(input.slice(result[0]!.charStart, result[0]!.charEnd)).toBe('Hola mundo.');
    expect(input.slice(result[1]!.charStart, result[1]!.charEnd)).toBe('¿Cómo estás?');
  });

  it('preserves common Spanish and English abbreviations without false splits', () => {
    const input =
      'El Sr. García habló con la Dra. Pérez en la pág. 12 sobre Mr. Smith y St. Louis, etc. Luego se fue.';
    const result = segmentText(input);

    expect(result).toHaveLength(2);
    expect(result[0]!.text).toBe(
      'El Sr. García habló con la Dra. Pérez en la pág. 12 sobre Mr. Smith y St. Louis, etc.',
    );
    expect(result[1]!.text).toBe('Luego se fue.');
  });

  it('does not split decimal numbers or initials', () => {
    const input = 'El valor de pi es 3.14 aproximadamente. J. K. Rowling escribió la saga.';
    const result = segmentText(input);

    expect(result).toHaveLength(2);
    expect(result[0]!.text).toBe('El valor de pi es 3.14 aproximadamente.');
    expect(result[1]!.text).toBe('J. K. Rowling escribió la saga.');
  });

  it('handles Spanish dialogue dashes and ellipsis', () => {
    const input = '—No puedo creerlo... —dijo ella. —Pues créelo —respondió él.';
    const result = segmentText(input);

    expect(result.length).toBeGreaterThanOrEqual(2);
    expect(result[0]!.text).toContain('—No puedo creerlo...');
    expect(result[result.length - 1]!.text).toContain('—respondió él.');
  });

  it('splits overly long sentences (> 320 chars) cleanly at ; : or , boundaries', () => {
    const clauseA =
      'En un lugar de la Mancha, de cuyo nombre no quiero acordarme, no ha mucho tiempo que vivía un hidalgo de los de lanza en astillero, adarga antigua, rocín flaco y galgo corredor';
    const clauseB =
      'una olla de algo más vaca que carnero, salpicón las más noches, duelos y quebrantos los sábados, lantejas los viernes, algún palomino de añadidura los domingos';
    const clauseC = 'consumían las tres partes de su hacienda en aquella apacible casa castellana.';
    const input = `${clauseA}; ${clauseB}, ${clauseC}`;
    expect(input.length).toBeGreaterThan(MAX_SENTENCE_LENGTH);

    const result = segmentText(input);
    expect(result.length).toBeGreaterThanOrEqual(2);
    for (const s of result) {
      expect(s.text.length).toBeLessThanOrEqual(MAX_SENTENCE_LENGTH);
    }
    expect(result[0]!.text.endsWith(';')).toBe(true);
  });

  it('skips whitespace-only and punctuation-only fragments', () => {
    const input = '   ...   ---   !   Hola.   ***   ';
    const result = segmentText(input);

    expect(result).toHaveLength(1);
    expect(result[0]!.text).toBe('Hola.');
  });

  it('segments multiple blocks preserving sequential indices and node refs', () => {
    const result = segmentBlocks([
      { text: 'Primera oración. Segunda oración.', locatorOrNodeRef: 'block:0' },
      { text: '   ', locatorOrNodeRef: 'block:1' },
      { text: 'Tercera oración!', locatorOrNodeRef: 'block:2' },
    ]);

    expect(result).toHaveLength(3);
    expect(result.map((s) => s.index)).toEqual([0, 1, 2]);
    expect(result.map((s) => s.locatorOrNodeRef)).toEqual(['block:0', 'block:0', 'block:2']);
  });
});
