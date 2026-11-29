// Tests for outline resolution, against an injected `doc` instead of a document.
//
// Three things the reader depends on: a page number that is 1-based, a depth that
// is the entry's own nesting level, and a row that fails to resolve being dropped
// ALONE — a parent with a dead destination must not take its children with it.

import { describe, expect, it } from 'vitest';

import { collectOutline, outlinePageOf, resolveOutline } from '../../app/src/main/assets/pdfjs/outline.mjs';

// Just enough of a PDFDocumentProxy: named destinations and page references are
// looked up in tables, so "missing" means "the file cannot resolve this".
const fakeDoc = ({ outline = null, destinations = {}, pageIndices = {} } = {}) => ({
  calls: [],
  async getOutline() {
    this.calls.push('getOutline');
    if (outline instanceof Error) throw outline;
    return outline;
  },
  async getDestination(name) {
    this.calls.push(`getDestination:${name}`);
    if (!(name in destinations)) throw new Error(`no destination named ${name}`);
    return destinations[name];
  },
  async getPageIndex(ref) {
    this.calls.push(`getPageIndex:${JSON.stringify(ref)}`);
    const key = JSON.stringify(ref);
    if (!(key in pageIndices)) throw new Error(`no page for ${key}`);
    return pageIndices[key];
  },
});

const REF = { num: 12, gen: 0 };

describe('outlinePageOf', () => {
  it('turns a 0-based page index into a 1-based page', async () => {
    expect(await outlinePageOf(fakeDoc(), [0, { name: 'XYZ' }, 0, 0, 0])).toBe(1);
    expect(await outlinePageOf(fakeDoc(), [41, { name: 'XYZ' }, 0, 0, 0])).toBe(42);
  });

  it('resolves a page reference through getPageIndex', async () => {
    const doc = fakeDoc({ pageIndices: { [JSON.stringify(REF)]: 9 } });

    expect(await outlinePageOf(doc, [REF, { name: 'XYZ' }, 0, 0, 0])).toBe(10);
  });

  it('resolves a named destination through getDestination', async () => {
    const doc = fakeDoc({ destinations: { chapterTwo: [5, { name: 'Fit' }] } });

    expect(await outlinePageOf(doc, 'chapterTwo')).toBe(6);
  });

  it('returns null for a destination the file does not define', async () => {
    expect(await outlinePageOf(fakeDoc(), 'nowhere')).toBeNull();
  });

  it('returns null for a page reference that will not resolve', async () => {
    expect(await outlinePageOf(fakeDoc(), [REF, { name: 'XYZ' }, 0, 0, 0])).toBeNull();
  });

  it('returns null for a URL destination and for an empty array', async () => {
    // An entry pointing at a URL instead of a page: the first element is not a page.
    expect(await outlinePageOf(fakeDoc(), ['https://example.com', { name: 'Fit' }])).toBeNull();
    expect(await outlinePageOf(fakeDoc(), [])).toBeNull();
    expect(await outlinePageOf(fakeDoc(), null)).toBeNull();
  });

  it('returns null for a negative page index', async () => {
    expect(await outlinePageOf(fakeDoc(), [-1, { name: 'XYZ' }, 0, 0, 0])).toBeNull();
  });
});

describe('resolveOutline', () => {
  it('flattens nested items depth-first, keeping depth and order', async () => {
    const doc = fakeDoc({
      outline: [
        { title: 'Front matter', dest: [0, { name: 'Fit' }], items: [] },
        {
          title: 'Book I',
          dest: [9, { name: 'Fit' }],
          items: [
            { title: 'Invocation', dest: [9, { name: 'Fit' }], items: [] },
            {
              title: 'The gods',
              dest: [21, { name: 'Fit' }],
              items: [{ title: 'Athena', dest: [23, { name: 'Fit' }], items: [] }],
            },
          ],
        },
        { title: 'Book II', dest: [39, { name: 'Fit' }], items: [] },
      ],
    });

    expect(await resolveOutline(doc)).toEqual([
      { title: 'Front matter', depth: 0, page: 1 },
      { title: 'Book I', depth: 0, page: 10 },
      { title: 'Invocation', depth: 1, page: 10 },
      { title: 'The gods', depth: 1, page: 22 },
      { title: 'Athena', depth: 2, page: 24 },
      { title: 'Book II', depth: 0, page: 40 },
    ]);
  });

  it('drops an unresolvable row, not the tree under it', async () => {
    const doc = fakeDoc({
      outline: [
        {
          title: 'Broken parent',
          dest: [REF, { name: 'XYZ' }, 0, 0, 0], // no entry in pageIndices
          items: [{ title: 'Reachable child', dest: [3, { name: 'Fit' }], items: [] }],
        },
      ],
    });

    // The child keeps the depth it had under its parent, one level in.
    expect(await resolveOutline(doc)).toEqual([{ title: 'Reachable child', depth: 1, page: 4 }]);
  });

  it('drops a row with a dead named destination without touching its siblings', async () => {
    const doc = fakeDoc({
      outline: [
        { title: 'Dead', dest: 'missing-name', items: [] },
        { title: 'Alive', dest: [1, { name: 'Fit' }], items: [] },
      ],
    });

    expect(await resolveOutline(doc)).toEqual([{ title: 'Alive', depth: 0, page: 2 }]);
  });

  it('yields an empty list for a document with no outline', async () => {
    expect(await resolveOutline(fakeDoc())).toEqual([]);
    expect(await resolveOutline(fakeDoc({ outline: [] }))).toEqual([]);
  });

  it('yields an empty list when the outline itself throws', async () => {
    expect(await resolveOutline(fakeDoc({ outline: new Error('broken catalog') }))).toEqual([]);
  });

  it('yields an empty list for a missing document', async () => {
    expect(await resolveOutline(null)).toEqual([]);
  });

  it('keeps an entry with no title as an empty title', async () => {
    const doc = fakeDoc({ outline: [{ title: undefined, dest: [0, { name: 'Fit' }] }] });

    expect(await resolveOutline(doc)).toEqual([{ title: '', depth: 0, page: 1 }]);
  });
});

describe('collectOutline', () => {
  it('appends to the caller list and reports the depth it was given', async () => {
    const out = [{ title: 'Already there', depth: 0, page: 1 }];
    const doc = fakeDoc();

    await collectOutline(doc, [{ title: 'Child', dest: [4, { name: 'Fit' }] }], 2, out);

    expect(out).toEqual([
      { title: 'Already there', depth: 0, page: 1 },
      { title: 'Child', depth: 2, page: 5 },
    ]);
  });

  it('walks children of an entry that has no resolvable page', async () => {
    const doc = fakeDoc();
    const out = [];

    await collectOutline(doc, [{ title: 'Parent', dest: null, items: [{ title: 'Child', dest: [0, { name: 'Fit' }] }] }], 0, out);

    expect(out).toEqual([{ title: 'Child', depth: 1, page: 1 }]);
  });
});
