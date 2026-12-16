import { describe, expect, it, vi } from 'vitest';
import { settleDefinition, settleTranslation } from '$lib/features/reader/highlight/lookupOffline';
import type { DefinitionResult } from '$lib/shared/ports/DictionaryLookupPort';
import { translationFailureOutcome } from '$lib/shared/services/translation/translationOutcome';

const ATTRIBUTION = 'Wiktionary, CC BY-SA 4.0 (https://www.wiktionary.org/)';

function connection(offline: boolean) {
  return { offline, reportUnreachable: vi.fn() };
}

const saved: DefinitionResult = {
  word: 'casa',
  definitions: [{ text: 'Edificio para habitar.', partOfSpeech: 'sustantivo' }],
  source: 'native',
  attribution: ATTRIBUTION,
};

describe('settleDefinition', () => {
  it('network failure + miss: keeps the offline state and reports it', () => {
    const conn = connection(false);
    const miss: DefinitionResult = {
      word: 'casa',
      definitions: [],
      source: null,
      attribution: ATTRIBUTION,
      offline: true,
    };

    const settled = settleDefinition(miss, conn);

    expect(settled.offline).toBe(true);
    expect(settled.savedOffline).toBeUndefined();
    expect(conn.reportUnreachable).toHaveBeenCalledTimes(1);
  });

  it('network failure + hit: the saved result is marked saved offline', () => {
    const conn = connection(true);

    const settled = settleDefinition(saved, conn);

    expect(settled.definitions).toEqual(saved.definitions);
    expect(settled.savedOffline).toBe(true);
    expect(conn.reportUnreachable).not.toHaveBeenCalled();
  });

  it('online: the result is untouched', () => {
    expect(settleDefinition(saved, connection(false))).toBe(saved);
  });

  it('a word not found offline is still "no definition", not saved offline', () => {
    const notFound = { ...saved, definitions: [], source: null };
    expect(settleDefinition(notFound, connection(true)).savedOffline).toBeUndefined();
  });
});

describe('settleTranslation', () => {
  it('network failure + miss: the friendly offline outcome, reported', () => {
    const conn = connection(false);
    const outcome = translationFailureOutcome(
      new Error('TRANSLATE_NETWORK: translation request failed: dns error'),
    );

    expect(settleTranslation(outcome, conn)).toEqual({ status: 'offline' });
    expect(conn.reportUnreachable).toHaveBeenCalledTimes(1);
  });

  it('network failure + hit: the saved translation is marked saved offline', () => {
    const settled = settleTranslation(
      { status: 'ok', text: 'house', source: 'es', target: 'en', sourceOrigin: 'book' },
      connection(true),
    );

    expect(settled).toMatchObject({ status: 'ok', text: 'house', savedOffline: true });
  });

  it('online: an ok translation carries no offline label', () => {
    const settled = settleTranslation(
      { status: 'ok', text: 'house', source: 'es', target: 'en', sourceOrigin: 'book' },
      connection(false),
    );

    expect(settled).not.toHaveProperty('savedOffline');
  });
});
