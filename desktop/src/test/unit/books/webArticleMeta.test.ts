import { describe, expect, it, vi } from 'vitest';
import {
  estimateReadMinutesFromText,
  estimateReadMinutesFromWordCount,
  formatEstimatedReadMinutes,
  getEstimatedReadMinutes,
  getWebArticleSourceDomain,
  getWebArticleSourceUrl,
  isWebArticleBook,
  openOriginalSourceUrl,
} from '$lib/shared/books/webArticleMeta';

describe('webArticleMeta', () => {
  it('estimates reading time at ~200 words/min with a 1-minute floor', () => {
    expect(estimateReadMinutesFromWordCount(0)).toBeNull();
    expect(estimateReadMinutesFromWordCount(-10)).toBeNull();
    expect(estimateReadMinutesFromWordCount(45)).toBe(1);
    expect(estimateReadMinutesFromWordCount(200)).toBe(1);
    expect(estimateReadMinutesFromWordCount(201)).toBe(2);
    expect(estimateReadMinutesFromWordCount(1000)).toBe(5);

    expect(estimateReadMinutesFromText('   ')).toBeNull();
    expect(estimateReadMinutesFromText('word '.repeat(450))).toBe(3);
    expect(formatEstimatedReadMinutes(6)).toBe('~6 min');
  });

  it('identifies web articles and decodes source URL, domain, and reading minutes', () => {
    const fromProvenance = {
      sourceAddonId: 'web-article:7',
      sourceItemId: 'https://www.example.com/essays/quiet-reading',
    };
    expect(isWebArticleBook(fromProvenance)).toBe(true);
    expect(getWebArticleSourceUrl(fromProvenance)).toBe(
      'https://www.example.com/essays/quiet-reading',
    );
    expect(getWebArticleSourceDomain(fromProvenance)).toBe('example.com');
    expect(getEstimatedReadMinutes(fromProvenance)).toBe(7);

    const fromDtoFields = {
      sourceUrl: 'https://blog.rust-lang.org/2026/post',
      estimatedReadMinutes: 4,
    };
    expect(isWebArticleBook(fromDtoFields)).toBe(true);
    expect(getWebArticleSourceDomain(fromDtoFields)).toBe('blog.rust-lang.org');
    expect(getEstimatedReadMinutes(fromDtoFields)).toBe(4);

    const regularAddonBook = {
      sourceAddonId: 'org.example.gutendex',
      sourceItemId: 'gutenberg:1342',
    };
    expect(isWebArticleBook(regularAddonBook)).toBe(false);
    expect(getWebArticleSourceUrl(regularAddonBook)).toBeNull();
    expect(getEstimatedReadMinutes(regularAddonBook)).toBeNull();
  });

  it('opens only validated public HTTPS original source URLs', async () => {
    const opener = vi.fn().mockResolvedValue(undefined);

    expect(await openOriginalSourceUrl('https://example.com/post', opener)).toBe(true);
    expect(opener).toHaveBeenCalledWith('https://example.com/post');

    opener.mockClear();
    expect(await openOriginalSourceUrl('http://example.com/post', opener)).toBe(false);
    expect(await openOriginalSourceUrl('javascript:alert(1)', opener)).toBe(false);
    expect(await openOriginalSourceUrl('https://127.0.0.1/admin', opener)).toBe(false);
    expect(await openOriginalSourceUrl('https://localhost/secret', opener)).toBe(false);
    expect(opener).not.toHaveBeenCalled();
  });
});
