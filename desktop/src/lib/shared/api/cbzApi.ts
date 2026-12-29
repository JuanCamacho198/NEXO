import { invoke } from '$lib/shared/api/invokeWrapper';
import { toBytes } from '$lib/shared/utils/bytes';

export type CbzComicInfo = {
  title?: string | null;
  series?: string | null;
  number?: string | null;
  writer?: string | null;
  penciller?: string | null;
  summary?: string | null;
  manga: boolean;
  genre?: string | null;
  language?: string | null;
  publisher?: string | null;
  year?: string | null;
};

export type CbzPageInfo = {
  index: number;
  mimeType: string;
  byteSize: number;
};

export type CbzOpenResult = {
  bookId: string;
  pageCount: number;
  pages: CbzPageInfo[];
  comicInfo?: CbzComicInfo | null;
  isManga: boolean;
};

export async function openCbz(bookId: string, filePath: string): Promise<CbzOpenResult> {
  return invoke<CbzOpenResult>('openCbz', { bookId, filePath });
}

export async function getCbzPage(
  bookId: string,
  pageIndex: number,
  filePath?: string,
): Promise<Uint8Array> {
  const payload = await invoke<ArrayBuffer | number[]>('getCbzPage', {
    bookId,
    pageIndex,
    ...(filePath ? { filePath } : {}),
  });
  return toBytes(payload);
}

export async function closeCbz(bookId: string): Promise<void> {
  await invoke('closeCbz', { bookId });
}
