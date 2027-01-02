import type { UnlistenFn } from '@tauri-apps/api/event';
import {
  cancelAudiobookTranscription,
  cancelTranscriptionModelDownload,
  cancelTranscriptionRuntimeDownload,
  deleteTranscriptionModel,
  downloadTranscriptionModel,
  downloadTranscriptionRuntime,
  getTranscriptionRuntimeStatus,
  listenTranscriptionProgress,
  listenTranscriptionRuntimeProgress,
  listTranscriptionModels,
  parseCommandError,
  transcribeAudiobookChapter,
} from '$lib/shared/api/audiobookTranscriptionApi';
import type {
  TranscribeAudiobookChapterInput,
  TranscriptionDownloadProgress,
  TranscriptionModelInfo,
  TranscriptionRuntimeProgress,
  TranscriptionRuntimeStatus,
} from '$lib/shared/types';
import {
  defaultTranscriptionModelDef,
  engineHasBuiltInRuntime,
  fallbackTranscriptionModels,
  readActiveTranscriptionModelId,
  transcriptionModelDef,
  writeActiveTranscriptionModelId,
} from './audiobookTranscription';

export const DEFAULT_TRANSCRIPTION_RUNTIME: TranscriptionRuntimeStatus = {
  installed: false,
  binaryPath: null,
  platform: '',
  arch: '',
  assetName: '',
  approxSizeBytes: 5_000_000,
  downloadUrl: '',
};

export interface AudiobookTranscriptionManagerPort {
  listModels(): Promise<TranscriptionModelInfo[]>;
  downloadModel(
    modelId: string,
    onProgress: (progress: TranscriptionDownloadProgress) => void,
  ): Promise<TranscriptionModelInfo>;
  cancelDownload(modelId: string): Promise<boolean>;
  deleteModel(modelId: string): Promise<TranscriptionModelInfo>;
  transcribeChapter(input: TranscribeAudiobookChapterInput): Promise<string>;
  cancelTranscription?(): Promise<boolean>;
  hasChapterTranscript?(bookId: string, trackIndex: number): Promise<boolean> | boolean;
  getRuntimeStatus?(): Promise<TranscriptionRuntimeStatus>;
  downloadRuntime?(
    onProgress: (progress: TranscriptionRuntimeProgress) => void,
  ): Promise<TranscriptionRuntimeStatus>;
  cancelRuntimeDownload?(): Promise<boolean>;
}

export type BatchTranscriptionProgress = {
  bookId: string;
  current: number;
  total: number;
  currentTrackIndex: number;
  cancelled: boolean;
};

export type TranscribeWholeBookOptions = {
  hasTranscript?: (trackIndex: number) => Promise<boolean> | boolean;
  onChapterTranscribed?: (trackIndex: number, vttContent: string) => Promise<void> | void;
};

export type BatchTranscriptionResult = {
  completed: number;
  failed: number;
  skipped: number;
  cancelled: boolean;
};

export function createTauriTranscriptionManagerPort(): AudiobookTranscriptionManagerPort {
  return {
    listModels: () => listTranscriptionModels(),
    downloadModel: async (modelId, onProgress) => {
      let unlisten: UnlistenFn | null = null;
      try {
        unlisten = await listenTranscriptionProgress((progress) => {
          if (progress.modelId === modelId) onProgress(progress);
        });
        return await downloadTranscriptionModel(modelId);
      } finally {
        unlisten?.();
      }
    },
    cancelDownload: (modelId) => cancelTranscriptionModelDownload(modelId),
    deleteModel: (modelId) => deleteTranscriptionModel(modelId),
    transcribeChapter: (input) => transcribeAudiobookChapter(input),
    cancelTranscription: () => cancelAudiobookTranscription(),
    getRuntimeStatus: () => getTranscriptionRuntimeStatus(),
    downloadRuntime: async (onProgress) => {
      let unlisten: UnlistenFn | null = null;
      try {
        unlisten = await listenTranscriptionRuntimeProgress(onProgress);
        return await downloadTranscriptionRuntime();
      } finally {
        unlisten?.();
      }
    },
    cancelRuntimeDownload: () => cancelTranscriptionRuntimeDownload(),
  };
}

