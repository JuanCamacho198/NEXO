export type AudiobookCue = {
  startMs: number;
  endMs: number;
  text: string;
};

export type CueParseOptions = {
  durationMs?: number;
};

const HTML_ENTITY_MAP: Readonly<Record<string, string>> = {
  amp: '&',
  lt: '<',
  gt: '>',
  quot: '"',
  apos: "'",
  nbsp: ' ',
};

function decodeCueText(raw: string): string {
  return raw
    .replace(/<[^>]*>/g, '')
    .replace(/&(#x[0-9a-f]+|#\d+|[a-z]+);/gi, (match, entity: string) => {
      if (entity.startsWith('#x') || entity.startsWith('#X')) {
        const code = Number.parseInt(entity.slice(2), 16);
        return Number.isFinite(code) ? String.fromCodePoint(code) : match;
      }
      if (entity.startsWith('#')) {
        const code = Number.parseInt(entity.slice(1), 10);
        return Number.isFinite(code) ? String.fromCodePoint(code) : match;
      }
      return HTML_ENTITY_MAP[entity.toLowerCase()] ?? match;
    })
    .replace(/\s+/g, ' ')
    .trim();
}

export function parseCueTimestampMs(raw: string): number | null {
  const value = raw.trim().replace(',', '.');
  if (value === '') return null;
  const parts = value.split(':');
  if (parts.length < 2 || parts.length > 3) return null;
  const secondsPart = parts[parts.length - 1] ?? '';
  const secondsValue = Number(secondsPart);
  const minutesValue = Number(parts[parts.length - 2] ?? '');
  const hoursValue = parts.length === 3 ? Number(parts[0] ?? '') : 0;
  if (
    !Number.isFinite(secondsValue) ||
    !Number.isFinite(minutesValue) ||
    !Number.isFinite(hoursValue) ||
    secondsValue < 0 ||
    minutesValue < 0 ||
    hoursValue < 0
  ) {
    return null;
  }
  const totalSeconds = hoursValue * 3600 + minutesValue * 60 + secondsValue;
  return Math.round(totalSeconds * 1000);
}

export function parseWebVttCues(source: string): AudiobookCue[] {
  const normalized = source.replace(/^\uFEFF/, '').replace(/\r\n?/g, '\n');
  const blocks = normalized.split(/\n{2,}/);
  const cues: AudiobookCue[] = [];
  for (const block of blocks) {
    const lines = block.split('\n').map((line) => line.trimEnd());
    const firstNonEmpty = lines.find((line) => line.trim() !== '')?.trim() ?? '';
    if (
      firstNonEmpty === '' ||
      /^WEBVTT(?:\s|$)/i.test(firstNonEmpty) ||
      /^(NOTE|STYLE|REGION)(?:\s|$)/i.test(firstNonEmpty)
    ) {
      continue;
    }
    const timingIndex = lines.findIndex((line) => line.includes('-->'));
    if (timingIndex < 0) continue;
    const timing = lines[timingIndex] ?? '';
    const [startRaw, endRaw] = timing.split('-->');
    if (!startRaw || !endRaw) continue;
    const startMs = parseCueTimestampMs(startRaw);
    const parsedEnd = parseCueTimestampMs(endRaw.trim().split(/\s+/)[0] ?? '');
    if (startMs === null) continue;
    const endMs = parsedEnd !== null && parsedEnd > startMs ? parsedEnd : startMs + 1000;
    const text = decodeCueText(lines.slice(timingIndex + 1).join(' '));
    if (text === '') continue;
    cues.push({ startMs, endMs, text });
  }
  return cues.sort((first, second) => first.startMs - second.startMs);
}

