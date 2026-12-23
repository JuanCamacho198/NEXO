import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
import { parseAudiobookCues, type AudiobookCue } from './audiobookCueParser';
import type { AudiobookPlayerStore } from './audiobookPlayerStore.svelte';

export type AudiobookTranscriptPort = {
  fileExists(path: string): Promise<boolean>;
  readText(path: string): Promise<string>;
};

export type AudiobookTranscriptBook = {
  id: string;
  filePath: string;
};

const defaultLibraryAdapter = new TauriLibraryAdapter();
const defaultPort: AudiobookTranscriptPort = {
  fileExists: (path) => defaultLibraryAdapter.fileExists(path),
  readText: async (path) => {
    const bytes = await defaultLibraryAdapter.getFileBytes(path);
    return new TextDecoder().decode(bytes);
  },
};

function transcriptDirectory(filePath: string): string {
  const normalized = filePath.replace(/\\/g, '/').replace(/\/+$/, '');
  if (/\.(mp3|m4b|m4a|wav|ogg|flac)$/i.test(normalized)) {
    const slash = normalized.lastIndexOf('/');
    return slash > 0 ? normalized.slice(0, slash) : normalized;
  }
  return normalized;
}

function safeStem(raw: string): string {
  return raw
    .trim()
    .replace(/[<>:"/\\|?*\u0000-\u001f]/g, '_')
    .replace(/\s+/g, '_')
    .replace(/_+/g, '_')
    .replace(/^_+|_+$/g, '');
}

function candidateTranscriptPaths(
  book: AudiobookTranscriptBook,
  track: { fileName: string; title: string } | null,
): string[] {
  const directory = transcriptDirectory(book.filePath);
  if (directory === '') return [];
  const stems = new Set<string>();
  if (track) {
    const fileStem = track.fileName.replace(/\.[a-z0-9]+$/i, '');
    const titleStem = safeStem(track.title);
    if (fileStem.trim() !== '') stems.add(safeStem(fileStem));
    if (titleStem !== '') stems.add(titleStem);
  }
  const candidates: string[] = [];
  for (const stem of stems) {
    candidates.push(
      `${directory}/${stem}.vtt`,
      `${directory}/${stem}.txt`,
      `${directory}/transcripts/${stem}.vtt`,
      `${directory}/transcripts/${stem}.txt`,
      `${directory}/subtitles/${stem}.vtt`,
      `${directory}/captions/${stem}.vtt`,
    );
  }
  candidates.push(`${directory}/transcript.vtt`, `${directory}/transcript.txt`);
  return [...new Set(candidates)];
}

export function useAudiobookTranscript(params: {
  getBook: () => AudiobookTranscriptBook | null;
  getPlayer: () => AudiobookPlayerStore;
  getPort?: () => AudiobookTranscriptPort | undefined;
}): {
  readonly cues: AudiobookCue[];
  readonly transcriptSource: string | null;
  readonly transcriptError: string | null;
  loadTranscriptFile(file: File): Promise<void>;
} {
  function resolvePort(): AudiobookTranscriptPort {
    return params.getPort?.() ?? defaultPort;
  }

  let cues = $state<AudiobookCue[]>([]);
  let transcriptSource = $state<string | null>(null);
  let transcriptError = $state<string | null>(null);
  let requestToken = 0;
  let lastBookId: string | null = null;
  const manualCues = new Map<string, { cues: AudiobookCue[]; source: string }>();

  function durationOf(player: AudiobookPlayerStore): number {
    return Math.max(0, player.durationMs || player.currentTrack?.durationMs || 0);
  }

  async function loadSidecar(
    book: AudiobookTranscriptBook,
    track: { fileName: string; title: string } | null,
    durationMs: number,
    token: number,
  ): Promise<void> {
    const candidates = candidateTranscriptPaths(book, track);
    const port = resolvePort();
    for (const candidate of candidates) {
      let exists = false;
      try {
        exists = await port.fileExists(candidate);
      } catch {
        exists = false;
      }
      if (!exists) continue;
      try {
        const text = await port.readText(candidate);
        const parsed = parseAudiobookCues(text, { durationMs });
        if (token !== requestToken) return;
        if (parsed.length > 0) {
          cues = parsed;
          transcriptSource = candidate;
          transcriptError = null;
          return;
        }
      } catch {
        // Try the next candidate; a broken sidecar never blocks the panel.
      }
    }
    if (token !== requestToken) return;
    cues = [];
    transcriptSource = null;
    transcriptError = null;
  }

  $effect(() => {
    const book = params.getBook();
    const player = params.getPlayer();
    const bookId = book?.id ?? null;
    const filePath = book?.filePath?.trim() ?? '';
    const track = player.currentTrack;
    const trackIndex = player.currentTrackIndex;
    const trackKey = track ? `${track.id}|${track.fileName}|${track.title}` : '';
    const durationMs = durationOf(player);
    void trackKey;
    if (bookId !== lastBookId) {
      lastBookId = bookId;
      manualCues.clear();
      requestToken += 1;
      cues = [];
      transcriptSource = null;
      transcriptError = null;
    }
    if (!bookId) return;
    const manualKey = `${bookId}:${trackIndex}`;
    const manual = manualCues.get(manualKey);
    if (manual) {
      cues = manual.cues;
      transcriptSource = manual.source;
      transcriptError = null;
      return;
    }
    if (filePath === '' || !track) {
      cues = [];
      transcriptSource = null;
      return;
    }
    const token = ++requestToken;
    void loadSidecar({ id: bookId, filePath }, track, durationMs, token);
  });

  async function loadTranscriptFile(file: File): Promise<void> {
    const player = params.getPlayer();
    const bookId = params.getBook()?.id ?? null;
    if (!bookId) return;
    requestToken += 1;
    try {
      const text = await file.text();
      const parsed = parseAudiobookCues(text, { durationMs: durationOf(player) });
      if (parsed.length === 0) {
        transcriptError = 'EMPTY_TRANSCRIPT';
        return;
      }
      const key = `${bookId}:${player.currentTrackIndex}`;
      manualCues.set(key, { cues: parsed, source: file.name });
      cues = parsed;
      transcriptSource = file.name;
      transcriptError = null;
    } catch {
      transcriptError = 'TRANSCRIPT_READ_FAILED';
    }
  }

  return {
    get cues() {
      return cues;
    },
    get transcriptSource() {
      return transcriptSource;
    },
    get transcriptError() {
      return transcriptError;
    },
    loadTranscriptFile,
  };
}
