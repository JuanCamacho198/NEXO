export type TranscriptionEngineName = 'whisper' | 'parakeet' | 'tinyasr' | (string & {});

export type TranscriptionModelDef = {
  id: string;
  engine: TranscriptionEngineName;
  label: string;
  approxSizeBytes: number;
  languages: string[];
  downloadUrl: string;
  default: boolean;
};

export type TranscriptionModelInfo = TranscriptionModelDef & {
  installed: boolean;
  localPath: string | null;
  installedBytes: number;
};

export type TranscriptionDownloadPhase = 'progress' | 'completed' | 'failed' | 'cancelled';

export type TranscriptionDownloadProgress = {
  modelId: string;
  transferId: string;
  bytesDownloaded: number;
  totalBytes: number;
  fraction: number;
  phase: TranscriptionDownloadPhase;
};

export type TranscriptionRuntimeStatus = {
  installed: boolean;
  binaryPath: string | null;
  platform: string;
  arch: string;
  assetName: string;
  approxSizeBytes: number;
  downloadUrl: string;
};

export type TranscriptionRuntimeProgress = {
  transferId: string;
  bytesDownloaded: number;
  totalBytes: number;
  fraction: number;
  phase: TranscriptionDownloadPhase;
};

export type TranscribeAudiobookChapterInput = {
  bookId: string;
  trackIndex: number;
  modelId: string;
  language?: string | null;
};

export type AudiobookTranscriptSyncRow = {
  userId: string;
  bookId: string;
  trackIndex: number;
  vttContent: string;
  engine: string;
  modelId: string;
  language: string | null;
  updatedAt: string;
};
