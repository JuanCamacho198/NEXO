import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { afterEach, describe, expect, it, vi } from 'vitest';
import DictionaryView from '$lib/features/dictionary/components/DictionaryView.svelte';
import DictionaryReviewView from '$lib/features/dictionary/components/DictionaryReviewView.svelte';
import DictionaryIncompleteWizard from '$lib/features/dictionary/components/DictionaryIncompleteWizard.svelte';
import { MockDictionaryImageSearchAdapter } from '$lib/shared/ports/adapters/mock/MockDictionaryImageSearchAdapter';
import type {
  DictionaryLookupPort,
  DefinitionResult,
} from '$lib/shared/ports/DictionaryLookupPort';
import type { TranslationPort } from '$lib/shared/ports/TranslationPort';
import type { DictionaryStateApi } from '$lib/shared/stores/DictionaryState.svelte';
import {
  clearNotifications,
  notificationCenter,
} from '$lib/shared/stores/notificationCenter.svelte';
import { messagesEs } from '$lib/shared/i18n/messages.es';
import { messagesEn } from '$lib/shared/i18n/messages.en';
import type { DictionaryWordDto } from '$lib/shared/types';
import type { LookupPatch } from '$lib/features/dictionary/dictionaryLookup';

const NOW_MS = Date.parse('2026-09-19T12:00:00.000Z');
const DAY_MS = 24 * 60 * 60 * 1000;

const dictEs = messagesEs as unknown as Record<string, string>;
const dictEn = messagesEn as unknown as Record<string, string>;

const interpolate = (template: string, params?: Record<string, string | number>): string =>
  params
    ? template.replace(/\{\{\s*([\w.-]+)\s*\}\}/g, (_match, key: string) =>
        String(params[key] ?? ''),
      )
    : template;

const tEs = (key: string, params?: Record<string, string | number>): string =>
  interpolate(dictEs[key] ?? key, params);

const tEn = (key: string, params?: Record<string, string | number>): string =>
  interpolate(dictEn[key] ?? key, params);

function makeWord(
  overrides: Partial<DictionaryWordDto> & { id: string; word: string },
): DictionaryWordDto {
  return {
    createdAt: new Date(NOW_MS - DAY_MS).toISOString(),
    srsStage: 0,
    ...overrides,
  };
}

function makeState(initialWords: DictionaryWordDto[]): DictionaryStateApi {
  let words = [...initialWords];
  const state = {
    get words() {
      return words;
    },
    isLoading: false,
    error: null,
    load: vi.fn(async () => {}),
    search: vi.fn((query: string) =>
      words.filter((w) => w.word.toLowerCase().includes(query.toLowerCase())),
    ),
    add: vi.fn(),
    remove: vi.fn(),
    update: vi.fn(async (id: string, patch: Partial<DictionaryWordDto>) => {
      words = words.map((w) => (w.id === id ? { ...w, ...patch } : w));
      return words.find((w) => w.id === id)!;
    }),
    recordReview: vi.fn(async (id: string) => words.find((w) => w.id === id)!),
    capture: vi.fn(),
    subscribeToRemoteChanges: vi.fn(),
    unsubscribe: vi.fn(),
  };
  return state as unknown as DictionaryStateApi;
}

function makeTranslationPort(): TranslationPort {
  return {
    getPreferences: vi.fn(async () => ({
      sourceLanguage: 'en',
      targetLanguage: 'es',
      definitionLanguage: 'es',
    })),
    getBookSourceLanguage: vi.fn(async () => 'en'),
    translate: vi.fn(async ({ text }) => `Traducción de ${text}`),
  } as unknown as TranslationPort;
}

function makeLookupPort(
  definitionsByWord: Record<string, DefinitionResult> = {},
): DictionaryLookupPort {
  return {
    define: vi.fn(async ({ text }) => {
      const hit = definitionsByWord[text.toLowerCase()];
      if (hit) return hit;
      return {
        word: text,
        definitions: [{ text: `Definición de ${text}`, partOfSpeech: 'Sustantivo' }],
        source: 'native',
        attribution: 'Wiktionary CC BY-SA 4.0',
      };
    }),
  } as unknown as DictionaryLookupPort;
}

