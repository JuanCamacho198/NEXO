import { fireEvent, render, screen } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import ReaderJumpBackPill from '$lib/features/reader/chrome/ReaderJumpBackPill.svelte';
import type { EpubJumpPoint } from '$lib/features/reader/viewer-epub/useEpubJumpHistory.svelte';
import type { MessageKey } from '$lib/shared/i18n';

const t = (key: MessageKey, params?: Record<string, string | number>): string => {
  if (key === 'reader.jumpBackTo') return `Volver a ${params?.label ?? ''}`;
  if (key === 'reader.jumpBack') return 'Volver';
  if (key === 'reader.jumpBackDismiss') return 'Ocultar botón de regreso';
  return key;
};

function makeTarget(overrides: Partial<EpubJumpPoint> = {}): EpubJumpPoint {
  return {
    chapterIndex: 2,
    cfi: 'epubcfi(/6/3!/4/2:0)',
    page: 4,
    scrollTop: 240,
    label: 'Prólogo',
    reason: 'footnote',
    ...overrides,
  };
}

describe('ReaderJumpBackPill', () => {
  it('renders nothing when target is null', () => {
    render(ReaderJumpBackPill, {
      props: {
        target: null,
        onJumpBack: vi.fn(),
        onDismiss: vi.fn(),
        t,
      },
    });

    expect(screen.queryByTestId('reader-jump-back-pill')).toBeNull();
  });

  it('renders the chapter label and calls onJumpBack on click', async () => {
    const onJumpBack = vi.fn();
    const onDismiss = vi.fn();

    render(ReaderJumpBackPill, {
      props: {
        target: makeTarget({ label: 'Capítulo 3' }),
        onJumpBack,
        onDismiss,
        t,
      },
    });

    const btn = screen.getByTestId('reader-jump-back-btn');
    expect(btn).toHaveTextContent('Volver a Capítulo 3');

    await fireEvent.click(btn);
    expect(onJumpBack).toHaveBeenCalledTimes(1);
    expect(onDismiss).not.toHaveBeenCalled();
  });

  it('renders fallback label when target.label is empty', () => {
    render(ReaderJumpBackPill, {
      props: {
        target: makeTarget({ label: '   ' }),
        onJumpBack: vi.fn(),
        onDismiss: vi.fn(),
        t,
      },
    });

    expect(screen.getByTestId('reader-jump-back-btn')).toHaveTextContent('Volver');
  });

  it('calls onDismiss when clicking the dismiss button', async () => {
    const onJumpBack = vi.fn();
    const onDismiss = vi.fn();

    render(ReaderJumpBackPill, {
      props: {
        target: makeTarget(),
        onJumpBack,
        onDismiss,
        t,
      },
    });

    const dismissBtn = screen.getByLabelText('Ocultar botón de regreso');
    await fireEvent.click(dismissBtn);

    expect(onDismiss).toHaveBeenCalledTimes(1);
    expect(onJumpBack).not.toHaveBeenCalled();
  });

  it('triggers onJumpBack on Alt+ArrowLeft when target is present', async () => {
    const onJumpBack = vi.fn();

    render(ReaderJumpBackPill, {
      props: {
        target: makeTarget(),
        onJumpBack,
        onDismiss: vi.fn(),
        t,
      },
    });

    await fireEvent.keyDown(window, { key: 'ArrowLeft', altKey: true });
    expect(onJumpBack).toHaveBeenCalledTimes(1);
  });

  it('ignores Alt+ArrowLeft when target is null, in an input, or when a modal is open', async () => {
    const onJumpBackNull = vi.fn();
    render(ReaderJumpBackPill, {
      props: {
        target: null,
        onJumpBack: onJumpBackNull,
        onDismiss: vi.fn(),
        t,
      },
    });
    await fireEvent.keyDown(window, { key: 'ArrowLeft', altKey: true });
    expect(onJumpBackNull).not.toHaveBeenCalled();

    const onJumpBack = vi.fn();
    render(ReaderJumpBackPill, {
      props: {
        target: makeTarget(),
        onJumpBack,
        onDismiss: vi.fn(),
        t,
      },
    });

    // Focused input should not trigger jump-back
    const input = document.createElement('input');
    document.body.appendChild(input);
    await fireEvent.keyDown(input, { key: 'ArrowLeft', altKey: true });
    expect(onJumpBack).not.toHaveBeenCalled();
    input.remove();

    // Open modal dialog should not trigger jump-back
    const modal = document.createElement('div');
    modal.setAttribute('role', 'dialog');
    modal.setAttribute('aria-modal', 'true');
    document.body.appendChild(modal);
    await fireEvent.keyDown(window, { key: 'ArrowLeft', altKey: true });
    expect(onJumpBack).not.toHaveBeenCalled();
    modal.remove();
  });

  it('adjusts bottom offset for fullscreen and chromeVisible', async () => {
    const { rerender } = render(ReaderJumpBackPill, {
      props: {
        target: makeTarget(),
        isFullscreen: true,
        chromeVisible: true,
        onJumpBack: vi.fn(),
        onDismiss: vi.fn(),
        t,
      },
    });

    expect(screen.getByTestId('reader-jump-back-pill').className).toContain('bottom-20');

    await rerender({
      target: makeTarget(),
      isFullscreen: true,
      chromeVisible: false,
      onJumpBack: vi.fn(),
      onDismiss: vi.fn(),
      t,
    });
    expect(screen.getByTestId('reader-jump-back-pill').className).toContain('bottom-5');
  });
});
