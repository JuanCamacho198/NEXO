export type ReadingStatus = 'to_read' | 'reading' | 'completed';

export interface EffectiveStatus {
  status: ReadingStatus;
  automatic: boolean;
}

export function deriveReadingStatus(progressPct: number): ReadingStatus {
  if (progressPct >= 100) return 'completed';
  if (progressPct > 0) return 'reading';
  return 'to_read';
}

export function effectiveReadingStatus(
  stored: ReadingStatus | null | undefined,
  progressPct: number,
): EffectiveStatus {
  if (stored) return { status: stored, automatic: false };
  return { status: deriveReadingStatus(progressPct), automatic: true };
}