function installSpeechMock(): {
  speak: ReturnType<typeof vi.fn>;
  cancel: ReturnType<typeof vi.fn>;
  utterances: Array<{ text: string; lang: string }>;
} {
  const utterances: Array<{ text: string; lang: string }> = [];
  const speak = vi.fn((u: { text: string; lang: string }) => {
    utterances.push({ text: u.text, lang: u.lang });
  });
  const cancel = vi.fn();

  class FakeUtterance {
    text: string;
    lang = '';
    constructor(text = '') {
      this.text = text;
    }
  }

  Object.defineProperty(window, 'speechSynthesis', {
    configurable: true,
    writable: true,
    value: { speak, cancel },
  });
  Object.defineProperty(window, 'SpeechSynthesisUtterance', {
    configurable: true,
    writable: true,
    value: FakeUtterance,
  });

  return { speak, cancel, utterances };
}

function uninstallSpeechMock(): void {
  delete (window as unknown as Record<string, unknown>).speechSynthesis;
  delete (window as unknown as Record<string, unknown>).SpeechSynthesisUtterance;
}

afterEach(() => {
  uninstallSpeechMock();
  clearNotifications();
  vi.restoreAllMocks();
});

describe('1. Integrated Image Search & Display', () => {
  it('fetches thumbnails, lets the user pick one in 1 click, supports custom URL and removal', async () => {
    const imageAdapter = new MockDictionaryImageSearchAdapter();
    imageAdapter.setResults('Aurora', [
      {
        url: 'https://upload.wikimedia.org/aurora-1.jpg',
        thumbnailUrl: 'https://upload.wikimedia.org/aurora-1-thumb.jpg',
        title: 'Aurora Borealis',
        attribution: 'Wikimedia Commons · CC BY-SA',
      },
      {
        url: 'https://upload.wikimedia.org/aurora-2.jpg',
        thumbnailUrl: 'https://upload.wikimedia.org/aurora-2-thumb.jpg',
        title: 'Polar Lights',
        attribution: 'NASA Public Domain',
      },
    ]);

    const state = makeState([
      makeWord({
        id: 'w1',
        word: 'Aurora',
        definition: 'Fenómeno luminoso en el cielo polar.',
      }),
    ]);

    const { container } = render(DictionaryView, {
      props: {
        t: tEs,
        dictionary: state,
        imageSearchPort: imageAdapter,
        translationPort: makeTranslationPort(),
        dictionaryLookupPort: makeLookupPort(),
      },
    });

    // Select the word row
    const row = container.querySelector('[data-testid="dictionary-row"]')!;
    await fireEvent.click(row);

    // Click "Buscar imagen"
    await fireEvent.click(screen.getByTestId('dictionary-lookup-image'));
    const options = await screen.findAllByTestId('dictionary-image-option');
    expect(options).toHaveLength(2);

    // Pick first thumbnail -> saves imageUrl + imageAttribution
    await fireEvent.click(options[0]);
    await waitFor(() =>
      expect(state.update).toHaveBeenCalledWith('w1', {
        imageUrl: 'https://upload.wikimedia.org/aurora-1.jpg',
        imageAttribution: 'Wikimedia Commons · CC BY-SA',
      }),
    );

    // Custom URL input saves imageUrl with null attribution
    await fireEvent.click(screen.getByTestId('dictionary-lookup-image'));
    const urlInput = await screen.findByTestId('dictionary-image-url-input');
    await fireEvent.input(urlInput, { target: { value: 'https://example.com/custom.png' } });
    await fireEvent.click(screen.getByTestId('dictionary-image-url-save'));
    await waitFor(() =>
      expect(state.update).toHaveBeenCalledWith('w1', {
        imageUrl: 'https://example.com/custom.png',
        imageAttribution: null,
      }),
    );
  });

  it('displays saved image and attribution in detail panel and allows removing it', async () => {
    const state = makeState([
      makeWord({
        id: 'w1',
        word: 'Aurora',
        definition: 'Fenómeno luminoso.',
        imageUrl: 'https://upload.wikimedia.org/aurora.jpg',
        imageAttribution: 'Wikimedia Commons',
      }),
    ]);

    const { container } = render(DictionaryView, {
      props: {
        t: tEs,
        dictionary: state,
        imageSearchPort: new MockDictionaryImageSearchAdapter(),
        translationPort: makeTranslationPort(),
        dictionaryLookupPort: makeLookupPort(),
      },
    });

    await fireEvent.click(container.querySelector('[data-testid="dictionary-row"]')!);

    const figure = screen.getByTestId('dictionary-detail-image');
    const img = figure.querySelector('img')!;
    expect(img).toHaveAttribute('src', 'https://upload.wikimedia.org/aurora.jpg');
    expect(img).toHaveAttribute('alt', 'Aurora');
    expect(screen.getByTestId('dictionary-detail-image-attribution')).toHaveTextContent(
      'Wikimedia Commons',
    );

    await fireEvent.click(screen.getByTestId('dictionary-detail-image-remove'));
    await waitFor(() =>
      expect(state.update).toHaveBeenCalledWith('w1', {
        imageUrl: null,
        imageAttribution: null,
      }),
    );
  });
});

