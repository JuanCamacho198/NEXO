import {
  importBook,
  isDrmProtectedImportError,
  isDuplicateImportError,
  type ImportProgress,
} from '$lib/shared/services/BookImportService';
import { enrichLibraryBookAfterImport } from '$lib/shared/services/addons/libraryMetadata';
import { BulkImportService, type BulkImportProgress } from '$lib/shared/services/BulkImportService';
import { pickFiles, pickFolder, type FilePickerResult } from '$lib/shared/services/FilePicker';
import { classifyDroppedPaths, fileNameFromPath } from '$lib/shared/services/fileDropImport';
import { extractPdfMetadata } from '$lib/shared/services/pdfThumbnail';
import { extractEpubImportMetadata } from '$lib/shared/services/epubImportMetadata';
import { inferGenreFromText } from '$lib/shared/services/genreHeuristic';
import type { BulkImportSummary, ScanFolderResult } from '$lib/shared/types';
import type { LibraryPort } from '$lib/shared/ports/LibraryPort';
import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
import { notify } from '$lib/shared/stores/notificationCenter.svelte';
import { logger } from '$lib/shared/logger/Logger';
import { i18n, type MessageKey } from '$lib/shared/i18n';
import {
  importSourceFormatFromFileName,
  isPackagedOnImportFileName,
  stripImportableBookExtension,
} from '$lib/shared/books/bookFormat';
import { get } from 'svelte/store';

export type ImportNoticeStatus = 'importing' | 'success' | 'error';

export type MultiImportCounters = {
  imported: number;
  duplicates: number;
  drmSkipped: number;
  failed: number;
};

export type ImportNotice = {
  status: ImportNoticeStatus;
  fileName: string;
  message: string;
  percentage: number;
  /** Optional pre-formatted banner headline (used for multi-file batch summaries). */
  summary?: string;
};

const SUCCESS_DISMISS_MS = 3500;
const ERROR_DISMISS_MS = SUCCESS_DISMISS_MS;
const BATCH_SUMMARY_DISMISS_MS = 6000;

export function formatBatchImportSummary(
  counters: MultiImportCounters,
  translate: (key: MessageKey, params?: Record<string, string | number>) => string = (
    key,
    params,
  ) => i18n.t(get(i18n.locale), key, params),
): string {
  const parts: string[] = [];
  if (counters.imported > 0) {
    parts.push(
      translate(
        counters.imported === 1
          ? 'import.batchSummary.importedOne'
          : 'import.batchSummary.importedOther',
        { count: counters.imported },
      ),
    );
  }
  if (counters.duplicates > 0) {
    parts.push(
      translate(
        counters.duplicates === 1
          ? 'import.batchSummary.duplicateOne'
          : 'import.batchSummary.duplicateOther',
        { count: counters.duplicates },
      ),
    );
  }
  if (counters.drmSkipped > 0) {
    parts.push(
      translate(
        counters.drmSkipped === 1 ? 'import.batchSummary.drmOne' : 'import.batchSummary.drmOther',
        { count: counters.drmSkipped },
      ),
    );
  }
  if (counters.failed > 0) {
    parts.push(
      translate(
        counters.failed === 1 ? 'import.batchSummary.failedOne' : 'import.batchSummary.failedOther',
        { count: counters.failed },
      ),
    );
  }
  return parts.join(' · ');
}

class BulkImportDomainState {
  private readonly libraryPort: LibraryPort;

  constructor(deps: { libraryPort?: LibraryPort } = {}) {
    this.libraryPort = deps.libraryPort ?? new TauriLibraryAdapter();
    this.bulkImportService = new BulkImportService({ libraryPort: this.libraryPort });
  }

  // ─── State ───
  isBulkImportOpen = $state(false);
  isBulkScanning = $state(false);
  isBulkImporting = $state(false);
  bulkImportFolderPath = $state<string | null>(null);
  bulkImportFolderName = $state<string | null>(null);
  bulkScanResult = $state<ScanFolderResult | null>(null);
  bulkScanError = $state<string | null>(null);
  bulkImportProgress = $state<BulkImportProgress | null>(null);
  bulkImportSummary = $state<BulkImportSummary | null>(null);