function errorMessage(error: unknown): string {
  const parsed = parseCommandError(error);
  if (parsed && parsed.message.trim() !== '') return parsed.message;
  if (error instanceof Error && error.message.trim() !== '') return error.message;
  if (typeof error === 'string' && error.trim() !== '') return error;
  if (typeof error === 'object' && error !== null && 'message' in error) {
    const message = (error as { message?: unknown }).message;
    if (typeof message === 'string' && message.trim() !== '') return message;
  }
  return 'Transcription request failed';
}

export class AudiobookTranscriptionStore {
  models = $state<TranscriptionModelInfo[]>(fallbackTranscriptionModels());
  activeModelId = $state<string>(readActiveTranscriptionModelId());
  isLoading = $state(false);
  error = $state<string | null>(null);
  modelErrors = $state<Record<string, string | null>>({});
  progress = $state<Record<string, TranscriptionDownloadProgress | undefined>>({});
  runtime = $state<TranscriptionRuntimeStatus | null>(null);
  runtimeProgress = $state<TranscriptionRuntimeProgress | null>(null);
  runtimeError = $state<string | null>(null);
  isDownloadingRuntime = $state(false);
  batchProgress = $state<BatchTranscriptionProgress | null>(null);
  private readonly port: AudiobookTranscriptionManagerPort;
  private loadPromise: Promise<void> | null = null;
  private runtimePromise: Promise<boolean> | null = null;
  private batchCancelRequested = false;

  constructor(port: AudiobookTranscriptionManagerPort = createTauriTranscriptionManagerPort()) {
    this.port = port;
  }

  get activeModel(): TranscriptionModelInfo {
    return (
      this.models.find((model) => model.id === this.activeModelId) ??
      this.models.find((model) => model.default) ??
      this.models[0] ?? {
        ...defaultTranscriptionModelDef(),
        installed: false,
        localPath: null,
        installedBytes: 0,
      }
    );
  }

  get activeModelInstalled(): boolean {
    return this.activeModel.installed;
  }

  get activeModelProgress(): TranscriptionDownloadProgress | null {
    return this.progress[this.activeModelId] ?? null;
  }

  get whisperRuntimeReady(): boolean {
    return this.runtime?.installed === true;
  }

  get runtimeReady(): boolean {
    if (engineHasBuiltInRuntime(this.activeModel.engine)) return true;
    return this.runtime?.installed === true;
  }

  isRuntimeInstalledFor(modelId: string): boolean {
    const model = this.models.find((item) => item.id === modelId) ?? transcriptionModelDef(modelId);
    if (model && engineHasBuiltInRuntime(model.engine)) return true;
    return this.runtime?.installed === true;
  }

  get runtimePercent(): number {
    const progress = this.runtimeProgress;
    if (!progress || progress.totalBytes <= 0) return 0;
    return Math.min(100, Math.round((progress.bytesDownloaded / progress.totalBytes) * 100));
  }

  async loadModels(): Promise<void> {
    if (this.loadPromise) return this.loadPromise;
    this.isLoading = true;
    this.loadPromise = (async () => {
      try {
        const listed = await this.port.listModels();
        if (Array.isArray(listed) && listed.length > 0) {
          this.models = listed;
          if (!listed.some((model) => model.id === this.activeModelId)) {
            const fallback = listed.find((model) => model.default) ?? listed[0]!;
            this.activeModelId = fallback.id;
            writeActiveTranscriptionModelId(fallback.id);
          }
        }
        this.error = null;
      } catch (err) {
        this.error = errorMessage(err);
      } finally {
        this.isLoading = false;
        this.loadPromise = null;
      }
    })();
    return this.loadPromise;
  }

  setActiveModel(modelId: string): void {
    if (!transcriptionModelDef(modelId)) return;
    this.activeModelId = modelId;
    writeActiveTranscriptionModelId(modelId);
  }

  async loadRuntimeStatus(): Promise<void> {
    const getStatus = this.port.getRuntimeStatus;
    if (!getStatus) return;
    try {
      const status = await getStatus();
      if (status && typeof status.installed === 'boolean') {
        this.runtime = status;
        this.runtimeError = null;
      }
    } catch (err) {
      this.runtimeError = errorMessage(err);
    }
  }

