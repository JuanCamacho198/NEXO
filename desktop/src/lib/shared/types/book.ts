export type BookDto = {
  id: string;
  title: string;
  author: string;
  filePath: string;
  format: string;
  syncStatus: string;
  currentPage: number;
  totalPages: number;
  createdAt: string;
  updatedAt: string;
  genre?: string | null;
  /** Addon that delivered this book; null for books imported from disk. */
  sourceAddonId?: string | null;
  /** Addon-namespaced item id (e.g. `gutenberg:1342`); frozen after protocol 3.0.0. */
  sourceItemId?: string | null;
  isbn13?: string | null;
  /** Canonical HTTPS source URL for books saved as web articles. */
  sourceUrl?: string | null;
  /** Estimated reading time in minutes (~200 words/min) for saved web articles. */
  estimatedReadMinutes?: number | null;
};

export type SaveBookFileMeta = {
  title?: string;
  author?: string;
  format?: string;
  sourceAddonId?: string;
  sourceItemId?: string;
};

export type ReadingProgressDto = {
  id: string;
  bookId: string;
  cfiLocation: string;
  percentage: number;
  updatedAt: string;
};

export type SaveProgressInput = {
  bookId: string;
  cfiLocation: string;
  percentage: number;
  chapterIndex?: number | null;
};

export type HighlightDto = {
  id: string;
  bookId: string;
  text: string;
  color: string;
  pageNumber: number;
  note?: string | null;
  createdAt: string;
  updatedAt: string;
  /**
   * EPUB only. The Canonical Fragment Identifier that pins the
   * highlight to a specific range inside a chapter. Null for PDF
   * highlights and for legacy EPUB highlights saved before the
   * CFI-persistence change.
   */
  cfi?: string | null;
  /**
   * PDF only. `{"v":1,"rects":[…]}` — page-relative CSS px at scale 1,
   * top-left origin, 2 decimals. Authoritative geometry for rendering.
   * Null for EPUB highlights and for legacy PDF rows created before the
   * column existed (those paint nothing, which is what they always did).
   */
  rectJson?: string | null;
};

export type BookmarkDto = {
  id: string;
  bookId: string;
  pageNumber: number;
  title?: string;
  createdAt: string;
  cfiLocation?: string | null;
  locatorJson?: string | null;
  updatedAt?: string;
};

export type SaveHighlightInput = {
  id: string;
  bookId: string;
  text: string;
  color: string;
  pageNumber: number;
  page?: number;
  rectLeft: number;
  rectRight: number;
  rectTop: number;
  rectBottom: number;
  cfi: string | null;
  note?: string | null;
  /** PDF only: `{"v":1,"rects":[…]}` at scale 1, 2 decimals. */
  rectJson?: string | null;
};

export type SaveBookmarkInput = {
  id: string;
  bookId: string;
  pageNumber: number;
  /** Whole-book progression 0..1 when known; Rust stores it as `position`. */
  position?: number;
  title?: string;
  createdAt: string;
  cfiLocation?: string | null;
  locatorJson?: string | null;
};

export type TagDto = {
  id: string;
  name: string;
  color?: string | null;
  createdAt: string;
};

export type DictionaryWordDto = {
  id: string;
  word: string;
  createdAt: string;
  normalizedWord?: string | null;
  userId?: string | null;
  tags?: string[] | null;
  srsStage?: number | null;
  updatedAt?: string | null;
  deletedAt?: string | null;
  syncedAt?: string | null;
  definition?: string | null;
  partOfSpeech?: string | null;
  phonetic?: string | null;
  example?: string | null;
  quote?: string | null;
  sourceBookId?: string | null;
  sourceBookTitle?: string | null;
  sourceBookAuthor?: string | null;
  sourceChapter?: string | null;
  sourceLocator?: string | null;
  translation?: string | null;
  nextReviewAt?: string | null;
  lastReviewedAt?: string | null;
  imageUrl?: string | null;
  imageAttribution?: string | null;
};

/**
 * The six reader-captured evidence fields (REQ-DRE-003, REQ-DSI-003). The
 * declaration lives beside the capture orchestration that builds it; it is
 * re-exported here so the type has exactly one definition — a second
 * declaration in this file would be free to drift from that one.
 */
export type { DictionaryEvidence } from '$lib/shared/dictionary/captureFromSelection';

export type BookCoverDto = {
  bookId: string;
  storagePath: string;
  mimeType: string;
  width?: number;
  height?: number;
  byteSize: number;
};

export type UpsertBookCoverInput = {
  bookId: string;
  data: number[];
  mimeType?: string;
};

/**
 * Discriminated action kinds for highlight events originating from a
 * viewer. `open` is fired by the EPUB/PDF iframe when the user clicks
 * a persisted highlight (the parent renders the Menu 2 toolbar).
 * `updateColor` and `delete` are fired by the Menu 2 toolbar itself.
 * `close` dismisses the toolbar without mutating the highlight.
 */
export type HighlightActionKind = 'open' | 'updateColor' | 'delete' | 'close';

/**
 * Options payload for `onHighlightAction`. `color` is the current
 * color (hex) for `open` and the new color for `updateColor`. `x`
 * and `y` are parent-viewport coordinates (the click point) for
 * `open` so the parent can anchor the Menu 2 toolbar.
 */
export interface HighlightActionOpts {
  color?: string;
  text?: string;
  x?: number;
  y?: number;
  /**
   * The highlight's on-screen box, when the viewer can measure it (EPUB). The
   * menu then sits above the text; without it, it falls back to the point.
   */
  anchor?: { left: number; right: number; top: number; bottom: number };
}

// ─── Sync Observability (PR3) ─────────────────────────────────────
export type SyncScope =
  'progress' | 'bookmarks' | 'highlights' | 'sessions' | 'catalog' | 'dictionary' | 'library';

export type RealtimeStatus = 'connected' | 'connecting' | 'closed' | 'error';

export interface SyncHealth {
  lastSyncAt: string | null;
  pendingCount: number;
  lastError: string | null;
  realtimeStatus: RealtimeStatus;
  outboxDepth?: number;
  nextRetryAt?: string | null;
  realtime?: Record<string, RealtimeStatus>;
}

export interface SyncConflict {
  id: string;
  scope: SyncScope;
  localUpdatedAt: string;
  remoteUpdatedAt: string;
  word?: string;
  localWord?: string;
  remoteWord?: string;
  resolution?: 'keep_local' | 'keep_remote';
}
