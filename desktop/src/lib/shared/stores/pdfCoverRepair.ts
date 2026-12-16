import { isBlankImageBytes } from '$lib/shared/services/blankImage';
import { logger } from '$lib/shared/logger/Logger';
import type { ReaderBook } from '$lib/shared/types';
import { parseBookFormat } from '$lib/shared/books/bookFormat';

/**
 * Before pdf.js was given its JPEG 2000 decoder, a scanned PDF's first page
 * rendered white and that white picture was stored as the book's cover. Each
 * PDF cover is checked once; a blank one is generated again.
 */
const STORAGE_KEY = 'nexo.pdfBlankCoverCheck.v1';

type Deps = {
  readCover: (path: string) => Promise<Uint8Array>;
  regenerate: (book: ReaderBook) => Promise<void>;
  storage?: Pick<Storage, 'getItem' | 'setItem'> | null;
};

function loadChecked(storage: Deps['storage']): Set<string> {
  try {
    const raw = storage?.getItem(STORAGE_KEY);
    const ids: unknown = raw ? JSON.parse(raw) : [];
    return new Set(Array.isArray(ids) ? ids.filter((id) => typeof id === 'string') : []);
  } catch {
    return new Set();
  }
}

function saveChecked(storage: Deps['storage'], checked: Set<string>): void {
  try {
    storage?.setItem(STORAGE_KEY, JSON.stringify([...checked]));
  } catch {
    /* storage full or unavailable: the check simply runs again next launch */
  }
}

// Regenerating reloads the library, which calls back in here.
let running = false;

export async function repairBlankPdfCovers(books: ReaderBook[], deps: Deps): Promise<number> {
  if (running || typeof createImageBitmap !== 'function') return 0;
  const storage = deps.storage === undefined ? globalThis.localStorage : deps.storage;
  const checked = loadChecked(storage);
  const pending = books.filter(
    (b) =>
      parseBookFormat(b.format) === 'pdf' &&
      typeof b.coverPath === 'string' &&
      b.coverPath.trim().length > 0 &&
      !checked.has(b.id),
  );
  let repaired = 0;
  running = true;
  try {
    for (const book of pending) {
      checked.add(book.id);
      saveChecked(storage, checked);
      try {
        if (await isBlankImageBytes(await deps.readCover(book.coverPath as string))) {
          await deps.regenerate(book);
          repaired += 1;
        }
      } catch (e) {
        logger.warn(
          '[Library] blank PDF cover check failed',
          { bookId: book.id, error: e instanceof Error ? e.message : String(e) },
          'library',
        );
      }
    }
  } finally {
    running = false;
  }
  return repaired;
}
