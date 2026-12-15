import {
  RESULTS_CAP,
  searchBook,
  type BookSearchHit,
  type BookSearchProgress,
  type EpubSearchSource,
} from './epubBookSearch';

export const SEARCH_DEBOUNCE_MS = 250;
/** Same floor as Android's search sheet. */
export const MIN_QUERY_LENGTH = 2;

export type LiveSearchStatus = 'idle' | 'tooShort' | 'searching' | 'done';

export type LiveBookSearch = {
  readonly query: string;
  readonly searchedQuery: string;
  readonly status: LiveSearchStatus;
  readonly results: BookSearchHit[];
  readonly chapterCount: number;
  readonly progress: BookSearchProgress;
  readonly capped: boolean;
  readonly cap: number;
  readonly activeIndex: number;
  readonly activeHit: BookSearchHit | null;
  setQuery(query: string): void;
  next(): void;
  prev(): void;
  select(index: number): void;
  reset(): void;
};

export function createEpubLiveSearch(deps: {
  getSource: () => EpubSearchSource | null;
  onActivate?: (hit: BookSearchHit) => void;
  debounceMs?: number;
  cap?: number;
}): LiveBookSearch {
  const debounceMs = deps.debounceMs ?? SEARCH_DEBOUNCE_MS;
  const cap = deps.cap ?? RESULTS_CAP;
  let query = $state('');
  let searchedQuery = $state('');
  let status = $state<LiveSearchStatus>('idle');
  let results = $state.raw<BookSearchHit[]>([]);
  let progress = $state.raw<BookSearchProgress>({ done: 0, total: 0 });
  let capped = $state(false);
  let activeIndex = $state(-1);
  const chapterCount = $derived(new Set(results.map((h) => h.spineIndex)).size);

  let timer: ReturnType<typeof setTimeout> | null = null;
  let running: AbortController | null = null;

  function cancel(): void {
    if (timer) clearTimeout(timer);
    timer = null;
    running?.abort();
    running = null;
  }

  function start(text: string): void {
    const source = deps.getSource();
    if (!source) {
      status = 'idle';
      return;
    }
    const controller = new AbortController();
    running = controller;
    searchedQuery = text;
    results = [];
    activeIndex = -1;
    capped = false;
    progress = { done: 0, total: source.chapters.length };
    status = 'searching';
    void searchBook(source, text, {
      signal: controller.signal,
      cap,
      onHits: (hits, p) => {
        if (controller.signal.aborted) return;
        if (hits.length > 0) results = [...results, ...hits];
        progress = p;
      },
    }).then(
      (outcome) => {
        if (controller.signal.aborted) return;
        capped = outcome.capped;
        status = 'done';
        running = null;
      },
      () => {
        if (controller.signal.aborted) return;
        status = 'done';
        running = null;
      },
    );
  }

  function setQuery(next: string): void {
    if (next === query) return;
    query = next;
    cancel();
    const text = next.trim();
    if (text.length === 0) {
      reset();
      return;
    }
    if (text.length < MIN_QUERY_LENGTH) {
      searchedQuery = '';
      results = [];
      activeIndex = -1;
      status = 'tooShort';
      return;
    }
    timer = setTimeout(() => {
      timer = null;
      start(text);
    }, debounceMs);
  }

  function select(index: number): void {
    const hit = results[index];
    if (!hit) return;
    activeIndex = index;
    deps.onActivate?.(hit);
  }

  function step(delta: number): void {
    const count = results.length;
    if (count === 0) return;
    const from = activeIndex < 0 ? (delta > 0 ? -1 : 0) : activeIndex;
    select((from + delta + count) % count);
  }

  function reset(): void {
    cancel();
    query = '';
    searchedQuery = '';
    results = [];
    activeIndex = -1;
    capped = false;
    progress = { done: 0, total: 0 };
    status = 'idle';
  }

  return {
    get query() {
      return query;
    },
    get searchedQuery() {
      return searchedQuery;
    },
    get status() {
      return status;
    },
    get results() {
      return results;
    },
    get chapterCount() {
      return chapterCount;
    },
    get progress() {
      return progress;
    },
    get capped() {
      return capped;
    },
    get cap() {
      return cap;
    },
    get activeIndex() {
      return activeIndex;
    },
    get activeHit() {
      return results[activeIndex] ?? null;
    },
    setQuery,
    next: () => step(1),
    prev: () => step(-1),
    select,
    reset,
  };
}
