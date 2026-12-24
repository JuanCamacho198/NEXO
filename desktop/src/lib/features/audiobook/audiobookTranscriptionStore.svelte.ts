import type { UnlistenFn } from '@tauri-apps/api/event';
import {
  cancelTranscriptionModelDownload,
  deleteTranscriptionModel,
  downloadTranscriptionModel,
  listenTranscriptionProgress,
  listTranscriptionModels,
  transcribeAudiobookChapter,
} from '$lib/shared/api/audiobookTranscriptionApi';
import type {
  TranscribeAudiobookChapterInput,
  TranscriptionDownloadProgress,
  TranscriptionModelInfo,
} from '$lib/shared/types';
import {
  defaultTranscriptionModelDef,
  fallbackTranscriptionModels,
  readActiveTranscriptionModelId,
  transcriptionModelDef,
  writeActiveTranscriptionModelId,
} from './audiobookTranscription';

export interface AudiobookTranscriptionManagerPort {
  listModels(): Promise<TranscriptionModelInfo[]>;
  downloadModel(
    modelId: string,
    onProgress: (progress: TranscriptionDownloadProgress) => void,
  ): Promise<TranscriptionModelInfo>;
  cancelDownload(modelId: string): Promise<boolean>;
  deleteModel(modelId: string): Promise<TranscriptionModelInfo>;
  transcribeChapter(input: TranscribeAudiobookChapterInput): Promise<string>;
}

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
  };
}

function errorMessage(error: unknown): string {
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
  private readonly port: AudiobookTranscriptionManagerPort;
  private loadPromise: Promise<void> | null = null;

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

  async downloadModel(modelId: string): Promise<void> {
    if (!transcriptionModelDef(modelId)) return;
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

  private replaceModel(info: TranscriptionModelInfo): void {
    this.models = this.models.map((model) => (model.id === info.id ? info : model));
  }
}

export const audiobookTranscriptionStore = new AudiobookTranscriptionStore();
