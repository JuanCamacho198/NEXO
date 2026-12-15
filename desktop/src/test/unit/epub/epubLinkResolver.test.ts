import { describe, expect, it } from 'vitest';
import {
  findSpineIndexForHref,
  resolveEpubLink,
  resolveRelativeEpubPath,
} from '$lib/features/reader/viewer-epub/epubLinkResolver';

describe('resolveRelativeEpubPath', () => {
  it('resolves sibling and parent-relative EPUB paths', () => {
    expect(resolveRelativeEpubPath('index_split_010.html', 'index_split_056.html')).toBe(
      'index_split_056.html',
    );
    expect(resolveRelativeEpubPath('OEBPS/Text/ch1.xhtml', '../Notes/notes.xhtml')).toBe(
      'OEBPS/Notes/notes.xhtml',
    );
    expect(resolveRelativeEpubPath('OEBPS/Text/ch1.xhtml', './ch2.xhtml#sec1')).toBe(
      'OEBPS/Text/ch2.xhtml',
    );
  });
});

describe('findSpineIndexForHref', () => {
  const spine = [
    'OEBPS/Text/cover.xhtml',
    'OEBPS/Text/ch1.xhtml',
    'OEBPS/Text/ch2.xhtml',
    'OEBPS/Notes/endnotes.xhtml',
  ];

  it('matches exact, suffix, and basename paths', () => {
    expect(findSpineIndexForHref('OEBPS/Text/ch2.xhtml', spine)).toBe(2);
    expect(findSpineIndexForHref('Text/ch2.xhtml', spine)).toBe(2);
    expect(findSpineIndexForHref('endnotes.xhtml', spine)).toBe(3);
    expect(findSpineIndexForHref('missing.xhtml', spine)).toBe(-1);
  });
});

describe('resolveEpubLink', () => {
  const calibreSpine = ['index_split_000.html', 'index_split_010.html', 'index_split_056.html'];

  it('classifies same-chapter #fragment links', () => {
    expect(resolveEpubLink('#fn1', 'index_split_010.html', calibreSpine, 1)).toEqual({
      kind: 'same-chapter',
      href: '#fn1',
      fragment: 'fn1',
    });
  });

  it('classifies self-chapter file#fragment links as same-chapter', () => {
    expect(
      resolveEpubLink('index_split_010.html#fn2', 'index_split_010.html', calibreSpine, 1),
    ).toEqual({
      kind: 'same-chapter',
      href: 'index_split_010.html#fn2',
      fragment: 'fn2',
    });
  });

  it('resolves Calibre cross-chapter footnote links like index_split_056.html#filepos1507590', () => {
    expect(
      resolveEpubLink(
        'index_split_056.html#filepos1507590',
        'index_split_010.html',
        calibreSpine,
        1,
      ),
    ).toEqual({
      kind: 'cross-chapter',
      href: 'index_split_056.html#filepos1507590',
      targetPath: 'index_split_056.html',
      targetSpineIndex: 2,
      fragment: 'filepos1507590',
    });
  });

  it('resolves relative cross-chapter links like ../Text/notes.xhtml#n1', () => {
    const nestedSpine = ['OEBPS/Text/ch1.xhtml', 'OEBPS/Text/notes.xhtml'];
    expect(
      resolveEpubLink('../Text/notes.xhtml#n1', 'OEBPS/Text/ch1.xhtml', nestedSpine, 0),
    ).toEqual({
      kind: 'cross-chapter',
      href: '../Text/notes.xhtml#n1',
      targetPath: 'OEBPS/Text/notes.xhtml',
      targetSpineIndex: 1,
      fragment: 'n1',
    });
  });

  it('resolves plain cross-chapter links without fragment', () => {
    expect(
      resolveEpubLink('index_split_056.html', 'index_split_010.html', calibreSpine, 1),
    ).toEqual({
      kind: 'cross-chapter',
      href: 'index_split_056.html',
      targetPath: 'index_split_056.html',
      targetSpineIndex: 2,
      fragment: null,
    });
  });

  it('classifies external links (https, http, mailto)', () => {
    expect(
      resolveEpubLink('https://example.com/ref', 'index_split_010.html', calibreSpine, 1),
    ).toEqual({
      kind: 'external',
      href: 'https://example.com/ref',
      url: 'https://example.com/ref',
    });
    expect(
      resolveEpubLink('mailto:reader@example.com', 'index_split_010.html', calibreSpine, 1),
    ).toEqual({
      kind: 'external',
      href: 'mailto:reader@example.com',
      url: 'mailto:reader@example.com',
    });
  });

  it('returns unresolved for empty, unsafe schemes, or unknown files', () => {
    expect(resolveEpubLink('', 'index_split_010.html', calibreSpine, 1).kind).toBe('unresolved');
    expect(resolveEpubLink('#', 'index_split_010.html', calibreSpine, 1).kind).toBe('unresolved');
    expect(
      resolveEpubLink('javascript:alert(1)', 'index_split_010.html', calibreSpine, 1).kind,
    ).toBe('unresolved');
    expect(
      resolveEpubLink('nonexistent.xhtml#x', 'index_split_010.html', calibreSpine, 1).kind,
    ).toBe('unresolved');
  });
});
