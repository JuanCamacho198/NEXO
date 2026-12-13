import { findChapterMatches } from './chapterMatcher';
import { foldQuery } from './searchText';

export type SearchChapter = {
  spineIndex: number;
  /** The chapter's place in reading order, 1-based: the fallback name. */
  number: number;
  title: string | null;
};

export type EpubSearchSource = {
  chapters: SearchChapter[];
  /** The chapter as the reader lays it out, or null when it cannot be read. */
  loadChapter: (spineIndex: number) => Promise<Document | null>;
  rangeToCfi: (range: Range, spineIndex: number, doc: Document) => string | null;
};

export type BookSearchHit = {
  id: string;
  spineIndex: number;
  chapterNumber: number;
  chapterTitle: string | null;
  /** The hit's position among the chapter's hits: a fallback when its CFI drifts. */
  ordinal: number;
  cfi: string | null;
  before: string;
  match: string;
  after: string;
};

export type BookSearchProgress = { done: number; total: number };

/** Android shows at most this many results too. */
export const RESULTS_CAP = 300;

const nextTurn = (): Promise<void> => new Promise((resolve) => setTimeout(resolve, 0));

/**
 * Searches the book one chapter at a time, handing each chapter's hits to
 * `onHits` as soon as they are found and yielding to the event loop between
 * chapters, so typing and scrolling stay responsive on long books. Stops at
 * the cap or as soon as `signal` aborts; nothing is reported after an abort.
 */
export async function searchBook(
  source: EpubSearchSource,
  query: string,
  opts: {
    signal: AbortSignal;
    onHits: (hits: BookSearchHit[], progress: BookSearchProgress) => void;
    cap?: number;
  },
): Promise<{ capped: boolean }> {
  const folded = foldQuery(query);
  const cap = opts.cap ?? RESULTS_CAP;
  const total = source.chapters.length;
  let found = 0;
  for (let i = 0; i < total; i += 1) {
    if (opts.signal.aborted) return { capped: false };
    const chapter = source.chapters[i]!;
    let doc: Document | null = null;
    try {
      doc = await source.loadChapter(chapter.spineIndex);
    } catch {
      doc = null;
    }
    if (opts.signal.aborted) return { capped: false };
    const hits: BookSearchHit[] = [];
    if (doc && folded) {
      const matches = findChapterMatches(doc, folded);
      for (let ordinal = 0; ordinal < matches.length && found < cap; ordinal += 1) {
        const m = matches[ordinal]!;
        hits.push({
          id: `${chapter.spineIndex}:${ordinal}`,
          spineIndex: chapter.spineIndex,
          chapterNumber: chapter.number,
          chapterTitle: chapter.title,
          ordinal,
          cfi: source.rangeToCfi(m.range, chapter.spineIndex, doc),
          before: m.before,
          match: m.match,
          after: m.after,
        });
        found += 1;
      }
    }
    opts.onHits(hits, { done: i + 1, total });
    if (found >= cap) return { capped: true };
    await nextTurn();
  }
  return { capped: false };
}
