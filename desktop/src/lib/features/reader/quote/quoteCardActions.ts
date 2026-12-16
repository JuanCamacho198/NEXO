import { save } from '@tauri-apps/plugin-dialog';
import { readFile, writeFile } from '@tauri-apps/plugin-fs';

export async function loadCoverImage(path: string | null | undefined): Promise<ImageBitmap | null> {
  const trimmed = path?.trim();
  if (!trimmed) return null;
  try {
    const blob = /^https?:\/\//i.test(trimmed)
      ? await (await fetch(trimmed)).blob()
      : new Blob([await readFile(trimmed)]);
    return await createImageBitmap(blob);
  } catch {
    return null;
  }
}

export async function copyQuoteImage(blob: Blob): Promise<void> {
  await navigator.clipboard.write([new ClipboardItem({ 'image/png': blob })]);
}

export function quoteFileName(title: string): string {
  const base = title
    .replace(/[\\/:*?"<>|\u0000-\u001f]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
  return `${base || 'nexo'}-cita.png`;
}

export async function saveQuoteImage(blob: Blob, title: string): Promise<boolean> {
  const path = await save({
    defaultPath: quoteFileName(title),
    filters: [{ name: 'PNG', extensions: ['png'] }],
  });
  if (!path) return false;
  await writeFile(path, new Uint8Array(await blob.arrayBuffer()));
  return true;
}
