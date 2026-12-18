import type {
  CatalogBook,
  TorrentAccessOption,
} from '$lib/shared/services/catalog/CatalogProvider';
import { addonSourceIdOf } from '$lib/shared/services/catalog/CatalogProvider';
import { torrentTransfersStore } from '$lib/shared/services/addons/torrentTransfersStore.svelte';

const starting = new Set<string>();

/**
 * Starts the torrent the reader clicked; never call it on their behalf. The
 * backend re-checks the master switch and the addon's consent before any I/O.
 * Finding peers can take minutes, so a second click on a torrent that is still
 * starting is ignored.
 *
 * @returns the error code when the transfer could not start, else `null`.
 */
export async function startTorrentOption(
  book: CatalogBook,
  option: TorrentAccessOption,
): Promise<string | null> {
  if (starting.has(option.infoHash)) return null;
  starting.add(option.infoHash);
  try {
    const transfer = await torrentTransfersStore.start({
      addonId: option.addonId ?? addonSourceIdOf(book.provider) ?? '',
      bookId: book.id,
      infoHash: option.infoHash,
      sources: [...option.sources],
      ...(option.name !== undefined ? { name: option.name } : {}),
      ...(option.title !== undefined ? { title: option.title } : {}),
      ...(option.formatHint !== undefined ? { formatHint: option.formatHint } : {}),
      ...(option.fileIdx !== undefined ? { fileIdx: option.fileIdx } : {}),
      ...(option.fileMustInclude !== undefined ? { fileMustInclude: option.fileMustInclude } : {}),
    });
    return transfer === null
      ? (torrentTransfersStore.lastErrorCode ?? 'TORRENT_UNKNOWN_ERROR')
      : null;
  } finally {
    starting.delete(option.infoHash);
  }
}
