/** PR5 SafeCover rendering — remote URL, native asset protocol streaming, and fs fallback. */
import { render, screen, waitFor } from '@testing-library/svelte';
import { convertFileSrc } from '@tauri-apps/api/core';
import { readFile } from '@tauri-apps/plugin-fs';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import SafeCover from '$lib/features/library/components/SafeCover.svelte';

vi.mock('@tauri-apps/api/core', () => ({
  convertFileSrc: vi.fn((p: string) => `asset://localhost/${p}`),
}));

vi.mock('@tauri-apps/plugin-fs', () => ({
  readFile: vi.fn(),
  BaseDirectory: { AppData: 0 },
}));

const mockedReadFile = readFile as unknown as ReturnType<typeof vi.fn>;
const mockedConvertFileSrc = convertFileSrc as unknown as ReturnType<typeof vi.fn>;

describe('SafeCover — remote & local cover rendering', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders a remote https URL directly without Tauri fs', async () => {
    render(SafeCover, {
      props: { path: 'https://cdn.example.com/covers/user-1/book-1/cover.jpg', alt: 'Cover' },
    });
    await waitFor(() =>
      expect(screen.getByRole('img')).toHaveAttribute(
        'src',
        'https://cdn.example.com/covers/user-1/book-1/cover.jpg',
      ),
    );
    expect(mockedReadFile).not.toHaveBeenCalled();
    expect(mockedConvertFileSrc).not.toHaveBeenCalled();
  });

  it('falls back to the default letter cover when the remote image fails', async () => {
    const { container } = render(SafeCover, {
      props: { path: 'https://invalid.example.com/cover.jpg', alt: 'Cover' },
    });
    const img = container.querySelector('img');
    expect(img).not.toBeNull();
    img?.dispatchEvent(new Event('error'));
    await waitFor(() => expect(screen.getByRole('img', { name: 'Cover' })).toBeTruthy());
    expect(container.querySelector('img')).toBeNull();
  });

  it('streams local file covers through convertFileSrc without reading bytes into JS heap', async () => {
    render(SafeCover, { props: { path: 'C:/covers/book-1.jpg', alt: 'Cover' } });
    await waitFor(() => {
      const img = screen.getByRole('img');
      expect(img).toHaveAttribute('src', 'asset://localhost/C:/covers/book-1.jpg');
      expect(img).toHaveAttribute('loading', 'lazy');
      expect(img).toHaveAttribute('decoding', 'async');
    });
    expect(mockedConvertFileSrc).toHaveBeenCalledWith('C:/covers/book-1.jpg');
    expect(mockedReadFile).not.toHaveBeenCalled();
  });

  it('falls back to Tauri fs blob when asset protocol image fails to load', async () => {
    mockedReadFile.mockResolvedValue(new Uint8Array([137, 80, 78, 71]));
    const originalCreate = URL.createObjectURL;
    const originalRevoke = URL.revokeObjectURL;
    URL.createObjectURL = vi.fn(() => 'blob:local-cover') as unknown as typeof URL.createObjectURL;
    URL.revokeObjectURL = vi.fn() as unknown as typeof URL.revokeObjectURL;
    try {
      const { container } = render(SafeCover, {
        props: { path: 'C:/outside-appdata/book-1.jpg', alt: 'Cover' },
      });
      const assetImg = container.querySelector('img');
      expect(assetImg).not.toBeNull();
      assetImg?.dispatchEvent(new Event('error'));

      await waitFor(() =>
        expect(mockedReadFile).toHaveBeenCalledWith('C:/outside-appdata/book-1.jpg'),
      );
      await waitFor(() =>
        expect(screen.getByRole('img')).toHaveAttribute('src', 'blob:local-cover'),
      );
    } finally {
      URL.createObjectURL = originalCreate;
      URL.revokeObjectURL = originalRevoke;
    }
  });

  it('shows the default fallback when both asset protocol and local fs read fail', async () => {
    mockedReadFile.mockRejectedValue(new Error('EACCES'));
    const { container } = render(SafeCover, {
      props: { path: 'C:/covers/missing.jpg', alt: 'Cover' },
    });
    const assetImg = container.querySelector('img');
    expect(assetImg).not.toBeNull();
    assetImg?.dispatchEvent(new Event('error'));

    await waitFor(() => expect(container.querySelector('img')).toBeNull());
    await waitFor(() => expect(screen.getByRole('img', { name: 'Cover' })).toBeTruthy());
  });
});