  /**
   * Ensures the official precompiled whisper-cli runtime is available in
   * `<app_data>/bin/whisper/`. Concurrent calls share one download. Missing
   * runtime support on a legacy/test port resolves true so system binaries keep
   * working.
   */
  ensureRuntime(): Promise<boolean> {
    if (this.runtime?.installed === true) return Promise.resolve(true);
    if (this.runtimePromise) return this.runtimePromise;
    this.runtimePromise = (async () => {
      this.isDownloadingRuntime = true;
      this.runtimeError = null;
      try {
        if (this.port.getRuntimeStatus) {
          const current = await this.port.getRuntimeStatus();
          if (current && typeof current.installed === 'boolean') {
            this.runtime = current;
            if (current.installed) return true;
          }
        }
        if (!this.port.downloadRuntime) {
          return this.runtime?.installed ?? true;
        }
        this.runtimeProgress = {
          transferId: 'transcription:whisper-cli-runtime',
          bytesDownloaded: 0,
          totalBytes:
            this.runtime?.approxSizeBytes ?? DEFAULT_TRANSCRIPTION_RUNTIME.approxSizeBytes,
          fraction: 0,
          phase: 'progress',
        };
        const status = await this.port.downloadRuntime((progress) => {
          this.runtimeProgress = progress;
        });
        if (status && typeof status.installed === 'boolean') {
          this.runtime = status;
        } else if (this.runtime) {
          this.runtime = { ...this.runtime, installed: true };
        }
        this.runtimeProgress = {
          transferId: 'transcription:whisper-cli-runtime',
          bytesDownloaded: this.runtime?.approxSizeBytes ?? 0,
          totalBytes: this.runtime?.approxSizeBytes ?? 0,
          fraction: 1,
          phase: 'completed',
        };
        return this.runtime?.installed ?? true;
      } catch (err) {
        const message = errorMessage(err);
        this.runtimeError = message;
        if (this.runtimeProgress) {
          this.runtimeProgress = {
            ...this.runtimeProgress,
            phase: message.includes('CANCELLED') ? 'cancelled' : 'failed',
          };
        }
        return false;
      } finally {
        this.isDownloadingRuntime = false;
        this.runtimePromise = null;
      }
    })();
    return this.runtimePromise;
  }

  async downloadRuntime(): Promise<boolean> {
    return this.ensureRuntime();
  }

  async cancelRuntimeDownload(): Promise<void> {
    try {
      await this.port.cancelRuntimeDownload?.();
    } catch (err) {
      this.runtimeError = errorMessage(err);
    }
  }

  /** Ensures the whisper runtime plus the transcription model are ready. */
  async ensureTranscriptionReady(modelId: string): Promise<boolean> {
    const model = transcriptionModelDef(modelId);
    if (!model) return false;
    if (model.engine === 'whisper') {
      await this.ensureRuntime();
    }
    const current = this.models.find((item) => item.id === modelId);
    if (!current?.installed) {
      await this.downloadModel(modelId, true);
    }
    return this.models.find((item) => item.id === modelId)?.installed === true;
  }

  async downloadModel(modelId: string, skipRuntime = false): Promise<void> {
    const modelDef = transcriptionModelDef(modelId);
    if (!modelDef) return;
    if (modelDef.engine === 'whisper' && !skipRuntime) {
      await this.ensureRuntime();
    }
    if (this.progress[modelId]?.phase === 'progress') return;
    if (this.progress[modelId]) {
      const next = { ...this.progress };
      delete next[modelId];
      this.progress = next;
    }
    this.modelErrors = { ...this.modelErrors, [modelId]: null };
    try {
      const info = await this.port.downloadModel(modelId, (progress) => {
        this.progress = { ...this.progress, [modelId]: progress };
      });
      this.replaceModel(info);
      this.progress = {
        ...this.progress,
        [modelId]: {
          modelId,
          transferId: `transcription:${modelId}`,
          bytesDownloaded: info.installedBytes || info.approxSizeBytes,
          totalBytes: info.installedBytes || info.approxSizeBytes,
          fraction: 1,
          phase: 'completed',
        },
      };
      this.error = null;
    } catch (err) {
      const message = errorMessage(err);
      this.modelErrors = { ...this.modelErrors, [modelId]: message };
      const current = this.progress[modelId];
      this.progress = {
        ...this.progress,
        [modelId]: {
          modelId,
          transferId: current?.transferId ?? `transcription:${modelId}`,
          bytesDownloaded: current?.bytesDownloaded ?? 0,
          totalBytes: current?.totalBytes ?? 0,
          fraction: current?.fraction ?? 0,
          phase: message.includes('CANCELLED') ? 'cancelled' : 'failed',
        },
      };
    }
  }

