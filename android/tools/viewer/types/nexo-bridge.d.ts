// The viewer's outbound contract, and the two globals Kotlin calls into.
//
// This file is the JavaScript-side mirror of
// `android/app/src/main/java/com/nexo/presentation/screen/pdfjs/PdfJsMessage.kt`.
// Kotlin parses these objects by hand with `JSONObject`, so the field names,
// the nullability and the page convention here are the reader's ABI, not a
// description of it: renaming a member is a reader bug in both files or neither.
//
// Everything below is global on purpose (no top-level `import`/`export`), so a
// `// @ts-check`ed `.mjs` module can name these types in JSDoc without importing
// anything — the shipped modules must stay import-only-of-each-other.
//
// Conventions the two sides agree on:
// - Every page number is 1-based, exactly as PDF.js reports it. `0` is not a
//   page; where Kotlin uses `0` it means "nothing" (see `NexoPdfSearchResults`).
// - Every length is CSS px. `rects` and `pageSize` are page-relative at scale 1;
//   `bounds` and `pageRect` are raw `getBoundingClientRect()` in WebView view
//   space, so they may be negative when the page is scrolled off-screen.

/** A client rect, page-relative and scale-1. Maps back to the view with `pageRect.left + x * scale`. */
interface NexoPdfRect {
  x: number;
  y: number;
  width: number;
  height: number;
}

/** A box in WebView view space, top-left origin, raw CSS px. */
interface NexoPdfPageRect {
  left: number;
  top: number;
  width: number;
  height: number;
}

/**
 * The selected range's viewport rect. Kotlin normalises an inverted range
 * (`bottom < top`, a selection spanning CSS columns) at the parse boundary, so
 * the viewer posts what `getBoundingClientRect()` gave it, unswapped.
 */
interface NexoPdfBounds {
  left: number;
  top: number;
  right: number;
  bottom: number;
}

/** A page's box at scale 1. Any mapping of a rect back to the page needs it. */
interface NexoPdfPageSize {
  width: number;
  height: number;
}

/** One flattened outline row. `depth` is the entry's own nesting level, `page` is 1-based. */
interface NexoPdfOutlineItem {
  title: string;
  depth: number;
  page: number;
}

/**
 * One search hit. `pageIndex` is 0-based — the same index Kotlin stores as
 * `pdfpage:N` — while `page` on the envelope is 1-based. `pageLabel` is always
 * empty: translating a page label is the sheet's job, not the viewer's.
 */
interface NexoPdfSearchRow {
  pageIndex: number;
  pageLabel: string;
  snippet: string;
}

interface NexoPdfLoadedMessage {
  type: 'loaded';
  numPages: number;
}

interface NexoPdfPageMessage {
  type: 'page';
  page: number;
  total: number;
}

interface NexoPdfVisiblePage {
  page: number;
  pageRect: NexoPdfPageRect;
}

/**
 * Where the current page sits and at what scale its page-relative rects are drawn;
 * `pages` lists every page intersecting the container, current one included.
 */
interface NexoPdfViewportMessage {
  type: 'viewport';
  page: number;
  pageRect: NexoPdfPageRect;
  scale: number;
  pages: NexoPdfVisiblePage[];
}

/**
 * An empty selection carries no page and no text — never a fake `pageNumber: 0`
 * standing in for one. `pageNumber` is absent rather than null so the payload
 * stays two keys long.
 */
interface NexoPdfEmptySelectionMessage {
  type: 'selection';
  empty: true;
  pageNumber?: undefined;
}

interface NexoPdfFilledSelectionMessage {
  type: 'selection';
  empty: false;
  pageNumber: number;
  text: string;
  rects: NexoPdfRect[];
  bounds: NexoPdfBounds;
  pageSize: NexoPdfPageSize;
  scale: number;
}

type NexoPdfSelectionMessage = NexoPdfEmptySelectionMessage | NexoPdfFilledSelectionMessage;

