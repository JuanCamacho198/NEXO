import { describe, expect, it } from 'vitest';
import {
  createEpubJumpHistory,
  type EpubJumpPoint,
} from '$lib/features/reader/viewer-epub/useEpubJumpHistory.svelte';

function makePoint(overrides: Partial<EpubJumpPoint> = {}): EpubJumpPoint {
  return {
    chapterIndex: 1,
    cfi: 'epubcfi(/6/2!/4/2/1:0)',
    page: 2,
    scrollTop: 120,
    label: 'Capítulo 1',
    reason: 'footnote',
    ...overrides,
  };
}

describe('useEpubJumpHistory', () => {
  it('starts empty with null current and false hasHistory', () => {
    const history = createEpubJumpHistory();
    expect(history.current).toBeNull();
    expect(history.hasHistory).toBe(false);
    expect(history.length).toBe(0);
    expect(history.pop()).toBeNull();
  });

  it('pushes and pops points in LIFO order and trims labels', () => {
    const history = createEpubJumpHistory();
    const first = makePoint({ chapterIndex: 1, cfi: 'epubcfi(/6/2!/4/2:0)', label: '  Prólogo  ' });
    const second = makePoint({
      chapterIndex: 4,
      cfi: 'epubcfi(/6/5!/4/8:12)',
      label: 'Capítulo 4',
      reason: 'toc',
    });

    history.push(first);
    expect(history.hasHistory).toBe(true);
    expect(history.length).toBe(1);
    expect(history.current).toEqual({ ...first, label: 'Prólogo' });

    history.push(second);
    expect(history.length).toBe(2);
    expect(history.current).toEqual(second);

    expect(history.pop()).toEqual(second);
    expect(history.current).toEqual({ ...first, label: 'Prólogo' });
    expect(history.length).toBe(1);

    expect(history.pop()).toEqual({ ...first, label: 'Prólogo' });
    expect(history.current).toBeNull();
    expect(history.hasHistory).toBe(false);
    expect(history.length).toBe(0);
    expect(history.pop()).toBeNull();
  });

  it('caps the stack at 10 entries by default, dropping the oldest entries', () => {
    const history = createEpubJumpHistory();
    for (let i = 0; i < 14; i += 1) {
      history.push(
        makePoint({
          chapterIndex: i,
          cfi: `epubcfi(/6/${i + 1}!/4/2:0)`,
          label: `Cap ${i}`,
        }),
      );
    }

    expect(history.length).toBe(10);
    expect(history.current?.chapterIndex).toBe(13);

    const popped: number[] = [];
    while (history.hasHistory) {
      const item = history.pop();
      if (item) popped.push(item.chapterIndex);
    }
    expect(popped).toEqual([13, 12, 11, 10, 9, 8, 7, 6, 5, 4]);
  });

  it('respects a custom maxEntries bound', () => {
    const history = createEpubJumpHistory(3);
    for (let i = 1; i <= 5; i += 1) {
      history.push(makePoint({ chapterIndex: i, cfi: `epubcfi(/6/${i}!/4:0)` }));
    }
    expect(history.length).toBe(3);
    expect(history.pop()?.chapterIndex).toBe(5);
    expect(history.pop()?.chapterIndex).toBe(4);
    expect(history.pop()?.chapterIndex).toBe(3);
    expect(history.pop()).toBeNull();
  });

  it('deduplicates consecutive identical CFI positions', () => {
    const history = createEpubJumpHistory();
    const point = makePoint({ chapterIndex: 2, cfi: 'epubcfi(/6/3!/4/2:4)', scrollTop: 300 });
    history.push(point);
    history.push({ ...point, scrollTop: 302, reason: 'link' });

    expect(history.length).toBe(1);
    expect(history.current?.reason).toBe('footnote');
  });

  it('deduplicates consecutive identical positions without CFI within scroll epsilon', () => {
    const history = createEpubJumpHistory();
    history.push(makePoint({ chapterIndex: 2, cfi: null, page: 3, scrollTop: 200 }));
    history.push(makePoint({ chapterIndex: 2, cfi: null, page: 3, scrollTop: 202 }));
    expect(history.length).toBe(1);

    // Different scroll offset outside epsilon is kept
    history.push(makePoint({ chapterIndex: 2, cfi: null, page: 3, scrollTop: 260 }));
    expect(history.length).toBe(2);

    // Different page is kept
    history.push(makePoint({ chapterIndex: 2, cfi: null, page: 4, scrollTop: 260 }));
    expect(history.length).toBe(3);
  });

  it('allows pushing the same position again after an intervening jump', () => {
    const history = createEpubJumpHistory();
    const a = makePoint({ chapterIndex: 1, cfi: 'epubcfi(/6/2!/4:0)' });
    const b = makePoint({ chapterIndex: 5, cfi: 'epubcfi(/6/6!/4:0)' });

    history.push(a);
    history.push(b);
    history.push(a);

    expect(history.length).toBe(3);
    expect(history.pop()?.chapterIndex).toBe(1);
    expect(history.pop()?.chapterIndex).toBe(5);
    expect(history.pop()?.chapterIndex).toBe(1);
  });

  it('clears all entries on clear()', () => {
    const history = createEpubJumpHistory();
    history.push(makePoint({ chapterIndex: 1, cfi: 'epubcfi(/6/2!/4:0)' }));
    history.push(makePoint({ chapterIndex: 2, cfi: 'epubcfi(/6/3!/4:0)' }));

    history.clear();
    expect(history.current).toBeNull();
    expect(history.hasHistory).toBe(false);
    expect(history.length).toBe(0);
  });
});
