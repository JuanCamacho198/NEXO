import { describe, expect, it, vi } from 'vitest';
import {
  createDictionaryLookupHandlers,
  defaultTranslatePair,
  detectDiacriticLanguage,
  formatAttribution,
  lemmaCandidates,
  resolveWordLookupLanguages,
} from '$lib/features/dictionary/dictionaryLookup';
import type {
  DefinitionResult,
  DictionaryLookupPort,
} from '$lib/shared/ports/DictionaryLookupPort';
import type { TranslationPort } from '$lib/shared/ports/TranslationPort';
import type { DictionaryWordDto } from '$lib/shared/types';

function makeWord(
  overrides: Partial<DictionaryWordDto> & { id: string; word: string },
): DictionaryWordDto {
  return {
    createdAt: '2026-09-19T12:00:00.000Z',
    ...overrides,
  };
}

function makeTranslationPort(opts?: {
  sourceLanguage?: string | null;
  targetLanguage?: string | null;
  definitionLanguage?: string | null;
  bookSourceLanguage?: string | null;
}): TranslationPort {
  return {
    getPreferences: vi.fn(async () => ({
      sourceLanguage: opts?.sourceLanguage ?? null,
      targetLanguage: opts?.targetLanguage ?? 'es',
      definitionLanguage: opts?.definitionLanguage ?? 'es',
    })),
    getBookSourceLanguage: vi.fn(async () => opts?.bookSourceLanguage ?? null),
    translate: vi.fn(
      async ({ text, sourceLang, targetLang }) => `${sourceLang}->${targetLang}:${text}`,
    ),
  } as unknown as TranslationPort;
}

describe('defaultTranslatePair', () => {
  it('flips Spanish source to ES -> EN when reader target is es', () => {
    expect(defaultTranslatePair('es', 'es', 'es')).toEqual({
      sourceLang: 'es',
      targetLang: 'en',
    });
  });

  it('flips English source to EN -> ES when reader target is en', () => {
    expect(defaultTranslatePair('en', 'en', 'en')).toEqual({
      sourceLang: 'en',
      targetLang: 'es',
    });
  });

  it('keeps distinct source -> target pairs intact', () => {
    expect(defaultTranslatePair('fr', 'es', 'es')).toEqual({
      sourceLang: 'fr',
      targetLang: 'es',
    });
  });

  it('falls back to EN -> ES when source is unknown and reader target is es', () => {
    expect(defaultTranslatePair(null, 'es', 'es')).toEqual({
      sourceLang: 'en',
      targetLang: 'es',
    });
  });
});

describe('detectDiacriticLanguage', () => {
  it('detects Spanish, Portuguese, French, and German diacritics', () => {
    expect(detectDiacriticLanguage('estratégicos')).toBe('es');
    expect(detectDiacriticLanguage('niño')).toBe('es');
    expect(detectDiacriticLanguage('coração')).toBe('pt');
    expect(detectDiacriticLanguage('œuvre')).toBe('fr');
    expect(detectDiacriticLanguage('Straße')).toBe('de');
    expect(detectDiacriticLanguage('strategy')).toBeNull();
  });
});

describe('lemmaCandidates', () => {
  it('generates Spanish base-form candidates preserving accents', () => {
    expect(lemmaCandidates('estratégicos', 'es')).toContain('estratégico');
    expect(lemmaCandidates('felices', 'es')).toContain('feliz');
    expect(lemmaCandidates('naciones', 'es')).toContain('nación');
    expect(lemmaCandidates('árboles', 'es')).toContain('árbol');
    expect(lemmaCandidates('estratégica', 'es')).toContain('estratégico');
    expect(lemmaCandidates('estratégicas', 'es')).toEqual(
      expect.arrayContaining(['estratégica', 'estratégico']),
    );
  });

  it('generates English base-form candidates', () => {
    expect(lemmaCandidates('strategies', 'en')).toContain('strategy');
    expect(lemmaCandidates('walked', 'en')).toContain('walk');
    expect(lemmaCandidates('making', 'en')).toContain('make');
  });

  it('generates French/Portuguese/Italian plural base candidates', () => {
    expect(lemmaCandidates('livres', 'fr')).toContain('livre');
    expect(lemmaCandidates('casas', 'pt')).toContain('casa');
  });
});

describe('resolveWordLookupLanguages priority chain', () => {
  it('detects Spanish for "estratégicos" from "El arte de la guerra" and yields ES -> EN', async () => {
    const word = makeWord({
      id: 'w1',
      word: 'estratégicos',
      sourceBookId: 'book-sun-tzu',
      sourceBookTitle: 'El arte de la guerra',
      quote: 'Los planes estratégicos con la fuerza del ejército.',
    });

    const resolved = await resolveWordLookupLanguages(
      word,
      makeTranslationPort({ targetLanguage: 'es', definitionLanguage: 'es' }),
      'es',
    );

    expect(resolved.wordLang).toBe('es');
    expect(resolved.readerLang).toBe('es');
    expect(resolved.sourceLang).toBe('es');
    expect(resolved.targetLang).toBe('en');
  });

  it('prefers manual book preference > book metadata > local detection > account preference', async () => {
    const word = makeWord({
      id: 'w1',
      word: 'estratégicos',
      sourceBookId: 'book-1',
      sourceBookTitle: 'El arte de la guerra',
    });

    // 1. Manual book preference wins over metadata and local detection
    const r1 = await resolveWordLookupLanguages(
      word,
      makeTranslationPort({ bookSourceLanguage: 'fr', sourceLanguage: 'de' }),
      'es',
      () => 'it',
    );
    expect(r1.wordLang).toBe('fr');

    // 2. Book metadata wins over local detection and account preference
    const r2 = await resolveWordLookupLanguages(
      word,
      makeTranslationPort({ bookSourceLanguage: null, sourceLanguage: 'de' }),
      'es',
      () => 'it',
    );
    expect(r2.wordLang).toBe('it');

    // 3. Local detection wins over account preference
    const r3 = await resolveWordLookupLanguages(
      word,
      makeTranslationPort({ bookSourceLanguage: null, sourceLanguage: 'de' }),
      'es',
      () => null,
    );
    expect(r3.wordLang).toBe('es');

    // 4. Account preference used when nothing else matches
    const plainWord = makeWord({ id: 'w2', word: 'plan' });
    const r4 = await resolveWordLookupLanguages(
      plainWord,
      makeTranslationPort({ bookSourceLanguage: null, sourceLanguage: 'de' }),
      'es',
      () => null,
    );
    expect(r4.wordLang).toBe('de');
  });
});

