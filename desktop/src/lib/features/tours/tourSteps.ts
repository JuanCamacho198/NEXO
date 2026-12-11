import type { MessageKey } from '$lib/shared/i18n';
import type { MetricEvent, MetricName } from '$lib/shared/logger/metricTypes';
import type { CatalogBook } from '$lib/shared/services/catalog';
import { BUILTIN_GUTENDEX } from '$lib/shared/services/catalog/CatalogProvider';
import { gutenbergCoverUrl } from '$lib/shared/services/catalog/mappers';

export type TourId = 'library_v1' | 'reader_v1' | 'tip_first_highlight_v1';

export interface TourStep {
  /** Matches a `data-tour="<target>"` attribute in the DOM. */
  target: string;
  titleKey: MessageKey;
  bodyKey: MessageKey;
  /** Step 1 of `library_v1` offers the sample book next to "Next". */
  sampleBook?: boolean;
}

export interface TourDefinition {
  id: TourId;
  route: 'library' | 'reader';
  steps: readonly TourStep[];
}

export const LIBRARY_TOUR: TourDefinition = {
  id: 'library_v1',
  route: 'library',
  steps: [
    {
      target: 'library-import',
      titleKey: 'tour_library_v1_1_title',
      bodyKey: 'tour_library_v1_1_body',
      sampleBook: true,
    },
    {
      target: 'nav-discover',
      titleKey: 'tour_library_v1_2_title',
      bodyKey: 'tour_library_v1_2_body',
    },
  ],
};

export const READER_TOUR: TourDefinition = {
  id: 'reader_v1',
  route: 'reader',
  steps: [
    {
      target: 'reader-controls',
      titleKey: 'tour_reader_v1_1_title',
      bodyKey: 'tour_reader_v1_1_body',
    },
    {
      target: 'reader-text-settings',
      titleKey: 'tour_reader_v1_2_title',
      bodyKey: 'tour_reader_v1_2_body',
    },
    {
      target: 'reader-page',
      titleKey: 'tour_reader_v1_3_title',
      bodyKey: 'tour_reader_v1_3_body',
    },
    {
      target: 'reader-bookmark',
      titleKey: 'tour_reader_v1_4_title',
      bodyKey: 'tour_reader_v1_4_body',
    },
  ],
};

export const FIRST_HIGHLIGHT_TIP: TourDefinition = {
  id: 'tip_first_highlight_v1',
  route: 'reader',
  steps: [
    {
      target: 'reader-page',
      titleKey: 'tour_tip_first_highlight_v1_1_title',
      bodyKey: 'tour_tip_first_highlight_v1_1_body',
    },
  ],
};

type RecordMetric = (event: Omit<MetricEvent, 'id' | 'sessionId' | 'timestamp'>) => unknown;

export type TourOutcome = 'completed' | 'skipped';

/**
 * One pass through a tour. Pure step logic + metrics; the UI decides when a
 * step is actually on screen (`showCurrent`) and persists the outcome.
 */
export class TourRun {
  index = 0;
  outcome: TourOutcome | null = null;
  private lastShown = -1;

  constructor(
    readonly tour: TourDefinition,
    private readonly record: RecordMetric,
  ) {}

  get step(): TourStep {
    return this.tour.steps[this.index];
  }

  get total(): number {
    return this.tour.steps.length;
  }

  get isLast(): boolean {
    return this.index === this.total - 1;
  }

  get isFinished(): boolean {
    return this.outcome !== null;
  }

  /** Call each time the current step becomes visible, including after a pause. */
  showCurrent(): void {
    if (this.isFinished) return;
    this.lastShown = this.index;
    this.emit('tour_step_viewed', this.index);
  }

  /** Advances; on the last step completes the tour. Returns the outcome when it ended. */
  next(): TourOutcome | null {
    if (this.isFinished) return this.outcome;
    if (!this.isLast) {
      this.index += 1;
      return null;
    }
    return this.finish('completed');
  }

  skip(): TourOutcome {
    return this.isFinished ? (this.outcome as TourOutcome) : this.finish('skipped');
  }

  /** A CTA inside a step (the sample book) that ends the tour as completed. */
  completeEarly(): TourOutcome {
    return this.isFinished ? (this.outcome as TourOutcome) : this.finish('completed');
  }

  private finish(outcome: TourOutcome): TourOutcome {
    this.outcome = outcome;
    const step = outcome === 'completed' ? Math.max(this.lastShown, 0) : this.index;
    this.emit(outcome === 'completed' ? 'tour_completed' : 'tour_skipped', step);
    return outcome;
  }

  private emit(name: MetricName, stepIndex: number): void {
    try {
      this.record({
        name,
        count: 1,
        success: true,
        tags: { tour: this.tour.id, step: String(stepIndex + 1), platform: 'desktop' },
      });
    } catch {
      // Metrics must never break the tour.
    }
  }
}

const SAMPLE_BOOKS = {
  es: { gutenbergId: 53552, title: 'Obras escogidas', author: 'Gustavo Adolfo Bécquer' },
  en: { gutenbergId: 11, title: "Alice's Adventures in Wonderland", author: 'Lewis Carroll' },
} as const;

/** Public-domain sample book: English for `en`, Bécquer for every other locale. */
export function sampleBookFor(locale: string): CatalogBook {
  const pick = locale === 'en' ? SAMPLE_BOOKS.en : SAMPLE_BOOKS.es;
  return {
    id: `gutendex:${pick.gutenbergId}`,
    provider: BUILTIN_GUTENDEX,
    title: pick.title,
    authors: [pick.author],
    coverUrl: gutenbergCoverUrl(pick.gutenbergId),
    languages: [locale === 'en' ? 'en' : 'es'],
    subjects: [],
    downloadUrl: `https://www.gutenberg.org/ebooks/${pick.gutenbergId}.epub3.images`,
    isPublicDomain: true,
  };
}

export interface Box {
  top: number;
  left: number;
  width: number;
  height: number;
}

const BUBBLE_GAP = 12;
const VIEWPORT_MARGIN = 12;

const clamp = (value: number, min: number, max: number): number =>
  Math.min(Math.max(value, min), Math.max(min, max));

/**
 * Where the bubble goes: below the target when it fits, else above, else
 * beside it (a tall sidebar item); always inside the viewport. No target →
 * centered.
 */
export function placeBubble(
  target: Box | null,
  bubble: { width: number; height: number },
  viewport: { width: number; height: number },
): { top: number; left: number } {
  const maxLeft = viewport.width - bubble.width - VIEWPORT_MARGIN;
  const maxTop = viewport.height - bubble.height - VIEWPORT_MARGIN;
  if (!target) {
    return {
      top: clamp((viewport.height - bubble.height) / 2, VIEWPORT_MARGIN, maxTop),
      left: clamp((viewport.width - bubble.width) / 2, VIEWPORT_MARGIN, maxLeft),
    };
  }
  const centeredLeft = clamp(
    target.left + target.width / 2 - bubble.width / 2,
    VIEWPORT_MARGIN,
    maxLeft,
  );
  const below = target.top + target.height + BUBBLE_GAP;
  if (below + bubble.height <= viewport.height - VIEWPORT_MARGIN) {
    return { top: below, left: centeredLeft };
  }
  const above = target.top - BUBBLE_GAP - bubble.height;
  if (above >= VIEWPORT_MARGIN) return { top: above, left: centeredLeft };
  return {
    top: clamp(target.top, VIEWPORT_MARGIN, maxTop),
    left: clamp(target.left + target.width + BUBBLE_GAP, VIEWPORT_MARGIN, maxLeft),
  };
}
