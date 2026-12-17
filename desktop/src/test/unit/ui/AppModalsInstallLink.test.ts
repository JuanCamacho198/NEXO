import { render, screen } from '@testing-library/svelte';
import { afterEach, describe, expect, it, vi } from 'vitest';

const { invoke } = vi.hoisted(() => ({ invoke: vi.fn() }));
vi.mock('@tauri-apps/api/core', async (original) => ({
  ...(await original<typeof import('@tauri-apps/api/core')>()),
  invoke,
}));

import AppModals from '$lib/shared/ui/layout/AppModals.svelte';
import { handleDeepLinkUrls } from '$lib/features/addons/installDeepLink';
import { handleCollectionDeepLinkUrls } from '$lib/features/addons/collectionDeepLink';

const MANIFEST = {
  id: 'space-books',
  name: 'Example Books',
  version: '1.0.0',
  catalogs: [{ type: 'book', id: 'main', name: 'Main catalog' }],
  resources: ['catalog'],
};

function serve(status: number, body: unknown): void {
  invoke.mockImplementation(async (command: string) =>
    command === 'fetchAddonResource'
      ? {
          status,
          contentType: 'application/json',
          body: [...new TextEncoder().encode(JSON.stringify(body))],
        }
      : null,
  );
}

const LINK = encodeURIComponent('https://example.com/manifest.json');

describe('install links reach the app shell', () => {
  afterEach(() => invoke.mockReset());

  it('nexo://install fetches the manifest and asks for confirmation', async () => {
    serve(200, MANIFEST);
    render(AppModals);

    await handleDeepLinkUrls([`nexo://install?url=${LINK}`]);

    expect(await screen.findByText('Example Books')).toBeInTheDocument();
    expect(invoke).toHaveBeenCalledWith('fetchAddonResource', {
      url: 'https://example.com/manifest.json',
    });
  });

  it('a broken nexo://install link says so', async () => {
    serve(404, {});
    render(AppModals);

    await handleDeepLinkUrls([`nexo://install?url=${LINK}`]);

    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });

  it('a broken nexo://collection link says so', async () => {
    serve(404, {});
    render(AppModals);

    await handleCollectionDeepLinkUrls([`nexo://collection?url=${LINK}`]);

    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });
});
