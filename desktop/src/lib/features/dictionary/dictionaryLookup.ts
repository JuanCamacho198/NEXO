import type {
  DefinitionResult,
  DictionaryLookupPort,
} from '$lib/shared/ports/DictionaryLookupPort';
import type {
  DictionaryImageCandidate,
  DictionaryImageSearchPort,
} from '$lib/shared/ports/DictionaryImageSearchPort';
import type { TranslationPort } from '$lib/shared/ports/TranslationPort';
import { normalizeLanguageTag } from '$lib/shared/services/translation/translationLanguages';
import { detectLanguage } from '$lib/shared/services/translation/translationLanguageDetection';
import { translationFailureOutcome } from '$lib/shared/services/translation/translationOutcome';
import { settleDefinition } from '$lib/features/reader/highlight/lookupOffline';
import { connectionStatus } from '$lib/stores/connectionStatus.svelte';
import type { DictionaryWordDto } from '$lib/shared/types';

export const SUPPORTED_TRANSLATE_LANGS = ['en', 'es', 'fr', 'de', 'pt', 'it'] as const;
export type SupportedTranslateLang = (typeof SUPPORTED_TRANSLATE_LANGS)[number];

export interface TranslateLanguagePair {
  sourceLang: string;
  targetLang: string;
}

export interface WordLookupLanguages extends TranslateLanguagePair {
  readerLang: string;
  wordLang: string | null;
}

export type TranslateLookupResult =
  | { status: 'ok'; text: string; sourceLang: string; targetLang: string }
  | { status: 'empty' }
  | { status: 'offline' }
  | { status: 'error' };

export type LookupPatch = {
  definition?: string;
  partOfSpeech?: string;
  translation?: string;
  imageUrl?: string | null;
  imageAttribution?: string | null;
};

export type DefineWordFn = (
  word: DictionaryWordDto,
  langOverride?: string | null,
) => Promise<DefinitionResult>;
export type TranslateWordFn = (
  word: DictionaryWordDto,
  pair?: TranslateLanguagePair,
) => Promise<TranslateLookupResult>;
export type ResolveTranslatePairFn = (word: DictionaryWordDto) => Promise<TranslateLanguagePair>;
export type SearchImagesFn = (word: DictionaryWordDto) => Promise<DictionaryImageCandidate[]>;
export type ResolveSpeechLangFn = (word: DictionaryWordDto) => Promise<string | null>;

/**
 * Lightweight diacritic/script heuristic used only when the token-based
 * `detectLanguage` returns `null` (for example on a single saved word or a
 * very short book title).
 */
export function detectDiacriticLanguage(text: string | null | undefined): string | null {
  if (!text) return null;
  const trimmed = text.trim();
  if (!trimmed) return null;
  if (/[ñÑ¿¡]/.test(trimmed)) return 'es';
  if (/[ãõÃÕ]/.test(trimmed)) return 'pt';
  if (/[ßäöÄÖ]/.test(trimmed)) return 'de';
  if (/[œæŒÆèêàùÈÊÀÙ]/.test(trimmed)) return 'fr';
  if (/[çÇ]/.test(trimmed)) return 'fr';
  if (/[áéíóúüÁÉÍÓÚÜ]/.test(trimmed)) return 'es';
  return null;
}

function detectWordContextLanguage(
  word: Partial<Pick<DictionaryWordDto, 'word' | 'quote' | 'sourceBookTitle'>>,
): string | null {
  const candidates = [word.quote, word.sourceBookTitle, word.word];
  for (const sample of candidates) {
    if (!sample) continue;
    const detected = normalizeLanguageTag(detectLanguage(sample));
    if (detected) return detected;
  }

  for (const sample of [word.word, word.quote, word.sourceBookTitle]) {
    const heuristic = detectDiacriticLanguage(sample);
    if (heuristic) return heuristic;
  }

  return null;
}

