import { getCurrentWebview, type DragDropEvent } from '@tauri-apps/api/webview';
import { importSourceFormatFromFileName, isAudiobookFileName } from '$lib/shared/books/bookFormat';
import type { FilePickerResult } from '$lib/shared/services/FilePicker';
import { logger } from '$lib/shared/logger/Logger';

export type DragDropOverlayState = {
  active: boolean;
  supported: boolean;
  fileCount: number;
};

export type ClassifiedDroppedPaths = {
  /** Single-file books (`.epub`, `.pdf`, `.fb2`, `.fb2.zip`, `.mobi`, `.azw3`, `.prc`, `.txt`, `.md`, `.html`) and single `.m4b` audiobooks. */
  bookFiles: FilePickerResult[];
  /** Multi-track audio files (e.g. `.mp3`) grouped to import as one audiobook. */
  groupedAudioFiles: FilePickerResult[];
  /** Paths with unsupported extensions (e.g. `.docx`, plain `.zip`). */
  unsupportedFiles: FilePickerResult[];
  /** True when at least one dropped path is importable. */
  hasSupportedFiles: boolean;
};

export function fileNameFromPath(filePath: string): string {
  const trimmed = filePath.trim().replace(/[\\/]+$/, '');
  const parts = trimmed.split(/[\\/]/);
  return parts[parts.length - 1] ?? trimmed;
}

export function classifyDroppedPaths(paths: readonly string[]): ClassifiedDroppedPaths {
  const bookFiles: FilePickerResult[] = [];
  const groupedAudioFiles: FilePickerResult[] = [];
  const unsupportedFiles: FilePickerResult[] = [];

  for (const rawPath of paths) {
    const path = rawPath.trim();
    if (!path) continue;
    const name = fileNameFromPath(path);
    const format = importSourceFormatFromFileName(name);
    if (format === null) {
      unsupportedFiles.push({ path, name });
      continue;
    }
    if (format === 'audiobook' && isAudiobookFileName(name)) {
      const lower = name.toLowerCase();
      if (lower.endsWith('.m4b')) {
        bookFiles.push({ path, name });
      } else {
        groupedAudioFiles.push({ path, name });
      }
      continue;
    }
    bookFiles.push({ path, name });
  }

  return {
    bookFiles,
    groupedAudioFiles,
    unsupportedFiles,
    hasSupportedFiles: bookFiles.length > 0 || groupedAudioFiles.length > 0,
  };
}

export type DragDropSubscriptionSource = {
  onDragDropEvent: (handler: (event: { payload: DragDropEvent }) => void) => Promise<() => void>;
};

export type FileDropImportOptions = {
  onStateChange: (state: DragDropOverlayState) => void;
  onDropPaths: (paths: string[]) => void;
  /** Optional injection point for unit tests; defaults to Tauri's current webview. */
  webview?: DragDropSubscriptionSource;
};

export async function installFileDropImport(options: FileDropImportOptions): Promise<() => void> {
  const { onStateChange, onDropPaths } = options;

  let target: DragDropSubscriptionSource;
  if (options.webview) {
    target = options.webview;
  } else {
    try {
      target = getCurrentWebview();
    } catch {
      // Running in a plain browser environment (e.g. Vitest / Playwright without Tauri).
      return () => {};
    }
  }

  let lastState: DragDropOverlayState = { active: false, supported: true, fileCount: 0 };

  const emitState = (next: DragDropOverlayState): void => {
    if (
      lastState.active === next.active &&
      lastState.supported === next.supported &&
      lastState.fileCount === next.fileCount
    ) {
      return;
    }
    lastState = next;
    onStateChange(next);
  };

  try {
    return await target.onDragDropEvent((event) => {
      const payload = event.payload;
      if (payload.type === 'enter') {
        const paths = payload.paths ?? [];
        const classified = classifyDroppedPaths(paths);
        emitState({
          active: true,
          // Some OS drag-enter events omit paths until drop; stay optimistic if empty.
          supported: paths.length === 0 ? true : classified.hasSupportedFiles,
          fileCount: paths.length,
        });
      } else if (payload.type === 'over') {
        if (!lastState.active) {
          emitState({ active: true, supported: true, fileCount: 0 });
        }
      } else if (payload.type === 'leave') {
        emitState({ active: false, supported: true, fileCount: 0 });
      } else if (payload.type === 'drop') {
        emitState({ active: false, supported: true, fileCount: 0 });
        if (payload.paths && payload.paths.length > 0) {
          onDropPaths(payload.paths);
        }
      }
    });
  } catch (error) {
    logger.debug(
      '[fileDropImport] drag-drop listener unavailable in current runtime',
      { error: error instanceof Error ? error.message : String(error) },
      'import',
    );
    return () => {};
  }
}
