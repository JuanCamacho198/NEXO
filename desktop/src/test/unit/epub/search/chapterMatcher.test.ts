import { describe, expect, it } from 'vitest';
import {
  findChapterMatches,
  SNIPPET_CONTEXT,
} from '$lib/features/reader/viewer-epub/search/chapterMatcher';
import { foldQuery } from '$lib/features/reader/viewer-epub/search/searchText';

const parse = (body: string): Document =>
  new DOMParser().parseFromString(
    `<!DOCTYPE html><html><head><style>.cancion{}</style></head><body>${body}</body></html>`,
    'text/html',
  );

const find = (body: string, query: string): ReturnType<typeof findChapterMatches> =>
  findChapterMatches(parse(body), foldQuery(query));

describe('findChapterMatches', () => {
  it('finds accented text with an unaccented, lowercase query', () => {
    const hits = find('<p>Una CANCIÓN triste.</p>', 'cancion');
    expect(hits).toHaveLength(1);
    expect(hits[0]!.range.toString()).toBe('CANCIÓN');
    expect(hits[0]!.match).toBe('CANCIÓN');
  });

  it('returns every hit in one paragraph, in order, each with its own snippet', () => {
    const hits = find('<p>gato uno, gato dos, gato tres</p>', 'gato');
    expect(hits.map((h) => h.after)).toEqual([
      ' uno, gato dos, gato tres',
      ' dos, gato tres',
      ' tres',
    ]);
    expect(hits.map((h) => h.before)).toEqual(['', 'gato uno, ', 'gato uno, gato dos, ']);
  });

  it('matches across inline tags and maps the range to both text nodes', () => {
    const doc = parse('<p>la <em>can</em>ción del mar</p>');
    const [hit] = findChapterMatches(doc, foldQuery('canción del'));
    expect(hit).toBeDefined();
    expect(hit!.range.toString()).toBe('canción del');
    expect(hit!.range.startContainer.parentElement?.localName).toBe('em');
    expect(hit!.range.endContainer.parentElement?.localName).toBe('p');
    expect(hit!.match).toBe('canción del');
  });

  it('does not match across a paragraph break', () => {
    expect(find('<p>fin del</p><p>mundo</p>', 'del mundo')).toHaveLength(0);
  });

  it('reads <br> as a space', () => {
    expect(find('<p>fin del<br>mundo</p>', 'del mundo')).toHaveLength(1);
  });

  it('matches across source line breaks inside a paragraph', () => {
    expect(find('<p>fin del\n   mundo</p>', 'del mundo')).toHaveLength(1);
  });

  it('ignores style and script text', () => {
    expect(find('<script>var cancion = 1;</script><p>nada</p>', 'cancion')).toHaveLength(0);
  });

  it('cuts long context at a word boundary and marks the cut', () => {
    // 9-char words: the 40-char window starts and ends mid-word.
    const left = 'palabras '.repeat(12);
    const right = ' otrasotr'.repeat(12);
    const [hit] = find(`<p>${left}OBJETIVO${right}</p>`, 'objetivo');
    expect(hit!.before.startsWith('…')).toBe(true);
    expect(hit!.before.length).toBeLessThanOrEqual(SNIPPET_CONTEXT + 1);
    expect(new Set(hit!.before.slice(1).trim().split(' '))).toEqual(new Set(['palabras']));
    expect(hit!.after.endsWith('…')).toBe(true);
    expect(hit!.after.length).toBeLessThanOrEqual(SNIPPET_CONTEXT + 1);
    expect(new Set(hit!.after.slice(0, -1).trim().split(' '))).toEqual(new Set(['otrasotr']));
  });

  it('keeps short context whole, without ellipses', () => {
    const [hit] = find('<p>Hola mundo cruel</p>', 'mundo');
    expect(hit!.before).toBe('Hola ');
    expect(hit!.after).toBe(' cruel');
  });

  it('finds nothing for an empty query', () => {
    expect(find('<p>algo</p>', '   ')).toEqual([]);
  });
});
