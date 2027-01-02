import { fireEvent, render, screen } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import CoverLightboxModal from '$lib/shared/ui/books/CoverLightboxModal.svelte';

const t = (key: string, params?: Record<string, string | number>): string =>
  params ? `${key}:${JSON.stringify(params)}` : key;

describe('CoverLightboxModal', () => {
  it('renders centered object-contain cover when open with a valid coverPath', () => {
    render(CoverLightboxModal, {
      props: {
        open: true,
        coverPath: 'https://example.org/cover.jpg',
        title: 'Dune',
        t,
      },
    });

    const dialog = screen.getByTestId('cover-lightbox-modal');
    expect(dialog).toBeInTheDocument();
    expect(dialog).toHaveAttribute('role', 'dialog');
    expect(dialog).toHaveAttribute('aria-modal', 'true');

    const img = screen.getByRole('img', { name: 'Dune' });
    expect(img).toHaveClass('object-contain');
    expect(img).toHaveAttribute('src', 'https://example.org/cover.jpg');
  });

  it('does not render when closed or when coverPath is empty', () => {
    const { unmount } = render(CoverLightboxModal, {
      props: { open: false, coverPath: 'https://example.org/cover.jpg', title: 'Dune', t },
    });
    expect(screen.queryByTestId('cover-lightbox-modal')).not.toBeInTheDocument();
    unmount();

    render(CoverLightboxModal, {
      props: { open: true, coverPath: '   ', title: 'Dune', t },
    });
    expect(screen.queryByTestId('cover-lightbox-modal')).not.toBeInTheDocument();
  });

  it('closes via the close button, backdrop click, and Escape key', async () => {
    const onClose = vi.fn();
    const { unmount } = render(CoverLightboxModal, {
      props: {
        open: true,
        coverPath: 'https://example.org/cover.jpg',
        title: 'Dune',
        t,
        onClose,
      },
    });

    await fireEvent.click(screen.getByTestId('cover-lightbox-close'));
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(screen.queryByTestId('cover-lightbox-modal')).not.toBeInTheDocument();
    unmount();

    const onBackdropClose = vi.fn();
    const { unmount: unmountBackdrop } = render(CoverLightboxModal, {
      props: {
        open: true,
        coverPath: 'https://example.org/cover.jpg',
        title: 'Dune',
        t,
        onClose: onBackdropClose,
      },
    });
    await fireEvent.click(screen.getByTestId('cover-lightbox-backdrop'));
    expect(onBackdropClose).toHaveBeenCalledTimes(1);
    expect(screen.queryByTestId('cover-lightbox-modal')).not.toBeInTheDocument();
    unmountBackdrop();

    const onEscClose = vi.fn();
    render(CoverLightboxModal, {
      props: {
        open: true,
        coverPath: 'https://example.org/cover.jpg',
        title: 'Dune',
        t,
        onClose: onEscClose,
      },
    });
    await fireEvent.keyDown(window, { key: 'Escape' });
    expect(onEscClose).toHaveBeenCalledTimes(1);
    expect(screen.queryByTestId('cover-lightbox-modal')).not.toBeInTheDocument();
  });
});
