import { describe, expect, it } from 'vitest';
import {
  cleanPdfPages,
  cleanPdfPageText,
  detectRunningHeadersAndFooters,
  isStandalonePageNumber,
  normalizeRunningLine,
} from '$lib/features/reader/tts/pdfTextCleaner';

describe('pdfTextCleaner', () => {
  describe('hyphenated line-break rejoining', () => {
    it('rejoins soft hyphenated Spanish and English words split across lines', () => {
      const raw = 'Esta es una pala-\nbra dividida y también extraor-\ndinaria.';
      expect(cleanPdfPageText(raw)).toBe(
        'Esta es una palabra dividida y también extraordinaria.',
      );
    });

    it('rejoins Unicode soft hyphens (\\u00AD) across line breaks and inside words', () => {
      const raw = 'Com\u00ADputa\u00AD\ndora moderna.';
      expect(cleanPdfPageText(raw)).toBe('Computadora moderna.');
    });

    it('rejoins hyphenated line breaks with trailing/leading horizontal whitespace', () => {
      const raw = 'El desarro-   \n  llo continúa.';
      expect(cleanPdfPageText(raw)).toBe('El desarrollo continúa.');
    });

    it('preserves real compound hyphens (capitalized, numeric, multi-part, known prefixes)', () => {
      expect(cleanPdfPageText('Ruta Madrid-\nBarcelona hoy.')).toBe(
        'Ruta Madrid-Barcelona hoy.',
      );
      expect(cleanPdfPageText('El virus COVID-\n19 cambió todo.')).toBe(
        'El virus COVID-19 cambió todo.',
      );
      expect(cleanPdfPageText('Periodo 2020-\n2025 completo.')).toBe(
        'Periodo 2020-2025 completo.',
      );
      expect(cleanPdfPageText('Keep up-to-\ndate with news.')).toBe(
        'Keep up-to-date with news.',
      );
      expect(cleanPdfPageText('She has strong self-\nesteem and is well-\nknown.')).toBe(
        'She has strong self-esteem and is well-known.',
      );
    });
  });

  describe('standalone page number removal', () => {
    it('detects plain, decorated, labeled, and ratio page numbers', () => {
      expect(isStandalonePageNumber('42')).toBe(true);
      expect(isStandalonePageNumber('- 42 -')).toBe(true);
      expect(isStandalonePageNumber('— 108 —')).toBe(true);
      expect(isStandalonePageNumber('Página 42')).toBe(true);
      expect(isStandalonePageNumber('Pág. 42')).toBe(true);
      expect(isStandalonePageNumber('Page 42')).toBe(true);
      expect(isStandalonePageNumber('Page 42 of 300')).toBe(true);
      expect(isStandalonePageNumber('Página 42 de 300')).toBe(true);
      expect(isStandalonePageNumber('42 / 300')).toBe(true);
      expect(isStandalonePageNumber('42/300')).toBe(true);
      expect(isStandalonePageNumber('Capítulo 42')).toBe(false);
      expect(isStandalonePageNumber('En 1984 ocurrió algo.')).toBe(false);
    });

    it('removes standalone page numbers from page text', () => {
      const raw = [
        '42',
        '',
        'El primer párrafo continúa',
        'sin interrupciones.',
        '',
        '- 42 -',
        'Página 42',
        'Page 42',
        '42 / 300',
      ].join('\n');

      expect(cleanPdfPageText(raw)).toBe('El primer párrafo continúa sin interrupciones.');
    });

    it('removes isolated Roman numerals only at top/bottom of page', () => {
      const frontMatter = ['iv', '', 'Prólogo del autor.', '', 'xii'].join('\n');
      expect(cleanPdfPageText(frontMatter)).toBe('Prólogo del autor.');

      // Roman numeral in the middle of a page (e.g., section heading) is preserved
      const midSection = ['Texto inicial.', '', 'IV', '', 'Texto siguiente.'].join('\n');
      expect(cleanPdfPageText(midSection)).toBe('Texto inicial.\n\nIV\n\nTexto siguiente.');
    });

    it('returns empty string when a page contains only a page number', () => {
      expect(cleanPdfPageText('   42   ')).toBe('');
      expect(cleanPdfPageText('Page 12 of 200')).toBe('');
    });
  });

  describe('line wraps and paragraph preservation', () => {
    it('collapses mid-sentence line wraps into spaces while preserving paragraph breaks', () => {
      const raw = [
        'En un lugar de la Mancha,',
        'de cuyo nombre no quiero acordarme,',
        'no ha mucho tiempo que vivía un hidalgo.',
        '',
        'Tenía en su casa una ama',
        'que pasaba de los cuarenta.',
      ].join('\n');

      expect(cleanPdfPageText(raw)).toBe(
        'En un lugar de la Mancha, de cuyo nombre no quiero acordarme, no ha mucho tiempo que vivía un hidalgo.\n\n' +
          'Tenía en su casa una ama que pasaba de los cuarenta.',
      );
    });

    it('normalizes Windows CRLF line endings and extra spaces', () => {
      const raw = 'Primera   línea\r\nsegunda   línea.\r\n\r\nTercera   línea.';
      expect(cleanPdfPageText(raw)).toBe('Primera línea segunda línea.\n\nTercera línea.');
    });

    it('handles empty and whitespace-only input cleanly', () => {
      expect(cleanPdfPageText('')).toBe('');
      expect(cleanPdfPageText('   \n\n\t  ')).toBe('');
    });
  });

  describe('repeating running headers and footers', () => {
    it('normalizes running lines by ignoring edge page numbers', () => {
      expect(normalizeRunningLine('12   DON QUIJOTE')).toBe('don quijote');
      expect(normalizeRunningLine('DON QUIJOTE   13')).toBe('don quijote');
    });

    it('detects and strips repeating running headers and footers across pages', () => {
      const pages = [
        '12  EL QUIJOTE\n\nPrimer párrafo de la página doce.\n\nEditorial Clásica',
        'EL QUIJOTE  13\n\nPrimer párrafo de la página trece.\n\nEditorial Clásica',
        '14  EL QUIJOTE\n\nPrimer párrafo de la página catorce.\n\nEditorial Clásica',
      ];

      const detected = detectRunningHeadersAndFooters(pages);
      expect(detected.headers.has('el quijote')).toBe(true);
      expect(detected.footers.has('editorial clásica')).toBe(true);

      const cleaned = cleanPdfPages(pages);
      expect(cleaned).toEqual([
        'Primer párrafo de la página doce.',
        'Primer párrafo de la página trece.',
        'Primer párrafo de la página catorce.',
      ]);
    });

    it('does not strip unique first/last lines that do not repeat', () => {
      const pages = [
        'Capítulo Uno\n\nContenido uno.\n\nFinal uno.',
        'Capítulo Dos\n\nContenido dos.\n\nFinal dos.',
      ];

      const cleaned = cleanPdfPages(pages);
      expect(cleaned).toEqual([
        'Capítulo Uno\n\nContenido uno.\n\nFinal uno.',
        'Capítulo Dos\n\nContenido dos.\n\nFinal dos.',
      ]);
    });
  });
});
