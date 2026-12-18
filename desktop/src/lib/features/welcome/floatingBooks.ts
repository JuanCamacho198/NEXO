export type Rect = { left: number; top: number; right: number; bottom: number };

/** Where a book goes when text or the card needs its place. */
type BookExit = 'left' | 'down' | 'fade';

/**
 * Lengths are in welcome units: 1 unit is 1% of the width of a 16:9 window.
 * `x` and `y` run from the anchor: the window centre, its left or right edge,
 * or its bottom.
 */
export type WelcomeBook = {
  id: string;
  src: string;
  width: number;
  ratio: number;
  xAnchor: 'left' | 'center' | 'right';
  yAnchor: 'center' | 'bottom';
  x: number;
  y: number;
  exit: BookExit;
  /** How far it bobs each way, in px, and how many degrees it tilts. */
  amplitude: number;
  tilt: number;
  /** Bobs per shared clock turn, and where in the turn it starts (radians). */
  cycles: number;
  phase: number;
  /** Pointer parallax travel in px: nearer books move more. */
  parallax: number;
  opacity: number;
};

/** Same clock as Android's `AuthStage.kt`: one turn every 24 s. */
const CLOCK_SECONDS = 24;

/** Closest a book may get to text, card or window controls while it moves. */
export const BOOK_CLEARANCE = 12;

/** An edge book pushed out until less than this share shows is hidden instead. */
const MIN_VISIBLE_SHARE = 0.18;

const FADE_SCALES = [1, 0.85, 0.7];

/** Painted in order, far to near: distant books are smaller, paler and slower. */
export const WELCOME_BOOKS: readonly WelcomeBook[] = [
  {
    id: 'faint',
    src: './welcome/book-faint.webp',
    width: 5.4,
    ratio: 200 / 163,
    xAnchor: 'center',
    yAnchor: 'center',
    x: -0.6,
    y: -10,
    exit: 'fade',
    amplitude: 3,
    tilt: -1.4,
    cycles: 1,
    phase: 1.9,
    parallax: 1.5,
    opacity: 0.8,
  },
  {
    id: 'top',
    src: './welcome/book-top.webp',
    width: 11,
    ratio: 420 / 309,
    xAnchor: 'center',
    yAnchor: 'center',
    x: -9.2,
    y: -21,
    exit: 'fade',
    amplitude: 6,
    tilt: -2,
    cycles: 2,
    phase: 3.5,
    parallax: 4,
    opacity: 1,
  },
  {
    id: 'left',
    src: './welcome/book-left.webp',
    width: 13,
    ratio: 440 / 315,
    xAnchor: 'left',
    yAnchor: 'center',
    x: -5.2,
    y: 2.4,
    exit: 'left',
    amplitude: 5,
    tilt: -1.4,
    cycles: 2,
    phase: 0.9,
    parallax: 5,
    opacity: 1,
  },
  {
    id: 'right',
    src: './welcome/book-right.webp',
    width: 15,
    ratio: 515 / 390,
    xAnchor: 'right',
    yAnchor: 'bottom',
    x: -14,
    y: -10.4,
    exit: 'down',
    amplitude: 5,
    tilt: 1.3,
    cycles: 2,
    phase: 5,
    parallax: 6,
    opacity: 1,
  },
  {
    id: 'front',
    src: './welcome/book-front.webp',
    width: 23,
    ratio: 775 / 568,
    xAnchor: 'center',
    yAnchor: 'bottom',
    x: -7,
    y: -7.4,
    exit: 'down',
    amplitude: 7,
    tilt: 1.8,
    cycles: 2,
    phase: 0,
    parallax: 8,
    opacity: 1,
  },
];

export type BookMotion = { period: number; bobDelay: number; tiltDelay: number };

/**
 * Android moves each book by sin(angle) and tilts it by cos(angle). The CSS
 * version runs two alternating half-turn animations, so each one starts
 * wherever the book's phase puts it: the tilt a quarter turn ahead of the bob.
 */
export function bookMotion({ cycles, phase }: WelcomeBook): BookMotion {
  const period = CLOCK_SECONDS / cycles;
  const secondsAt = (angle: number): number => (angle / (2 * Math.PI)) * period;
  return {
    period,
    bobDelay: -secondsAt(phase + Math.PI / 2),
    tiltDelay: -secondsAt(phase + Math.PI),
  };
}

