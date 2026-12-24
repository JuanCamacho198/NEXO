import { describe, expect, it } from 'vitest';
import {
  computeLinkedEpubChapterIndex,
  epubChapterHtmlToText,
  rankEpubCandidates,
  titleSimilarityScore,
} from '$lib/features/audiobook/audiobookEpubLinks';

describe('audiobook EPUB link helpers', () => {
  it('ranks EPUB library books by title similarity and excludes non-EPUB books', () => {
    const books = [
      { id: 'pdf-1', title: 'Pride and Prejudice', format: 'pdf' },
      { id: 'epub-other', title: 'Moby Dick', format: 'epub', author: 'Herman Melville' },
      {
        id: 'epub-match',
        title: 'Pride and Prejudice: Annotated Edition',
        format: 'epub',
        author: 'Jane Austen',
      },
      { id: 'epub-same-id', title: 'Pride and Prejudice', format: 'epub' },
    ];
    const ranked = rankEpubCandidates(books, 'Pride and Prejudice', 'epub-same-id');
    expect(ranked.map((book) => book.id)).toEqual(['epub-match', 'epub-other']);
    expect(ranked[0]?.author).toBe('Jane Austen');
    expect(titleSimilarityScore('Pride and Prejudice', 'Pride and Prejudice')).toBeGreaterThan(
      titleSimilarityScore('Pride and Prejudice', 'Moby Dick'),
    );
  });

  it('matches chapter index when cues exist and falls back to proportional progress without cues', () => {
    const base = {
      audioTrackIndex: 0,
      audioTrackCount: 4,
      positionMs: 0,
      durationMs: 60_000,
      totalElapsedMs: 0,
      totalDurationMs: 240_000,
      epubChapterCount: 8,
    };
    expect(computeLinkedEpubChapterIndex({ ...base, hasCues: true })).toBe(0);
    expect(computeLinkedEpubChapterIndex({ ...base, audioTrackIndex: 2, hasCues: true })).toBe(2);
    expect(
      computeLinkedEpubChapterIndex({
        ...base,
        totalElapsedMs: 120_000,
        hasCues: false,
      }),
    ).toBe(4);
    expect(
      computeLinkedEpubChapterIndex({
        ...base,
        totalElapsedMs: 999_999,
        hasCues: false,
      }),
    ).toBe(7);
  });

  it('extracts clean chapter text from XHTML', () => {
    const text = epubChapterHtmlToText(
      `<html><head><title>Hidden</title><style>p{}</style></head><body><h1>Chapter One</h1><p>Hello&nbsp;world &amp; friends.</p><script>alert(1)</script></body></html>`,
    );
    expect(text).toContain('Chapter One');
    expect(text).toContain('Hello world & friends.');
    expect(text).not.toContain('alert');
    expect(text).not.toContain('Hidden');
  });
});
