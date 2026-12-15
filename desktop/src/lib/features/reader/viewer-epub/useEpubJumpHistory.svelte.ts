/**
 * Bounded jump-back history stack for non-linear EPUB navigation
 * (footnotes, internal links, TOC jumps, and in-book search jumps).
 */

export type EpubJumpReason = 'footnote' | 'link' | 'toc' | 'search';

export interface EpubJumpPoint {
  chapterIndex: number;
  cfi: string | null;
  /** 1-based page in paginated mode (or reading-order page in scroll mode). */
  page: number;
  /** Container scroll offset in scroll mode. */
  scrollTop: number;
  /** Short chapter title or fallback label (e.g. "pág. 3"). */
  label: string;
  reason: EpubJumpReason;
}

const DEFAULT_MAX_ENTRIES = 10;
const SCROLL_EPSILON_PX = 4;

function isSameJumpPoint(a: EpubJumpPoint, b: EpubJumpPoint): boolean {
  if (a.chapterIndex !== b.chapterIndex) return false;
  if (a.cfi !== null && b.cfi !== null) return a.cfi === b.cfi;
  if (a.cfi !== b.cfi) return false;
  return a.page === b.page && Math.abs(a.scrollTop - b.scrollTop) < SCROLL_EPSILON_PX;
}

export function createEpubJumpHistory(maxEntries: number = DEFAULT_MAX_ENTRIES): {
  readonly current: EpubJumpPoint | null;
  readonly hasHistory: boolean;
  readonly length: number;
  push(point: EpubJumpPoint): void;
  pop(): EpubJumpPoint | null;
  clear(): void;
} {
  const limit = Math.max(1, Math.trunc(maxEntries));
  let stack = $state<EpubJumpPoint[]>([]);

  const current = $derived<EpubJumpPoint | null>(
    stack.length > 0 ? (stack[stack.length - 1] ?? null) : null,
  );
  const hasHistory = $derived(stack.length > 0);
  const length = $derived(stack.length);

  function push(point: EpubJumpPoint): void {
    const normalized: EpubJumpPoint = {
      ...point,
      label: point.label.trim(),
    };
    const top = stack[stack.length - 1];
    if (top && isSameJumpPoint(top, normalized)) return;

    const next = [...stack, normalized];
    stack = next.length > limit ? next.slice(next.length - limit) : next;
  }

  function pop(): EpubJumpPoint | null {
    if (stack.length === 0) return null;
    const top = stack[stack.length - 1] ?? null;
    stack = stack.slice(0, -1);
    return top;
  }

  function clear(): void {
    if (stack.length === 0) return;
    stack = [];
  }

  return {
    get current(): EpubJumpPoint | null {
      return current;
    },
    get hasHistory(): boolean {
      return hasHistory;
    },
    get length(): number {
      return length;
    },
    push,
    pop,
    clear,
  };
}

export type EpubJumpHistoryState = ReturnType<typeof createEpubJumpHistory>;