  isImporting = $state(false);
  importProgress = $state<ImportProgress | null>(null);
  lastBatchSummary = $state<MultiImportCounters | null>(null);

  /**
   * Persistent import notice for the top progress banner. Lives across the
   * full lifecycle of a single-file import (start → success/error) and is
   * cleared manually via `dismissImportNotice()` or automatically after
   * SUCCESS_DISMISS_MS (success) / ERROR_DISMISS_MS (error).
   */
  importNotice = $state<ImportNotice | null>(null);

  // Internal
  bulkImportService: BulkImportService;
  private importNoticeTimeoutId: ReturnType<typeof setTimeout> | null = null;
  // Stable identity of the currently visible error notice, used for dedup.
  // Kept separate from the visible label so the banner can show the metadata
  // display name while the progress and catch paths dedup on the same file.
  private importNoticeDedupKey: string | null = null;

  // ─── Callback for post-import refresh ───
  onLibraryRefreshNeeded: (() => Promise<void>) | null = null;

  // ─── Notice lifecycle ───

  dismissImportNotice(): void {
    if (this.importNoticeTimeoutId) {
      clearTimeout(this.importNoticeTimeoutId);
      this.importNoticeTimeoutId = null;
    }
    this.importNotice = null;
    this.importNoticeDedupKey = null;
  }

  private setImportNotice(notice: ImportNotice, autoDismissMs?: number): void {
    if (this.importNoticeTimeoutId) {
      clearTimeout(this.importNoticeTimeoutId);
      this.importNoticeTimeoutId = null;
    }
    this.importNotice = notice;
    if (autoDismissMs !== undefined) {
      this.importNoticeTimeoutId = setTimeout(() => {
        this.importNotice = null;
        this.importNoticeTimeoutId = null;
      }, autoDismissMs);
    }
  }

  /**
   * FR-BI2: single error reporter. Auto-dismisses after ERROR_DISMISS_MS and
   * dedups identical errors. The dedup identity is the import's source path,
   * which is stable across the progress and catch paths of the same failure
   * even when the metadata display name differs from the filename stem. The
   * visible label is passed separately so the banner keeps the most useful
   * name.
   *
   * FR-DN1 feed: every reported error also records one tray entry per event
   * (before banner dedup — the tray counts outcome events, not visible
   * banners). Feed-only: banner behavior below is unchanged.
   */
  private reportImportError(identity: string, message: string, label: string = identity): void {
    notify({
      source: 'import',
      severity: 'error',
      i18nKey: 'notifications.kind.importFailure',
      i18nParams: { name: label, detail: message },
      target: { kind: 'route', route: 'library' },
    });
    const current = this.importNotice;
    if (
      current?.status === 'error' &&
      this.importNoticeDedupKey === identity &&
      current.message === message
    ) {
      return;
    }
    this.importNoticeDedupKey = identity;
    this.setImportNotice(
      {
        status: 'error',
        fileName: label,
        message,
        percentage: 0,
      },
      ERROR_DISMISS_MS,
    );
  }

  // ─── Single & multi-file import ───

  async handleImportFile(): Promise<void> {
    const files = await pickFiles();
    if (files.length === 0) {
      return;
    }
    if (files.length === 1) {
      await this.importSelectedFiles(files);
      return;
    }
    const formats = files.map((candidate) => importSourceFormatFromFileName(candidate.name));
    if (formats.every((candidate) => candidate === 'audiobook')) {
      await this.importSelectedFiles(files);
      return;
    }
    await this.handleDroppedPaths(files.map((candidate) => candidate.path));
  }

