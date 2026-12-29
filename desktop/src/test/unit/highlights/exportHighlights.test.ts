import { describe, expect, it } from 'vitest';
import {
  buildExportFilename,
  formatHighlightsForExport,
  groupHighlightsByBook,
  resolveHighlightColorId,
  sanitizeExportFilename,
  type ExportableBookHighlights,
  type HighlightExportOptions,
} from '$lib/features/highlights/exportHighlights';
import type { HighlightDto, LibraryBookDto } from '$lib/shared/types';
import type { MessageKey } from '$lib/shared/i18n';

const ALL_ON: HighlightExportOptions = {
  format: 'markdown',
  includeNotes: true,
  includeColors: true,
  includeTags: true,
};

const FIXED_STRINGS = {
  exportTitle: 'Subrayados y notas',
  noteLabel: 'Nota',
  pagePrefix: 'Pág.',
  exportDate: '2026-12-20',
};

const sampleBook: ExportableBookHighlights = {
  bookId: 'book-1',
  bookTitle: 'Meditaciones',
  author: 'Marco Aurelio',
  highlights: [
    {
      text: 'Tienes poder sobre tu mente, no sobre los acontecimientos externos.',
      note: 'Recordar esto en momentos difíciles.',
      colorLabel: 'Amarillo',
      tags: ['estoicismo', 'mente'],
      pageNumber: 42,
    },
    {
      text: 'Primera línea de la cita.\nSegunda línea de la cita.',
      note: null,
      colorLabel: 'Azul',
      tags: ['#favorito'],
      locationLabel: 'Cap. 4 · Pág. 88',
    },
  ],
};

const secondBook: ExportableBookHighlights = {
  bookId: 'book-2',
  bookTitle: 'Dune',
  author: 'Frank Herbert',
  highlights: [
    {
      text: 'El miedo es el asesino de la mente.',
      note: 'Letanía contra el miedo',
      colorLabel: 'Verde',
      tags: ['scifi'],
      pageNumber: 12,
    },
  ],
};