export type WelcomeStage = { width: number; height: number; unit: number };

export type BookPlacement = {
  id: string;
  rect: Rect;
  visible: boolean;
};

const widthOf = (rect: Rect): number => rect.right - rect.left;
const heightOf = (rect: Rect): number => rect.bottom - rect.top;

function restingRect(book: WelcomeBook, stage: WelcomeStage): Rect {
  const width = book.width * stage.unit;
  const originX = { left: 0, center: stage.width / 2, right: stage.width }[book.xAnchor];
  const originY = book.yAnchor === 'center' ? stage.height / 2 : stage.height;
  const left = originX + book.x * stage.unit;
  const top = originY + book.y * stage.unit;
  return { left, top, right: left + width, bottom: top + width / book.ratio };
}

/** How far past its box the bob, the tilt and the parallax can take a book. */
function reach(book: WelcomeBook, rect: Rect): { x: number; y: number } {
  const swing = Math.sin((Math.abs(book.tilt) * Math.PI) / 180) / 2;
  return {
    x: heightOf(rect) * swing + book.parallax + BOOK_CLEARANCE,
    y: widthOf(rect) * swing + book.parallax + book.amplitude + BOOK_CLEARANCE,
  };
}

function moved(rect: Rect, dx: number, dy: number): Rect {
  return {
    left: rect.left + dx,
    top: rect.top + dy,
    right: rect.right + dx,
    bottom: rect.bottom + dy,
  };
}

function scaled(rect: Rect, scale: number): Rect {
  const dx = (widthOf(rect) * (1 - scale)) / 2;
  const dy = (heightOf(rect) * (1 - scale)) / 2;
  return {
    left: rect.left + dx,
    top: rect.top + dy,
    right: rect.right - dx,
    bottom: rect.bottom - dy,
  };
}

function firstHit(book: WelcomeBook, rect: Rect, obstacles: readonly Rect[]): Rect | undefined {
  const room = reach(book, rect);
  // Rounding slack, so a book resting exactly at its clearance is not a hit.
  const slack = 0.01;
  return obstacles.find(
    (other) =>
      rect.left - room.x < other.right - slack &&
      rect.right + room.x > other.left + slack &&
      rect.top - room.y < other.bottom - slack &&
      rect.bottom + room.y > other.top + slack,
  );
}

function shownShare(rect: Rect, stage: WelcomeStage): number {
  const width = Math.min(rect.right, stage.width) - Math.max(rect.left, 0);
  const height = Math.min(rect.bottom, stage.height) - Math.max(rect.top, 0);
  if (width <= 0 || height <= 0) return 0;
  return (width * height) / (widthOf(rect) * heightOf(rect));
}

function placeBook(
  book: WelcomeBook,
  stage: WelcomeStage,
  obstacles: readonly Rect[],
): BookPlacement {
  const rest = restingRect(book, stage);

  if (book.exit === 'fade') {
    for (const scale of FADE_SCALES) {
      const rect = scaled(rest, scale);
      if (!firstHit(book, rect, obstacles)) return { id: book.id, rect, visible: true };
    }
    return { id: book.id, rect: rest, visible: false };
  }

  const pushed = slide(book, rest, book.exit, stage, obstacles);
  // Under a tall card the bottom books may still fit beside it.
  if (pushed.visible || book.exit === 'left') return pushed;
  const aside = slide(book, rest, 'left', stage, obstacles);
  return aside.visible ? aside : pushed;
}

function slide(
  book: WelcomeBook,
  rest: Rect,
  exit: BookExit,
  stage: WelcomeStage,
  obstacles: readonly Rect[],
): BookPlacement {
  let rect = rest;
  for (let pass = 0; pass <= obstacles.length; pass++) {
    const hit = firstHit(book, rect, obstacles);
    if (!hit) {
      return { id: book.id, rect, visible: shownShare(rect, stage) >= MIN_VISIBLE_SHARE };
    }
    const room = reach(book, rect);
    rect =
      exit === 'down'
        ? moved(rect, 0, hit.bottom + room.y - rect.top)
        : moved(rect, hit.left - room.x - rect.right, 0);
  }
  return { id: book.id, rect, visible: false };
}

export function placeBooks(
  books: readonly WelcomeBook[],
  stage: WelcomeStage,
  obstacles: readonly Rect[],
): BookPlacement[] {
  return books.map((book) => placeBook(book, stage, obstacles));
}