export function parseJsonCues(source: string): AudiobookCue[] | null {
  let parsed: unknown;
  try {
    parsed = JSON.parse(source);
  } catch {
    return null;
  }
  if (!Array.isArray(parsed)) return null;
  const cues: AudiobookCue[] = [];
  for (const entry of parsed) {
    if (typeof entry !== 'object' || entry === null) continue;
    const record = entry as { startMs?: unknown; endMs?: unknown; text?: unknown };
    const startMs = Number(record.startMs);
    const endRaw = Number(record.endMs);
    const text = typeof record.text === 'string' ? decodeCueText(record.text) : '';
    if (!Number.isFinite(startMs) || startMs < 0 || text === '') continue;
    const endMs = Number.isFinite(endRaw) && endRaw > startMs ? endRaw : startMs + 1000;
    cues.push({ startMs: Math.round(startMs), endMs: Math.round(endMs), text });
  }
  return cues.sort((first, second) => first.startMs - second.startMs);
}

function plainTextSegments(source: string): string[] {
  const trimmed = source.trim();
  if (trimmed === '') return [];
  const paragraphs = trimmed
    .split(/\n\s*\n+/)
    .map((paragraph) => decodeCueText(paragraph))
    .filter((paragraph) => paragraph !== '');
  if (paragraphs.length > 1) return paragraphs;
  const sentences = paragraphs[0]!
    .split(/(?<=[.!?…])\s+/)
    .map((part) => part.trim())
    .filter(Boolean);
  return sentences.length > 1 ? sentences : paragraphs;
}

export function parsePlainTextCues(source: string, durationMs = 0): AudiobookCue[] {
  const segments = plainTextSegments(source);
  if (segments.length === 0) return [];
  const weights = segments.map((segment) => Math.max(1, segment.length));
  const totalWeight = weights.reduce((sum, weight) => sum + weight, 0);
  const totalDuration = durationMs > 0 ? durationMs : Math.max(1000, segments.length * 4000);
  let accumulatedWeight = 0;
  let previousEnd = 0;
  return segments.map((text, index) => {
    accumulatedWeight += weights[index]!;
    const isLast = index === segments.length - 1;
    const startMs = previousEnd;
    const endMs = isLast
      ? Math.max(startMs + 1, Math.round(totalDuration))
      : Math.max(startMs + 1, Math.round((accumulatedWeight / totalWeight) * totalDuration));
    previousEnd = endMs;
    return { startMs, endMs, text };
  });
}

export function parseAudiobookCues(source: string, options: CueParseOptions = {}): AudiobookCue[] {
  const trimmed = source.replace(/^\uFEFF/, '').trim();
  if (trimmed === '') return [];
  if (/^WEBVTT(?:\s|$)/i.test(trimmed) || trimmed.includes('-->')) {
    const vtt = parseWebVttCues(trimmed);
    if (vtt.length > 0) return vtt;
  }
  if (trimmed.startsWith('[')) {
    const json = parseJsonCues(trimmed);
    if (json !== null) return json;
  }
  return parsePlainTextCues(trimmed, options.durationMs ?? 0);
}

function formatVttTimestamp(ms: number): string {
  const total = Math.max(0, Math.round(ms));
  const hours = Math.floor(total / 3_600_000);
  const minutes = Math.floor((total % 3_600_000) / 60_000);
  const seconds = Math.floor((total % 60_000) / 1000);
  const millis = total % 1000;
  const two = (value: number): string => String(value).padStart(2, '0');
  return `${two(hours)}:${two(minutes)}:${two(seconds)}.${String(millis).padStart(3, '0')}`;
}

export function cuesToWebVtt(cues: readonly AudiobookCue[]): string {
  if (cues.length === 0) return 'WEBVTT\n';
  const body = cues
    .map(
      (cue) =>
        `${formatVttTimestamp(cue.startMs)} --> ${formatVttTimestamp(cue.endMs)}\n${cue.text}`,
    )
    .join('\n\n');
  return `WEBVTT\n\n${body}\n`;
}

export function parseAudiobookCuesAsWebVtt(source: string, options: CueParseOptions = {}): string {
  return cuesToWebVtt(parseAudiobookCues(source, options));
}

export function findActiveCueIndex(cues: readonly AudiobookCue[], positionMs: number): number {
  let lastStarted = -1;
  for (let index = 0; index < cues.length; index += 1) {
    const cue = cues[index]!;
    if (positionMs >= cue.startMs && positionMs < cue.endMs) return index;
    if (positionMs >= cue.startMs) lastStarted = index;
  }
  return lastStarted;
}
