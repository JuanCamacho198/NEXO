/**
 * Dictionary visual-association image search port.
 *
 * Backed by the Rust `searchDictionaryImages` command (Wikipedia REST summary +
 * Wikimedia Commons raster search). A miss resolves to an empty array rather
 * than rejecting; only a network failure rejects.
 */

export interface DictionaryImageCandidate {
  url: string;
  thumbnailUrl: string;
  title: string;
  attribution: string;
}

export interface DictionaryImageSearchPort {
  /**
   * Searches for up to 6 raster image candidates matching `query`.
   * `lang` is an optional ISO 639-1 / BCP-47 code for Wikipedia summary lookup
   * (defaults to `'es'` on the backend when omitted or null).
   */
  searchImages(query: string, lang?: string | null): Promise<DictionaryImageCandidate[]>;
}
