/**
 * What a reader sees and hears when a page turns in paginated mode.
 *
 * The turn itself stays an instant `scrollLeft` assignment (see `applyPage` in
 * `useEpubPagination`): position tracking and the CFI bridge only ever see the
 * final offset. The animation is played afterwards on the page container as a
 * transform/opacity effect, which moves the container and the chapter frame
 * together, so every rect the visible-position code compares keeps its
 * relative geometry during the motion.
 *
 * Only real turns count. Chapter loads, position restores and search jumps do
 * not go through `afterTurn`, and a press that does not move the reader (the
 * last page of the book) is filtered by `turnMoved`.
 */
import type { ReaderPageTurnAnimation } from '$lib/shared/types';
import { shouldPlayPageTurnSound } from './epubPageTurnSound';

export const PAGE_TURN_SLIDE_MS = 250;
export const PAGE_TURN_FADE_MS = 180;
/** How far the incoming page starts from its resting place, as a share of its width. */
const SLIDE_OFFSET_PERCENT = 35;
const EASE_OUT = 'cubic-bezier(0.22, 1, 0.36, 1)';

export type PageTurnDelta = 1 | -1;

/** Where the reader is: the reading-order document and the page inside it. */
export type TurnPosition = { document: number; page: number };

export type PageTurnMotion = {
  keyframes: Keyframe[];
  options: KeyframeAnimationOptions;
};

/**
 * The animation a turn should play. Scroll mode has no page turns and a reader
 * who asked the system for less motion gets the instant turn, whatever they
 * picked here.
 */
export function resolvePageTurnAnimation(options: {
  paginated: boolean;
  animation: ReaderPageTurnAnimation;
  reducedMotion: boolean;
}): ReaderPageTurnAnimation {
  if (!options.paginated || options.reducedMotion) return 'none';
  return options.animation;
}

export function pageTurnMotion(
  animation: ReaderPageTurnAnimation,
  delta: PageTurnDelta,
): PageTurnMotion | null {
  if (animation === 'slide') {
    return {
      keyframes: [
        { transform: `translateX(${delta * SLIDE_OFFSET_PERCENT}%)`, opacity: 0.4 },
        { transform: 'translateX(0)', opacity: 1 },
      ],
      options: { duration: PAGE_TURN_SLIDE_MS, easing: EASE_OUT },
    };
  }
  if (animation === 'fade') {
    return {
      keyframes: [{ opacity: 0 }, { opacity: 1 }],
      options: { duration: PAGE_TURN_FADE_MS, easing: EASE_OUT },
    };
  }
  return null;
}

export function turnMoved(before: TurnPosition, after: TurnPosition): boolean {
  return before.document !== after.document || before.page !== after.page;
}

export type PageTurnFeedbackDeps = {
  isPaginated: () => boolean;
  getAnimation: () => ReaderPageTurnAnimation;
  prefersReducedMotion: () => boolean;
  animate: (motion: PageTurnMotion) => void;
  isSoundOn: () => boolean;
  playSound: () => void;
};

export function createPageTurnFeedback(deps: PageTurnFeedbackDeps): {
  /** A turn the reader asked for has been applied; `before`/`after` bracket it. */
  afterTurn(delta: PageTurnDelta, before: TurnPosition, after: TurnPosition): void;
  /** A different document has just been rendered at reading-order `document`. */
  onDocumentRendered(document: number): void;
} {
  // A turn that crosses into another document lands before that document has
  // rendered; animating then would move the old page. The motion waits for the
  // render of the document the turn was heading to.
  let pending: { document: number; motion: PageTurnMotion } | null = null;

  function motionFor(delta: PageTurnDelta): PageTurnMotion | null {
    const kind = resolvePageTurnAnimation({
      paginated: deps.isPaginated(),
      animation: deps.getAnimation(),
      reducedMotion: deps.prefersReducedMotion(),
    });
    return pageTurnMotion(kind, delta);
  }

  function afterTurn(delta: PageTurnDelta, before: TurnPosition, after: TurnPosition): void {
    if (!turnMoved(before, after)) return;
    if (shouldPlayPageTurnSound({ paginated: deps.isPaginated(), enabled: deps.isSoundOn() })) {
      deps.playSound();
    }
    const motion = motionFor(delta);
    if (!motion) return;
    if (after.document !== before.document) {
      pending = { document: after.document, motion };
      return;
    }
    deps.animate(motion);
  }

  function onDocumentRendered(document: number): void {
    const waiting = pending;
    pending = null;
    if (waiting && waiting.document === document && deps.isPaginated())
      deps.animate(waiting.motion);
  }

  return { afterTurn, onDocumentRendered };
}
