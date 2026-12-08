import { describe, expect, it, vi } from 'vitest';
import { LIBRARY_TOUR, TourRun, placeBubble, sampleBookFor } from '$lib/features/tours/tourSteps';

function metricsOf(record: ReturnType<typeof vi.fn>): string[] {
  return record.mock.calls.map(([e]) => `${e.name}:${e.tags.step}`);
}

describe('TourRun', () => {
  it('views each step, then completes on the last with that step', () => {
    const record = vi.fn();
    const run = new TourRun(LIBRARY_TOUR, record);
    run.showCurrent();
    expect(run.next()).toBeNull();
    run.showCurrent();
    expect(run.isLast).toBe(true);
    expect(run.next()).toBe('completed');
    expect(metricsOf(record)).toEqual([
      'tour_step_viewed:1',
      'tour_step_viewed:2',
      'tour_completed:2',
    ]);
    expect(record.mock.calls[0][0].tags).toEqual({
      tour: 'library_v1',
      step: '1',
      platform: 'desktop',
    });
  });

  it('skip reports the step it was on and ends the run once', () => {
    const record = vi.fn();
    const run = new TourRun(LIBRARY_TOUR, record);
    run.showCurrent();
    run.next();
    expect(run.skip()).toBe('skipped');
    expect(run.skip()).toBe('skipped');
    run.showCurrent();
    expect(metricsOf(record)).toEqual(['tour_step_viewed:1', 'tour_skipped:2']);
  });

  it('re-emits the view after a pause and the sample-book CTA completes on step 1', () => {
    const record = vi.fn();
    const run = new TourRun(LIBRARY_TOUR, record);
    run.showCurrent();
    run.showCurrent();
    expect(run.completeEarly()).toBe('completed');
    expect(metricsOf(record)).toEqual([
      'tour_step_viewed:1',
      'tour_step_viewed:1',
      'tour_completed:1',
    ]);
  });

  it('a throwing metrics sink never breaks the tour', () => {
    const run = new TourRun(LIBRARY_TOUR, () => {
      throw new Error('sink down');
    });
    expect(() => run.showCurrent()).not.toThrow();
    expect(run.skip()).toBe('skipped');
  });
});

describe('placeBubble', () => {
  const viewport = { width: 1000, height: 800 };
  const bubble = { width: 320, height: 160 };

  it('goes below the target when it fits, clamped horizontally', () => {
    expect(placeBubble({ top: 20, left: 900, width: 80, height: 40 }, bubble, viewport)).toEqual({
      top: 72,
      left: 668,
    });
  });

  it('goes above when there is no room below', () => {
    const pos = placeBubble({ top: 700, left: 100, width: 80, height: 40 }, bubble, viewport);
    expect(pos.top).toBe(700 - 12 - 160);
  });

  it('centers without a target', () => {
    expect(placeBubble(null, bubble, viewport)).toEqual({ top: 320, left: 340 });
  });
});

describe('sampleBookFor', () => {
  it('picks Alice for en and Bécquer for every other locale', () => {
    expect(sampleBookFor('en').downloadUrl).toBe(
      'https://www.gutenberg.org/ebooks/11.epub3.images',
    );
    expect(sampleBookFor('es').downloadUrl).toBe(
      'https://www.gutenberg.org/ebooks/53552.epub3.images',
    );
    expect(sampleBookFor('pt').id).toBe('gutendex:53552');
  });
});
