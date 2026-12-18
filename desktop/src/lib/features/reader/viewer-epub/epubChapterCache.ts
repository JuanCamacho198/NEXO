/**
 * Chapter HTML and font-presence answers for one open viewer. A chapter render
 * waited on two round-trips (the chapter from Rust, a HEAD per embedded font)
 * before its frame could start; the page counter asks for the same chapters
 * again. Both answers are fixed for a cached book, so they are asked once, and
 * the next chapter is asked for while the current one is being read.
 */
const MAX_CHAPTERS = 8;

export function createChapterCache<T>(
  fetchChapter: (bookId: string, spineIndex: number) => Promise<T>,
): {
  get(bookId: string, spineIndex: number): Promise<T>;
} {
  const chapters = new Map<string, Promise<T>>();
  return {
    get(bookId, spineIndex): Promise<T> {
      const key = `${bookId}#${spineIndex}`;
      const hit = chapters.get(key);
      if (hit) {
        chapters.delete(key);
        chapters.set(key, hit);
        return hit;
      }
      const load = fetchChapter(bookId, spineIndex);
      chapters.set(key, load);
      load.catch(() => chapters.delete(key));
      while (chapters.size > MAX_CHAPTERS) chapters.delete(chapters.keys().next().value as string);
      return load;
    },
  };
}

const MAX_FONT_PROBES = 256;

export function createFontProbeMemo(
  probe: (urls: string[]) => Promise<Set<string>>,
): (urls: string[]) => Promise<Set<string>> {
  const known = new Map<string, boolean>();
  return async (urls) => {
    const unknown = urls.filter((url) => !known.has(url));
    if (unknown.length > 0) {
      const missing = await probe(unknown);
      for (const url of unknown) {
        known.set(url, missing.has(url));
        while (known.size > MAX_FONT_PROBES) {
          known.delete(known.keys().next().value as string);
        }
      }
    }
    return new Set(urls.filter((url) => known.get(url)));
  };
}
