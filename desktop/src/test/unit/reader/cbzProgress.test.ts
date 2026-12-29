import { describe, expect, it } from 'vitest';
import {
  cbzBookmarkLocation,
  cbzPageOfBookmark,
  fixedPageOfBookmark,
} from '$lib/shared/sync/bookmarkLocation';
import {
  cbzLocalProgress,
  cbzOpenPage,
  cbzPageOfProgress,
  cbzProgressOf,
} from '$lib/shared/sync/fixedPageProgress';
import {
  decodeBookmarkPlace,
  encodeBookmarkPlace,
} from '$lib/features/reader/viewer-shared/readingPosition';

describe('CBZ bookmark & progress locators (cbzpage:<index>)', () => {
  it('encodes 1-based pages as 0-based cbzpage:<index> and decodes back', () => {
    expect(cbzBookmarkLocation(1)).toBe('cbzpage:0');
    expect(cbzBookmarkLocation(12)).toBe('cbzpage:11');
    expect(cbzBookmarkLocation(0)).toBe('cbzpage:0');
    expect(cbzBookmarkLocation(-5)).toBe('cbzpage:0');

    expect(cbzPageOfBookmark('cbzpage:0')).toBe(1);
    expect(cbzPageOfBookmark('cbzpage:11')).toBe(12);
    expect(cbzPageOfBookmark('page:7')).toBe(7);
    expect(cbzPageOfBookmark('pdfpage:3')).toBeNull();
    expect(cbzPageOfBookmark('epubcfi(/6/4!)')).toBeNull();

    expect(fixedPageOfBookmark('cbzpage:4')).toBe(5);
    expect(fixedPageOfBookmark('pdfpage:4')).toBe(5);
  });

  it('builds cbz progress payload compatible with reading_progress sync', () => {
    const progress = cbzProgressOf(12, 184, 'vol1.cbz');
    expect(progress).not.toBeNull();
    expect(progress?.cfiLocation).toBe('cbzpage:11');
    expect(progress?.percentage).toBeCloseTo((12 / 184) * 100, 5);
    expect(JSON.parse(progress!.locatorJson)).toEqual({
      href: 'vol1.cbz',
      type: 'application/vnd.comicbook+zip',
      locations: {
        position: 12,
        totalProgression: 11 / 184,
      },
    });
    expect(cbzProgressOf(1, 0, 'empty.cbz')).toBeNull();
  });

  it('resolves LWW open page between local and remote cbzpage progress', () => {
    expect(cbzPageOfProgress('cbzpage:9')).toBe(10);
    expect(cbzPageOfProgress('pdfpage:9')).toBeNull();

    const local = cbzLocalProgress(null, {
      currentPage: 5,
      updatedAt: '2026-06-01T10:00:00Z',
    });
    expect(local).toEqual({
      cfiLocation: 'cbzpage:4',
      updatedAt: '2026-06-01T10:00:00Z',
    });

    const newerRemote = { cfiLocation: 'cbzpage:19', updatedAt: '2026-06-01T12:00:00Z' };
    expect(cbzOpenPage(local, newerRemote)).toEqual({ page: 20, from: 'remote' });

    const olderRemote = { cfiLocation: 'cbzpage:1', updatedAt: '2026-06-01T08:00:00Z' };
    expect(cbzOpenPage(local, olderRemote)).toEqual({ page: 5, from: 'local' });

    const equalTimeRemote = { cfiLocation: 'cbzpage:25', updatedAt: '2026-06-01T10:00:00Z' };
    expect(cbzOpenPage(local, equalTimeRemote)).toEqual({ page: 5, from: 'local' });
  });

  it('round-trips CBZ bookmarks through readingPosition codec', () => {
    const encoded = encodeBookmarkPlace({ format: 'cbz', page: 18 });
    expect(encoded).toEqual({ pageNumber: 18, cfiLocation: 'cbzpage:17' });
    expect(decodeBookmarkPlace('cbz', encoded)).toEqual({ format: 'cbz', page: 18 });
  });
});
