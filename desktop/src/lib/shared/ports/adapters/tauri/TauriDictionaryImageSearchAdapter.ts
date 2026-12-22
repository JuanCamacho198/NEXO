import type {
  DictionaryImageCandidate,
  DictionaryImageSearchPort,
} from '$lib/shared/ports/DictionaryImageSearchPort';
import * as tauriClient from '$lib/shared/api/tauriClient';

export class TauriDictionaryImageSearchAdapter implements DictionaryImageSearchPort {
  searchImages(query: string, lang?: string | null): Promise<DictionaryImageCandidate[]> {
    return tauriClient.searchDictionaryImages(query, lang);
  }
}