  /**
   * Imports files dropped onto the desktop window via Tauri's `onDragDropEvent`
   * or multi-selected via the file picker.
   *
   * Single-item drops keep the exact single-book notice flow. Multi-item drops
   * accumulate `{ imported, duplicates, drmSkipped, failed }` and present one
   * consolidated localized summary at the end instead of flooding toasts.
   */
  async handleDroppedPaths(paths: readonly string[]): Promise<MultiImportCounters | void> {
    if (paths.length === 0) {
      return;
    }
    const classified = classifyDroppedPaths(paths);
    if (!classified.hasSupportedFiles) {
      const firstUnsupported = classified.unsupportedFiles[0];
      if (firstUnsupported) {
        this.reportImportError(
          firstUnsupported.path,
          i18n.t(get(i18n.locale), 'import.unsupportedFormat'),
          firstUnsupported.name,
        );
      }
      return;
    }

    const targets: FilePickerResult[][] = classified.bookFiles.map((bookFile) => [bookFile]);
    if (classified.groupedAudioFiles.length > 0) {
      targets.push(classified.groupedAudioFiles);
    }

    if (targets.length === 1 && classified.unsupportedFiles.length === 0) {
      try {
        await this.importSelectedFiles(targets[0]!);
      } catch {
        // Error banner & notification were already recorded inside importSelectedFiles.
      }
      return;
    }

    return await this.importBatch(targets, classified.unsupportedFiles.length);
  }

  private async buildExistingFileNameSet(): Promise<Set<string>> {
    const names = new Set<string>();
    try {
      if (typeof this.libraryPort.listBooks !== 'function') {
        return names;
      }
      const existing = await this.libraryPort.listBooks();
      for (const book of existing) {
        if (typeof book.filePath !== 'string' || !book.filePath.trim()) continue;
        const base = fileNameFromPath(book.filePath).toLowerCase();
        if (base) names.add(base);
      }
    } catch {
      // Best-effort duplicate pre-check: failure falls back to normal import.
    }
    return names;
  }

  private isDuplicateFileName(fileName: string, existingNames: ReadonlySet<string>): boolean {
    const lower = fileName.toLowerCase();
    if (existingNames.has(lower)) return true;
    if (isPackagedOnImportFileName(fileName)) {
      const stem = stripImportableBookExtension(fileName);
      if (stem && existingNames.has(`${stem}.epub`.toLowerCase())) {
        return true;
      }
    }
    return false;
  }

  private recordFileNameAsExisting(fileName: string, existingNames: Set<string>): void {
    const lower = fileName.toLowerCase();
    existingNames.add(lower);
    if (isPackagedOnImportFileName(fileName)) {
      const stem = stripImportableBookExtension(fileName);
      if (stem) existingNames.add(`${stem}.epub`.toLowerCase());
    }
  }

  private async importBatch(
    targets: FilePickerResult[][],
    unsupportedCount: number = 0,
  ): Promise<MultiImportCounters> {
    const counters: MultiImportCounters = {
      imported: 0,
      duplicates: 0,
      drmSkipped: 0,
      failed: unsupportedCount,
    };
    const existingNames = await this.buildExistingFileNameSet();
    const total = targets.length;

    this.isImporting = true;
    this.lastBatchSummary = null;

    try {
      for (let i = 0; i < total; i += 1) {
        const files = targets[i]!;
        const primary = files[0]!;
        const label =
          files.length > 1
            ? primary.path.split(/[\\/]/).filter(Boolean).slice(-2, -1)[0] ||
              stripImportableBookExtension(primary.name)
            : stripImportableBookExtension(primary.name);

        this.setImportNotice({
          status: 'importing',
          fileName: label,
          message: `${i + 1} / ${total}`,
          percentage: Math.round((i / total) * 100),
        });

        if (files.length === 1 && this.isDuplicateFileName(primary.name, existingNames)) {
          counters.duplicates += 1;
          continue;
        }

        try {
          await this.importSelectedFiles(files, { silent: true });
          counters.imported += 1;
          if (files.length === 1) {
            this.recordFileNameAsExisting(primary.name, existingNames);
          }
        } catch (error) {
          if (isDrmProtectedImportError(error)) {
            counters.drmSkipped += 1;
          } else if (isDuplicateImportError(error)) {
            counters.duplicates += 1;
          } else {
            counters.failed += 1;
          }
        }
      }

      if (counters.imported > 0) {
        await this.onLibraryRefreshNeeded?.();
      }

      this.lastBatchSummary = counters;
      const locale = get(i18n.locale);
      const summaryText = formatBatchImportSummary(counters, (key, params) =>
        i18n.t(locale, key, params),
      );
      const status: ImportNoticeStatus =
        counters.imported > 0 || (counters.failed === 0 && counters.drmSkipped === 0)
          ? 'success'
          : 'error';

      notify({
        source: 'import',
        severity: status === 'success' ? 'success' : 'error',
        i18nKey: 'notifications.kind.importBatchSummary',
        i18nParams: { detail: summaryText },
        target: { kind: 'route', route: 'library' },
      });

      this.setImportNotice(
        {
          status,
          fileName: summaryText,
          message: '',
          percentage: 100,
          summary: summaryText,
        },
        BATCH_SUMMARY_DISMISS_MS,
      );

      return counters;
    } finally {
      this.isImporting = false;
      this.importProgress = null;
    }
  }

