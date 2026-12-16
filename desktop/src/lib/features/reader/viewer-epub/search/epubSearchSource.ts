import { invoke } from '@tauri-apps/api/core';
import { buildChapterSrcdoc, type EpubChapterContent } from '../useEpubRender.svelte';
import { rangeToCFI, setSpine } from '../cfiBridge';
import type { EpubChapterMeta } from '../epubViewerHelpers';
import type { EpubSearchSource, SearchChapter } from './epubBookSearch';

export type EpubSearchSourceDeps = {
  bookId: string;
  resourcesPath: string;
  spineHrefs: string[];
  toc: EpubChapterMeta[];
  /** Spine indexes in reading order. */
  readingOrder: number[];
  fetchChapter?: (bookId: string, spineIndex: number) => Promise<EpubChapterContent>;
};

/** The outline entry a spine document sits under: its own, else the nearest one before it. */
export function chapterTitleFor(toc: EpubChapterMeta[], spineIndex: number): string | null {
  let best: EpubChapterMeta | null = null;
  for (const entry of toc) {
    if (entry.index > spineIndex) continue;
    if (!best || entry.index > best.index) best = entry;
  }
  const label = best?.label.trim();
  return label ? label : null;
}

/**
 * What the in-book search reads. A chapter is parsed from the same srcdoc the
 * reader frame loads, so a CFI computed here walks the same tree the frame's
 * CFI bridge resolves it against.
 */
export function createEpubSearchSource(deps: EpubSearchSourceDeps): EpubSearchSource {
  const fetchChapter =
    deps.fetchChapter ??
    ((bookId: string, chapterIndex: number) =>
      invoke<EpubChapterContent>('get_epub_chapter', { bookId, chapterIndex }));
  const order = deps.readingOrder.length > 0 ? deps.readingOrder : deps.spineHrefs.map((_, i) => i);
  const chapters: SearchChapter[] = order.map((spineIndex, i) => ({
    spineIndex,
    number: i + 1,
    title: chapterTitleFor(deps.toc, spineIndex),
  }));
  const parser = new DOMParser();

  return {
    chapters,
    async loadChapter(spineIndex) {
      const href = deps.spineHrefs[spineIndex];
      if (!href) return null;
      const data = await fetchChapter(deps.bookId, spineIndex);
      const srcdoc = buildChapterSrcdoc(
        data,
        deps.resourcesPath,
        deps.spineHrefs,
        href,
        spineIndex,
      );
      return parser.parseFromString(srcdoc, 'text/html');
    },
    rangeToCfi(range, spineIndex, doc) {
      const href = deps.spineHrefs[spineIndex];
      if (!href) return null;
      setSpine(deps.spineHrefs);
      return rangeToCFI(range, href, doc);
    },
  };
}
