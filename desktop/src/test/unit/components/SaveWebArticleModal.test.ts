import { render, screen, waitFor } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import SaveWebArticleModal from '$lib/features/library/components/SaveWebArticleModal.svelte';
import { createRssFeedsStore } from '$lib/shared/services/rss/RssFeedsStore';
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

  it('switches to RSS Feeds tab, subscribes to a feed, and saves an entry with 1 click', async () => {
    const user = userEvent.setup();
    const memory = new Map<string, string>();
    const rssStore = createRssFeedsStore({
      getItem: (k) => memory.get(k) ?? null,
      setItem: (k, v) => {
        memory.set(k, v);
      },
      removeItem: (k) => {
        memory.delete(k);
      },
    });
    const onFetchFeed = vi.fn().mockResolvedValue({
      feedUrl: 'https://quietcraft.substack.com/feed',
      title: 'Quiet Craft Weekly',
      siteUrl: 'https://quietcraft.substack.com/',
      description: 'Essays on reading',
      entries: [
        {
          id: 'post-101',
          title: 'Why Offline Libraries Matter',
          url: 'https://quietcraft.substack.com/p/why-offline-libraries-matter',
          publishedAt: '2026-04-15T09:00:00Z',
          author: 'Elena Vance',
          summary: 'Personal archives outlive link rot.',
        },
      ],
    });
    const onSave = vi.fn().mockResolvedValue(sampleBook);
    const onImported = vi.fn();

    render(SaveWebArticleModal, {
      props: { open: true, onClose: vi.fn(), onSave, onImported, onFetchFeed, rssStore, t },
    });

    await user.click(screen.getByTestId('web-article-tab-rss'));
    expect(screen.getByTestId('rss-feeds-panel')).toBeInTheDocument();

    const feedInput = screen.getByLabelText('Blog or RSS / Atom feed URL');
    await user.type(feedInput, 'https://quietcraft.substack.com/feed');
    await user.click(screen.getByTestId('rss-add-feed-button'));

    expect(onFetchFeed).toHaveBeenCalledWith('https://quietcraft.substack.com/feed');
    expect(await screen.findByText('Why Offline Libraries Matter')).toBeInTheDocument();

    await user.click(screen.getByTestId('rss-save-entry-post-101'));
    expect(onSave).toHaveBeenCalledWith({
      url: 'https://quietcraft.substack.com/p/why-offline-libraries-matter',
      includeImages: true,
    });
    await waitFor(() => {
      expect(onImported).toHaveBeenCalledWith(sampleBook);
    });
  });
});
