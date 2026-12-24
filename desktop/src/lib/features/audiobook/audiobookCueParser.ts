export type AudiobookWordTiming = {
  text: string;
  startMs: number;
  endMs: number;
  charStart: number;
  charEnd: number;
};

export type AudiobookCue = {
  startMs: number;
  endMs: number;
  text: string;
  words?: AudiobookWordTiming[];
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

function decodeEntity(entity: string, original: string): string {
  if (entity.startsWith('#x') || entity.startsWith('#X')) {
    const code = Number.parseInt(entity.slice(2), 16);
    return Number.isFinite(code) ? String.fromCodePoint(code) : original;
  }
  if (entity.startsWith('#')) {
    const code = Number.parseInt(entity.slice(1), 10);
    return Number.isFinite(code) ? String.fromCodePoint(code) : original;
  }
  return HTML_ENTITY_MAP[entity.toLowerCase()] ?? original;
}

function decodeCueText(raw: string): string {
  return raw
    .replace(/<[^>]*>/g, '')
    .replace(/&(#x[0-9a-f]+|#\d+|[a-z]+);/gi, (match, entity: string) =>
      decodeEntity(entity, match),
    )
    .replace(/\s+/g, ' ')
    .trim();
}

function parseInlineTimestampTag(tag: string): number | null {
  if (!/^(?:\d{1,3}:)?\d{1,2}:\d{2}[.,]\d{1,3}$/.test(tag)) return null;
  return parseCueTimestampMs(tag);
}

function parseCueMarkup(
  raw: string,
  cueStartMs: number,
  cueEndMs: number,
): { text: string; words?: AudiobookWordTiming[] } {
  let out = '';
  const boundaries: Array<{ pos: number; ms: number }> = [];
  const appendChar = (ch: string): void => {
    if (/\s/.test(ch)) {
      if (out.length === 0 || out.endsWith(' ')) return;
      out += ' ';
      return;
    }
    out += ch;
  };

  let cursor = 0;
  while (cursor < raw.length) {
    const ch = raw[cursor]!;
    if (ch === '<') {
      const close = raw.indexOf('>', cursor + 1);
      if (close !== -1) {
        const tag = raw.slice(cursor + 1, close).trim();
        const timestampMs = parseInlineTimestampTag(tag);
        if (timestampMs !== null) boundaries.push({ pos: out.length, ms: timestampMs });
        cursor = close + 1;
        continue;
      }
    }
    if (ch === '&') {
      const semi = raw.indexOf(';', cursor + 1);
      if (semi !== -1 && semi - cursor <= 12) {
        const entity = raw.slice(cursor + 1, semi);
        if (/^(#x[0-9a-f]+|#\d+|[a-z]+)$/i.test(entity)) {
          const decoded = decodeEntity(entity, raw.slice(cursor, semi + 1));
          for (const decodedChar of decoded) appendChar(decodedChar);
          cursor = semi + 1;
          continue;
        }
      }
    }
    appendChar(ch);
    cursor += 1;
  }

  const text = out.replace(/\s+$/, '');
  if (boundaries.length === 0 || text.length === 0) return { text };

  const sortedBoundaries = boundaries
    .map((boundary) => ({
      pos: Math.min(boundary.pos, text.length),
      ms: Math.max(0, boundary.ms),
    }))
    .sort((first, second) => first.pos - second.pos);
  const matches = Array.from(text.matchAll(/\S+/g));
  const words: AudiobookWordTiming[] = [];
  const explicitStarts: Array<number | null> = [];
  const wordWeights: number[] = [];
  let boundaryIndex = 0;
  for (const match of matches) {
    const charStart = match.index ?? 0;
    const charEnd = charStart + match[0].length;
    let explicitStart: number | null = null;
    for (let index = boundaryIndex; index < sortedBoundaries.length; index += 1) {
      const boundary = sortedBoundaries[index]!;
      if (boundary.pos <= charStart) {
        explicitStart = boundary.ms;
        boundaryIndex = index + 1;
      } else {
        break;
      }
    }
    words.push({
      text: match[0],
      startMs: cueStartMs,
      endMs: cueStartMs,
      charStart,
      charEnd,
    });
    explicitStarts.push(explicitStart);
    wordWeights.push(wordPauseWeight(match[0]));
  }

  const allocateStarts = (
    startIndex: number,
    endIndex: number,
    fromMs: number,
    toMs: number,
  ): void => {
    if (endIndex <= startIndex) return;
    const totalWeight =
      wordWeights.slice(startIndex, endIndex).reduce((sum, weight) => sum + weight, 0) || 1;
    const duration = Math.max(0, toMs - fromMs);
    let accumulated = 0;
    for (let index = startIndex; index < endIndex; index += 1) {
      const start = fromMs + Math.round((accumulated / totalWeight) * duration);
      words[index]!.startMs = Math.min(Math.max(cueStartMs, start), Math.max(cueStartMs, toMs));
      accumulated += wordWeights[index]!;
    }
  };

  const anchors: number[] = [];
  explicitStarts.forEach((start, index) => {
    if (start !== null) anchors.push(index);
  });

  if (anchors.length === 0) {
    for (const word of words) word.startMs = cueStartMs;
  } else {
    const firstAnchor = anchors[0]!;
    if (firstAnchor > 0) {
      allocateStarts(0, firstAnchor, cueStartMs, explicitStarts[firstAnchor]!);
    }
    for (let anchorPosition = 0; anchorPosition < anchors.length; anchorPosition += 1) {
      const anchor = anchors[anchorPosition]!;
      const nextAnchor = anchors[anchorPosition + 1];
      const fromMs = explicitStarts[anchor]!;
      const toMs = nextAnchor !== undefined ? explicitStarts[nextAnchor]! : cueEndMs;
      const endIndex = nextAnchor !== undefined ? nextAnchor : words.length;
      allocateStarts(anchor, endIndex, fromMs, toMs);
    }
  }

  for (let index = 0; index < words.length; index += 1) {
    const next = words[index + 1];
    const endMs = next ? next.startMs : cueEndMs;
    words[index]!.endMs = Math.round(Math.max(words[index]!.startMs, endMs));
  }
  return { text, words };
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
    const parsed = parseCueMarkup(lines.slice(timingIndex + 1).join(' '), startMs, endMs);
    if (parsed.text === '') continue;
    const cue: AudiobookCue = { startMs, endMs, text: parsed.text };
    if (parsed.words && parsed.words.length > 0) cue.words = parsed.words;
    cues.push(cue);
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

function wordPauseWeight(word: string): number {
  let weight = Math.max(1, word.length);
  for (const char of word) {
    if (char === ',' || char === ';' || char === ':') weight += 1;
    else if (char === '.' || char === '!' || char === '?') weight += 2;
  }
  return weight;
}

export function resolveCueWords(cue: AudiobookCue): AudiobookWordTiming[] {
  if (cue.words && cue.words.length > 0) return cue.words;
  const matches = Array.from(cue.text.matchAll(/\S+/g));
  if (matches.length === 0) return [];
  const weights = matches.map((match) => wordPauseWeight(match[0]));
  const totalWeight = weights.reduce((sum, weight) => sum + weight, 0) || 1;
  const duration = Math.max(0, cue.endMs - cue.startMs);
  let accumulated = 0;
  let cursor = cue.startMs;
  return matches.map((match, index) => {
    accumulated += weights[index]!;
    const isLast = index === matches.length - 1;
    const rawEnd = isLast
      ? cue.endMs
      : cue.startMs + Math.round((accumulated / totalWeight) * duration);
    const endMs = Math.max(cursor, Math.round(rawEnd));
    const word: AudiobookWordTiming = {
      text: match[0],
      startMs: Math.round(cursor),
      endMs,
      charStart: match.index ?? 0,
      charEnd: (match.index ?? 0) + match[0].length,
    };
    cursor = endMs;
    return word;
  });
}

export function findActiveWordIndex(
  words: readonly AudiobookWordTiming[],
  positionMs: number,
): number {
  for (let index = 0; index < words.length; index += 1) {
    const word = words[index]!;
    if (positionMs >= word.startMs && positionMs < word.endMs) return index;
    if (word.startMs === word.endMs && positionMs === word.startMs) return index;
  }
  return -1;
}