  private async importSelectedFiles(
    files: FilePickerResult[],
    options: { silent?: boolean } = {},
  ): Promise<void> {
    const silent = options.silent === true;
    const file = files[0]!;
    const formats = files.map((candidate) => importSourceFormatFromFileName(candidate.name));
    const invalidIndex = formats.findIndex((candidate) => candidate === null);
    if (invalidIndex >= 0) {
      const invalid = files[invalidIndex]!;
      const msg = i18n.t(get(i18n.locale), 'import.unsupportedFormat');
      if (silent) {
        throw new Error(msg);
      }
      this.reportImportError(invalid.path, msg, invalid.name);
      return;
    }
    const firstFormat = formats[0]!;
    if (firstFormat === 'audiobook') {
      const mixedIndex = formats.findIndex((candidate) => candidate !== 'audiobook');
      if (mixedIndex >= 0) {
        const mixed = files[mixedIndex]!;
        const msg = i18n.t(get(i18n.locale), 'import.unsupportedFormat');
        if (silent) {
          throw new Error(msg);
        }
        this.reportImportError(mixed.path, msg, mixed.name);
        return;
      }
    }
    const format = firstFormat;
    if (format !== 'audiobook' && files.length > 1) {
      const msg = i18n.t(get(i18n.locale), 'import.multipleUnsupported');
      if (silent) {
        throw new Error(msg);
      }
      this.reportImportError(file.path, msg, file.name);
      return;
    }
    const isMultipleAudio = format === 'audiobook' && files.length > 1;
    const sourcePaths = files.length > 1 ? files.map((candidate) => candidate.path) : undefined;
    const isPackagedOnImport = format !== 'audiobook' && isPackagedOnImportFileName(file.name);
    const folderParts = file.path.split(/[\\/]/).filter((part) => part.length > 0);
    const folderName = folderParts.length >= 2 ? folderParts[folderParts.length - 2]! : '';
    // Fallback title (filename without extension, or the containing folder for
    // a multi-track MP3 selection) used until metadata extraction completes.
    const fileStem = isMultipleAudio
      ? folderName || stripImportableBookExtension(file.name)
      : stripImportableBookExtension(file.name);

    if (!silent) {
      this.isImporting = true;
      this.setImportNotice({
        status: 'importing',
        fileName: fileStem,
        message: '', // populated on first progress callback
        percentage: 0,
      });
    }

    try {
      // Pull the title/author/subject from the file's embedded metadata
      // when possible. The PDF branch already extracted both via pdfjs;
      // the EPUB branch uses a lightweight epubjs one-shot. Either way,
      // a missing or empty metadata field falls back to the filename.
      let title: string | undefined;
      let author: string | undefined;
      let subject: string | null = null;
      try {
        if (!isPackagedOnImport) {
          if (format === 'pdf') {
            const meta = await extractPdfMetadata(file.path);
            if (meta.title?.trim()) title = meta.title.trim();
            if (meta.author?.trim()) author = meta.author.trim();
            if (meta.subject?.trim()) subject = meta.subject.trim();
          } else if (format === 'epub') {
            const meta = await extractEpubImportMetadata(file.path);
            if (meta.title?.trim()) title = meta.title.trim();
            if (meta.author?.trim()) author = meta.author.trim();
            if (meta.subject?.trim()) subject = meta.subject.trim();
          }
        }
      } catch (err) {
        // best-effort: fall through to filename-based title
        logger.debug(
          '[import] metadata extraction threw, falling back to filename',
          { error: err instanceof Error ? err.message : String(err) },
          'import',
        );
      }
      // Observability: log what we're about to commit to the backend so
      // "I imported a book and the title is still the filename" has a
      // paper trail in the dev console.
      logger.debug(
        '[import] resolved metadata',
        {
          format,
          file: file.name,
          titleSource:
            title && title !== fileStem ? 'metadata' : title ? 'filename-fallback' : 'none',
          authorSource: author ? 'metadata' : 'none',
          subjectSource: subject ? 'metadata' : 'none',
          title,
          author,
          subject,
        },
        'import',
      );
      // Genre resolution: prefer the embedded subject (EPUB <dc:subject>
      // or PDF info-dict Subject/Keywords) verbatim. Fall back to the
      // keyword heuristic over title + author so the book lands in a
      // sensible bucket when no metadata is present.
      const displayName = title ?? fileStem;
      const genre = subject ?? inferGenreFromText({ title: displayName, author: author ?? null });

      // Only pass `title` when extracted from embedded metadata — never pass
      // the raw filename stem so Rust's authoritative local metadata extractor
      // (OPF / XMP / smart filename parser) is never overwritten.
      const imported = await importBook(
        {
          sourcePath: file.path,
          ...(sourcePaths ? { sourcePaths } : {}),
          ...(title ? { title } : {}),
          ...(author ? { author } : {}),
          format,
          genre,
        },
        silent
          ? undefined
          : (progress) => {
              this.importProgress = progress;
              // Map service-level status to notice status. The progress
              // `message` is locale-correct (it comes from the service's own
              // i18n lookup) so we reuse it verbatim.
              const noticeStatus: ImportNoticeStatus =
                progress.status === 'complete'
                  ? 'success'
                  : progress.status === 'error'
                    ? 'error'
                    : 'importing';
              if (noticeStatus === 'error') {
                this.reportImportError(file.path, progress.message, displayName);
              } else {
                this.importNotice = {
                  status: noticeStatus,
                  fileName: displayName,
                  message: progress.message,
                  percentage: progress.percentage ?? 0,
                };
              }
            },
      );

      enrichLibraryBookAfterImport({
        id: imported.id,
        title: imported.title,
        isbn13: imported.isbn13 ?? null,
        sourceItemId: imported.sourceItemId ?? null,
        language: imported.language ?? null,
        genre: imported.genre ?? null,
        publishedDate: imported.publicationDate ?? null,
      });

      if (!silent) {
        const finalDisplayName = imported.title?.trim() || displayName;

        await this.onLibraryRefreshNeeded?.();

        // After successful import, ensure the banner shows a success state
        // for SUCCESS_DISMISS_MS. The progress callback already set it, but
        // (a) we re-confirm and (b) schedule the auto-dismiss here, where
        // the import lifecycle is owned. Record the tray entry.
        notify({
          source: 'import',
          severity: 'success',
          i18nKey: 'notifications.kind.importSuccess',
          i18nParams: { name: finalDisplayName },
          target: { kind: 'book', bookId: imported.id },
        });
        this.setImportNotice(
          {
            status: 'success',
            fileName: finalDisplayName,
            message: '', // resolved by banner i18n
            percentage: 100,
          },
          SUCCESS_DISMISS_MS,
        );
      }
    } catch (error) {
      if (!silent) {
        const errorMessage = error instanceof Error ? error.message : String(error);
        this.reportImportError(file.path, errorMessage, fileStem);
      }
      // Re-throw so the coordinator / batch runner can classify the error.
      throw error;
    } finally {
      if (!silent) {
        this.isImporting = false;
        this.importProgress = null;
      }
    }
  }

