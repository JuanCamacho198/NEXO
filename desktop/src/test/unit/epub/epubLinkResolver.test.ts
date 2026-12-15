import { describe, expect, it } from 'vitest';
import {
  findSpineIndexForHref,
  isFootnoteReference,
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

describe('isFootnoteReference', () => {
  function firstAnchor(html: string): Element {
    const doc = new DOMParser().parseFromString(`<html><body>${html}</body></html>`, 'text/html');
    return doc.querySelector('a')!;
  }

  it('detects EPUB 3 epub:type="noteref" in HTML5-parsed documents', () => {
    expect(isFootnoteReference(firstAnchor('<a href="#fn1" epub:type="noteref">1</a>'))).toBe(true);
    expect(
      isFootnoteReference(firstAnchor('<a href="#fn2" epub:type="bodymatter noteref">2</a>')),
    ).toBe(true);
  });

  it('detects DPUB-ARIA role="doc-noteref" references', () => {
    expect(isFootnoteReference(firstAnchor('<a href="#fn1" role="doc-noteref">1</a>'))).toBe(true);
    expect(isFootnoteReference(firstAnchor('<a href="#fn2" role="link doc-noteref">2</a>'))).toBe(
      true,
    );
  });

  it('detects XML-namespaced epub:type="noteref" in XHTML documents', () => {
    const xhtml = new DOMParser().parseFromString(
      '<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><a href="#fn1" epub:type="noteref">1</a></body></html>',
      'application/xhtml+xml',
    );
    expect(isFootnoteReference(xhtml.querySelector('a'))).toBe(true);
  });

  it('returns false for regular links, non-noteref roles, and nullish elements', () => {
    expect(isFootnoteReference(firstAnchor('<a href="#ch2">Chapter 2</a>'))).toBe(false);
    expect(isFootnoteReference(firstAnchor('<a href="#g1" epub:type="glossref">term</a>'))).toBe(
      false,
    );
    expect(isFootnoteReference(firstAnchor('<a href="#ref1" role="doc-backlink">back</a>'))).toBe(
      false,
    );
    expect(isFootnoteReference(null)).toBe(false);
    expect(isFootnoteReference(undefined)).toBe(false);
  });
});
