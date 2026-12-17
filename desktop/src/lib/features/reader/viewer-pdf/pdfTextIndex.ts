import type { IndexBookTextInput, ViewerPort } from '$lib/shared/ports/ViewerPort';
import { TauriViewerAdapter } from '$lib/shared/ports/adapters/tauri/TauriViewerAdapter';
import { logger } from '$lib/shared/logger/Logger';
import { describeError } from '$lib/shared/utils/describeError';

type TextItemLike = { str?: string; hasEOL?: boolean };
export type PdfTextSource = {
  numPages: number;
  getPage(n: number): Promise<{ getTextContent(): Promise<{ items: unknown[] }> }>;
};

export type PdfIndexOutcome = 'indexed' | 'already-indexed' | 'no-text' | 'cancelled';

/** Same joining rule as pdf.js's own find controller: items concatenate, `hasEOL` breaks the line. */
export function pageTextFromItems(items: unknown[]): string {
  let text = '';
  for (const item of items as TextItemLike[]) {
    if (typeof item?.str === 'string') text += item.str;
    if (item?.hasEOL) text += '\n';
  }
  return text.replace(/\s+/g, ' ').trim();
}

export const pdfPageLocator = (page: number): string => `page:${page}`;

export function pdfPageOf(locator: string): number | null {
  const match = /^page:(\d+)$/.exec(locator);
  return match ? Number(match[1]) : null;
}

const yieldToRenderer = (): Promise<void> => new Promise((resolve) => setTimeout(resolve, 0));

// A scanned book without a text layer yields no chunks; do not re-read it on every open.
const textlessThisSession = new Set<string>();

export async function indexPdfTextIfNeeded(
  doc: PdfTextSource,
  bookId: string,
  port: Pick<ViewerPort, 'hasBookTextIndex' | 'indexBookText'>,
  isCancelled: () => boolean,
): Promise<PdfIndexOutcome> {
  if (textlessThisSession.has(bookId)) return 'no-text';
  if (await port.hasBookTextIndex(bookId)) return 'already-indexed';

  const chunks: IndexBookTextInput['chunks'] = [];
  for (let page = 1; page <= doc.numPages; page += 1) {
    if (isCancelled()) return 'cancelled';
    const content = await (await doc.getPage(page)).getTextContent();
    const textContent = pageTextFromItems(content.items);
    if (textContent) chunks.push({ locator: pdfPageLocator(page), chunkIndex: page, textContent });
    await yieldToRenderer();
  }
  if (isCancelled()) return 'cancelled';
  if (chunks.length === 0) {
    textlessThisSession.add(bookId);
    return 'no-text';
  }
  await port.indexBookText({ bookId, chunks });
  return 'indexed';
}

const INDEX_START_DELAY_MS = 1500;

/** Indexes the book's text for in-book search after the first page has had time to paint. */
export function schedulePdfTextIndex(
  doc: PdfTextSource,
  bookId: string,
  isCancelled: () => boolean,
  port: Pick<ViewerPort, 'hasBookTextIndex' | 'indexBookText'> = new TauriViewerAdapter(),
): void {
  setTimeout(() => {
    if (isCancelled()) return;
    indexPdfTextIfNeeded(doc, bookId, port, isCancelled).catch((err: unknown) => {
      // Closing the book destroys the document under an in-flight page read.
      if (isCancelled()) return;
      // Search is a background extra; the book itself opened fine.
      logger.warn(
        'reader: text index failed',
        { format: 'pdf', bookId, error: describeError(err) },
        'reader',
      );
    });
  }, INDEX_START_DELAY_MS);
}
