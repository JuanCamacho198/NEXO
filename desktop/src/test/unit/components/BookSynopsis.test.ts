import { fireEvent, render, screen } from '@testing-library/svelte';
import { describe, expect, it } from 'vitest';
import BookSynopsis from '$lib/shared/ui/books/BookSynopsis.svelte';
import type { MessageKey } from '$lib/shared/i18n/messages.en';

const t = (key: MessageKey) => key;

const STANDARD_EBOOKS =
  '<p class="se-long-description"><i>Moby-Dick</i> is the tale of Captain Ahab&#8217;s hunt.</p>' +
  '<p class="se-long-description">Ishmael narrates <b>everything</b> &amp;mdash; at length.</p>' +
  '<script>alert(1)</script>';

describe('BookSynopsis', () => {
  it('renders clean paragraphs with emphasis and no markup characters', () => {
    render(BookSynopsis, { props: { text: STANDARD_EBOOKS, t } });
    expect(screen.getByRole('heading', { name: 'synopsis.title' })).toBeInTheDocument();
    const body = document.getElementById('book-synopsis');
    const paragraphs = body?.querySelectorAll('p') ?? [];
    expect(paragraphs).toHaveLength(2);
    expect(body?.textContent).not.toContain('<');
    expect(body?.textContent).not.toContain('alert');
    expect(body?.querySelector('em')?.textContent).toBe('Moby-Dick');
    expect(body?.querySelector('strong')?.textContent).toBe('everything');
    expect(paragraphs[1].textContent).toBe('Ishmael narrates everything — at length.');
    expect(body?.querySelector('[class*="se-"]')).toBeNull();
  });

  it('hides the whole section when nothing is left after cleaning', () => {
    render(BookSynopsis, { props: { text: '<p class="x">&nbsp;</p><br>', t } });
    expect(screen.queryByText('synopsis.title')).not.toBeInTheDocument();
  });

  it('offers no toggle when the text fits', () => {
    render(BookSynopsis, { props: { text: 'Short.', t, measureOverflow: () => false } });
    expect(screen.queryByText('synopsis.readMore')).not.toBeInTheDocument();
  });

  it('collapses by default and toggles read more / read less', async () => {
    render(BookSynopsis, {
      props: { text: 'Long text. '.repeat(200), t, measureOverflow: () => true },
    });
    const body = document.getElementById('book-synopsis');
    const toggle = screen.getByRole('button', { name: 'synopsis.readMore' });
    expect(body).toHaveAttribute('data-state', 'collapsed');
    expect(body).toHaveClass('is-clamped', 'is-faded');
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(toggle).toHaveAttribute('aria-controls', 'book-synopsis');

    await fireEvent.click(toggle);
    expect(body).toHaveAttribute('data-state', 'expanded');
    expect(body).not.toHaveClass('is-clamped');
    expect(screen.getByRole('button', { name: 'synopsis.readLess' })).toHaveAttribute(
      'aria-expanded',
      'true',
    );

    await fireEvent.click(screen.getByRole('button', { name: 'synopsis.readLess' }));
    expect(body).toHaveAttribute('data-state', 'collapsed');
    expect(screen.getByRole('button', { name: 'synopsis.readMore' })).toBeInTheDocument();
  });
});
