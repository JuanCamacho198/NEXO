/**
 * Integration: Discover hosts the addon read sheet for addon-sourced books.
 *
 * Opening an addon-sourced detail triggers `resolveAddonAccess`; an
 * unconsented addon rejects `CONSENT_REQUIRED`, the sheet renders the consent
 * prompt, and real `addonConsent.grant` lets the next resolve render the
 * addon's stream links. Non-addon books never touch addon resolution and keep
 * the generic legal-access links.
 */
import { afterEach, beforeEach, describe, expect, it, vi, type MockInstance } from 'vitest';
import { invoke } from '@tauri-apps/api/core';
import { render, screen, within } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';

import DiscoverScreen from '$lib/features/discover/DiscoverScreen.svelte';
import { discoverState } from '$lib/features/discover/DiscoverDomainState.svelte';
import { addonsState } from '$lib/features/addons/addonsStore.svelte';
import { addonConsent } from '$lib/shared/services/addons/AddonConsent';
import { liveCatalogProvider } from '$lib/shared/services/catalog/liveComposite';
import {
  catalogError,
  type AddonAccessResolution,
  type CatalogBook,
  type CatalogSource,
  type PagedResult,
} from '$lib/shared/services/catalog';
import type { MessageKey } from '$lib/shared/i18n';
import type { AddonManifestV3 } from '@nexo/addon-protocol';

const t = (key: MessageKey): string => key;

const ADDON_ID = '0123456789abcdef';
const EPUB_URL = 'https://archive.org/download/item/book.epub';
const PDF_URL = 'https://archive.org/download/item/book.pdf';
const EXTERNAL_URL = 'https://archive.org/details/item';

const ADDON_MANIFEST: AddonManifestV3 = {
  id: 'org.example.internet-archive',
  version: '3.0.0',
  name: 'Internet Archive',
  types: ['book'],
  catalogs: [],
  resources: [{ name: 'stream', types: ['book'] }],
};

const ADDON_BOOK: CatalogBook = {
  id: `addon:${ADDON_ID}:book-1`,
  provider: `addon:${ADDON_ID}` as CatalogSource,
  title: 'An Archived Book',
  authors: ['Public Domain Author'],
  coverUrl: null,
  languages: ['en'],
  subjects: [],
  downloadUrl: null,
};

const GUTENDEX_BOOK: CatalogBook = {
  id: 'gutendex:1342',
  provider: 'builtin:gutendex' as CatalogSource,
  title: 'Pride and Prejudice',
  authors: ['Jane Austen'],
  coverUrl: null,
  languages: ['en'],
  subjects: [],
  downloadUrl: null,
  formats: {
    'application/epub+zip': 'https://www.gutenberg.org/ebooks/1342.epub3.images',
  },
};

const STREAM_ACCESS: AddonAccessResolution = {
  canDownloadInApp: true,
  downloadUrl: EPUB_URL,
  owned: false,
  options: [
    {
      group: 'FREE',
      titleKey: 'discover.accessOpen',
      url: EPUB_URL,
      opensInApp: false,
      accessType: 'public-domain',
      label: 'EPUB · 2.1 MB',
      downloadable: true,
    },
    {
      group: 'FREE',
      titleKey: 'discover.accessOpen',
      url: PDF_URL,
      opensInApp: false,
      accessType: 'public-domain',
      label: 'PDF · 28.2 MB',
      downloadable: true,
    },
    {
      group: 'FREE',
      titleKey: 'discover.accessOpen',
      url: EXTERNAL_URL,
      opensInApp: false,
      accessType: 'borrow',
      label: 'Read online',
      downloadable: false,
      externalUrl: EXTERNAL_URL,
    },
  ],
};

const EMPTY_PAGE: PagedResult = { results: [], nexoPage: null, totalCount: 0 };

const invokeLog: { cmd: string; args?: Record<string, unknown> }[] = [];