interface NexoPdfOutlineMessage {
  type: 'outline';
  items: NexoPdfOutlineItem[];
}

/**
 * The find controller's answer. `items` is absent on a count-only answer — which
 * Kotlin reads as "keep the rows you have" — and present-but-empty on "the search
 * is over and found nothing". `pending` answers carry zeros for both counts
 * because the controller's numbers still belong to the previous query, and
 * `page` is `0` when no hit is selected.
 */
interface NexoPdfSearchCountsMessage {
  type: 'searchResults';
  query: string;
  total: number;
  current: number;
  page: number;
  pending: boolean;
  items?: undefined;
}

interface NexoPdfSearchRowsMessage {
  type: 'searchResults';
  query: string;
  total: number;
  current: number;
  page: number;
  pending: false;
  items: NexoPdfSearchRow[];
}

type NexoPdfSearchResultsMessage = NexoPdfSearchCountsMessage | NexoPdfSearchRowsMessage;

/**
 * The reader's zoom after a pinch settles: whole percent relative to the current
 * fit scale (100 = the fit itself), within 50..400.
 */
interface NexoPdfZoomMessage {
  type: 'zoom';
  zoom: number;
}

/** The viewer's reading settings. Any subset may be passed to `nexoApplyView`. */
interface NexoViewSettings {
  fit?: 'text' | 'width';
  /** Whole percent relative to the fit scale, clamped to 50..400. */
  zoom?: number;
  scroll?: 'vertical' | 'page';
  theme?: 'light' | 'sepia' | 'dark' | 'oled';
}

/** Saved dictionary words and the mark style Kotlin picked in Settings. */
interface NexoDictionaryMarks {
  words: string[];
  style: 'BOX' | 'UNDERLINE' | 'OFF';
}

interface NexoPdfErrorMessage {
  type: 'error';
  message: string;
}

/** Every object the viewer may hand to `window.nexoPdf.postMessage`, as JSON. */
type NexoPdfMessage =
  | NexoPdfLoadedMessage
  | NexoPdfPageMessage
  | NexoPdfViewportMessage
  | NexoPdfSelectionMessage
  | NexoPdfOutlineMessage
  | NexoPdfSearchResultsMessage
  | NexoPdfZoomMessage
  | NexoPdfErrorMessage;

/** The Kotlin-side bridge, injected by `PdfJsBridge` before the module loads. */
interface NexoPdfBridge {
  postMessage(json: string): void;
}

interface Window {
  /** Set by `viewer.html` before the module graph loads; absent if `Worker` threw. */
  nexoEarlyWorker?: Worker;
  /** Injected by Kotlin. Absent fixtures and tests never call through it. */
  nexoPdf: NexoPdfBridge;
  /** Kotlin → viewer: start a search. A blank query clears, like `nexoFindClear`. */
  nexoFind(query: unknown): void;
  /** Kotlin → viewer: drop the query, the paint and the rows. */
  nexoFindClear(): void;
  /** Kotlin → viewer: scroll to a 1-based page. Out-of-range values are ignored. */
  nexoGoToPage(page: unknown): void;
  /** Kotlin → viewer: mark the saved dictionary words. An empty list clears them. */
  nexoSetDictionaryMarks(marks: NexoDictionaryMarks): void;
  /** Kotlin → viewer: change any subset of the reading settings. Idempotent. */
  nexoApplyView(view: NexoViewSettings): void;
  /** Kotlin → viewer: next (`delta > 0`) or previous page; steps `|delta|` times. */
  nexoPageStep(delta: unknown): void;
  /** Kotlin → viewer: scroll one viewport down (`direction > 0`) or up (`direction < 0`). */
  nexoScrollScreen(direction: unknown): void;
  /** Kotlin → viewer: what is under this viewport point, a PDF link or plain page. */
  nexoTapKind(x: unknown, y: unknown): 'link' | 'page';
}
