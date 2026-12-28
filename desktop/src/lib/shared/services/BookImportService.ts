import { invoke } from '@tauri-apps/api/core';
import { toBytes } from '$lib/shared/utils/bytes';
import { i18n } from '$lib/shared/i18n';
import type { UiLocale } from '$lib/shared/types';
import { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import { ValidationError, validateBookImportInput } from '$lib/shared/validation/importSchemas';
import { logger } from '$lib/shared/logger/Logger';
import { computeContentHash } from '$lib/shared/sync/contentHash';

export type BookImportInput = {
  sourcePath: string;
  sourcePaths?: string[];
  title?: string;
  author?: string;
  format: string;
  genre?: string | null;
};

export type BookDto = {
  id: string;
  title: string;
  author: string;
  filePath: string;
  format: string;
  syncStatus: string;
  currentPage: number;
  totalPages: number;
  createdAt: string;
  updatedAt: string;
  genre?: string | null;
  language?: string | null;
  publicationDate?: string | null;
  sourceAddonId?: string | null;
  sourceItemId?: string | null;
  isbn13?: string | null;
};

export type ImportProgress = {
  status: 'reading' | 'importing' | 'complete' | 'error';
  message: string;
  percentage?: number;
};

const normalizeSourcePath = (value: string): string => {
  const trimmed = value.trim();
  if (trimmed.startsWith('file://')) {
    try {
      return decodeURIComponent(trimmed.replace(/^file:\/\//, ''));
    } catch {
      return trimmed.replace(/^file:\/\//, '');
    }
  }

  return trimmed;
};

export const readImportErrorMessage = (error: unknown, locale: UiLocale = 'en'): string => {
  const raw =
    error instanceof Error
      ? error.message
      : typeof error === 'string'
        ? error
        : typeof error === 'object' && error !== null
          ? (() => {
              const obj = error as { code?: unknown; message?: unknown };
              if (obj.code === 'DRM_PROTECTED') {
                return JSON.stringify({ code: 'DRM_PROTECTED' });
              }
              return typeof obj.message === 'string' ? obj.message : '';
            })()
          : '';

  if (raw.length > 0) {
    try {
      const parsed = JSON.parse(raw) as {
        code?: unknown;
        message?: unknown;
      };
      if (parsed.code === 'DRM_PROTECTED') {
        return i18n.t(locale, 'import.drmProtected');
      }
      if (typeof parsed.message === 'string' && parsed.message.length > 0) {
        return parsed.message;
      }
    } catch {
      if (raw.includes('DRM_PROTECTED')) {
        return i18n.t(locale, 'import.drmProtected');
      }
      return raw;
    }

    return raw;
  }

  return i18n.t(locale, 'errors.importCommandFailed');
};

export async function importBook(
  input: BookImportInput,
  onProgress?: (progress: ImportProgress) => void,
): Promise<BookDto> {
  const locale =
    i18n.toSupportedLocale((globalThis.localStorage?.getItem('nexo.ui.locale') ?? '').trim()) ??
    'es';
  onProgress?.({
    status: 'reading',
    message: i18n.t(locale, 'import.reading'),
  });

  try {
    const sourcePath = normalizeSourcePath(input.sourcePath);
    if (!sourcePath) {
      throw new Error(i18n.t(locale, 'import.emptyPath'));
    }

    const validation = validateBookImportInput({ ...input, sourcePath });
    if (!validation.ok) {
      const localized = i18n.t(locale, validation.key);
      const message = localized === validation.key ? validation.fallback : localized;
      throw new ValidationError(validation.key, message);
    }

    const book = await invoke<BookDto>('importBook', {
      input: {
        sourcePath,
        sourcePaths: input.sourcePaths,
        title: input.title,
        author: input.author,
        format: input.format,
        genre: input.genre ?? null,
      },
    });

    // Compute SHA-256 hash of the imported file for content-hash dedup
    // (PR 5 — cross-device book sync). Non-blocking on failure.
    let contentHash: string | undefined;
    try {
      const fileBytes = await getFileBytes(sourcePath);
      contentHash = await computeContentHash(fileBytes);
    } catch {
      // Non-blocking — hash failure does not break the import UX.
      // The reconciliation pass still works (just without dedup).
    }

    // Queue a BOOK outbox entry so metadata is pushed to Supabase
    // for cross-device catalog visibility. The outbox refuses a change with no
    // owner, so a signed-out import is left to the syncBookCatalog() pass.
    const userId = authState.userId;
    if (userId) {
      try {
        const outboxDao = new SyncOutboxDao();
        await outboxDao.add(
          'BOOK',
          book.id,
          'UPSERT',
          JSON.stringify({
            userId,
            title: book.title,
            author: book.author,
            format: book.format,
            totalPages: book.totalPages,
            content_hash: contentHash,
            importedAt: book.createdAt,
            updatedAt: book.updatedAt,
          }),
        );
      } catch (e) {
        // Non-blocking for the import UX, but must not be silent: if the outbox
        // write fails, the metadata would only reach Supabase via the
        // syncBookCatalog() reconciliation pass — and that pass needs to know the
        // gap exists. Logging here keeps the failure observable.
        logger.error(
          'Failed to enqueue BOOK outbox entry; syncBookCatalog will reconcile',
          { error: e instanceof Error ? e.message : String(e) },
          'import',
        );
      }
    }

    onProgress?.({
      status: 'importing',
      message: i18n.t(locale, 'import.importing'),
      percentage: 50,
    });

    onProgress?.({
      status: 'complete',
      message: i18n.t(locale, 'import.complete'),
      percentage: 100,
    });

    return book;
  } catch (error) {
    if (error instanceof ValidationError) {
      onProgress?.({
        status: 'error',
        message: error.fallback,
      });
      throw error;
    }
    const resolvedError = readImportErrorMessage(error, locale);
    onProgress?.({
      status: 'error',
      message: resolvedError,
    });

    throw new Error(resolvedError);
  }
}

export async function getFileBytes(filePath: string): Promise<Uint8Array> {
  return toBytes(await invoke<ArrayBuffer | number[]>('getFileBytes', { filePath }));
}
