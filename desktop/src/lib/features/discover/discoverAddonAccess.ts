import { addonsState } from '$lib/features/addons/addonsStore.svelte';
import { startTorrentOption } from '$lib/features/addons/startTorrentOption';
import {
  createAddonReadSheet,
  type AddonReadDownloadOutcome,
  type AddonReadDownloadTask,
} from '$lib/features/addons/useAddonReadSheet.svelte';
import { EMPTY_ADDON_ACCESS } from '$lib/shared/services/addons/AddonCatalogProvider';
import { addonConsent } from '$lib/shared/services/addons/AddonConsent';
import { addonSourceIdOf, type CatalogBook } from '$lib/shared/services/catalog';
import { liveCatalogProvider } from '$lib/shared/services/catalog/liveComposite';
import { torrentTransferErrorMessageKey } from '$lib/shared/services/addons/torrentTransfersStore.svelte';
import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
import type { MessageKey } from '$lib/shared/i18n/messages.en';
import { discoverState } from './DiscoverDomainState.svelte';

/**
 * Discover-hosted addon read sheet: same production ports as the Addons screen
 * (consent, installed manifest name, live v3 resolve, single Discover download
 * machine), so opening an addon-sourced book detail can resolve its streams.
 * The transfers panel lives on the Addons screen, so here a torrent start is
 * reported with toasts.
 */
export function createDiscoverAddonReadSheet(
  t: (key: MessageKey) => string,
): ReturnType<typeof createAddonReadSheet> {
  return createAddonReadSheet({
    consent: {
      grant: (id: string) => addonConsent.grant(id),
      revoke: (id: string) => addonConsent.revoke(id),
    },
    addonNameOf: (id: string) =>
      addonsState.installed.find((row) => row.id === id)?.manifest.name ?? id,
    resolve: (book: CatalogBook) =>
      addonSourceIdOf(book.provider) === null
        ? Promise.resolve({ ...EMPTY_ADDON_ACCESS, options: [] })
        : (liveCatalogProvider.resolveAddonAccess?.(book) ??
          Promise.resolve({ ...EMPTY_ADDON_ACCESS, options: [] })),
    download: (
      book: CatalogBook,
      url: string,
      onProgress: (downloaded: number, total: number | null) => void,
    ): AddonReadDownloadTask => {
      const promise = (async (): Promise<AddonReadDownloadOutcome> => {
        onProgress(0, null);
        const timer = setInterval(() => {
          onProgress(discoverState.progressBytes, discoverState.progressTotal);
        }, 100);
        try {
          await discoverState.startDownloadUrl(book, url);
        } finally {
          clearInterval(timer);
        }
        if (discoverState.downloadState === 'imported') return { kind: 'imported' };
        if (discoverState.downloadState === 'cancelled') return { kind: 'cancelled' };
        return { kind: 'failed', code: 'UPSTREAM_ERROR' };
      })();
      return { promise, cancel: () => discoverState.cancelDownload() };
    },
    startTorrent: async (book, option) => {
      pushToast('info', t('discover.torrentStarting'));
      const errorCode = await startTorrentOption(book, option);
      if (errorCode !== null) pushToast('error', t(torrentTransferErrorMessageKey(errorCode)));
    },
  });
}
