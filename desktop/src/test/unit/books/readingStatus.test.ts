import { describe, expect, it } from 'vitest';
import { deriveReadingStatus, effectiveReadingStatus } from '$lib/shared/books/readingStatus';

describe('reading status derivation', () => {
  it('derives from progress', () => {
    expect(deriveReadingStatus(0)).toBe('to_read');
    expect(deriveReadingStatus(0.5)).toBe('reading');
    expect(deriveReadingStatus(99)).toBe('reading');
    expect(deriveReadingStatus(100)).toBe('completed');
  });

  it('a stored status is manual and wins over progress', () => {
    expect(effectiveReadingStatus('completed', 10)).toEqual({
      status: 'completed',
      automatic: false,
    });
  });

  it('a null stored status is automatic', () => {
    expect(effectiveReadingStatus(null, 40)).toEqual({ status: 'reading', automatic: true });
    expect(effectiveReadingStatus(undefined, 0)).toEqual({ status: 'to_read', automatic: true });
  });
});
