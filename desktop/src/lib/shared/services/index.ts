export { BulkImportService, type BulkImportProgress } from './BulkImportService';
export { SyncService } from './SyncService';
export {
  extractPdfMetadata,
  generatePdfFirstPageThumbnail,
  type PdfMetadata,
} from './pdfThumbnail';
export {
  pickFile,
  pickFiles,
  pickFolder,
  type FilePickerResult,
  type FolderPickerResult,
} from './FilePicker';
export {
  importBook,
  getFileBytes,
  type BookImportInput,
  type BookDto,
  type ImportProgress,
} from './BookImportService';
export type { StorageProvider } from './storage/StorageProvider';
export { GDriveProvider } from './storage/GDriveProvider';
export {
  getDriveUsage,
  DRIVE_USAGE_CACHE_TTL_MS,
  type DriveUsage,
  type DriveUsageReader,
} from './storage/DriveUsageService';
export * from './catalog';
export { DriveColdBackupService } from './DriveColdBackupService';
export {
  extractEpubImportMetadata,
  extractEpubMetadataFromBytes,
  parseOpfDirectly,
  type ImportEpubMetadata,
} from './epubImportMetadata';
export {
  inferGenreFromText,
  KEYWORD_TABLE,
  UNCLASSIFIED_GENRE,
  type CanonicalGenre,
  type ConcreteCanonicalGenre,
} from './genreHeuristic';
export { fromCfi, derivePage, parseSpineIndex } from './LocatorCodec';
export type { CanonicalLocator, LocatorLocations } from './LocatorCodec';
export {
  registerSupabaseCallbackHandler,
  restoreSession,
  readStoredSession,
  signInAnonymously,
  signInWithGoogle,
  signOut,
} from './SupabaseAuthService';
export {
  abandonCode,
  completePasswordReset,
  isPasswordValid,
  sendCode,
  signInWithEmail,
  signUpWithEmail,
  toEmailAuthError,
  verifyCode,
  type EmailAuthErrorCode,
} from './EmailAuthService';
export { isAnonymousSession } from './anonymousSession';
export type { SupabaseSessionData } from '$lib/shared/stores/AuthState.svelte';
export {
  beginDriveConnect,
  consumeDriveAuthResult,
  disconnectDrive,
  DriveConfigError,
  DriveOAuthError,
  getDriveAccessToken,
  isDriveAuthorized,
  parseDriveCallbackUrl,
  refreshDriveAccessToken,
  type DriveAuthResult,
  type DriveCallbackErrorCode,
  type DriveConfigErrorCode,
} from './DriveConnectService';
export {
  markDriveDeclined,
  shouldShowDrivePrompt,
  type DrivePromptInput,
} from './driveConnectPromptGate';
