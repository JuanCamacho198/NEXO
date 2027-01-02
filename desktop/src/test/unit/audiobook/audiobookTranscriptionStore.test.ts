import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  AudiobookTranscriptionStore,
  type AudiobookTranscriptionManagerPort,
} from '$lib/features/audiobook/audiobookTranscriptionStore.svelte';
import {
  defaultTranscriptionModelDef,
  fallbackTranscriptionModels,
  normalizeTranscriptionLanguage,
  transcriptionModelDef,
} from '$lib/features/audiobook/audiobookTranscription';
import type {
  TranscriptionModelInfo,
  TranscriptionRuntimeProgress,
  TranscriptionRuntimeStatus,
} from '$lib/shared/types';

function installedWhisperModel(): TranscriptionModelInfo {
  const def = defaultTranscriptionModelDef();
  return { ...def, installed: true, localPath: '/models/ggml-base.bin', installedBytes: 1000 };
}

function runtimeStatus(installed: boolean): TranscriptionRuntimeStatus {
  return {
    installed,
    binaryPath: installed ? '/app/bin/whisper/whisper-cli.exe' : null,
    platform: 'windows',
    arch: 'x64',
    assetName: 'whisper-bin-x64.zip',
    approxSizeBytes: 5_000_000,
    downloadUrl:
      'https://github.com/ggml-org/whisper.cpp/releases/download/v1.9.2/whisper-bin-x64.zip',
  };
}

function fakePort(overrides: Partial<AudiobookTranscriptionManagerPort> = {}) {
  const base: AudiobookTranscriptionManagerPort = {
    listModels: vi.fn(async () => fallbackTranscriptionModels()),
    downloadModel: vi.fn(async () => installedWhisperModel()),
    cancelDownload: vi.fn(async () => true),
    deleteModel: vi.fn(async () => fallbackTranscriptionModels()[0]!),
    transcribeChapter: vi.fn(async () => 'WEBVTT\n'),
    getRuntimeStatus: vi.fn(async () => runtimeStatus(false)),
    downloadRuntime: vi.fn(async (onProgress) => {
      const progress: TranscriptionRuntimeProgress = {
        transferId: 'transcription:whisper-cli-runtime',
        bytesDownloaded: 2_500_000,
        totalBytes: 5_000_000,
        fraction: 0.5,
        phase: 'progress',
      };
      onProgress(progress);
      return runtimeStatus(true);
    }),
    cancelRuntimeDownload: vi.fn(async () => true),
    ...overrides,
  };
  return base;
}

