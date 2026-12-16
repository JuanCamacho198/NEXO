import type { debugState } from '$lib/shared/debug/debugState.svelte';
import type { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';
import type { LibraryBookDto } from '$lib/shared/types/library';
import type { ViewerPort } from '$lib/shared/ports/ViewerPort';
import type { SpineResolver } from './useSpineResolver.svelte';

export type ActiveBook = LibraryBookDto & { filePath: string };

export type PersistedHighlight = {
  id: string;
  color: string;
  pageNumber: number;
  rects: Array<{ left: number; top: number; width: number; height: number }>;
  cfi?: string | null;
  text?: string;
  note?: string | null;
};

export type HighlightDeleteSnapshot = {
  highlight: PersistedHighlight;
  bookId: string | null;
};

export type SelectionData = {
  text: string;
  bounds: { left: number; top: number; right: number; bottom: number };
  rects: Array<{ left: number; top: number; width: number; height: number }>;
  pageNumber: number;
  cfi: string | null;
  /** EPUB evidence: the containing paragraph (`null` when there is no block ancestor). */
  quote?: string | null;
  /** EPUB evidence: the chapter label the selection came from. */
  chapterTitle?: string | null;
};

export type HighlightsDeps = {
  getBook: () => ActiveBook | null;
  spine: SpineResolver;
  outbox: SyncOutboxDao;
  viewerPort?: ViewerPort;
  getHighlightsVersion?: () => number;
  getUserId?: () => string | null;
  getDebugState?: () => typeof debugState | null;
};

/** `HighlightsDeps` with its defaults applied, shared by the highlight sub-modules. */
export type ResolvedHighlightsDeps = {
  getBook: () => ActiveBook | null;
  spine: SpineResolver;
  outbox: SyncOutboxDao;
  viewerPort: ViewerPort;
  getUserId: () => string | null;
  getDbg: () => typeof debugState | null;
};

/** Read/write access to the owner's `$state` highlight list. */
export type HighlightList = {
  value: PersistedHighlight[];
};
