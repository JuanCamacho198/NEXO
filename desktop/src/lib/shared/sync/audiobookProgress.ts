/**
 * An audiobook reading position as Android writes it to `reading_progress`
 * (the audio mirror of `ReadingProgressTracker.updatePdfProgress`):
 *   - `cfiLocation`: `audio:<trackIndex>:<positionMs>`, both zero-based offsets;
 *   - `percentage`: whole-book progression 0..100, two decimals;
 *   - `locatorJson`: `{href, type, locations: {trackIndex, positionMs,
 *     totalDurationMs, totalProgression}}`.
 * Contract `audiobook-progress.json`.
 */

export type AudiobookProgress = {
  cfiLocation: string;
  percentage: number;
  locatorJson: string;
};

/** One playable track of a downloaded audiobook, as the library stores it. */
export type AudiobookTrack = {
  fileName: string;
  durationMs: number;
};

/** A place inside an audiobook: which track, and how far into it. */
export type AudioPosition = {
  trackIndex: number;
  positionMs: number;
};

type TimedProgress = { cfiLocation: string; updatedAt: string } | null | undefined;

/** `audio:<trackIndex>:<positionMs>`; the audio mirror of `pdfBookmarkLocation`. */
export function audioBookmarkLocation(trackIndex: number, positionMs: number): string {
  return `audio:${Math.max(0, Math.trunc(trackIndex))}:${Math.max(0, Math.trunc(positionMs))}`;
}

/**
 * The audio position a stored `cfiLocation` names, or null for anything that is
 * not a well-formed audio locator (an EPUB CFI, a PDF page, a negative or
 * non-numeric track, a locator with no position).
 */
const AUDIO_LOCATION = /^audio:(\d+):(\d+)$/;

export function parseAudioPosition(cfiLocation: string | null | undefined): AudioPosition | null {
  if (typeof cfiLocation !== 'string') return null;
  const match = AUDIO_LOCATION.exec(cfiLocation);
  if (!match) return null;
  const trackIndex = Number(match[1]);
  const positionMs = Number(match[2]);
  if (!Number.isSafeInteger(trackIndex) || !Number.isSafeInteger(positionMs)) return null;
  return { trackIndex, positionMs };
}

/** Rounds half away from zero at `decimals`, so the stored number is stable. */
function roundTo(value: number, decimals: number): number {
  const factor = 10 ** decimals;
  return Math.round(value * factor) / factor;
}

function clamp(value: number, min: number, max: number): number {
  return Number.isFinite(value) ? Math.min(Math.max(min, Math.trunc(value)), max) : min;
}

/**
 * The progress row for a position inside a book's tracks: the locator names the
 * track it lands in (out-of-range indices clamp to the first/last track, a
 * negative offset to the track start, an overshoot to the track end) and the
 * whole-book percentage is the elapsed time over every track's duration.
 * Returns null for a book with no tracks or no track duration, since there is
 * no progression to record.
 */
export function audiobookProgressOf(
  trackIndex: number,
  positionMs: number,
  tracks: readonly AudiobookTrack[],
): AudiobookProgress | null {
  const totalDurationMs = tracks.reduce(
    (sum, track) => sum + (Number.isFinite(track.durationMs) ? Math.max(0, track.durationMs) : 0),
    0,
  );
  if (tracks.length === 0 || totalDurationMs <= 0) return null;

  const index = clamp(trackIndex, 0, tracks.length - 1);
  const track = tracks[index]!;
  const elapsedBefore = tracks
    .slice(0, index)
    .reduce((sum, earlier) => sum + Math.max(0, earlier.durationMs), 0);
  const offset = clamp(positionMs, 0, Math.max(0, track.durationMs));
  const elapsed = elapsedBefore + offset;
  const progression = elapsed / totalDurationMs;

  return {
    cfiLocation: audioBookmarkLocation(index, offset),
    percentage: roundTo(Math.min(100, Math.max(0, progression * 100)), 2),
    locatorJson: JSON.stringify({
      href: track.fileName,
      type: 'audio/mpeg',
      locations: {
        trackIndex: index,
        positionMs: offset,
        totalDurationMs,
        totalProgression: roundTo(Math.min(1, Math.max(0, progression)), 4),
      },
    }),
  };
}

/**
 * The desktop's own audio position to weigh against the phone's: the same rules
 * as `pdfOpenPage` — the remote row wins only when it is strictly newer than
 * the local one (equal times keep local) and only when both rows name an audio
 * position. An empty local time keeps local, since it cannot be ordered.
 */
export function audiobookOpenPosition(
  local: TimedProgress,
  remote: TimedProgress,
): (AudioPosition & { from: 'local' | 'remote' }) | null {
  const localPosition = parseAudioPosition(local?.cfiLocation);
  const remotePosition = parseAudioPosition(remote?.cfiLocation);
  const fromLocal = localPosition === null ? null : { ...localPosition, from: 'local' as const };
  if (remotePosition === null) return fromLocal;
  const fromRemote = { ...remotePosition, from: 'remote' as const };
  if (!local || localPosition === null) return fromRemote;
  const localTime = Date.parse(local.updatedAt);
  if (Number.isNaN(localTime)) return fromLocal;
  // A null remote row parses to null above, so this can only be an unparseable
  // time; NaN never wins, which keeps local.
  const remoteTime = remote ? Date.parse(remote.updatedAt) : Number.NaN;
  return remoteTime > localTime ? fromRemote : fromLocal;
}
