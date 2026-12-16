import { describe, expect, it } from 'vitest';
import {
  findFragmentElement,
  resolveFootnoteNote,
} from '$lib/features/reader/viewer-epub/epubViewerHelpers';

function docOf(body: string): Document {
  return new DOMParser().parseFromString(
    `<!DOCTYPE html><html><head></head><body>${body}</body></html>`,
    'text/html',
  );
}

describe('resolveFootnoteNote (U5)', () => {
  it('returns null for non-fragment, empty, or missing targets', () => {
    const doc = docOf('<p id="n1">Note one</p>');
    expect(resolveFootnoteNote(null, doc)).toBeNull();
    expect(resolveFootnoteNote('', doc)).toBeNull();
    expect(resolveFootnoteNote('#', doc)).toBeNull();
    expect(resolveFootnoteNote('chapter2.xhtml#n1', doc)).toBeNull();
    expect(resolveFootnoteNote('#missing', doc)).toBeNull();
  });

  it('resolves by id and collapses whitespace', () => {
    const doc = docOf('<li id="fn3">  Hello\n   world  </li>');
    expect(resolveFootnoteNote('#fn3', doc)).toEqual({ id: 'fn3', text: 'Hello world' });
  });

  it('returns null for targets without text', () => {
    const doc = docOf('<span id="empty">   </span>');
    expect(resolveFootnoteNote('#empty', doc)).toBeNull();
  });

  it('extracts Calibre-style empty anchor inside a paragraph', () => {
    const doc = docOf(
      '<p class="calibre_12"><a id="filepos1507590"></a>[1] Philip Larkin, «This Be The Verse».</p>',
    );
    expect(resolveFootnoteNote('#filepos1507590', doc)).toEqual({
      id: 'filepos1507590',
      text: '[1] Philip Larkin, «This Be The Verse».',
    });
  });

  it('extracts text from immediate sibling when empty anchor precedes note block', () => {
    const doc = docOf(
      '<div><a id="filepos99"></a><p>[2] Sibling note text.</p><p>[3] Next note.</p></div>',
    );
    expect(resolveFootnoteNote('#filepos99', doc)).toEqual({
      id: 'filepos99',
      text: '[2] Sibling note text.',
    });
  });

  it('extracts text from enclosing div or li for empty anchor', () => {
    const divDoc = docOf('<div class="note"><a id="d1"></a>Div footnote body.</div>');
    expect(resolveFootnoteNote('#d1', divDoc)).toEqual({
      id: 'd1',
      text: 'Div footnote body.',
    });

    const liDoc = docOf('<ol><li><a name="ep2"></a>EPUB2 named anchor note.</li></ol>');
    expect(resolveFootnoteNote('#ep2', liDoc)).toEqual({
      id: 'ep2',
      text: 'EPUB2 named anchor note.',
    });
  });

  it('findFragmentElement locates by id or name without throwing on special chars', () => {
    const doc = docOf('<a name="note:1"></a><p id="sec.2">Section 2</p>');
    expect(findFragmentElement('note:1', doc)?.tagName).toBe('A');
    expect(findFragmentElement('sec.2', doc)?.tagName).toBe('P');
    expect(findFragmentElement('missing', doc)).toBeNull();
  });

  it('caps long notes at 600 chars', () => {
    const doc = docOf(`<p id="long">${'x'.repeat(900)}</p>`);
    const note = resolveFootnoteNote('#long', doc);
    expect(note?.text.length).toBe(600);
  });

  it('extracts text via textContent from hidden EPUB 3 <aside epub:type="footnote"> elements', () => {
    const doc = docOf(
      '<p>Body text<a href="#fn1" epub:type="noteref" role="doc-noteref">1</a>.</p>' +
        '<aside epub:type="footnote" role="doc-footnote" id="fn1" style="display: none">' +
        '<p>1. Hidden EPUB 3 footnote body.</p>' +
        '</aside>',
    );
    expect(resolveFootnoteNote('#fn1', doc)).toEqual({
      id: 'fn1',
      text: '1. Hidden EPUB 3 footnote body.',
    });
  });

  it('extracts text from hidden EPUB 3 rearnote <aside> with multiple paragraphs', () => {
    const doc = docOf(
      '<aside epub:type="rearnote" role="doc-rearnote" id="rn1" style="display: none">' +
        '<p>First line.</p><p>Second line.</p>' +
        '</aside>',
    );
    expect(resolveFootnoteNote('#rn1', doc)).toEqual({
      id: 'rn1',
      text: 'First line.Second line.',
    });
  });
});