function registeredAddonRow(): Record<string, unknown> {
  return {
    id: ADDON_ID,
    url: 'https://archive.example/manifest.json',
    manifestJson: JSON.stringify(ADDON_MANIFEST),
    enabled: true,
    addedAt: 1,
    manifestCheckedAt: Date.now(),
  };
}

function consentWrites(): { id: unknown; granted: unknown }[] {
  return invokeLog
    .filter((entry) => entry.cmd === 'setAddonConsent')
    .map((entry) => ({ id: entry.args?.id, granted: entry.args?.granted }));
}

let resolveSpy: MockInstance<NonNullable<typeof liveCatalogProvider.resolveAddonAccess>>;

beforeEach(async () => {
  invokeLog.length = 0;
  vi.mocked(invoke).mockImplementation(async (cmd: string, args?: unknown) => {
    invokeLog.push({ cmd, args: args as Record<string, unknown> | undefined });
    switch (cmd) {
      case 'listInstalledAddons':
        return [registeredAddonRow()];
      case 'listAddonConsents':
        return [];
      default:
        return null;
    }
  });

  vi.spyOn(liveCatalogProvider, 'listSources').mockReturnValue([]);
  vi.spyOn(liveCatalogProvider, 'supportsFeatured').mockReturnValue(false);
  vi.spyOn(liveCatalogProvider, 'supportsTopic').mockReturnValue(false);
  vi.spyOn(liveCatalogProvider, 'featured').mockResolvedValue(EMPTY_PAGE);
  vi.spyOn(liveCatalogProvider, 'topic').mockResolvedValue(EMPTY_PAGE);
  vi.spyOn(liveCatalogProvider, 'searchSource').mockResolvedValue(EMPTY_PAGE);
  vi.spyOn(liveCatalogProvider, 'resolveBookAuthorities').mockImplementation(
    async (book: CatalogBook) => book,
  );
  vi.spyOn(liveCatalogProvider, 'getDetails').mockImplementation(async (id: string) => {
    if (id === ADDON_BOOK.id) return ADDON_BOOK;
    if (id === GUTENDEX_BOOK.id) return GUTENDEX_BOOK;
    throw catalogError('NOT_FOUND', `unknown catalog id ${id}`);
  });

  resolveSpy = vi.spyOn(liveCatalogProvider, 'resolveAddonAccess').mockImplementation(async () => {
    await addonConsent.ensureLoaded();
    if (!addonConsent.hasConsent(ADDON_ID)) {
      throw catalogError('CONSENT_REQUIRED', `no addon consented to stream ${ADDON_BOOK.id}`);
    }
    return STREAM_ACCESS;
  });

  await addonConsent.revoke(ADDON_ID);
  await addonsState.refresh();
  invokeLog.length = 0;
});

afterEach(() => {
  discoverState.dismissDetail();
  vi.restoreAllMocks();
});

