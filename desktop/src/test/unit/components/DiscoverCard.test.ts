// @vitest-environment jsdom
import { render, screen } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import DiscoverCard from '$lib/features/discover/DiscoverCard.svelte';
import {
  BUILTIN_GUTENDEX,
  BUILTIN_INTERNET_ARCHIVE,
  BUILTIN_LIBRIVOX,
  type CatalogBook,
} from '$lib/shared/services/catalog';
import type { MessageKey } from '$lib/shared/i18n/messages.en';
import { messagesEs } from '$lib/shared/i18n/messages.es';

const tEs = (key: MessageKey, params?: Record<string, string | number>): string => {
  let text = messagesEs[key] ?? key;
  if (params) {
    for (const [k, v] of Object.entries(params)) {
      text = text.replace(`{{${k}}}`, String(v));
    }
  }
  return text;
};

describe('DiscoverCard — audiobook badge', () => {
  it('renders a discrete audiobook badge with headphones icon, duration, and chapter count', () => {
    const audiobook: CatalogBook = {
      id: 'librivox:10',
      provider: BUILTIN_LIBRIVOX,
      mediaType: 'audiobook',
      title: 'Don Quijote',
      authors: ['Miguel de Cervantes'],
      coverUrl: 'https://archive.org/services/img/quijote',
      languages: ['es'],
      subjects: [],
      downloadUrl: null,
      durationSeconds: 6 * 3600 + 20 * 60,
      chapterCount: 12,
      narrators: ['Ana Lectura'],
    };

    render(DiscoverCard, { props: { book: audiobook, onOpen: vi.fn(), t: tEs } });

    const badge = screen.getByTestId('discover-card-audiobook-badge');
    expect(badge).toHaveTextContent('6h 20m');
    expect(badge).toHaveTextContent('12 capítulos');
    expect(badge.querySelector('svg')).not.toBeNull();
    expect(screen.queryByTestId('discover-card-meta-badge')).toBeNull();
    expect(screen.getByTestId('discover-card-lang-badge')).toHaveTextContent('ES');
  });

  it('formats short audiobook durations and falls back to the format label when duration is absent', () => {
    const shortAudio: CatalogBook = {
      id: 'librivox:11',
      provider: BUILTIN_LIBRIVOX,
      mediaType: 'audiobook',
      title: 'Cuento breve',
      authors: ['Autor'],
      coverUrl: 'https://archive.org/services/img/cuento',
      languages: ['es'],
      subjects: [],
      downloadUrl: null,
      durationSeconds: 45 * 60,
    };

    const { unmount } = render(DiscoverCard, {
      props: { book: shortAudio, onOpen: vi.fn(), t: tEs },
    });
    expect(screen.getByTestId('discover-card-audiobook-badge')).toHaveTextContent('45m');
    unmount();

    const noMetaAudio: CatalogBook = { ...shortAudio, id: 'librivox:12', durationSeconds: 0 };
    render(DiscoverCard, { props: { book: noMetaAudio, onOpen: vi.fn(), t: tEs } });
    expect(screen.getByTestId('discover-card-audiobook-badge')).toHaveTextContent('Audiolibro');
  });

  it('does not render the audiobook badge on regular eBooks', () => {
    const ebook: CatalogBook = {
      id: 'gutendex:1342',
      provider: BUILTIN_GUTENDEX,
      mediaType: 'book',
      title: 'Pride and Prejudice',
      authors: ['Jane Austen'],
      coverUrl: 'https://www.gutenberg.org/cache/epub/1342/pg1342.cover.medium.jpg',
      languages: ['en'],
      subjects: ['Fiction'],
      downloadUrl: 'https://www.gutenberg.org/ebooks/1342.epub3.images',
      formats: { 'application/epub+zip': 'https://www.gutenberg.org/ebooks/1342.epub3.images' },
    };

    render(DiscoverCard, { props: { book: ebook, onOpen: vi.fn(), t: tEs } });

    expect(screen.queryByTestId('discover-card-audiobook-badge')).toBeNull();
    expect(screen.getByTestId('discover-card-meta-badge')).toHaveTextContent('EN · EPUB');
  });

  it('renders a compact single-line provider badge on covers (short "Archive" with full tooltip)', () => {
    const archiveAudio: CatalogBook = {
      id: 'archive:quijote',
      provider: BUILTIN_INTERNET_ARCHIVE,
      mediaType: 'audiobook',
      title: 'Don Quijote',
      authors: ['Cervantes'],
      coverUrl: 'https://archive.org/services/img/quijote',
      languages: ['es'],
      subjects: [],
      downloadUrl: null,
      durationSeconds: 7200,
    };

    render(DiscoverCard, { props: { book: archiveAudio, onOpen: vi.fn(), t: tEs } });

    const providerBadge = screen.getByTestId('discover-card-provider-badge');
    expect(providerBadge).toHaveTextContent('Archive');
    expect(providerBadge).toHaveAttribute('title', 'Internet Archive');
    expect(providerBadge.className).toContain('whitespace-nowrap');
    expect(providerBadge.className).toContain('truncate');
    expect(providerBadge.className).toContain('text-[10px]');
  });
});
