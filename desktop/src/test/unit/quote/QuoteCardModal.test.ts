import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import QuoteCardModal from '$lib/features/reader/quote/QuoteCardModal.svelte';

const renderQuoteCard = vi.hoisted(() => vi.fn());
const copyQuoteImage = vi.hoisted(() => vi.fn());
const saveQuoteImage = vi.hoisted(() => vi.fn());
const loadCoverImage = vi.hoisted(() => vi.fn());
const pushToast = vi.hoisted(() => vi.fn());

vi.mock('$lib/features/reader/quote/quoteCardRenderer', () => ({ renderQuoteCard }));
vi.mock('$lib/features/reader/quote/quoteCardActions', () => ({
  copyQuoteImage,
  saveQuoteImage,
  loadCoverImage,
}));
vi.mock('$lib/shared/stores/ToastQueue.svelte', () => ({ pushToast }));

const t = (key: string): string => key;
const blob = new Blob(['png'], { type: 'image/png' });

function mount() {
  return render(QuoteCardModal, {
    props: {
      open: true,
      text: 'Una cita',
      title: 'Libro',
      author: 'Autora',
      coverPath: null,
      onClose: vi.fn(),
      t,
    },
  });
}

describe('QuoteCardModal', () => {
  beforeEach(() => {
    localStorage.clear();
    vi.clearAllMocks();
    renderQuoteCard.mockResolvedValue(blob);
    loadCoverImage.mockResolvedValue(null);
    copyQuoteImage.mockResolvedValue(undefined);
    saveQuoteImage.mockResolvedValue(true);
    URL.createObjectURL = vi.fn(() => 'blob:preview');
    URL.revokeObjectURL = vi.fn();
  });

  it('re-renders with the chosen paper and remembers it', async () => {
    mount();
    await waitFor(() => expect(renderQuoteCard).toHaveBeenCalled());
    expect(renderQuoteCard.mock.calls.at(-1)?.[0]).toMatchObject({
      paper: 'ivory',
      format: 'post',
    });

    await fireEvent.click(await screen.findByTestId('quote-paper-kraft'));
    await waitFor(() =>
      expect(renderQuoteCard.mock.calls.at(-1)?.[0]).toMatchObject({ paper: 'kraft' }),
    );
    expect(localStorage.getItem('nexo.quoteCard.prefs')).toContain('kraft');
  });

  it('switches format', async () => {
    mount();
    await fireEvent.click(await screen.findByTestId('quote-format-story'));
    await waitFor(() =>
      expect(renderQuoteCard.mock.calls.at(-1)?.[0]).toMatchObject({ format: 'story' }),
    );
  });

  it('copies and saves the rendered image through the services', async () => {
    mount();
    const copy = await screen.findByTestId('quote-copy');
    await waitFor(() => expect(copy).not.toBeDisabled());
    await fireEvent.click(copy);
    await waitFor(() => expect(copyQuoteImage).toHaveBeenCalledWith(blob));

    await waitFor(() => expect(screen.getByTestId('quote-save')).not.toBeDisabled());
    await fireEvent.click(screen.getByTestId('quote-save'));
    await waitFor(() => expect(saveQuoteImage).toHaveBeenCalledWith(blob, 'Libro'));
  });
});
