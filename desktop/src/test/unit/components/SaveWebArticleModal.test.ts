import { render, screen, waitFor } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import SaveWebArticleModal from '$lib/features/library/components/SaveWebArticleModal.svelte';
import { messagesEn } from '$lib/shared/i18n/messages.en';
import type { MessageKey } from '$lib/shared/i18n';
import type { BookDto } from '$lib/shared/types';

const t = (key: MessageKey, params?: Record<string, string | number>): string => {
  const template: string = messagesEn[key] ?? key;
  if (!params) return template;
  return template.replace(/\{\{\s*([\w.-]+)\s*\}\}/g, (_match, token) =>
    String(params[token] ?? ''),
  );
};

const sampleBook: BookDto = {
  id: 'web-123',
  title: 'The Craft of Quiet Reading',
  author: 'Elena Vance',
  filePath: '/app-data/data/books/the-craft.epub',
  format: 'epub',
  syncStatus: 'local',
  currentPage: 0,
  totalPages: 0,
  createdAt: '2026-04-15T08:00:00Z',
  updatedAt: '2026-04-15T08:00:00Z',
};

describe('SaveWebArticleModal', () => {
  it('blocks private/non-HTTPS URLs client-side without calling onSave', async () => {
    const user = userEvent.setup();
    const onSave = vi.fn().mockResolvedValue(sampleBook);
    const onClose = vi.fn();

    render(SaveWebArticleModal, {
      props: { open: true, onClose, onSave, t },
    });

    const input = screen.getByLabelText('Article URL');
    await user.type(input, 'http://example.com/post');
    await user.click(screen.getByRole('button', { name: 'Save article' }));

    expect(screen.getByRole('alert')).toHaveTextContent(
      'Only HTTPS links are allowed for security.',
    );
    expect(onSave).not.toHaveBeenCalled();

    await user.clear(input);
    await user.type(input, 'https://127.0.0.1/secret');
    await user.click(screen.getByRole('button', { name: 'Save article' }));

    expect(screen.getByRole('alert')).toHaveTextContent(
      'Local and private network addresses cannot be accessed.',
    );
    expect(onSave).not.toHaveBeenCalled();
  });

  it('submits valid URL with includeImages toggle, shows loading state, and invokes onImported', async () => {
    const user = userEvent.setup();
    let resolveSave!: (book: BookDto) => void;
    const onSave = vi.fn(
      () =>
        new Promise<BookDto>((resolve) => {
          resolveSave = resolve;
        }),
    );
    const onImported = vi.fn();
    const onClose = vi.fn();

    render(SaveWebArticleModal, {
      props: { open: true, onClose, onSave, onImported, t },
    });

    const input = screen.getByLabelText('Article URL');
    const toggle = screen.getByRole('checkbox', { name: /Include images for offline reading/i });
    expect(toggle).toBeChecked();

    await user.click(toggle);
    expect(toggle).not.toBeChecked();

    await user.type(input, 'https://example.com/articles/rust-epub');
    await user.click(screen.getByRole('button', { name: 'Save article' }));

    expect(onSave).toHaveBeenCalledWith({
      url: 'https://example.com/articles/rust-epub',
      includeImages: false,
    });
    expect(screen.getByRole('button', { name: 'Saving article…' })).toBeDisabled();

    resolveSave(sampleBook);
    await waitFor(() => {
      expect(onImported).toHaveBeenCalledWith(sampleBook);
    });
  });

  it('displays localized backend error messages for coded failures', async () => {
    const user = userEvent.setup();
    const backendError = Object.assign(new Error('HTTP 404'), {
      commandError: {
        code: 'ARTICLE_HTTP_404',
        message: 'Remote server returned HTTP 404',
        recoverable: false,
      },
    });
    const onSave = vi.fn().mockRejectedValue(backendError);

    render(SaveWebArticleModal, {
      props: { open: true, onClose: vi.fn(), onSave, t },
    });

    await user.type(screen.getByLabelText('Article URL'), 'https://example.com/missing');
    await user.click(screen.getByRole('button', { name: 'Save article' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'The website returned an error (HTTP 404).',
    );
  });
});
