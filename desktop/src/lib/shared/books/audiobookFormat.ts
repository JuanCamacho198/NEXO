import { parseBookFormat } from './bookFormat';

export interface AudiobookTrackLike {
  durationMs?: number | null;
  byteSize?: number | null;
}

export interface AudiobookBookLike {
  durationSeconds?: number | null;
  chapterCount?: number | null;
  tracks?: readonly AudiobookTrackLike[] | null;
}

export const ALL_AUDIOBOOK_EXTENSIONS = [
  'm4b',
  'mp3',
  'm4a',
  'opus',
  'ogg',
  'flac',
  'aac',
] as const;

export function isAudiobookFormat(format: string | null | undefined): boolean {
  if (parseBookFormat(format) === 'audiobook') return true;
  if (typeof format !== 'string') return false;
  const normalized = format.trim().toLowerCase().replace(/^\./, '');
  if (!normalized) return false;
  if (normalized === 'audio') return true;
  return (ALL_AUDIOBOOK_EXTENSIONS as readonly string[]).includes(normalized);
}

export function isAudiobookPath(filePath: string | null | undefined): boolean {
  if (typeof filePath !== 'string') return false;
  const trimmed = filePath.trim();
  if (!trimmed) return false;
  const dot = trimmed.lastIndexOf('.');
  if (dot >= 0) {
    const ext = trimmed.slice(dot + 1).toLowerCase();
    if ((ALL_AUDIOBOOK_EXTENSIONS as readonly string[]).includes(ext)) return true;
  }
  const normalized = trimmed.replace(/\\/g, '/').toLowerCase();
  return normalized.startsWith('audiobooks/') || normalized.includes('/audiobooks/');
}

export function isAudiobookBook(
  book: { format?: string | null; filePath?: string | null } | null | undefined,
): boolean {
  if (!book) return false;
  return isAudiobookFormat(book.format) || isAudiobookPath(book.filePath);
}

/** Whole-book duration as `3h 0m`, `45m` or `30s`; zero/invalid collapses to `0m`. */
export function formatAudioDuration(totalSeconds: number | null | undefined): string {
  if (typeof totalSeconds !== 'number' || !Number.isFinite(totalSeconds) || totalSeconds <= 0) {
    return '0m';
  }
  const total = Math.round(totalSeconds);
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const seconds = total % 60;
  if (hours > 0) return `${hours}h ${minutes}m`;
  if (minutes > 0) return `${minutes}m`;
  return `${seconds}s`;
}

/** Track length as a clock string (`12:34` or `1:02:03`). */
export function formatTrackDuration(durationMs: number | null | undefined): string {
  if (typeof durationMs !== 'number' || !Number.isFinite(durationMs) || durationMs <= 0) {
    return '0:00';
  }
  const total = Math.round(durationMs / 1000);
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const seconds = total % 60;
  const two = (value: number): string => String(value).padStart(2, '0');
  if (hours > 0) return `${hours}:${two(minutes)}:${two(seconds)}`;
  return `${minutes}:${two(seconds)}`;
}

/** Human-readable byte size with one optional decimal (`1.5 MB`, `3 GB`). */
export function formatFileSize(bytes: number | null | undefined): string {
  if (typeof bytes !== 'number' || !Number.isFinite(bytes) || bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'] as const;
  let value = bytes;
  let unitIndex = 0;
  while (value >= 1024 && unitIndex < units.length - 1) {
    value /= 1024;
    unitIndex += 1;
  }
  const rounded = unitIndex === 0 ? Math.round(value) : Math.round(value * 10) / 10;
  const text = Number.isInteger(rounded) ? String(rounded) : rounded.toFixed(1);
  return `${text} ${units[unitIndex]}`;
}

export function sumAudiobookTrackBytes(
  tracks: readonly AudiobookTrackLike[] | null | undefined,
): number {
  if (!tracks) return 0;
  let total = 0;
  for (const track of tracks) {
    const size = track.byteSize;
    if (typeof size === 'number' && Number.isFinite(size) && size > 0) total += size;
  }
  return total;
}

export function sumAudiobookTrackDurationSeconds(
  tracks: readonly AudiobookTrackLike[] | null | undefined,
): number {
  if (!tracks) return 0;
  let totalMs = 0;
  for (const track of tracks) {
    const duration = track.durationMs;
    if (typeof duration === 'number' && Number.isFinite(duration) && duration > 0) {
      totalMs += duration;
    }
  }
  return Math.round(totalMs / 1000);
}

export function audiobookDurationSeconds(book: AudiobookBookLike | null | undefined): number {
  if (!book) return 0;
  if (typeof book.durationSeconds === 'number' && book.durationSeconds > 0) {
    return Math.round(book.durationSeconds);
  }
  return sumAudiobookTrackDurationSeconds(book.tracks);
}

export function audiobookChapterCount(book: AudiobookBookLike | null | undefined): number {
  if (!book) return 0;
  if (typeof book.chapterCount === 'number' && book.chapterCount > 0) {
    return Math.round(book.chapterCount);
  }
  return book.tracks?.length ?? 0;
}

export function audiobookSizeBytes(book: AudiobookBookLike | null | undefined): number {
  return sumAudiobookTrackBytes(book?.tracks);
}

export type AudiobookBadgeKey =
  'audiobook.chapterCount' | 'audiobook.chapterCountOne' | 'audiobook.formatLabel';

export function audiobookBadgeKey(chapterCount: number | null | undefined): AudiobookBadgeKey {
  if (typeof chapterCount === 'number' && chapterCount > 0) {
    return chapterCount === 1 ? 'audiobook.chapterCountOne' : 'audiobook.chapterCount';
  }
  return 'audiobook.formatLabel';
}
