import type {
  DictionaryImageCandidate,
  DictionaryImageSearchPort,
} from '$lib/shared/ports/DictionaryImageSearchPort';

type SearchImagesCall = {
  query: string;
  lang: string | null;
};

/**
 * In-memory dictionary image search double for tests.
 */
export class MockDictionaryImageSearchAdapter implements DictionaryImageSearchPort {
  #responses = new Map<string, DictionaryImageCandidate[] | Error>();
  #calls: SearchImagesCall[] = [];

  setResults(query: string, candidates: DictionaryImageCandidate[]): void {
    this.#responses.set(query.trim().toLowerCase(), candidates);
  }

  setError(query: string, error: Error): void {
    this.#responses.set(query.trim().toLowerCase(), error);
  }

  get calls(): ReadonlyArray<SearchImagesCall> {
    return this.#calls;
  }

  async searchImages(query: string, lang?: string | null): Promise<DictionaryImageCandidate[]> {
    const normalizedLang = lang ?? null;
    this.#calls.push({ query, lang: normalizedLang });
    const key = query.trim().toLowerCase();
    const pinned = this.#responses.get(key);
    if (pinned instanceof Error) throw pinned;
    if (pinned) return pinned;
    return [];
  }
}