  // ─── Bulk import ───

  openBulkImportModal(): void {
    this.isBulkImportOpen = true;
  }

  closeBulkImportModal(): void {
    if (this.isBulkImporting) {
      this.bulkImportService.cancel();
    }

    this.isBulkImportOpen = false;
    this.isBulkScanning = false;
    this.bulkScanError = null;
    this.bulkImportProgress = null;
    this.bulkImportSummary = null;
  }

  async handlePickBulkImportFolder(folderTitle: string): Promise<void> {
    const selected = await pickFolder(folderTitle);
    if (!selected) {
      return;
    }

    this.bulkImportFolderPath = selected.path;
    this.bulkImportFolderName = selected.name;
    this.bulkScanResult = null;
    this.bulkScanError = null;
    this.bulkImportProgress = null;
    this.bulkImportSummary = null;
  }

  async handleScanBulkImportFolder(): Promise<void> {
    if (!this.bulkImportFolderPath) {
      return;
    }

    this.isBulkScanning = true;
    this.bulkScanError = null;

    try {
      this.bulkScanResult = await this.libraryPort.scanFolder(this.bulkImportFolderPath);
    } catch (error) {
      this.bulkScanError = error instanceof Error ? error.message : 'Import failed';
    } finally {
      this.isBulkScanning = false;
    }
  }

