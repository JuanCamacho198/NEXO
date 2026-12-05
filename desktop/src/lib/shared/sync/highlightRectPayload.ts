/**
 * The Supabase `highlights.rect_json` jsonb column, in both representations the
 * app holds it in.
 *
 * The column carries the envelope Android writes — `{"v":1,"rects":[…]}`.
 * PostgREST hands it back already parsed into an object; SQLite hands the same
 * field back as TEXT. Every crossing (outbox payload → PostgREST, jsonb row →
 * SQLite) goes through here so no caller has to know which one it has.
 *
 * Each crossing re-emits the payload the way Android's `HighlightRectCodec`
 * does: only rects with four readable numbers survive (numeric strings are
 * read as numbers), unknown keys are dropped, numbers are rounded to 2 decimals
 * and the envelope is rewritten as version 1. `null`/blank/garbage, or no usable
 * rect at all, becomes `null` (no geometry) instead of throwing.
 */

const HIGHLIGHT_RECT_JSON_VERSION = 1;

type HighlightRectGeometry = {
  left: number;
  top: number;
  width: number;
  height: number;
};

export type HighlightRectJson = {
  v: number;
  rects: HighlightRectGeometry[];
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

const round2 = (value: number): number => Math.round(value * 100) / 100;

function readNumber(value: unknown): number | null {
  if (typeof value === 'number') return Number.isFinite(value) ? value : null;
  if (typeof value === 'string' && value.trim().length > 0) {
    const parsed = Number(value);
    return Number.isFinite(parsed) ? parsed : null;
  }
  return null;
}

function readRect(entry: unknown): HighlightRectGeometry | null {
  if (!isRecord(entry)) return null;
  const left = readNumber(entry.left);
  const top = readNumber(entry.top);
  const width = readNumber(entry.width);
  const height = readNumber(entry.height);
  if (left === null || top === null || width === null || height === null) return null;
  return { left: round2(left), top: round2(top), width: round2(width), height: round2(height) };
}

/**
 * Accepts the three shapes that reach us — a parsed jsonb object, the same
 * envelope as a JSON string (outbox payload, SQLite TEXT), or nothing at all —
 * and returns the cleaned envelope, or null when there is no geometry to carry.
 */
export function toHighlightRectJson(value: unknown): HighlightRectJson | null {
  let envelope: Record<string, unknown> | null = null;
  if (typeof value === 'string') {
    const raw = value.trim();
    if (raw.length === 0) return null;
    try {
      const parsed: unknown = JSON.parse(raw);
      envelope = isRecord(parsed) ? parsed : null;
    } catch {
      return null;
    }
  } else if (isRecord(value)) {
    envelope = value;
  }
  if (!envelope || !Array.isArray(envelope.rects)) return null;

  const rects = envelope.rects
    .map(readRect)
    .filter((rect): rect is HighlightRectGeometry => rect !== null);
  return rects.length > 0 ? { v: HIGHLIGHT_RECT_JSON_VERSION, rects } : null;
}

/** The TEXT to store in SQLite from a pulled jsonb value, or null. */
export function rectJsonToText(value: unknown): string | null {
  const envelope = toHighlightRectJson(value);
  return envelope ? JSON.stringify(envelope) : null;
}
