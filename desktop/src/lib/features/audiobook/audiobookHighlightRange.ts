export type AudiobookHighlightRange = {
  trackIndex: number;
  startMs: number;
  endMs: number;
  charStart?: number;
  charEnd?: number;
};

const BASE_RANGE = /^audio:(\d+):(\d+)-(\d+)$/;
const SUB_RANGE = /^audio:(\d+):(\d+)-(\d+):(\d+)-(\d+)$/;

function toNonNegativeInt(value: number): number {
  if (!Number.isFinite(value)) return 0;
  return Math.max(0, Math.trunc(value));
}

function ordered(a: number, b: number): [number, number] {
  return a <= b ? [a, b] : [b, a];
}

export function encodeAudiobookHighlightRange(range: AudiobookHighlightRange): string {
  const trackIndex = toNonNegativeInt(range.trackIndex);
  const [startMs, endMs] = ordered(toNonNegativeInt(range.startMs), toNonNegativeInt(range.endMs));
  const hasChars = range.charStart !== undefined && range.charEnd !== undefined;
  if (hasChars) {
    const [charStart, charEnd] = ordered(
      toNonNegativeInt(range.charStart as number),
      toNonNegativeInt(range.charEnd as number),
    );
    return `audio:${trackIndex}:${startMs}-${endMs}:${charStart}-${charEnd}`;
  }
  return `audio:${trackIndex}:${startMs}-${endMs}`;
}

export function decodeAudiobookHighlightRange(
  cfi: string | null | undefined,
): AudiobookHighlightRange | null {
  if (typeof cfi !== 'string') return null;
  const value = cfi.trim();
  const sub = SUB_RANGE.exec(value);
  if (sub) {
    const trackIndex = Number(sub[1]);
    const startMs = Number(sub[2]);
    const endMs = Number(sub[3]);
    const charStart = Number(sub[4]);
    const charEnd = Number(sub[5]);
    if (
      !Number.isSafeInteger(trackIndex) ||
      !Number.isSafeInteger(startMs) ||
      !Number.isSafeInteger(endMs) ||
      !Number.isSafeInteger(charStart) ||
      !Number.isSafeInteger(charEnd)
    ) {
      return null;
    }
    if (endMs < startMs || charEnd < charStart) return null;
    return { trackIndex, startMs, endMs, charStart, charEnd };
  }
  const base = BASE_RANGE.exec(value);
  if (!base) return null;
  const trackIndex = Number(base[1]);
  const startMs = Number(base[2]);
  const endMs = Number(base[3]);
  if (
    !Number.isSafeInteger(trackIndex) ||
    !Number.isSafeInteger(startMs) ||
    !Number.isSafeInteger(endMs)
  ) {
    return null;
  }
  if (endMs < startMs) return null;
  return { trackIndex, startMs, endMs };
}

export function formatAudiobookHighlightTimestamp(ms: number): string {
  if (!Number.isFinite(ms) || ms <= 0) return '00:00';
  const totalSeconds = Math.floor(ms / 1000);
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;
  const two = (value: number): string => String(value).padStart(2, '0');
  if (hours > 0) return `${hours}:${two(minutes)}:${two(seconds)}`;
  return `${two(minutes)}:${two(seconds)}`;
}

export type AudiobookHighlightRangeLike = {
  id: string;
  text: string;
  color: string;
  note?: string | null;
  range: AudiobookHighlightRange;
};

export type CueHighlightSegment = {
  key: string;
  text: string;
  highlightId: string | null;
  color: string | null;
};

type Span = {
  start: number;
  end: number;
  highlight: AudiobookHighlightRangeLike;
};

function clampCharSpan(length: number, range: AudiobookHighlightRange): [number, number] {
  const rawStart = range.charStart;
  const rawEnd = range.charEnd;
  const hasChars =
    typeof rawStart === 'number' &&
    typeof rawEnd === 'number' &&
    Number.isFinite(rawStart) &&
    Number.isFinite(rawEnd);
  if (!hasChars) return [0, length];
  const start = Math.min(length, Math.max(0, Math.trunc(rawStart as number)));
  const end = Math.min(length, Math.max(0, Math.trunc(rawEnd as number)));
  return start <= end ? [start, end] : [end, start];
}

export function buildCueHighlightSegments(
  cueText: string,
  highlights: ReadonlyArray<AudiobookHighlightRangeLike>,
  trackIndex: number,
  cueStartMs: number,
): CueHighlightSegment[] {
  if (highlights.length === 0 || cueText.length === 0) {
    return [{ key: 'text-0', text: cueText, highlightId: null, color: null }];
  }

  const spans: Span[] = highlights
    .filter(
      (highlight) =>
        highlight.range.trackIndex === trackIndex && highlight.range.startMs === cueStartMs,
    )
    .map((highlight) => {
      const [start, end] = clampCharSpan(cueText.length, highlight.range);
      return { start, end, highlight };
    })
    .filter((span) => span.end > span.start)
    .sort((a, b) => a.start - b.start || b.end - a.end);

  const nonOverlapping: Span[] = [];
  let cursor = 0;
  for (const span of spans) {
    if (span.start < cursor) continue;
    nonOverlapping.push(span);
    cursor = span.end;
  }

  if (nonOverlapping.length === 0) {
    return [{ key: 'text-0', text: cueText, highlightId: null, color: null }];
  }

  const segments: CueHighlightSegment[] = [];
  let offset = 0;
  for (const span of nonOverlapping) {
    if (span.start > offset) {
      segments.push({
        key: `text-${offset}`,
        text: cueText.slice(offset, span.start),
        highlightId: null,
        color: null,
      });
    }
    segments.push({
      key: `hl-${span.highlight.id}-${span.start}`,
      text: cueText.slice(span.start, span.end),
      highlightId: span.highlight.id,
      color: span.highlight.color,
    });
    offset = span.end;
  }
  if (offset < cueText.length) {
    segments.push({
      key: `text-${offset}`,
      text: cueText.slice(offset),
      highlightId: null,
      color: null,
    });
  }
  return segments;
}