describe('AudiobookTranscriptionStore runtime status', () => {
  beforeEach(() => {
    globalThis.localStorage?.clear();
  });

  it('loads the runtime status and reports ready when installed', async () => {
    const port = fakePort({ getRuntimeStatus: vi.fn(async () => runtimeStatus(true)) });
    const store = new AudiobookTranscriptionStore(port);
    expect(store.runtimeReady).toBe(false);

    await store.loadRuntimeStatus();

    expect(store.runtimeReady).toBe(true);
    expect(store.runtime?.binaryPath).toContain('whisper-cli.exe');
    expect(store.runtimeError).toBeNull();
    expect(store.isDownloadingRuntime).toBe(false);
  });

  it('auto-downloads the whisper runtime once when downloading Whisper Base', async () => {
    const port = fakePort();
    const store = new AudiobookTranscriptionStore(port);
    await store.loadModels();

    await store.downloadModel('whisper-base-q5_0');

    expect(port.downloadRuntime).toHaveBeenCalledTimes(1);
    expect(port.downloadModel).toHaveBeenCalledWith('whisper-base-q5_0', expect.any(Function));
    expect(store.runtimeReady).toBe(true);
    expect(store.runtimeProgress?.phase).toBe('completed');
    expect(store.isDownloadingRuntime).toBe(false);
    expect(store.runtimeError).toBeNull();
    expect(store.models.find((model) => model.id === 'whisper-base-q5_0')?.installed).toBe(true);
  });

  it('skips the runtime download when the runtime is already ready', async () => {
    const port = fakePort({ getRuntimeStatus: vi.fn(async () => runtimeStatus(true)) });
    const store = new AudiobookTranscriptionStore(port);

    const ready = await store.ensureRuntime();

    expect(ready).toBe(true);
    expect(port.downloadRuntime).not.toHaveBeenCalled();
  });

  it('surfaces runtime download failures without leaving downloading state stuck', async () => {
    const port = fakePort({
      downloadRuntime: vi.fn(async () => {
        throw new Error('AUDIOBOOK_TRANSCRIPTION_NETWORK');
      }),
    });
    const store = new AudiobookTranscriptionStore(port);

    const ready = await store.ensureRuntime();

    expect(ready).toBe(false);
    expect(store.runtimeReady).toBe(false);
    expect(store.runtimeError).toContain('AUDIOBOOK_TRANSCRIPTION_NETWORK');
    expect(store.runtimeProgress?.phase).toBe('failed');
    expect(store.isDownloadingRuntime).toBe(false);
  });

  it('deduplicates concurrent runtime download requests', async () => {
    let resolveRuntime!: (status: TranscriptionRuntimeStatus) => void;
    const port = fakePort({
      downloadRuntime: vi.fn(
        () =>
          new Promise<TranscriptionRuntimeStatus>((resolve) => {
            resolveRuntime = resolve;
          }),
      ),
    });
    const store = new AudiobookTranscriptionStore(port);

    const first = store.ensureRuntime();
    const second = store.ensureRuntime();
    await Promise.resolve();
    await Promise.resolve();
    expect(port.downloadRuntime).toHaveBeenCalledTimes(1);
    resolveRuntime(runtimeStatus(true));

    expect(await first).toBe(true);
    expect(await second).toBe(true);
    expect(store.runtimeReady).toBe(true);
  });

  it('ensures runtime and model together for one-click transcription', async () => {
    const port = fakePort();
    const store = new AudiobookTranscriptionStore(port);
    await store.loadModels();

    const ready = await store.ensureTranscriptionReady('whisper-base-q5_0');

    expect(ready).toBe(true);
    expect(port.downloadRuntime).toHaveBeenCalledTimes(1);
    expect(port.downloadModel).toHaveBeenCalledTimes(1);
    expect(store.runtimeReady).toBe(true);
    expect(store.models.find((model) => model.id === 'whisper-base-q5_0')?.installed).toBe(true);
  });

  it('extracts human-readable message from serialized CommandError JSON on download failure', async () => {
    const port = fakePort({
      getRuntimeStatus: vi.fn(async () => runtimeStatus(true)),
      downloadModel: vi.fn(async () => {
        throw JSON.stringify({
          code: 'AUDIOBOOK_TRANSCRIPTION_HTTP_404',
          message: 'AUDIOBOOK_TRANSCRIPTION_HTTP_404: Model download failed with HTTP 404',
          recoverable: false,
        });
      }),
    });
    const store = new AudiobookTranscriptionStore(port);
    await store.loadModels();

    await store.downloadModel('whisper-base-q5_0');

    expect(store.modelErrors['whisper-base-q5_0']).toBe(
      'AUDIOBOOK_TRANSCRIPTION_HTTP_404: Model download failed with HTTP 404',
    );
  });

  it('reports TinyASR runtime always ready without downloading whisper-cli', async () => {
    const tinyDef = transcriptionModelDef('tinyasr-en-es-it-pt')!;
    const installedTiny: TranscriptionModelInfo = {
      ...tinyDef,
      installed: true,
      localPath: '/models/tinyasr-en-es-it-pt',
      installedBytes: 38_731_524,
    };
    const port = fakePort({
      getRuntimeStatus: vi.fn(async () => runtimeStatus(false)),
      downloadModel: vi.fn(async () => installedTiny),
    });
    const store = new AudiobookTranscriptionStore(port);
    await store.loadModels();
    await store.loadRuntimeStatus();

    expect(store.runtimeReady).toBe(false);
    expect(store.isRuntimeInstalledFor('tinyasr-en-es-it-pt')).toBe(true);

    store.setActiveModel('tinyasr-en-es-it-pt');
    expect(store.runtimeReady).toBe(true);
    expect(store.whisperRuntimeReady).toBe(false);

    const ready = await store.ensureTranscriptionReady('tinyasr-en-es-it-pt');
    expect(ready).toBe(true);
    expect(port.downloadRuntime).not.toHaveBeenCalled();
    expect(port.downloadModel).toHaveBeenCalledWith('tinyasr-en-es-it-pt', expect.any(Function));
    expect(store.activeModelInstalled).toBe(true);
  });

  it('normalizes book language tags for TinyASR supported languages', () => {
    const langs = ['en', 'es', 'it', 'pt'];
    expect(normalizeTranscriptionLanguage('es-MX', langs)).toBe('es');
    expect(normalizeTranscriptionLanguage('pt_BR', langs)).toBe('pt');
    expect(normalizeTranscriptionLanguage('it', langs)).toBe('it');
    expect(normalizeTranscriptionLanguage('EN-us', langs)).toBe('en');
    expect(normalizeTranscriptionLanguage('fr', langs)).toBeNull();
    expect(normalizeTranscriptionLanguage('', langs)).toBeNull();
  });
});