  handleCancelBulkImport(): void {
    this.bulkImportService.cancel();
  }

  async handleStartBulkImport(): Promise<void> {
    if (
      !this.bulkImportFolderPath ||
      !this.bulkScanResult ||
      this.bulkScanResult.files.length === 0
    ) {
      return;
    }

    this.isBulkImporting = true;
    this.bulkScanError = null;
    this.bulkImportProgress = null;
    this.bulkImportSummary = null;

    try {
      const summary = await this.bulkImportService.importFolder(
        this.bulkImportFolderPath,
        (progress) => {
          this.bulkImportProgress = progress;
        },
      );

      this.bulkImportSummary = summary;

      // One tray entry per bulk-import outcome (feed-only).
      const drmSkipped = summary.results.filter(
        (item) => item.status === 'failed' && isDrmProtectedImportError(item.message ?? ''),
      ).length;
      const nonDrmFailed = Math.max(0, summary.failed - drmSkipped);
      const locale = get(i18n.locale);
      const summaryDetail = formatBatchImportSummary(
        {
          imported: summary.success,
          duplicates: summary.skipped,
          drmSkipped,
          failed: nonDrmFailed,
        },
        (key, params) => i18n.t(locale, key, params),
      );
      notify({
        source: 'import',
        severity: summary.failed === 0 ? 'success' : 'error',
        i18nKey:
          summary.failed === 0
            ? 'notifications.kind.importSuccess'
            : 'notifications.kind.importFailure',
        i18nParams: {
          name: this.bulkImportFolderName ?? this.bulkImportFolderPath ?? '',
          detail:
            summaryDetail ||
            `${summary.success} ok · ${summary.failed} failed · ${summary.skipped} skipped`,
        },
        target: { kind: 'route', route: 'library' },
      });

      if (
        summary.success > 0 ||
        summary.skipped > 0 ||
        summary.failed > 0 ||
        summary.cancelled > 0
      ) {
        await this.onLibraryRefreshNeeded?.();
      }
    } catch (error) {
      this.bulkScanError = error instanceof Error ? error.message : 'Import failed';
    } finally {
      this.isBulkImporting = false;
    }
  }
}

export const bulkImportState = new BulkImportDomainState();
export { BulkImportDomainState };
