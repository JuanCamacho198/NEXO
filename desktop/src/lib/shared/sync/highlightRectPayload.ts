/**
 * The Supabase `highlights.rect_json` jsonb column, in both representations the
 * app holds it in.
 *
 * The column carries the envelope Android writes — `{"v":1,"rects":[…]}`.
 * PostgREST hands it back already parsed into an object; SQLite hands the same
 * field back as TEXT. Every crossing (outbox payload → PostgREST, jsonb row →
 * SQLite) goes through here so no caller has to know which one it has.
 *
 * This module does not interpret the numbers. Which four numbers are usable and
 * what they mean is owned by the reader codec (`pdfHighlightRects.ts`); all this
 * guarantees is: the envelope survives, `null`/blank/garbage becomes `null` (no
 * geometry), and unknown keys or a newer `v` are tolerated rather than thrown
 * on — a row written by a newer client must not break an older one.
 */

export type HighlightRectJson = {
  v: number;
  rects: unknown[];
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/**
 * Accepts the three shapes that reach us — a parsed jsonb object, the same
 * envelope as a JSON string (outbox payload, SQLite TEXT), or nothing at all —
 * and returns the envelope, or null when there is no geometry to carry.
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
  if (!envelope) return null;

  const rects = envelope.rects;
  if (!Array.isArray(rects) || rects.length === 0) return null;

  const version = typeof envelope.v === 'number' && Number.isFinite(envelope.v) ? envelope.v : 1;
  return { v: version, rects };
}

/** The TEXT to store in SQLite from a pulled jsonb value, or null. */
export function rectJsonToText(value: unknown): string | null {
  const envelope = toHighlightRectJson(value);
  return envelope ? JSON.stringify(envelope) : null;
}