describe('createDictionaryLookupHandlers defineWord lemma & language fallback', () => {
  it('falls back from "estratégicos" to base lemma "estratégico" when exact word returns empty', async () => {
    const defineSpy = vi.fn(
      async ({
        text,
        wordLang,
      }: {
        text: string;
        wordLang?: string | null;
      }): Promise<DefinitionResult> => {
        if (text === 'estratégico' && wordLang === 'es') {
          return {
            word: 'estratégico',
            definitions: [
              { text: 'Perteneciente o relativo a la estrategia.', partOfSpeech: 'Adjetivo' },
            ],
            source: 'native',
            attribution: 'Wiktionary CC BY-SA 4.0',
          };
        }
        return {
          word: text,
          definitions: [],
          source: 'native',
          attribution: 'Wiktionary CC BY-SA 4.0',
        };
      },
    );

    const lookupPort = { define: defineSpy } as unknown as DictionaryLookupPort;
    const handlers = createDictionaryLookupHandlers({
      lookupPort,
      translationPort: makeTranslationPort({ targetLanguage: 'es', definitionLanguage: 'es' }),
      getBookLanguage: () => 'es',
      getUiLocale: () => 'es',
    });

    const word = makeWord({
      id: 'w1',
      word: 'estratégicos',
      sourceBookId: 'book-sun-tzu',
      sourceBookTitle: 'El arte de la guerra',
    });

    const result = await handlers.defineWord(word);
    expect(result.word).toBe('estratégico');
    expect(result.definitions).toHaveLength(1);
    expect(defineSpy).toHaveBeenNthCalledWith(
      1,
      expect.objectContaining({ text: 'estratégicos', wordLang: 'es', readerLang: 'es' }),
    );
    expect(defineSpy).toHaveBeenNthCalledWith(
      2,
      expect.objectContaining({ text: 'estratégico', wordLang: 'es', readerLang: 'es' }),
    );
  });

  it('respects explicit langOverride and skips wordLang: null fallback when overridden', async () => {
    const defineSpy = vi.fn(async ({ text }: { text: string }): Promise<DefinitionResult> => ({
      word: text,
      definitions: [],
      source: 'native',
      attribution: 'Wiktionary CC BY-SA 4.0',
    }));

    const handlers = createDictionaryLookupHandlers({
      lookupPort: { define: defineSpy } as unknown as DictionaryLookupPort,
      translationPort: makeTranslationPort({ targetLanguage: 'es', definitionLanguage: 'es' }),
      getUiLocale: () => 'es',
    });

    const word = makeWord({ id: 'w1', word: 'plan' });
    await handlers.defineWord(word, 'en');

    // Only called once with wordLang: 'en' (no null fallback because user explicitly chose 'en')
    expect(defineSpy).toHaveBeenCalledTimes(1);
    expect(defineSpy).toHaveBeenCalledWith(
      expect.objectContaining({ text: 'plan', wordLang: 'en' }),
    );
  });

  it('retries with wordLang: null for en.wiktionary coverage when auto-detected lang misses', async () => {
    const defineSpy = vi.fn(
      async ({
        text,
        wordLang,
      }: {
        text: string;
        wordLang?: string | null;
      }): Promise<DefinitionResult> => {
        if (wordLang === null) {
          return {
            word: text,
            definitions: [{ text: 'Fallback definition.', partOfSpeech: null }],
            source: 'translated',
            attribution: 'Wiktionary CC BY-SA 4.0',
          };
        }
        return {
          word: text,
          definitions: [],
          source: 'native',
          attribution: 'Wiktionary CC BY-SA 4.0',
        };
      },
    );

    const handlers = createDictionaryLookupHandlers({
      lookupPort: { define: defineSpy } as unknown as DictionaryLookupPort,
      translationPort: makeTranslationPort({ targetLanguage: 'es', definitionLanguage: 'es' }),
      getUiLocale: () => 'es',
    });

    const word = makeWord({ id: 'w1', word: 'serendipity' });
    const result = await handlers.defineWord(word);

    expect(result.definitions).toHaveLength(1);
    expect(defineSpy).toHaveBeenLastCalledWith(
      expect.objectContaining({ text: 'serendipity', wordLang: null }),
    );
  });
});

describe('formatAttribution', () => {
  it('extracts parenthesized Wiktionary URL and formats comma separators with middle dot', () => {
    expect(formatAttribution('Wiktionary, CC BY-SA 4.0 (https://www.wiktionary.org/)')).toEqual({
      label: 'Wiktionary · CC BY-SA 4.0',
      url: 'https://www.wiktionary.org/',
    });
  });

  it('preserves plain attribution text when no URL is present', () => {
    expect(formatAttribution('Wiktionary CC BY-SA 4.0')).toEqual({
      label: 'Wiktionary CC BY-SA 4.0',
      url: null,
    });
  });
});
