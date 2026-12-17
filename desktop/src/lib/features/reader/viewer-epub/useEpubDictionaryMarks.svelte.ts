import { dictionaryState } from '$lib/shared/stores/DictionaryState.svelte';
import { dictionaryMarkSetting } from '$lib/shared/stores/dictionaryMarkSetting.svelte';
import {
  DICTIONARY_WORD_FLAGS,
  buildDictionaryWordSource,
} from '$lib/shared/dictionary/dictionaryWordMatcher';

type MarksWindow = Window & {
  __epubDictionaryMarks?: {
    render: (payload: { source: string | null; flags: string; mode: string }) => void;
  };
};

export type EpubDictionaryMarksDeps = {
  getIframeEl: () => HTMLIFrameElement | null;
  getIsLoading: () => boolean;
  getLastRenderedChapter: () => number;
};

const MAX_RETRIES = 25;
const RETRY_INTERVAL_MS = 20;

/** Repaints the chapter's dictionary marks on chapter load, dictionary edits and setting changes. */
export function createEpubDictionaryMarks(deps: EpubDictionaryMarksDeps): void {
  const markSource = $derived.by(() => {
    const mode = dictionaryMarkSetting.mode;
    if (mode === 'off') return { mode, source: null as string | null };
    const source = buildDictionaryWordSource(
      dictionaryState.words.filter((w) => !w.deletedAt).map((w) => w.word ?? ''),
    );
    return { mode, source };
  });

  $effect(() => {
    const iframeEl = deps.getIframeEl();
    if (!iframeEl || deps.getIsLoading()) return;
    void deps.getLastRenderedChapter();
    const { mode, source } = markSource;

    let retries = 0;
    let timer: ReturnType<typeof setTimeout> | null = null;

    function apply(): void {
      const marks = (iframeEl!.contentWindow as MarksWindow | null)?.__epubDictionaryMarks;
      if (marks) {
        marks.render({ source, flags: DICTIONARY_WORD_FLAGS, mode });
        return;
      }
      if (retries++ < MAX_RETRIES) timer = setTimeout(apply, RETRY_INTERVAL_MS);
    }

    apply();
    const onLoad = (): void => {
      retries = 0;
      apply();
    };
    iframeEl.addEventListener('load', onLoad);

    return () => {
      if (timer) clearTimeout(timer);
      iframeEl.removeEventListener('load', onLoad);
    };
  });
}
