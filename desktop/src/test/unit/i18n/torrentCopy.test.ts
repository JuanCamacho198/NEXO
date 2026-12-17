import { describe, expect, it } from 'vitest';
import { messagesEn } from '$lib/shared/i18n/messages.en';
import { messagesEs } from '$lib/shared/i18n/messages.es';
import {
  torrentTransferErrorHintKey,
  torrentTransferErrorMessageKey,
} from '$lib/shared/services/addons/torrentTransfersStore.svelte';

/** Codes the built-in engine can produce, so their copy may not blame uTorrent. */
const SHARED_CODES = [
  'TORRENT_CLIENT_UNREACHABLE',
  'TORRENT_CLIENT_TIMEOUT',
  'TORRENT_NO_PEERS',
  'TORRENT_CLIENT_PARSE_ERROR',
  'TORRENT_CLIENT_API_ERROR',
  'TORRENT_CLIENT_INVALID_CONFIG',
  'TORRENT_CLIENT_DISK_FULL',
  'TORRENT_TRANSFER_NOT_IN_CLIENT',
  'TORRENT_TRANSFER_CLIENT_ERROR',
  'TORRENT_TRANSFER_STALLED',
  'TORRENT_SOMETHING_NEW',
];

describe('torrent copy fits both engines', () => {
  it.each([
    ['es', messagesEs],
    ['en', messagesEn],
  ])('%s', (_locale, messages) => {
    for (const code of SHARED_CODES) {
      expect(messages[torrentTransferErrorMessageKey(code)], code).not.toContain('uTorrent');
      // A hint may mention uTorrent only as the optional case.
      expect(messages[torrentTransferErrorHintKey(code)], code).not.toMatch(
        /(?<!Si usas |If you use )uTorrent/,
      );
    }
    for (const copy of Object.values(messages)) {
      expect(copy).not.toMatch(/cliente de torrents? local|local torrent client/i);
    }
  });
});
