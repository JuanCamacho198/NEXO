import type { ImportWebArticleInput, LibraryPort } from '$lib/shared/ports/LibraryPort';
import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
import { recordMetric } from '$lib/shared/logger/MetricsStore';
import { METRIC_NAMES } from '$lib/shared/logger/metricTypes';
import {
  createShelfQueryState,
  updateShelfQueryState,
  partitionHomeBooks,
  selectShelfBooks,
  getShelfQueryWarnings,
  promoteBookForReading,
} from '$lib/shared/stores/HomeState';
import {
  ensureEpubCover as coverEpub,
  ensurePdfCover as coverPdf,
  runCoverBatches,
} from './libraryCoverStrategy';
import { handleRemoveBookFromDrive as removeFlow } from './libraryRemoveFlow';
import type { BookDto, CollectionDto, LibraryBookDto, ReaderBook } from '$lib/shared/types';
import type { RssFeedDto } from '$lib/shared/services/rss/RssFeedsStore';
import { bookUserState } from '$lib/shared/services/BookUserStateService.svelte';
import { enqueueBookMetadataPush } from '$lib/shared/sync/bookMetadataPush';
import { parseBookFormat } from '$lib/shared/books/bookFormat';
import { findAndSaveOpenLibraryCover } from '$lib/shared/services/catalog/openLibraryCoverEnrichment';
type MaybeCommandError = Error & {
  commandError?: { code: string; message: string; recoverable: boolean };
};
class LibraryDomainState {
  private readonly libraryPort: LibraryPort;
  constructor(deps: { libraryPort?: LibraryPort } = {}) {
    this.libraryPort = deps.libraryPort ?? new TauriLibraryAdapter();
  }
  // ─── State 8 ───
  books = $state<ReaderBook[]>([]);
  shelfQueryState = $state(createShelfQueryState(''));
  collections = $state<CollectionDto[]>([]);
  isLoadingLibrary = $state(false);
  hasLoadedLibrary = $state(false);
  readerError = $state<string | null>(null);
  editingBook = $state<ReaderBook | null>(null);
  pendingRemoveBook = $state<ReaderBook | null>(null);
  isSaveWebArticleOpen = $state(false);
  thumbnailGenerationInFlight = new Set<string>();
  thumbnailGenerationAttempted = new Set<string>();
  // ─── derived 5 ───
  continueReadingBooks = $derived.by(() => partitionHomeBooks(this.books).continueReadingBooks);
  myShelfBooks = $derived.by(() => partitionHomeBooks(this.books).myShelfBooks);
  shelfBooks = $derived.by(() => selectShelfBooks(this.myShelfBooks, this.shelfQueryState));
  shelfWarnings = $derived.by(() => getShelfQueryWarnings(this.shelfQueryState));
  shelfSortToken = $derived.by(() => {
    for (let i = this.shelfQueryState.smartTokens.length - 1; i >= 0; i--) {
      const tok = this.shelfQueryState.smartTokens[i];
      if (tok.field === 'sort') return tok.value;
    }
    return null;
  });
  // ─── Constants ───
  readonly SHELF_TAB_OPTIONS = [
    { key: 'all', label: 'home.shelfTab.all' },
    { key: 'favorites', label: 'home.shelfTab.favorites' },
    { key: 'to_read', label: 'home.shelfTab.toRead' },
    { key: 'completed', label: 'home.shelfTab.completed' },
  ] as const;
  readonly SHELF_SORT_OPTIONS = [
    { key: 'progress', label: 'home.shelfSort.progress' },
    { key: 'date', label: 'home.shelfSort.date' },
    { key: 'last_read', label: 'home.shelfSort.lastRead' },
    { key: 'author', label: 'home.shelfSort.author' },
    { key: 'title', label: 'home.shelfSort.title' },
    { key: 'file_size', label: 'home.shelfSort.fileSize' },
  ] as const;
  getBookById(bookId: string | null): ReaderBook | null {
    if (!bookId) return null;
    return this.books.find((b) => b.id === bookId) ?? null;
  }
  hasResolvedCoverPath(book: Pick<LibraryBookDto, 'coverPath'>): boolean {
    return typeof book.coverPath === 'string' && book.coverPath.trim().length > 0;
  }
  shouldGeneratePdfCover(book: ReaderBook): boolean {
    if (parseBookFormat(book.format) !== 'pdf') return false;
    if (this.hasResolvedCoverPath(book)) return false;
    return book.filePath.trim().length > 0;
  }
  shouldGenerateEpubCover(book: ReaderBook): boolean {
    if (parseBookFormat(book.format) !== 'epub') return false;
    if (this.hasResolvedCoverPath(book)) return false;
    if (book.coverUserDeleted) return false;
    return book.filePath.trim().length > 0;
  }
  async ensureEpubCover(book: ReaderBook): Promise<void> {
    await coverEpub(book, {
      libraryPort: this.libraryPort,
      loadLibrary: () => this.loadLibrary(),
      inFlight: this.thumbnailGenerationInFlight,
    });
  }
  async ensurePdfCover(book: ReaderBook): Promise<void> {
    await coverPdf(book, {
      libraryPort: this.libraryPort,
      loadLibrary: () => this.loadLibrary(),
      inFlight: this.thumbnailGenerationInFlight,
    });
  }
  async loadLibrary(): Promise<void> {
    this.isLoadingLibrary = true;
    this.readerError = null;
    try {
      const [libraryRows, sourceRows, loadedCollections] = await Promise.all([
        this.libraryPort.listLibraryBooks(1),
        this.libraryPort.listBooks(),
        this.libraryPort.listCollections(),
      ]);
      this.collections = loadedCollections;
      const filePathById = new Map<string, string>(
        sourceRows.map((b: BookDto) => [b.id, b.filePath]),
      );
      this.books = libraryRows.map((entry: LibraryBookDto) => ({
        ...entry,
        // Both queries read the same `books` row with the same visibility
        // predicate, so the catalog map is normally authoritative. Fall back
        // to the library row's own path before concluding "no file": an empty
        // value means a sync stub, and callers hide stubs. Fabricating '' here
        // would hide a book that is actually readable.
        filePath: filePathById.get(entry.id) ?? entry.filePath ?? '',
        collectionIds: entry.collectionIds ?? [],
      }));
      this._booksJustChanged = true;
      await runCoverBatches(this.books, {
        shouldGeneratePdfCover: (b) => this.shouldGeneratePdfCover(b),
        shouldGenerateEpubCover: (b) => this.shouldGenerateEpubCover(b),
        attempted: this.thumbnailGenerationAttempted,
        ensureEpubCover: (b) => this.ensureEpubCover(b),
        ensurePdfCover: (b) => this.ensurePdfCover(b),
      });
    } catch (error) {
      const typed = error as MaybeCommandError;
      if (typed.commandError?.recoverable)
        this._lastRecoverableError = {
          code: typed.commandError.code,
          message: typed.commandError.message,
        };
      else
        this.readerError =
          typed.commandError?.message ?? (error instanceof Error ? error.message : 'Unknown error');
    } finally {
      this.isLoadingLibrary = false;
      this.hasLoadedLibrary = true;
    }
  }
  _booksJustChanged = false;
  _lastRecoverableError: { code: string; message: string } | null = null;
  consumeBooksJustChanged(): boolean {
    const v = this._booksJustChanged;
    this._booksJustChanged = false;
    return v;
  }
  consumeLastRecoverableError(): { code: string; message: string } | null {
    const v = this._lastRecoverableError;
    this._lastRecoverableError = null;
    return v;
  }
  private messageFrom(error: unknown): string {
    const t = error as MaybeCommandError;
    return t.commandError?.message ?? (error instanceof Error ? error.message : 'Unknown error');
  }
  async handleHideBook(book: ReaderBook): Promise<void> {
    try {
      await this.libraryPort.hideBook(book.id);
      await this.loadLibrary();
    } catch (e) {
      this.readerError = this.messageFrom(e);
    }
  }
  async handleRemoveBookFromDrive(book: ReaderBook): Promise<void> {
    await removeFlow(book, {
      libraryPort: this.libraryPort,
      loadLibrary: () => this.loadLibrary(),
      setReaderError: (m) => (this.readerError = m),
    });
  }
  async handleToggleFavorite(book: ReaderBook): Promise<void> {
    const isFav = book.collectionIds?.includes(1) ?? false;
    try {
      if (isFav)
        await this.libraryPort.removeBookFromCollection({ bookId: book.id, collectionId: 1 });
      else await this.libraryPort.addBookToCollection({ bookId: book.id, collectionId: 1 });
      await this.loadLibrary();
    } catch (e) {
      this.readerError = this.messageFrom(e);
    }
  }
  async handleStatusChange(
    book: ReaderBook,
    status: 'to_read' | 'reading' | 'completed' | null,
  ): Promise<void> {
    try {
      await bookUserState.setStatus(book.id, status);
      await this.loadLibrary();
    } catch (e) {
      this.readerError = this.messageFrom(e);
    }
  }
  handleEditBook(book: ReaderBook): void {
    this.editingBook = book;
  }
  openSaveWebArticleModal(): void {
    this.isSaveWebArticleOpen = true;
  }
  closeSaveWebArticleModal(): void {
    this.isSaveWebArticleOpen = false;
  }
  async importWebArticle(input: ImportWebArticleInput): Promise<BookDto> {
    const book = await this.libraryPort.importWebArticle(input);
    await this.loadLibrary();
    return book;
  }
  async fetchRssFeed(url: string): Promise<RssFeedDto> {
    return this.libraryPort.fetchRssFeed(url);
  }
  async handleDeleteCover(book: Pick<LibraryBookDto, 'id'>): Promise<void> {
    await this.libraryPort.deleteBookCover(book.id);
    const f = this.books.find((b) => b.id === book.id);
    // coverUserDeleted mirrors the backend flag: the EPUB pass must not restore the cover.
    if (f) Object.assign(f, { coverPath: null, coverUserDeleted: true });
  }
  // previewPath is the picked file: the stored copy can keep its old path and not repaint.
  async handleReplaceCover(
    bookId: string,
    cover: { data: number[]; mimeType: string; previewPath: string },
  ): Promise<void> {
    await this.libraryPort.upsertBookCover({ bookId, data: cover.data, mimeType: cover.mimeType });
    const f = this.books.find((b) => b.id === bookId);
    if (f) Object.assign(f, { coverPath: cover.previewPath, coverUserDeleted: false });
  }
  async handleFindOpenLibraryCover(
    book: Pick<LibraryBookDto, 'id' | 'title' | 'author' | 'isbn13'>,
  ): Promise<'updated' | 'not_found' | 'error'> {
    try {
      const result = await findAndSaveOpenLibraryCover(book, {
        libraryPort: this.libraryPort,
      });
      if (result.status === 'updated') {
        await this.loadLibrary();
        return 'updated';
      }
      return 'not_found';
    } catch {
      return 'error';
    }
  }
  /** @throws the save failure, so the editing surface can show it inline. */
  async handleSaveEditedBook(updatedBook: LibraryBookDto): Promise<void> {
    const rb = this.books.find((b) => b.id === updatedBook.id);
    if (!rb) return;
    const normalizedGenre =
      typeof updatedBook.genre === 'string' && updatedBook.genre.trim().length > 0
        ? updatedBook.genre.trim()
        : null;
    // upsertBook NULLs every column it is not sent: unedited fields keep the stored value.
    const pick = <K extends 'language' | 'publicationDate'>(k: K): string | null =>
      (k in updatedBook ? updatedBook[k] : rb[k]) ?? null;
    const language = pick('language');
    const publicationDate = pick('publicationDate');
    await this.libraryPort.upsertBook({
      id: updatedBook.id,
      title: updatedBook.title,
      author: updatedBook.author || '',
      filePath: rb.filePath,
      format: rb.format,
      syncStatus: 'local' as const,
      currentPage: rb.currentPage,
      totalPages: rb.totalPages,
      createdAt: rb.createdAt,
      updatedAt: rb.updatedAt,
      genre: normalizedGenre,
      language,
      publicationDate,
    });
    const descriptive = {
      description: (updatedBook.description ?? rb.description ?? '').trim() || null,
      publisher: (updatedBook.publisher ?? rb.publisher ?? '').trim() || null,
      tags: updatedBook.tags ?? rb.tags ?? [],
    };
    await this.libraryPort.updateBookDescriptiveMetadata(updatedBook.id, descriptive);
    await enqueueBookMetadataPush(updatedBook.id, descriptive).catch(() => {});
    this.books = this.books.map((b) =>
      b.id === updatedBook.id
        ? {
            ...b,
            title: updatedBook.title,
            author: updatedBook.author,
            genre: normalizedGenre,
            language: language ?? undefined,
            publicationDate: publicationDate ?? undefined,
            ...descriptive,
          }
        : b,
    );
    this.editingBook = null;
  }
  setShelfTab(tab: (typeof this.SHELF_TAB_OPTIONS)[number]['key']): void {
    this.shelfQueryState = updateShelfQueryState(this.shelfQueryState, { tab });
  }
  setShelfSort(sortKey: (typeof this.SHELF_SORT_OPTIONS)[number]['key']): void {
    this.shelfQueryState = updateShelfQueryState(this.shelfQueryState, { sortKey });
  }
  setShelfViewMode(viewMode: 'grid' | 'list'): void {
    this.shelfQueryState = updateShelfQueryState(this.shelfQueryState, { viewMode });
  }
  handleShelfQueryInput(event: Event): void {
    const t = event.target as HTMLInputElement;
    this.shelfQueryState = updateShelfQueryState(this.shelfQueryState, { rawQuery: t.value });
  }
  clearShelfQuery(): void {
    this.shelfQueryState = updateShelfQueryState(this.shelfQueryState, { rawQuery: '' });
  }
  promoteBookForReading(bookId: string): void {
    this.books = promoteBookForReading(this.books, bookId);
  }
  // The page change also stamps the book row in the database (`updated_at`),
  // which is what Home reads as a PDF's last-read time.
  updateBookPage(bookId: string, page: number, total: number, atIso?: string): void {
    const updatedAt = atIso ?? new Date().toISOString();
    this.books = this.books.map((b) =>
      b.id === bookId ? { ...b, currentPage: page, totalPages: total, updatedAt } : b,
    );
  }
  /**
   * Mirror a saved EPUB position into the loaded list, so Home shows the new
   * progress and "last read" on return instead of the boot-time snapshot (the
   * list is otherwise only reloaded on launch, sign-in and imports).
   */
  recordProgress(bookId: string, percentage: number, atIso: string): void {
    this.books = this.books.map((b) =>
      b.id === bookId ? { ...b, progressPercentage: percentage, progressUpdatedAt: atIso } : b,
    );
  }
  recordReaderOpenMetric(format: string): void {
    recordMetric(METRIC_NAMES.READER_OPEN, { feature: format.toLowerCase() });
  }
  // ─── Facade notes ───
  // 7 state: books, shelfQueryState, collections, isLoadingLibrary, readerError, editingBook, pendingRemoveBook
  // 5 derived: continueReadingBooks, myShelfBooks, shelfBooks, shelfWarnings, shelfSortToken
}
export const libraryState = new LibraryDomainState();
export { LibraryDomainState };
