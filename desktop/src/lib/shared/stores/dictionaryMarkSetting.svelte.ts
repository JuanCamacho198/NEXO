import {
  DEFAULT_DICTIONARY_MARK_MODE,
  parseDictionaryMarkMode,
  type DictionaryMarkMode,
} from '$lib/shared/dictionary/dictionaryMarkStyle';

const STORAGE_KEY = 'nexo.dictionary.markMode';

function readStored(): DictionaryMarkMode {
  try {
    return parseDictionaryMarkMode(globalThis.localStorage?.getItem(STORAGE_KEY));
  } catch {
    return DEFAULT_DICTIONARY_MARK_MODE;
  }
}

function createDictionaryMarkSetting(): {
  readonly mode: DictionaryMarkMode;
  set(next: DictionaryMarkMode): void;
} {
  let mode = $state<DictionaryMarkMode>(readStored());
  return {
    get mode(): DictionaryMarkMode {
      return mode;
    },
    set(next: DictionaryMarkMode): void {
      mode = next;
      try {
        globalThis.localStorage?.setItem(STORAGE_KEY, next);
      } catch {
        // Best-effort: the choice still applies for this session.
      }
    },
  };
}

export const dictionaryMarkSetting = createDictionaryMarkSetting();