  async cancelDownload(modelId: string): Promise<void> {
    try {
      await this.port.cancelDownload(modelId);
    } catch (err) {
      this.modelErrors = { ...this.modelErrors, [modelId]: errorMessage(err) };
    }
  }

  async deleteModel(modelId: string): Promise<void> {
    if (!transcriptionModelDef(modelId)) return;
    try {
      const info = await this.port.deleteModel(modelId);
      this.replaceModel(info);
      const next = { ...this.progress };
      delete next[modelId];
      this.progress = next;
      this.modelErrors = { ...this.modelErrors, [modelId]: null };
      this.error = null;
    } catch (err) {
      this.modelErrors = { ...this.modelErrors, [modelId]: errorMessage(err) };
    }
  }

  transcribeChapter(input: TranscribeAudiobookChapterInput): Promise<string> {
    return this.port.transcribeChapter(input);
  }

  cancelTranscription(): Promise<boolean> {
    return Promise.resolve(this.port.cancelTranscription?.() ?? false).catch(() => false);
  }

  cancelBatchTranscription(): void {
    this.batchCancelRequested = true;
    if (this.batchProgress) {
      this.batchProgress = { ...this.batchProgress, cancelled: true };
    }
    void this.cancelTranscription();
  }

  async transcribeWholeBook(
    bookId: string,
    trackIndices: ReadonlyArray<number>,
    modelId: string,
    language: string | null = null,
    options?: TranscribeWholeBookOptions,
  ): Promise<BatchTranscriptionResult> {
    if (this.batchProgress !== null) {
      return { completed: 0, failed: 0, skipped: 0, cancelled: false };
    }
    const uniqueIndices = [...new Set(trackIndices)];
    const checkHasTranscript =
      options?.hasTranscript ??
      (this.port.hasChapterTranscript
        ? (trackIndex: number) => this.port.hasChapterTranscript!(bookId, trackIndex)
        : null);

    const pending: number[] = [];
    let skipped = 0;
    for (const trackIndex of uniqueIndices) {
      let alreadyExists = false;
      if (checkHasTranscript) {
        try {
          alreadyExists = Boolean(await checkHasTranscript(trackIndex));
        } catch {
          alreadyExists = false;
        }
      }
      if (alreadyExists) {
        skipped += 1;
      } else {
        pending.push(trackIndex);
      }
    }

    if (pending.length === 0) {
      return { completed: 0, failed: 0, skipped, cancelled: false };
    }

    this.batchCancelRequested = false;
    let completed = 0;
    let failed = 0;
    let cancelled = false;
    this.batchProgress = {
      bookId,
      current: 0,
      total: pending.length,
      currentTrackIndex: pending[0]!,
      cancelled: false,
    };

    try {
      for (let i = 0; i < pending.length; i += 1) {
        if (this.batchCancelRequested || this.batchProgress?.cancelled) {
          cancelled = true;
          break;
        }
        const trackIndex = pending[i]!;
        this.batchProgress = {
          bookId,
          current: i,
          total: pending.length,
          currentTrackIndex: trackIndex,
          cancelled: false,
        };
        try {
          const vtt = await this.port.transcribeChapter({
            bookId,
            trackIndex,
            modelId,
            language,
          });
          if (this.batchCancelRequested || this.batchProgress?.cancelled) {
            cancelled = true;
            break;
          }
          await options?.onChapterTranscribed?.(trackIndex, vtt);
          completed += 1;
        } catch {
          if (this.batchCancelRequested || this.batchProgress?.cancelled) {
            cancelled = true;
            break;
          }
          failed += 1;
        }
        if (!this.batchCancelRequested && !this.batchProgress?.cancelled) {
          this.batchProgress = {
            bookId,
            current: i + 1,
            total: pending.length,
            currentTrackIndex: trackIndex,
            cancelled: false,
          };
        }
      }
    } finally {
      this.batchProgress = null;
      this.batchCancelRequested = false;
    }

    return { completed, failed, skipped, cancelled };
  }

  private replaceModel(info: TranscriptionModelInfo): void {
    this.models = this.models.map((model) => (model.id === info.id ? info : model));
  }
}

export const audiobookTranscriptionStore = new AudiobookTranscriptionStore();
