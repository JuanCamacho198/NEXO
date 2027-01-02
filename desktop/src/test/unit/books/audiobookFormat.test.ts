import { describe, expect, it } from 'vitest';
import {
  audiobookBadgeKey,
  audiobookChapterCount,
  audiobookDurationSeconds,
  audiobookSizeBytes,
  formatAudioDuration,
  formatFileSize,
  formatTrackDuration,
  isAudiobookBook,
  isAudiobookFormat,
  isAudiobookPath,
  sumAudiobookTrackBytes,
  sumAudiobookTrackDurationSeconds,
} from '$lib/shared/books/audiobookFormat';

describe('audiobook format helpers', () => {
  it('formats whole-book durations as hours/minutes/seconds', () => {
    expect(formatAudioDuration(10800)).toBe('3h 0m');
    expect(formatAudioDuration(5400)).toBe('1h 30m');
    expect(formatAudioDuration(2700)).toBe('45m');
    expect(formatAudioDuration(45)).toBe('45s');
    expect(formatAudioDuration(0)).toBe('0m');
    expect(formatAudioDuration(null)).toBe('0m');
  });

  it('formats track durations as clock strings', () => {
    expect(formatTrackDuration(754000)).toBe('12:34');
    expect(formatTrackDuration(3723000)).toBe('1:02:03');
    expect(formatTrackDuration(0)).toBe('0:00');
  });

  it('formats download sizes with binary units and trimmed decimals', () => {
    expect(formatFileSize(0)).toBe('0 B');
    expect(formatFileSize(512)).toBe('512 B');
    expect(formatFileSize(1536)).toBe('1.5 KB');
    expect(formatFileSize(1048576)).toBe('1 MB');
    expect(formatFileSize(500 * 1024 * 1024)).toBe('500 MB');
    expect(formatFileSize(1.5 * 1024 * 1024 * 1024)).toBe('1.5 GB');
  });

  it('sums only positive track sizes and durations', () => {
    const tracks = [
      { byteSize: 1000, durationMs: 60_000 },
      { byteSize: 0, durationMs: 30_000 },
      { byteSize: 2500, durationMs: 0 },
    ];
    expect(sumAudiobookTrackBytes(tracks)).toBe(3500);
    expect(sumAudiobookTrackDurationSeconds(tracks)).toBe(90);
    expect(audiobookSizeBytes({ tracks })).toBe(3500);
  });

  it('prefers catalog duration/chapterCount and falls back to tracks', () => {
    const tracks = [
      { byteSize: 1000, durationMs: 60_000 },
      { byteSize: 1000, durationMs: 90_000 },
    ];
    expect(audiobookDurationSeconds({ durationSeconds: 10800, tracks })).toBe(10800);
    expect(audiobookDurationSeconds({ tracks })).toBe(150);
    expect(audiobookChapterCount({ chapterCount: 12, tracks })).toBe(12);
    expect(audiobookChapterCount({ tracks })).toBe(2);
    expect(audiobookChapterCount(null)).toBe(0);
  });

  it('detects the audiobook format, audio extensions, audio paths, and badge key', () => {
    expect(isAudiobookFormat('audiobook')).toBe(true);
    expect(isAudiobookFormat('AUDIOBOOK')).toBe(true);
    expect(isAudiobookFormat('audio')).toBe(true);
    expect(isAudiobookFormat('m4b')).toBe(true);
    expect(isAudiobookFormat('.MP3')).toBe(true);
    expect(isAudiobookFormat('m4a')).toBe(true);
    expect(isAudiobookFormat('opus')).toBe(true);
    expect(isAudiobookFormat('ogg')).toBe(true);
    expect(isAudiobookFormat('flac')).toBe(true);
    expect(isAudiobookFormat('aac')).toBe(true);
    expect(isAudiobookFormat('epub')).toBe(false);
    expect(isAudiobookFormat('pdf')).toBe(false);

    expect(isAudiobookPath('C:\\data\\books\\audiobooks\\cuentos-1')).toBe(true);
    expect(isAudiobookPath('audiobooks/cuentos-1')).toBe(true);
    expect(isAudiobookPath('/books/story.m4b')).toBe(true);
    expect(isAudiobookPath('/books/story.MP3')).toBe(true);
    expect(isAudiobookPath('/books/story.epub')).toBe(false);

    expect(isAudiobookBook({ format: 'm4b', filePath: '/books/x.bin' })).toBe(true);
    expect(isAudiobookBook({ format: 'unknown', filePath: 'audiobooks/cuentos' })).toBe(true);
    expect(isAudiobookBook({ format: 'epub', filePath: '/books/novel.epub' })).toBe(false);

    expect(audiobookBadgeKey(12)).toBe('audiobook.chapterCount');
    expect(audiobookBadgeKey(1)).toBe('audiobook.chapterCountOne');
    expect(audiobookBadgeKey(0)).toBe('audiobook.formatLabel');
    expect(audiobookBadgeKey(null)).toBe('audiobook.formatLabel');
  });
});