describe('Discover addon access wiring', () => {
  it('opens addon access for an addon detail: consent prompt, grant, stream labels, download choice, dismiss', async () => {
    const user = userEvent.setup();
    const startDownloadSpy = vi.spyOn(discoverState, 'startDownloadUrl');
    render(DiscoverScreen, { t });

    await vi.waitFor(() => expect(liveCatalogProvider.listSources).toHaveBeenCalled());
    // Cold start: Discover refreshes installed addons on mount so the sheet
    // header can resolve the addon name before the Addons screen is visited.
    await vi.waitFor(() =>
      expect(invokeLog.some((entry) => entry.cmd === 'listInstalledAddons')).toBe(true),
    );

    await discoverState.openDetail(ADDON_BOOK);

    await vi.waitFor(() => expect(resolveSpy).toHaveBeenCalledTimes(1));
    expect(resolveSpy).toHaveBeenCalledWith(
      expect.objectContaining({ id: ADDON_BOOK.id, provider: ADDON_BOOK.provider }),
    );

    await vi.waitFor(() => expect(screen.getByText('addons.consent.title')).toBeInTheDocument());
    expect(consentWrites()).toEqual([]);
    expect(document.querySelector(`a[href="${EPUB_URL}"]`)).toBeNull();

    await user.click(screen.getByRole('button', { name: 'addons.consent.allow' }));

    await vi.waitFor(() => expect(resolveSpy).toHaveBeenCalledTimes(2));
    await vi.waitFor(() =>
      expect(screen.getByText('addons.readSheet.legalNotice')).toBeInTheDocument(),
    );
    expect(consentWrites().at(-1)).toEqual({ id: ADDON_ID, granted: true });
    expect(addonConsent.hasConsent(ADDON_ID)).toBe(true);
    expect(screen.getByText('Internet Archive')).toBeInTheDocument();
    // Opening the sheet never auto-downloads: every direct option waits for a click.
    expect(startDownloadSpy).not.toHaveBeenCalled();
    expect(screen.getByText('EPUB · 2.1 MB')).toBeInTheDocument();
    expect(screen.getByText('PDF · 28.2 MB')).toBeInTheDocument();
    expect(document.querySelector(`a[href="${EPUB_URL}"]`)).toBeNull();
    expect(document.querySelector(`a[href="${PDF_URL}"]`)).toBeNull();
    // External streams keep opening in the browser.
    const externalLink = document.querySelector(`a[href="${EXTERNAL_URL}"]`);
    expect(externalLink).not.toBeNull();
    expect(externalLink?.textContent).toContain('Read online');
    // The generic web-search fallback is suppressed for addon-sourced books.
    expect(screen.queryByRole('link', { name: 'discover.accessWebSearch' })).toBeNull();
    expect(screen.queryByText('discover.accessTitle')).toBeNull();

    startDownloadSpy.mockImplementation(async () => {
      discoverState.downloadState = 'imported';
    });
    const pdfRow = screen.getByText('PDF · 28.2 MB').closest('li');
    expect(pdfRow).not.toBeNull();
    await user.click(
      within(pdfRow as HTMLElement).getByRole('button', { name: 'discover.download' }),
    );
    await vi.waitFor(() => expect(startDownloadSpy).toHaveBeenCalledWith(ADDON_BOOK, PDF_URL));

    discoverState.dismissDetail();
    await vi.waitFor(() => expect(document.querySelector(`a[href="${EXTERNAL_URL}"]`)).toBeNull());
    await vi.waitFor(() => expect(screen.queryByText('addons.readSheet.legalNotice')).toBeNull());
  });

  it('does not resolve addon access for non-addon books and keeps generic access links', async () => {
    render(DiscoverScreen, { t });

    await vi.waitFor(() => expect(liveCatalogProvider.listSources).toHaveBeenCalled());

    await discoverState.openDetail(GUTENDEX_BOOK);

    await vi.waitFor(() => expect(screen.getByText('Pride and Prejudice')).toBeInTheDocument());
    expect(resolveSpy).not.toHaveBeenCalled();
    expect(screen.queryByText('addons.consent.title')).toBeNull();
    expect(screen.queryByText('addons.readSheet.resolving')).toBeNull();
    expect(screen.getByRole('link', { name: 'discover.accessGutenberg' })).toHaveAttribute(
      'href',
      'https://www.gutenberg.org/ebooks/1342',
    );
    expect(screen.getByText('discover.accessTitle')).toBeInTheDocument();
  });

  it('shows retry on a resolve error and re-resolves through the sheet handler', async () => {
    const user = userEvent.setup();
    await addonConsent.grant(ADDON_ID);
    resolveSpy.mockRejectedValueOnce(catalogError('UPSTREAM_ERROR', 'boom'));

    render(DiscoverScreen, { t });
    await vi.waitFor(() => expect(liveCatalogProvider.listSources).toHaveBeenCalled());

    await discoverState.openDetail(ADDON_BOOK);

    await vi.waitFor(() => expect(screen.getByText('addons.readSheet.error')).toBeInTheDocument());
    await user.click(screen.getByRole('button', { name: 'discover.retry' }));

    await vi.waitFor(() => expect(screen.getByText('EPUB · 2.1 MB')).toBeInTheDocument());
    expect(resolveSpy).toHaveBeenCalledTimes(2);
  });
});