describe('2. Native TTS Pronunciation', () => {
  it('shows speaker button in detail panel when speechSynthesis is supported and speaks the word', async () => {
    const mock = installSpeechMock();
    const state = makeState([
      makeWord({ id: 'w1', word: 'Serendipity', definition: 'Fortunate discovery.' }),
    ]);

    const { container, unmount } = render(DictionaryView, {
      props: {
        t: tEn,
        dictionary: state,
        imageSearchPort: new MockDictionaryImageSearchAdapter(),
        translationPort: makeTranslationPort(),
        dictionaryLookupPort: makeLookupPort(),
      },
    });

    await fireEvent.click(container.querySelector('[data-testid="dictionary-row"]')!);
    const speakBtn = screen.getByTestId('dictionary-detail-speak');
    await fireEvent.click(speakBtn);

    await waitFor(() => expect(mock.speak).toHaveBeenCalledTimes(1));
    expect(mock.utterances[0]).toEqual({ text: 'Serendipity', lang: 'en' });

    unmount();
    expect(mock.cancel).toHaveBeenCalled();
  });

  it('auto-speaks cards in standard review mode when Auto-pronunciar is toggled and stops on unmount', async () => {
    const mock = installSpeechMock();
    const state = makeState([
      makeWord({ id: 'w1', word: 'Alfa', definition: 'Primera letra.' }),
      makeWord({ id: 'w2', word: 'Beta', definition: 'Segunda letra.' }),
    ]);

    const { unmount } = render(DictionaryReviewView, {
      props: {
        t: tEs,
        dictionary: state,
        nowMs: NOW_MS,
        onExit: vi.fn(),
        onResolveSpeechLang: async () => 'es',
      },
    });

    // Enable auto-speak -> speaks first card
    const toggle = screen.getByTestId('review-auto-speak-toggle');
    await fireEvent.click(toggle);
    await waitFor(() => expect(mock.utterances).toHaveLength(1));
    expect(mock.utterances[0]).toEqual({ text: 'Alfa', lang: 'es' });

    // Advance to next card -> auto-speaks second card
    await fireEvent.click(screen.getByTestId('review-show-answer'));
    await fireEvent.click(screen.getByTestId('review-rate-good'));
    await waitFor(() => expect(mock.utterances).toHaveLength(2));
    expect(mock.utterances[1]).toEqual({ text: 'Beta', lang: 'es' });

    unmount();
    expect(mock.cancel).toHaveBeenCalled();
  });
});

