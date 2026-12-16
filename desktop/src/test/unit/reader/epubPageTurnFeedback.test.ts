import { describe, expect, it, vi } from 'vitest';
import {
  createPageTurnFeedback,
  pageTurnMotion,
  PAGE_TURN_FADE_MS,
  PAGE_TURN_SLIDE_MS,
  resolvePageTurnAnimation,
  type PageTurnFeedbackDeps,
} from '$lib/features/reader/viewer-epub/epubPageTurnFeedback';
import type { ReaderPageTurnAnimation } from '$lib/shared/types';

describe('resolvePageTurnAnimation', () => {
  const options: ReaderPageTurnAnimation[] = ['none', 'slide', 'fade'];

  it.each(options)('plays %s in pages mode', (animation) => {
    expect(resolvePageTurnAnimation({ paginated: true, animation, reducedMotion: false })).toBe(
      animation,
    );
  });

  it.each(options)('never animates in scroll mode (%s saved)', (animation) => {
    expect(resolvePageTurnAnimation({ paginated: false, animation, reducedMotion: false })).toBe(
      'none',
    );
  });

  it.each(options)('reduced motion turns %s into none', (animation) => {
    expect(resolvePageTurnAnimation({ paginated: true, animation, reducedMotion: true })).toBe(
      'none',
    );
  });
});

describe('pageTurnMotion', () => {
  it('slides in from the side the reader is heading to, over ~250 ms', () => {
    const forward = pageTurnMotion('slide', 1);
    const back = pageTurnMotion('slide', -1);
    expect(forward?.options.duration).toBe(PAGE_TURN_SLIDE_MS);
    expect(forward?.keyframes[0]?.transform).toMatch(/^translateX\(\d/);
    expect(back?.keyframes[0]?.transform).toMatch(/^translateX\(-\d/);
    expect(forward?.keyframes.at(-1)?.transform).toBe('translateX(0)');
  });

  it('fades over ~180 ms', () => {
    const fade = pageTurnMotion('fade', 1);
    expect(fade?.options.duration).toBe(PAGE_TURN_FADE_MS);
    expect(fade?.keyframes.map((frame) => frame.opacity)).toEqual([0, 1]);
  });

  it('has no motion for none', () => {
    expect(pageTurnMotion('none', 1)).toBeNull();
  });
});

function setup(overrides: Partial<PageTurnFeedbackDeps> = {}): {
  feedback: ReturnType<typeof createPageTurnFeedback>;
  animate: ReturnType<typeof vi.fn>;
  playSound: ReturnType<typeof vi.fn>;
} {
  const animate = vi.fn();
  const playSound = vi.fn();
  const feedback = createPageTurnFeedback({
    isPaginated: () => true,
    getAnimation: () => 'slide',
    prefersReducedMotion: () => false,
    animate,
    isSoundOn: () => true,
    playSound,
    ...overrides,
  });
  return { feedback, animate, playSound };
}

describe('createPageTurnFeedback', () => {
  it('animates a turn inside the document right away', () => {
    const { feedback, animate } = setup();
    feedback.afterTurn(1, { document: 3, page: 2 }, { document: 3, page: 3 });
    expect(animate).toHaveBeenCalledTimes(1);
  });

  it('does nothing when the press did not move the reader (last page of the book)', () => {
    const { feedback, animate } = setup();
    feedback.afterTurn(1, { document: 9, page: 4 }, { document: 9, page: 4 });
    expect(animate).not.toHaveBeenCalled();
  });

  it('waits for the next document to render before animating a boundary turn', () => {
    const { feedback, animate } = setup();
    feedback.afterTurn(1, { document: 3, page: 7 }, { document: 4, page: 7 });
    expect(animate).not.toHaveBeenCalled();
    feedback.onDocumentRendered(4);
    expect(animate).toHaveBeenCalledTimes(1);
  });

  it('a render the reader did not turn into (restore, search jump) does not animate', () => {
    const { feedback, animate } = setup();
    feedback.onDocumentRendered(5);
    feedback.afterTurn(1, { document: 3, page: 7 }, { document: 4, page: 1 });
    feedback.onDocumentRendered(8);
    feedback.onDocumentRendered(4);
    expect(animate).not.toHaveBeenCalled();
  });

  it('stays still in scroll mode and with reduced motion', () => {
    const scroll = setup({ isPaginated: () => false });
    scroll.feedback.afterTurn(1, { document: 1, page: 1 }, { document: 2, page: 1 });
    scroll.feedback.onDocumentRendered(2);
    const reduced = setup({ prefersReducedMotion: () => true });
    reduced.feedback.afterTurn(1, { document: 1, page: 1 }, { document: 1, page: 2 });
    expect(scroll.animate).not.toHaveBeenCalled();
    expect(reduced.animate).not.toHaveBeenCalled();
  });
});

describe('page-turn sound trigger', () => {
  it('plays on a real turn, inside a document or across one', () => {
    const { feedback, playSound } = setup();
    feedback.afterTurn(1, { document: 3, page: 2 }, { document: 3, page: 3 });
    feedback.afterTurn(1, { document: 3, page: 3 }, { document: 4, page: 1 });
    expect(playSound).toHaveBeenCalledTimes(2);
  });

  it('stays silent when the press did not move the reader', () => {
    const { feedback, playSound } = setup();
    feedback.afterTurn(-1, { document: 0, page: 1 }, { document: 0, page: 1 });
    expect(playSound).not.toHaveBeenCalled();
  });

  it('stays silent on a chapter load, restore or search jump', () => {
    const { feedback, playSound } = setup();
    feedback.onDocumentRendered(6);
    expect(playSound).not.toHaveBeenCalled();
  });

  it('stays silent when off or in scroll mode', () => {
    const off = setup({ isSoundOn: () => false });
    off.feedback.afterTurn(1, { document: 1, page: 1 }, { document: 1, page: 2 });
    const scroll = setup({ isPaginated: () => false });
    scroll.feedback.afterTurn(1, { document: 1, page: 1 }, { document: 2, page: 1 });
    expect(off.playSound).not.toHaveBeenCalled();
    expect(scroll.playSound).not.toHaveBeenCalled();
  });

  it('plays even when reduced motion turns the animation off', () => {
    const { feedback, playSound, animate } = setup({ prefersReducedMotion: () => true });
    feedback.afterTurn(1, { document: 1, page: 1 }, { document: 1, page: 2 });
    expect(playSound).toHaveBeenCalledTimes(1);
    expect(animate).not.toHaveBeenCalled();
  });
});