describe('AudiobookTranscriptionStore batch transcription', () => {
  beforeEach(() => {
    globalThis.localStorage?.clear();
  });

  it('transcribes pending chapters sequentially, skips existing ones, and continues on chapter failure', async () => {
    const transcribed: Array<{ trackIndex: number; vtt: string }> = [];
    const port = fakePort({
      transcribeChapter: vi.fn(async (input) => {
        if (input.trackIndex === 2) {
          throw new Error('CHAPTER_2_FAILED');
        }
        return `WEBVTT\n\n00:00:00.000 --> 00:00:02.000\nChapter ${input.trackIndex}\n`;
      }),
    });
    const store = new AudiobookTranscriptionStore(port);

    const result = await store.transcribeWholeBook(
      'book-1',
      [0, 1, 2, 3],
      'whisper-base-q5_0',
      'es',
      {
        hasTranscript: (trackIndex) => trackIndex === 1,
        onChapterTranscribed: (trackIndex, vtt) => {
          transcribed.push({ trackIndex, vtt });
        },
      },
    );

    expect(result).toEqual({ completed: 2, failed: 1, skipped: 1, cancelled: false });
    expect(store.batchProgress).toBeNull();
    expect(port.transcribeChapter).toHaveBeenCalledTimes(3);
    expect(port.transcribeChapter).toHaveBeenNthCalledWith(1, {
      bookId: 'book-1',
      trackIndex: 0,
      modelId: 'whisper-base-q5_0',
      language: 'es',
    });
    expect(port.transcribeChapter).toHaveBeenNthCalledWith(2, {
      bookId: 'book-1',
      trackIndex: 2,
      modelId: 'whisper-base-q5_0',
      language: 'es',
    });
    expect(port.transcribeChapter).toHaveBeenNthCalledWith(3, {
      bookId: 'book-1',
      trackIndex: 3,
      modelId: 'whisper-base-q5_0',
      language: 'es',
    });
    expect(transcribed.map((item) => item.trackIndex)).toEqual([0, 3]);
  });

  it('stops cleanly and invokes native cancelTranscription when cancelBatchTranscription is called mid-run', async () => {
    let resolveFirst!: (vtt: string) => void;
    const cancelTranscription = vi.fn().mockResolvedValue(true);
    const port = fakePort({
      cancelTranscription,
      transcribeChapter: vi.fn(
        (input) =>
          new Promise<string>((resolve) => {
            if (input.trackIndex === 0) {
              resolveFirst = resolve;
            } else {
              resolve('WEBVTT\n');
            }
          }),
      ),
    });
    const store = new AudiobookTranscriptionStore(port);
    const onChapterTranscribed = vi.fn();

    const promise = store.transcribeWholeBook('book-1', [0, 1, 2], 'whisper-base-q5_0', 'en', {
      onChapterTranscribed,
    });

    await Promise.resolve();
    expect(store.batchProgress).toEqual({
      bookId: 'book-1',
      current: 0,
      total: 3,
      currentTrackIndex: 0,
      cancelled: false,
    });

    store.cancelBatchTranscription();
    expect(store.batchProgress?.cancelled).toBe(true);
    expect(cancelTranscription).toHaveBeenCalledTimes(1);

    resolveFirst('WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nDone\n');
    const result = await promise;

    expect(result).toEqual({ completed: 0, failed: 0, skipped: 0, cancelled: true });
    expect(store.batchProgress).toBeNull();
    expect(port.transcribeChapter).toHaveBeenCalledTimes(1);
    expect(onChapterTranscribed).not.toHaveBeenCalled();
  });
});