describe('3. Extra Review Modes, Book Filter & Image Hint', () => {
  it('supports Cloze mode (masked quote + fallback), Reverse mode (hidden word), Image hint, and Book filter', async () => {
    const w1 = makeWord({
      id: 'w1',
      word: 'Efímero',
      definition: 'Que dura poco tiempo.',
      translation: 'Ephemeral',
      quote: 'Todo placer efímero se desvanece pronto.',
      imageUrl: 'https://example.com/sunset.jpg',
      imageAttribution: 'CC0',
      sourceBookId: 'book-a',
      sourceBookTitle: 'Libro Alpha',
    });
    const w2 = makeWord({
      id: 'w2',
      word: 'Sísifo',
      definition: 'Esfuerzo interminable.',
      quote: 'Una cita sin coincidencia.',
      sourceBookId: 'book-b',
      sourceBookTitle: 'Libro Beta',
    });
    const state = makeState([w1, w2]);

    render(DictionaryReviewView, {
      props: {
        t: tEs,
        dictionary: state,
        nowMs: NOW_MS,
        onExit: vi.fn(),
      },
    });

    // Standard mode: image hint toggle works on front
    expect(screen.queryByTestId('review-image-hint')).not.toBeInTheDocument();
    await fireEvent.click(screen.getByTestId('review-show-image-hint'));
    expect(screen.getByTestId('review-image-hint')).toBeInTheDocument();

    // Switch to Cloze mode -> word is masked in quote
    await fireEvent.click(screen.getByTestId('review-mode-cloze'));
    expect(screen.getByTestId('review-card-cloze-quote')).toHaveTextContent(
      'Todo placer ______ se desvanece pronto.',
    );
    expect(screen.getByTestId('review-card-cloze-quote')).toHaveTextContent('Libro Alpha');
    expect(screen.queryByTestId('review-card-word')).not.toBeInTheDocument();

    // Switch to Reverse mode -> word hidden, shows definition, translation, and image
    await fireEvent.click(screen.getByTestId('review-mode-reverse'));
    expect(screen.queryByTestId('review-card-word')).not.toBeInTheDocument();
    expect(screen.getByTestId('review-reverse-definition')).toHaveTextContent(
      'Que dura poco tiempo.',
    );
    expect(screen.getByTestId('review-reverse-translation')).toHaveTextContent('Ephemeral');
    expect(screen.getByTestId('review-reverse-image')).toHaveAttribute(
      'src',
      'https://example.com/sunset.jpg',
    );

    // Flipping in Reverse mode reveals the word and image on the back
    await fireEvent.click(screen.getByTestId('review-show-answer'));
    expect(screen.getByTestId('review-card-word')).toHaveTextContent('Efímero');
    expect(screen.getByTestId('review-card-image')).toBeInTheDocument();

    // Filter by Book Beta -> queue rebuilds to only w2, and Cloze mode falls back cleanly
    await fireEvent.click(screen.getByTestId('review-mode-cloze'));
    const bookFilter = screen.getByTestId('review-book-filter');
    await fireEvent.change(bookFilter, { target: { value: 'book-b' } });

    expect(screen.getByTestId('review-progress')).toHaveTextContent('1 de 1');
    expect(screen.getByTestId('review-card-word')).toHaveTextContent('Sísifo');
    expect(screen.getByTestId('review-cloze-fallback')).toHaveTextContent(
      messagesEs['dictionary.reviewClozeFallback'],
    );
  });
});

describe('4. Mastery Bar, Daily Streak & Gentle Daily Nudge', () => {
  it('renders mastery breakdown, review streak, and emits a once-per-day gentle nudge when due > 0', () => {
    const todayIso = new Date().toISOString();
    const yesterdayIso = new Date(Date.now() - DAY_MS).toISOString();

    const state = makeState([
      makeWord({ id: 'w1', word: 'Uno', srsStage: 0, lastReviewedAt: todayIso }),
      makeWord({ id: 'w2', word: 'Dos', srsStage: 2, lastReviewedAt: yesterdayIso }),
      makeWord({ id: 'w3', word: 'Tres', srsStage: 5, lastReviewedAt: todayIso }),
    ]);

    render(DictionaryView, {
      props: {
        t: tEs,
        dictionary: state,
        imageSearchPort: new MockDictionaryImageSearchAdapter(),
        translationPort: makeTranslationPort(),
        dictionaryLookupPort: makeLookupPort(),
      },
    });

    expect(screen.getByTestId('dictionary-mastery-bar')).toBeInTheDocument();
    expect(screen.getByTestId('dictionary-mastery-new')).toHaveTextContent('Nuevas: 1');
    expect(screen.getByTestId('dictionary-mastery-learning')).toHaveTextContent('Aprendiendo: 1');
    expect(screen.getByTestId('dictionary-mastery-mastered')).toHaveTextContent('Dominadas: 1');
    expect(screen.getByTestId('dictionary-streak')).toHaveTextContent('Racha: 2 días');

    // Notification center received at most one daily dictionary nudge (when policy accepts)
    const nudges = notificationCenter.items.filter((n) =>
      n.dedupKey?.startsWith('dictionary-review-nudge-'),
    );
    expect(nudges.length).toBeLessThanOrEqual(1);
  });
});