/**
 * Picks a valid `sourceLang → targetLang` pair where both sides are known and
 * distinct. When `sourceHint` is known and matches the reader's target language
 * (e.g. a Spanish word for a Spanish reader), keeps `sourceLang` as the word's
 * language and flips `targetLang` to `'en'` (or `'es'` if source is `'en'`).
 */
export function defaultTranslatePair(
  sourceHint: string | null | undefined,
  targetHint: string | null | undefined,
  uiLocale: string | null | undefined,
): TranslateLanguagePair {
  const preferredTarget =
    normalizeLanguageTag(targetHint) ?? normalizeLanguageTag(uiLocale) ?? 'es';
  const normalizedSource = normalizeLanguageTag(sourceHint);

  if (normalizedSource) {
    if (normalizedSource === preferredTarget) {
      return {
        sourceLang: normalizedSource,
        targetLang: normalizedSource === 'en' ? 'es' : 'en',
      };
    }
    return { sourceLang: normalizedSource, targetLang: preferredTarget };
  }

  return {
    sourceLang: preferredTarget === 'en' ? 'es' : 'en',
    targetLang: preferredTarget,
  };
}

/**
 * Generates deduplicated base-form / lemma candidates for an inflected word
 * (excluding the original word, preserving accents).
 */
export function lemmaCandidates(word: string, lang: string | null): string[] {
  const trimmed = word.trim();
  if (trimmed.length < 3) return [];

  const lower = trimmed.toLowerCase();
  const seen = new Set<string>([lower]);
  const out: string[] = [];

  const push = (candidate: string): void => {
    const clean = candidate.trim();
    if (clean.length < 2) return;
    const key = clean.toLowerCase();
    if (seen.has(key)) return;
    seen.add(key);
    out.push(clean);
  };

  const normalizedLang = normalizeLanguageTag(lang);

  if (normalizedLang === 'es' || normalizedLang === null) {
    if (lower.endsWith('ces') && trimmed.length > 4) {
      push(`${trimmed.slice(0, -3)}z`);
    }
    if (lower.endsWith('os') && trimmed.length > 3) {
      push(`${trimmed.slice(0, -2)}o`);
    }
    if (lower.endsWith('as') && trimmed.length > 3) {
      push(`${trimmed.slice(0, -2)}a`);
      push(`${trimmed.slice(0, -2)}o`);
    }
    if (lower.endsWith('ciones') && trimmed.length > 6) {
      push(`${trimmed.slice(0, -6)}ción`);
    }
    if (lower.endsWith('siones') && trimmed.length > 6) {
      push(`${trimmed.slice(0, -6)}sión`);
    }
    if (lower.endsWith('es') && trimmed.length > 4) {
      push(trimmed.slice(0, -2));
    }
    if (lower.endsWith('s') && trimmed.length > 3) {
      push(trimmed.slice(0, -1));
    }
    if (lower.endsWith('a') && trimmed.length > 3) {
      push(`${trimmed.slice(0, -1)}o`);
    }
  } else if (normalizedLang === 'en') {
    if (lower.endsWith('ies') && trimmed.length > 4) {
      push(`${trimmed.slice(0, -3)}y`);
    }
    if (lower.endsWith('es') && trimmed.length > 3) {
      push(trimmed.slice(0, -2));
    }
    if (lower.endsWith('s') && trimmed.length > 3) {
      push(trimmed.slice(0, -1));
    }
    if (lower.endsWith('ed') && trimmed.length > 4) {
      push(trimmed.slice(0, -2));
      push(trimmed.slice(0, -1));
    }
    if (lower.endsWith('ing') && trimmed.length > 5) {
      push(trimmed.slice(0, -3));
      push(`${trimmed.slice(0, -3)}e`);
    }
  } else if (normalizedLang === 'fr' || normalizedLang === 'pt' || normalizedLang === 'it') {
    if (lower.endsWith('es') && trimmed.length > 4) {
      push(trimmed.slice(0, -2));
    }
    if (lower.endsWith('as') && trimmed.length > 3) {
      push(`${trimmed.slice(0, -2)}a`);
      push(`${trimmed.slice(0, -2)}o`);
    }
    if (lower.endsWith('s') && trimmed.length > 3) {
      push(trimmed.slice(0, -1));
    }
  }

  return out;
}