describe('formatHighlightsForExport — Markdown', () => {
  it('formats a single book with author, multiline quotes, notes, colors, and tags', () => {
    const out = formatHighlightsForExport([sampleBook], ALL_ON, FIXED_STRINGS);

    expect(out).toBe(
      [
        '# Meditaciones',
        '',
        '*Marco Aurelio* · 2 subrayados · 2026-12-20',
        '',
        '---',
        '',
        '> Tienes poder sobre tu mente, no sobre los acontecimientos externos.',
        '',
        '**Nota:** Recordar esto en momentos difíciles.',
        '',
        '*Pág. 42 · Amarillo · #estoicismo #mente*',
        '',
        '---',
        '',
        '> Primera línea de la cita.',
        '> Segunda línea de la cita.',
        '',
        '*Cap. 4 · Pág. 88 · Azul · #favorito*',
      ].join('\n'),
    );
  });

  it('omits blank author in single-book metadata line', () => {
    const bookWithoutAuthor: ExportableBookHighlights = {
      ...sampleBook,
      author: '   ',
      highlights: [sampleBook.highlights[0]],
    };
    const out = formatHighlightsForExport([bookWithoutAuthor], ALL_ON, FIXED_STRINGS);

    expect(out).toContain('# Meditaciones\n\n1 subrayado · 2026-12-20');
    expect(out).not.toContain('** ·');
  });

  it('formats multiple books with export title, summary line, and per-book headings', () => {
    const out = formatHighlightsForExport([sampleBook, secondBook], ALL_ON, FIXED_STRINGS);

    expect(out).toContain('# Subrayados y notas\n\n3 subrayados · 2 libros · 2026-12-20\n\n---');
    expect(out).toContain('## Meditaciones\n\n*Marco Aurelio*');
    expect(out).toContain('## Dune\n\n*Frank Herbert*');
    expect(out).toContain('> El miedo es el asesino de la mente.');
    expect(out).toContain('**Nota:** Letanía contra el miedo');
    expect(out).toContain('*Pág. 12 · Verde · #scifi*');
  });

  it('respects includeNotes, includeColors, and includeTags toggles independently', () => {
    const noNotes = formatHighlightsForExport(
      [sampleBook],
      { ...ALL_ON, includeNotes: false },
      FIXED_STRINGS,
    );
    expect(noNotes).not.toContain('**Nota:**');
    expect(noNotes).toContain('*Pág. 42 · Amarillo · #estoicismo #mente*');

    const noColors = formatHighlightsForExport(
      [sampleBook],
      { ...ALL_ON, includeColors: false },
      FIXED_STRINGS,
    );
    expect(noColors).toContain('**Nota:** Recordar esto en momentos difíciles.');
    expect(noColors).toContain('*Pág. 42 · #estoicismo #mente*');
    expect(noColors).not.toContain('Amarillo');

    const noTags = formatHighlightsForExport(
      [sampleBook],
      { ...ALL_ON, includeTags: false },
      FIXED_STRINGS,
    );
    expect(noTags).toContain('*Pág. 42 · Amarillo*');
    expect(noTags).not.toContain('#estoicismo');

    const allOff = formatHighlightsForExport(
      [sampleBook],
      { format: 'markdown', includeNotes: false, includeColors: false, includeTags: false },
      FIXED_STRINGS,
    );
    expect(allOff).not.toContain('**Nota:**');
    expect(allOff).not.toContain('Amarillo');
    expect(allOff).not.toContain('#estoicismo');
    expect(allOff).toContain('*Pág. 42*');
  });

  it('includes source URL and domain in Markdown and plain text export for web articles', () => {
    const articleBook: ExportableBookHighlights = {
      bookId: 'art-1',
      bookTitle: 'The Craft of Quiet Reading',
      author: 'Elena Vance',
      sourceUrl: 'https://www.ledger.example.com/essays/quiet-reading',
      highlights: [
        {
          text: 'A quiet page is an invitation to think slowly.',
          note: 'Great thesis line.',
          colorLabel: 'Amarillo',
          tags: ['reading'],
          pageNumber: 1,
        },
      ],
    };

    const md = formatHighlightsForExport([articleBook], ALL_ON, {
      ...FIXED_STRINGS,
      sourceLabel: 'Fuente',
    });
    expect(md).toContain(
      '**Fuente:** [ledger.example.com](https://www.ledger.example.com/essays/quiet-reading)',
    );

    const multiMd = formatHighlightsForExport([articleBook, secondBook], ALL_ON, {
      ...FIXED_STRINGS,
      sourceLabel: 'Source',
    });
    expect(multiMd).toContain(
      '## The Craft of Quiet Reading\n\n*Elena Vance*\n\n**Source:** [ledger.example.com](https://www.ledger.example.com/essays/quiet-reading)',
    );

    const txt = formatHighlightsForExport(
      [articleBook],
      { ...ALL_ON, format: 'plain_text' },
      { ...FIXED_STRINGS, sourceLabel: 'Fuente' },
    );
    expect(txt).toContain(
      'Fuente: https://www.ledger.example.com/essays/quiet-reading (ledger.example.com)',
    );
  });

  it('attaches sourceUrl in groupHighlightsByBook for web articles only', () => {
    const t = (key: MessageKey) => key;
    const books = [
      {
        id: 'art-1',
        title: 'Quiet Reading',
        author: 'Elena Vance',
        sourceAddonId: 'web-article:5',
        sourceItemId: 'https://ledger.example.com/quiet-reading',
      },
    ] as unknown as LibraryBookDto[];
    const highlights: HighlightDto[] = [
      {
        id: 'h-art',
        bookId: 'art-1',
        text: 'Quoted line',
        note: null,
        color: '#FACC15',
        pageNumber: 1,
        cfi: null,
        rectJson: '[]',
        createdAt: '2026-12-20T10:00:00Z',
        updatedAt: '2026-12-20T10:00:00Z',
      },
    ];
    const grouped = groupHighlightsByBook(highlights, books, new Map(), t);
    expect(grouped[0].sourceUrl).toBe('https://ledger.example.com/quiet-reading');
  });

  it('returns empty string when there are no non-empty highlights', () => {
    expect(formatHighlightsForExport([], ALL_ON, FIXED_STRINGS)).toBe('');
    expect(
      formatHighlightsForExport(
        [{ bookId: 'b', bookTitle: 'Empty', highlights: [{ text: '   ' }] }],
        ALL_ON,
        FIXED_STRINGS,
      ),
    ).toBe('');
  });
});

describe('formatHighlightsForExport — Plain Text', () => {
  const PLAIN_ALL_ON: HighlightExportOptions = {
    format: 'plain_text',
    includeNotes: true,
    includeColors: true,
    includeTags: true,
  };

  it('formats a single book without Markdown markers', () => {
    const out = formatHighlightsForExport([sampleBook], PLAIN_ALL_ON, FIXED_STRINGS);

    expect(out).toBe(
      [
        'Meditaciones',
        '============',
        'Marco Aurelio | 2 subrayados | 2026-12-20',
        '',
        '"Tienes poder sobre tu mente, no sobre los acontecimientos externos."',
        'Nota: Recordar esto en momentos difíciles.',
        '[Pág. 42 | Amarillo | #estoicismo #mente]',
        '',
        '---',
        '',
        '"Primera línea de la cita.',
        'Segunda línea de la cita."',
        '[Cap. 4 · Pág. 88 | Azul | #favorito]',
      ].join('\n'),
    );
    expect(out).not.toContain('# Meditaciones');
    expect(out).not.toContain('**Nota:**');
    expect(out).not.toContain('> ');
  });

  it('formats multiple books cleanly in plain text', () => {
    const out = formatHighlightsForExport([sampleBook, secondBook], PLAIN_ALL_ON, FIXED_STRINGS);

    expect(out).toContain(
      'Subrayados y notas\n==================\n3 subrayados | 2 libros | 2026-12-20',
    );
    expect(out).toContain('Meditaciones — Marco Aurelio\n----------------------------');
    expect(out).toContain('Dune — Frank Herbert\n--------------------');
    expect(out).toContain('"El miedo es el asesino de la mente."');
    expect(out).toContain('Nota: Letanía contra el miedo');
    expect(out).toContain('[Pág. 12 | Verde | #scifi]');
  });

  it('omits metadata bracket line when location, color, and tags are all absent or disabled', () => {
    const minimal: ExportableBookHighlights = {
      bookId: 'b1',
      bookTitle: 'Notas',
      highlights: [{ text: 'Solo texto', colorLabel: 'Amarillo', tags: ['a'] }],
    };
    const out = formatHighlightsForExport(
      [minimal],
      { format: 'plain_text', includeNotes: false, includeColors: false, includeTags: false },
      FIXED_STRINGS,
    );

    expect(out).toContain('"Solo texto"');
    expect(out).not.toContain('[');
  });
});

