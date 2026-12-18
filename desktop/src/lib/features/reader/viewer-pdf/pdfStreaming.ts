import type { PDFDocumentProxy, PDFDocumentLoadingTask } from 'pdfjs-dist';
import type { PdfOutlineItem } from '$lib/shared/types';
import type { LibraryPort } from '$lib/shared/ports/LibraryPort';
import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
import { metricsStore } from '$lib/shared/logger/MetricsStore';
import { METRIC_NAMES } from '$lib/shared/logger/metricTypes';
import { bucketDurationMs } from '$lib/shared/logger/metricBuckets';
import { openPdfDocument } from '$lib/shared/services/pdfjsConfig';

let libraryPort: LibraryPort = new TauriLibraryAdapter();

export function setPdfStreamingLibraryPort(port: LibraryPort): void {
  libraryPort = port;
}

// ──────────────────────────────────────────
// 1. Document Cache
// ──────────────────────────────────────────

export interface PdfCacheEntry {
  document: PDFDocumentProxy;
  outline: PdfOutlineItem[];
  outlineLoaded: boolean;
}

const documentCache = new Map<string, PdfCacheEntry>();
// Opening a book warms the cache while the viewer mounts and asks for the
// same file; both share one read instead of racing two.
const pendingLoads = new Map<
  string,
  Promise<{ document: PDFDocumentProxy; loadingTask: PDFDocumentLoadingTask }>
>();
const MAX_CACHED_DOCUMENTS = 8;

export function getCachedDocument(filePath: string): PdfCacheEntry | undefined {
  const entry = documentCache.get(filePath);
  if (entry) {
    // Refresh LRU order on cache hits so recently used books stay warm.
    documentCache.delete(filePath);
    documentCache.set(filePath, entry);
  }
  return entry;
}

export function setCachedDocument(filePath: string, entry: PdfCacheEntry): void {
  if (documentCache.has(filePath)) {
    documentCache.delete(filePath);
    documentCache.set(filePath, entry);
    return;
  }
  while (documentCache.size >= MAX_CACHED_DOCUMENTS) {
    const firstKey = documentCache.keys().next().value;
    if (!firstKey) break;
    removeCachedDocument(firstKey);
  }
  documentCache.set(filePath, entry);
}

export function removeCachedDocument(filePath: string): void {
  const entry = documentCache.get(filePath);
  if (entry) {
    entry.document.loadingTask.destroy().catch(() => {
      // swallow teardown errors
    });
    documentCache.delete(filePath);
  }
}

export function clearDocumentCache(): void {
  for (const [key] of documentCache) {
    removeCachedDocument(key);
  }
}

// ──────────────────────────────────────────
// 2. PDF Loading (full-file via Tauri IPC)
// ──────────────────────────────────────────

/**
 * Loads a PDF document by reading the entire file via Tauri IPC.
 * For local files this is faster and more reliable than range-request
 * streaming, which pdfjs-dist v5.x no longer supports via PDFDataRangeTransport.
 */
async function loadPdfFromFile(
  filePath: string,
  onProgress?: (loaded: number, total: number) => void,
  onLoadingTask?: (task: PDFDocumentLoadingTask) => void,
): Promise<{ loadingTask: PDFDocumentLoadingTask; document: PDFDocumentProxy }> {
  const fileData = await libraryPort.getFileBytes(filePath);

  const loadingTask = openPdfDocument(fileData);
  onLoadingTask?.(loadingTask);

  if (onProgress) {
    loadingTask.onProgress = (progress: { loaded: number; total: number }) => {
      onProgress(progress.loaded, progress.total);
    };
  }

  const document = await loadingTask.promise;
  return { loadingTask, document };
}

// ──────────────────────────────────────────
// 3. Lazy outline loading
// ──────────────────────────────────────────

/**
 * Load the PDF outline/TOC. Call this lazily (e.g., when user opens the TOC panel)
 * rather than eagerly during document load.
 */
export async function loadPdfOutline(
  document: PDFDocumentProxy,
  filePath: string,
): Promise<PdfOutlineItem[]> {
  const cached = documentCache.get(filePath);
  if (cached?.outlineLoaded) {
    return cached.outline;
  }

  const rawOutline = await document.getOutline();
  const outline = normalizeOutlineItems(rawOutline ?? []);

  if (cached) {
    cached.outline = outline;
    cached.outlineLoaded = true;
  }

  return outline;
}

// ──────────────────────────────────────────
// 4. Public API
// ──────────────────────────────────────────

export async function createPdfDocument(
  filePath: string,
  options?: {
    onProgress?: (loaded: number, total: number) => void;
    onLoadingTask?: (task: PDFDocumentLoadingTask) => void;
  },
): Promise<{ document: PDFDocumentProxy; loadingTask: PDFDocumentLoadingTask }> {
  // Check cache first (refreshes LRU order on hit)
  const cached = getCachedDocument(filePath);
  if (cached) {
    return { document: cached.document, loadingTask: null as unknown as PDFDocumentLoadingTask };
  }

  const pending = pendingLoads.get(filePath);
  if (pending) return pending;
  const load = loadAndCache(filePath, options?.onProgress, options?.onLoadingTask);
  pendingLoads.set(filePath, load);
  try {
    return await load;
  } finally {
    pendingLoads.delete(filePath);
  }
}

async function loadAndCache(
  filePath: string,
  onProgress?: (loaded: number, total: number) => void,
  onLoadingTask?: (task: PDFDocumentLoadingTask) => void,
): Promise<{ document: PDFDocumentProxy; loadingTask: PDFDocumentLoadingTask }> {
  const openStart = performance.now();
  const result = await loadPdfFromFile(filePath, onProgress, onLoadingTask);
  const openElapsed = performance.now() - openStart;
  metricsStore.record({
    name: METRIC_NAMES.READER_OPEN,
    durationMs: Math.round(openElapsed),
    bucketedDurationMs: bucketDurationMs(openElapsed),
    count: 1,
    success: true,
    tags: { source: 'reader', engine: 'pdfjs', format: 'pdf', platform: 'desktop' },
  });

  // Cache the document through setCachedDocument so MAX_CACHED_DOCUMENTS eviction runs
  setCachedDocument(filePath, {
    document: result.document,
    outline: [],
    outlineLoaded: false,
  });

  return result;
}

export { documentCache };

// ──────────────────────────────────────────
// 5. Internal helpers
// ──────────────────────────────────────────

interface RawOutlineItem {
  title?: unknown;
  dest?: unknown;
  items?: unknown[];
}

function normalizeOutlineItems(rawItems: unknown[], parentId = 'outline'): PdfOutlineItem[] {
  const normalized: PdfOutlineItem[] = [];

  rawItems.forEach((rawItem, index) => {
    if (!rawItem || typeof rawItem !== 'object') {
      return;
    }

    const item = rawItem as RawOutlineItem;
    const children = Array.isArray(item.items)
      ? normalizeOutlineItems(item.items, `${parentId}-${index}`)
      : [];

    const destination =
      typeof item.dest === 'string' || Array.isArray(item.dest) ? item.dest : null;

    normalized.push({
      id: `${parentId}-${index}`,
      title: toOutlineTitle(item.title),
      dest: destination,
      items: children,
    });
  });

  return normalized;
}

function toOutlineTitle(title: unknown): string {
  if (typeof title !== 'string') {
    return 'Untitled';
  }
  const normalized = title.trim();
  return normalized.length > 0 ? normalized : 'Untitled';
}