/**
 * Resolves both definition (`readerLang`, `wordLang`) and translation
 * (`sourceLang`, `targetLang`) languages using a deterministic priority chain:
 * 1. Manual book preference (`translationPort.getBookSourceLanguage`)
 * 2. Book metadata language (`getBookLanguage`)
 * 3. Local language detection on quote, book title, and word (with diacritic fallback)
 * 4. Account `preferences.sourceLanguage`
 */
export async function resolveWordLookupLanguages(
  word: Pick<DictionaryWordDto, 'sourceBookId'> &
    Partial<Pick<DictionaryWordDto, 'word' | 'quote' | 'sourceBookTitle'>>,
  translationPort: TranslationPort,
  uiLocale: string | null | undefined,
  getBookLanguage?: (bookId: string) => string | null | undefined,
): Promise<WordLookupLanguages> {
  const [preferences, bookSource] = await Promise.all([
    translationPort.getPreferences().catch(() => null),
    word.sourceBookId
      ? translationPort.getBookSourceLanguage(word.sourceBookId).catch(() => null)
      : Promise.resolve(null),
  ]);

  const bookMetaLang = word.sourceBookId ? (getBookLanguage?.(word.sourceBookId) ?? null) : null;

  const readerLang =
    normalizeLanguageTag(preferences?.definitionLanguage) ??
    normalizeLanguageTag(preferences?.targetLanguage) ??
    normalizeLanguageTag(uiLocale) ??
    'es';

  const wordLang =
    normalizeLanguageTag(bookSource) ??
    normalizeLanguageTag(bookMetaLang) ??
    detectWordContextLanguage(word) ??
    normalizeLanguageTag(preferences?.sourceLanguage) ??
    null;

  const { sourceLang, targetLang } = defaultTranslatePair(
    wordLang,
    preferences?.targetLanguage ?? null,
    uiLocale,
  );

  return { readerLang, wordLang, sourceLang, targetLang };
}

export interface FormattedAttribution {
  label: string;
  url: string | null;
}

/**
 * Cleans raw dictionary attribution strings such as
 * `"Wiktionary, CC BY-SA 4.0 (https://www.wiktionary.org/)"` into a compact
 * caption (`"Wiktionary · CC BY-SA 4.0"`) with an optional external URL.
 */
export function formatAttribution(raw: string): FormattedAttribution {
  const trimmed = raw.trim();
  const urlMatch = trimmed.match(/\s*\((https?:\/\/[^)\s]+)\)\s*$/);
  const url = urlMatch ? urlMatch[1] : null;
  const withoutUrl = (urlMatch ? trimmed.slice(0, urlMatch.index) : trimmed).trim();
  const label = withoutUrl.replace(/,\s+/g, ' · ');
  return { label, url };
}

export function primaryDefinitionFrom(result: DefinitionResult): {
  definition: string;
  partOfSpeech: string | null;
} | null {
  const first = result.definitions.find((item) => item.text.trim().length > 0);
  if (!first) return null;
  const partOfSpeech = first.partOfSpeech?.trim() || null;
  return { definition: first.text.trim(), partOfSpeech };
}