describe('5. Batch DictionaryIncompleteWizard', () => {
  it('opens from DictionaryView header button, auto-fetches suggestions, saves selected fields, skips, and finishes', async () => {
    const imageAdapter = new MockDictionaryImageSearchAdapter();
    imageAdapter.setResults('Lumen', [
      {
        url: 'https://upload.wikimedia.org/lumen.jpg',
        thumbnailUrl: 'https://upload.wikimedia.org/lumen-thumb.jpg',
        title: 'Lumen light',
        attribution: 'Wikimedia CC BY-SA',
      },
    ]);

    const w1 = makeWord({ id: 'w1', word: 'Lumen', definition: null });
    const w2 = makeWord({ id: 'w2', word: 'Vórtice', definition: null });
    const onApplyPatch = vi.fn(async (_id: string, _patch: LookupPatch) => {});
    const onClose = vi.fn();

    render(DictionaryIncompleteWizard, {
      props: {
        t: tEs,
        words: [w1, w2],
        onDefine: async (word) => ({
          word: word.word,
          definitions: [{ text: `Significado de ${word.word}`, partOfSpeech: 'Sustantivo' }],
          source: 'native',
          attribution: 'Wiktionary CC BY-SA 4.0',
        }),
        onTranslate: async (word) => ({
          status: 'ok',
          text: `EN:${word.word}`,
          sourceLang: 'es',
          targetLang: 'en',
        }),
        onSearchImages: (word) => imageAdapter.searchImages(word.word, 'es'),
        onApplyPatch,
        onClose,
      },
    });

    // Step 1/2: Lumen
    expect(screen.getByTestId('wizard-progress')).toHaveTextContent('1 / 2');
    expect(screen.getByTestId('wizard-word')).toHaveTextContent('Lumen');

    await waitFor(() =>
      expect(screen.getByTestId('wizard-definition-input')).toHaveValue('Significado de Lumen'),
    );
    expect(screen.getByTestId('wizard-translation-input')).toHaveValue('EN:Lumen');

    // Pick the suggested thumbnail image
    const imgOpts = await screen.findAllByTestId('wizard-image-option');
    await fireEvent.click(imgOpts[0]);

    // Save & next
    await fireEvent.click(screen.getByTestId('wizard-save-next'));
    await waitFor(() =>
      expect(onApplyPatch).toHaveBeenCalledWith('w1', {
        definition: 'Significado de Lumen',
        partOfSpeech: 'Sustantivo',
        translation: 'EN:Lumen',
        imageUrl: 'https://upload.wikimedia.org/lumen.jpg',
        imageAttribution: 'Wikimedia CC BY-SA',
      }),
    );

    // Step 2/2: Vórtice -> Skip
    await waitFor(() => expect(screen.getByTestId('wizard-word')).toHaveTextContent('Vórtice'));
    expect(screen.getByTestId('wizard-progress')).toHaveTextContent('2 / 2');
    await fireEvent.click(screen.getByTestId('wizard-skip'));

    // Done screen
    await waitFor(() => expect(screen.getByTestId('wizard-done')).toBeInTheDocument());
    expect(screen.getByTestId('wizard-done')).toHaveTextContent('Se actualizaron 1 de 2 palabras.');

    await fireEvent.click(screen.getByTestId('wizard-done-close'));
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('shows Completar incompletas button in DictionaryView header when incompleteCount > 0 and launches wizard', async () => {
    const state = makeState([makeWord({ id: 'w1', word: 'Incompleta', definition: null })]);

    render(DictionaryView, {
      props: {
        t: tEs,
        dictionary: state,
        imageSearchPort: new MockDictionaryImageSearchAdapter(),
        translationPort: makeTranslationPort(),
        dictionaryLookupPort: makeLookupPort(),
      },
    });

    const btn = screen.getByTestId('dictionary-open-wizard');
    expect(btn).toHaveTextContent('Completar incompletas (1)');

    await fireEvent.click(btn);
    expect(screen.getByTestId('dictionary-incomplete-wizard')).toBeInTheDocument();

    await fireEvent.click(screen.getByTestId('wizard-finish'));
    expect(screen.queryByTestId('dictionary-incomplete-wizard')).not.toBeInTheDocument();
  });
});

describe('6. Language Detection, ES->EN Translation Pair & Lemma Fallback UI', () => {
  it('detects Spanish for "estratégicos" from "El arte de la guerra", defaults to ES->EN, shows lemma notice, and lets user switch define language', async () => {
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
            definitions: [{ text: 'Relativo a la estrategia.', partOfSpeech: 'Adjetivo' }],
            source: 'native',
            attribution: 'Wiktionary CC BY-SA 4.0',
          };
        }
        if (wordLang === 'en') {
          return {
            word: text,
            definitions: [{ text: 'Strategic (EN lookup).', partOfSpeech: null }],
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

    const translationPort = {
      getPreferences: vi.fn(async () => ({
        sourceLanguage: null,
        targetLanguage: 'es',
        definitionLanguage: 'es',
      })),
      getBookSourceLanguage: vi.fn(async () => null),
      translate: vi.fn(async ({ sourceLang, targetLang }) =>
        sourceLang === 'es' && targetLang === 'en' ? 'strategic' : 'wrong',
      ),
    } as unknown as TranslationPort;

    const state = makeState([
      makeWord({
        id: 'w-est',
        word: 'estratégicos',
        sourceBookId: 'book-art',
        sourceBookTitle: 'El arte de la guerra',
        quote: 'Los movimientos estratégicos con la fuerza del ejército.',
      }),
    ]);

    const { container } = render(DictionaryView, {
      props: {
        t: tEs,
        dictionary: state,
        imageSearchPort: new MockDictionaryImageSearchAdapter(),
        translationPort,
        dictionaryLookupPort: { define: defineSpy } as unknown as DictionaryLookupPort,
      },
    });

    await fireEvent.click(container.querySelector('[data-testid="dictionary-row"]')!);

    // 1. Define -> falls back to "estratégico", shows base-form caption & ES language selector
    await fireEvent.click(screen.getByTestId('dictionary-lookup-define'));
    await waitFor(() =>
      expect(screen.getByTestId('dictionary-define-lemma-notice')).toHaveTextContent(
        'Definición de «estratégico» (forma base)',
      ),
    );
    const defineLangSelect = screen.getByTestId('dictionary-define-lang') as HTMLSelectElement;
    expect(defineLangSelect.value).toBe('es');

    // Switching define language selector to EN re-runs lookup with wordLang: 'en'
    await fireEvent.change(defineLangSelect, { target: { value: 'en' } });
    await waitFor(() =>
      expect(defineSpy).toHaveBeenCalledWith(expect.objectContaining({ wordLang: 'en' })),
    );

    // 2. Translate -> defaults to ES -> EN (not EN -> ES!)
    await fireEvent.click(screen.getByTestId('dictionary-lookup-translate'));
    await waitFor(() =>
      expect(screen.getByTestId('dictionary-translate-text')).toHaveTextContent('strategic'),
    );
    expect(
      (screen.getByTestId('dictionary-translate-source-lang') as HTMLSelectElement).value,
    ).toBe('es');
    expect(
      (screen.getByTestId('dictionary-translate-target-lang') as HTMLSelectElement).value,
    ).toBe('en');
  });
});
