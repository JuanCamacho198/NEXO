import { connectionStatus } from '$lib/stores/connectionStatus.svelte';
import { settingsState } from '$lib/shared/stores/SettingsDomainState.svelte';
import { TauriDictionaryLookupAdapter } from '$lib/shared/ports/adapters/tauri/TauriDictionaryLookupAdapter';
import { TauriTranslationAdapter } from '$lib/shared/ports/adapters/tauri/TauriTranslationAdapter';
import type {
  DefinitionResult,
  DictionaryLookupPort,
} from '$lib/shared/ports/DictionaryLookupPort';
import type { TranslationOutcome, TranslationPort } from '$lib/shared/ports/TranslationPort';
import { resolveTranslationSourceWithDetection } from '$lib/shared/services/translation/translationLanguageResolution';
import { resolveDefinitionLanguage } from '$lib/shared/services/translation/definitionLanguage';
import { translationFailureOutcome } from '$lib/shared/services/translation/translationOutcome';
import { normalizeLanguageTag } from '$lib/shared/services/translation/translationLanguages';
import {
  settleDefinition,
  settleTranslation,
  type LookupConnection,
} from '$lib/features/reader/highlight/lookupOffline';

export type AudiobookLookupBook = {
  id?: string | null;
  title?: string | null;
  author?: string | null;
  language?: string | null;
} | null;

export type AudiobookLookupLanguageChange = {
  source: string | null;
  target: string | null;
  changed: 'source' | 'target';
};

export type AudiobookLookupHandlers = {
  translate(text: string): Promise<TranslationOutcome>;
  define(text: string): Promise<DefinitionResult>;
  changeLanguages(next: AudiobookLookupLanguageChange): Promise<void>;
};

export function createAudiobookLookupHandlers(params: {
  getBook: () => AudiobookLookupBook;
  translationPort?: TranslationPort;
  dictionaryLookupPort?: DictionaryLookupPort;
  getLocale?: () => string | undefined;
  connection?: LookupConnection;
}): AudiobookLookupHandlers {
  const translationPort = params.translationPort ?? new TauriTranslationAdapter();
  const dictionaryLookupPort = params.dictionaryLookupPort ?? new TauriDictionaryLookupAdapter();
  const getLocale = params.getLocale ?? ((): string | undefined => settingsState.locale);
  const connection = params.connection ?? connectionStatus;

  async function translate(text: string): Promise<TranslationOutcome> {
    const book = params.getBook();
    const bookId = book?.id ?? null;
    const [preferences, bookSourceLanguage] = await Promise.all([
      translationPort.getPreferences().catch(() => null),
      bookId === null
        ? Promise.resolve(null)
        : translationPort.getBookSourceLanguage(bookId).catch(() => null),
    ]);
    const resolution = resolveTranslationSourceWithDetection(
      preferences?.sourceLanguage ?? null,
      book?.language ?? undefined,
      text,
      getLocale(),
      bookSourceLanguage,
      preferences?.targetLanguage ?? null,
      '',
    );
    if (resolution.kind === 'no-translation') {
      return {
        status: 'refused',
        reason: resolution.reason,
        source: resolution.source,
        target: resolution.target,
        sourceOrigin: resolution.sourceOrigin,
      };
    }
    try {
      const translated = await translationPort.translate({
        text,
        sourceLang: resolution.source,
        targetLang: resolution.target,
        cacheOnly: connection.offline,
      });
      return settleTranslation(
        {
          status: 'ok',
          text: translated,
          source: resolution.source,
          target: resolution.target,
          sourceOrigin: resolution.sourceOrigin,
        },
        connection,
      );
    } catch (error) {
      return settleTranslation(translationFailureOutcome(error), connection);
    }
  }

  async function define(text: string): Promise<DefinitionResult> {
    let preferences = null;
    try {
      preferences = await translationPort.getPreferences();
    } catch {
      preferences = null;
    }
    const book = params.getBook();
    const result = await dictionaryLookupPort.define({
      text,
      readerLang: resolveDefinitionLanguage(preferences?.definitionLanguage, getLocale()),
      wordLang: normalizeLanguageTag(book?.language),
      cacheOnly: connection.offline,
    });
    return settleDefinition(result, connection);
  }

  async function changeLanguages(next: AudiobookLookupLanguageChange): Promise<void> {
    try {
      if (next.changed === 'source') {
        const bookId = params.getBook()?.id ?? null;
        if (bookId === null) return;
        await translationPort.saveBookSourceLanguage({
          bookId,
          sourceLanguage: next.source,
        });
        return;
      }
      const stored = await translationPort.getPreferences().catch(() => null);
      await translationPort.savePreferences({
        sourceLanguage: stored?.sourceLanguage ?? null,
        targetLanguage: next.target,
      });
    } catch {
      // Best effort: retranslation still runs with the picked pair.
    }
  }

  return { translate, define, changeLanguages };
}