export function createDictionaryLookupHandlers(deps: {
  lookupPort: DictionaryLookupPort;
  translationPort: TranslationPort;
  imageSearchPort?: DictionaryImageSearchPort;
  getBookLanguage?: (bookId: string) => string | null | undefined;
  getUiLocale: () => string;
}): {
  defineWord: DefineWordFn;
  translateWord: TranslateWordFn;
  resolveTranslatePair: ResolveTranslatePairFn;
  searchImages: SearchImagesFn;
  resolveSpeechLang: ResolveSpeechLangFn;
} {
  async function resolveTranslatePair(word: DictionaryWordDto): Promise<TranslateLanguagePair> {
    const resolved = await resolveWordLookupLanguages(
      word,
      deps.translationPort,
      deps.getUiLocale(),
      deps.getBookLanguage,
    );
    return { sourceLang: resolved.sourceLang, targetLang: resolved.targetLang };
  }

  async function resolveSpeechLang(word: DictionaryWordDto): Promise<string | null> {
    const resolved = await resolveWordLookupLanguages(
      word,
      deps.translationPort,
      deps.getUiLocale(),
      deps.getBookLanguage,
    );
    return resolved.wordLang ?? resolved.readerLang ?? null;
  }

  async function searchImages(word: DictionaryWordDto): Promise<DictionaryImageCandidate[]> {
    if (!deps.imageSearchPort) return [];
    const resolved = await resolveWordLookupLanguages(
      word,
      deps.translationPort,
      deps.getUiLocale(),
      deps.getBookLanguage,
    );
    const lang = resolved.wordLang ?? resolved.readerLang;
    const candidates = await deps.imageSearchPort.searchImages(word.word, lang);
    return candidates.slice(0, 6);
  }

  async function runSingleDefine(
    text: string,
    readerLang: string,
    wordLang: string | null,
  ): Promise<DefinitionResult> {
    const result = await deps.lookupPort.define({
      text,
      readerLang,
      wordLang,
      cacheOnly: connectionStatus.offline,
    });
    return settleDefinition(result, connectionStatus);
  }

  async function defineWord(
    word: DictionaryWordDto,
    langOverride?: string | null,
  ): Promise<DefinitionResult> {
    const { readerLang, wordLang } = await resolveWordLookupLanguages(
      word,
      deps.translationPort,
      deps.getUiLocale(),
      deps.getBookLanguage,
    );

    const normalizedOverride = normalizeLanguageTag(langOverride);
    const hasOverride = normalizedOverride !== null;
    const effectiveWordLang = hasOverride ? normalizedOverride : (wordLang ?? readerLang ?? null);

    const primary = await runSingleDefine(word.word, readerLang, effectiveWordLang);
    if (primary.definitions.length > 0 || primary.offline) {
      return primary;
    }

    const candidates = lemmaCandidates(word.word, effectiveWordLang).slice(0, 3);
    for (const candidate of candidates) {
      const lemmaResult = await runSingleDefine(candidate, readerLang, effectiveWordLang);
      if (lemmaResult.offline || lemmaResult.definitions.length > 0) {
        return lemmaResult;
      }
    }

    if (!hasOverride && effectiveWordLang !== null) {
      const coverageFallback = await runSingleDefine(word.word, readerLang, null);
      if (coverageFallback.offline || coverageFallback.definitions.length > 0) {
        return coverageFallback;
      }
    }

    return primary;
  }

  async function translateWord(
    word: DictionaryWordDto,
    pair?: TranslateLanguagePair,
  ): Promise<TranslateLookupResult> {
    const resolvedPair = pair ?? (await resolveTranslatePair(word));
    try {
      const translated = await deps.translationPort.translate({
        text: word.word,
        sourceLang: resolvedPair.sourceLang,
        targetLang: resolvedPair.targetLang,
        cacheOnly: connectionStatus.offline,
      });
      const trimmed = translated.trim();
      if (!trimmed) return { status: 'empty' };
      return {
        status: 'ok',
        text: trimmed,
        sourceLang: resolvedPair.sourceLang,
        targetLang: resolvedPair.targetLang,
      };
    } catch (error) {
      const outcome = translationFailureOutcome(error);
      if (outcome.status === 'offline') {
        connectionStatus.reportUnreachable();
        return { status: 'offline' };
      }
      if (outcome.status === 'no-result') {
        return { status: 'empty' };
      }
      return { status: 'error' };
    }
  }

  return { defineWord, translateWord, resolveTranslatePair, searchImages, resolveSpeechLang };
}