describe('sanitizeExportFilename & buildExportFilename', () => {
  it('strips invalid filesystem characters and collapses whitespace', () => {
    expect(sanitizeExportFilename('  El: Libro / *Prohibido*? "Test" <1|2>  ')).toBe(
      'El Libro Prohibido Test 1 2',
    );
  });

  it('caps filename length at 80 characters', () => {
    const longTitle = 'A'.repeat(120);
    expect(sanitizeExportFilename(longTitle)).toHaveLength(80);
  });

  it('returns fallback when sanitized name is empty', () => {
    expect(sanitizeExportFilename('\\\\/**??||')).toBe('subrayados');
    expect(sanitizeExportFilename('   ', 'highlights')).toBe('highlights');
  });

  it('builds single-book and multi-book filenames with correct extension', () => {
    expect(buildExportFilename([sampleBook], 'markdown', 'subrayados', '2026-12-20')).toBe(
      'Meditaciones.md',
    );
    expect(buildExportFilename([sampleBook], 'plain_text', 'subrayados', '2026-12-20')).toBe(
      'Meditaciones.txt',
    );
    expect(
      buildExportFilename([sampleBook, secondBook], 'markdown', 'subrayados', '2026-12-20'),
    ).toBe('subrayados-2026-12-20.md');
    expect(
      buildExportFilename([sampleBook, secondBook], 'plain_text', 'subrayados', '2026-12-20'),
    ).toBe('subrayados-2026-12-20.txt');
  });
});

describe('resolveHighlightColorId & groupHighlightsByBook', () => {
  it('resolves canonical hex, legacy hex, legacy keys, and unknown values', () => {
    expect(resolveHighlightColorId('#FACC15')).toBe('yellow');
    expect(resolveHighlightColorId('#4ade80')).toBe('green');
    expect(resolveHighlightColorId('#3B82F6')).toBe('blue');
    expect(resolveHighlightColorId('#F97316')).toBe('orange');
    expect(resolveHighlightColorId('#EF4444')).toBe('red');
    expect(resolveHighlightColorId('blue')).toBe('blue');
    expect(resolveHighlightColorId('not-a-color')).toBe('yellow');
  });

  it('groups HighlightDto rows by book and attaches localized color labels and tags', () => {
    const t = (key: MessageKey) => {
      const map: Partial<Record<MessageKey, string>> = {
        'highlight.color.yellow': 'Amarillo',
        'highlight.color.blue': 'Azul',
        'settings.unknownBook': 'Libro desconocido',
      };
      return map[key] ?? key;
    };

    const books = [
      { id: 'b1', title: 'Dune', author: 'Frank Herbert' },
    ] as unknown as LibraryBookDto[];

    const highlights: HighlightDto[] = [
      {
        id: 'h1',
        bookId: 'b1',
        text: 'Cita 1',
        note: 'Mi nota',
        color: '#FACC15',
        pageNumber: 10,
        cfi: null,
        rectJson: '[]',
        createdAt: '2026-12-20T10:00:00Z',
        updatedAt: '2026-12-20T10:00:00Z',
      },
      {
        id: 'h2',
        bookId: 'missing-book',
        text: 'Cita 2',
        note: null,
        color: 'blue',
        pageNumber: 0,
        cfi: null,
        rectJson: '[]',
        createdAt: '2026-12-20T11:00:00Z',
        updatedAt: '2026-12-20T11:00:00Z',
      },
    ];

    const tags = new Map<string, string[]>([['h1', ['scifi', 'clave']]]);
    const grouped = groupHighlightsByBook(highlights, books, tags, t);

    expect(grouped).toHaveLength(2);
    expect(grouped[0]).toEqual({
      bookId: 'b1',
      bookTitle: 'Dune',
      author: 'Frank Herbert',
      highlights: [
        {
          text: 'Cita 1',
          note: 'Mi nota',
          colorLabel: 'Amarillo',
          tags: ['scifi', 'clave'],
          pageNumber: 10,
          createdAt: '2026-12-20T10:00:00Z',
        },
      ],
    });
    expect(grouped[1]).toEqual({
      bookId: 'missing-book',
      bookTitle: 'Libro desconocido',
      author: null,
      highlights: [
        {
          text: 'Cita 2',
          note: null,
          colorLabel: 'Azul',
          tags: [],
          pageNumber: null,
          createdAt: '2026-12-20T11:00:00Z',
        },
      ],
    });
  });
});
