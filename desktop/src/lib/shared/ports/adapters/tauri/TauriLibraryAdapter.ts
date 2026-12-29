import type {
  ImportWebArticleInput,
  LibraryPort,
  UpsertBookInput,
  PerBookSize,
} from '$lib/shared/ports/LibraryPort';
import type {
  BookDto,
  CollectionDto,
  CreateCollectionInput,
  BookCollectionInput,
  LibraryBookDto,
  SaveBookFileMeta,
  UpsertBookCoverInput,
  ScanFolderResult,
} from '$lib/shared/types';
import type { RssFeedDto } from '$lib/shared/services/rss/RssFeedsStore';
import { bookUserState } from '$lib/shared/services/BookUserStateService.svelte';
import * as tauriClient from '$lib/shared/api/tauriClient';

export class TauriLibraryAdapter implements LibraryPort {
  listLibraryBooks(responseVersion?: number): Promise<LibraryBookDto[]> {
    return tauriClient.listLibraryBooks(responseVersion);
  }

  listBooks(): Promise<BookDto[]> {
    return tauriClient.listBooks();
  }

  scanFolder(path: string): Promise<ScanFolderResult> {
    return tauriClient.scanFolder(path);
  }

  importWebArticle(input: ImportWebArticleInput): Promise<BookDto> {
    return tauriClient.importWebArticle(input);
  }

  fetchRssFeed(url: string): Promise<RssFeedDto> {
    return tauriClient.fetchRssFeed(url);
  }

  upsertBook(book: UpsertBookInput): Promise<void> {
    return tauriClient.upsertBook(book);
  }

  hideBook(bookId: string): Promise<void> {
    return tauriClient.hideBookFromLibrary(bookId);
  }

  updateBookDescriptiveMetadata(
    bookId: string,
    input: { description: string | null; publisher: string | null; tags: string[] },
  ): Promise<void> {
    return tauriClient.updateBookDescriptiveMetadata(bookId, input);
  }

  setReadingStatus(bookId: string, status: string | null): Promise<void> {
    return tauriClient.setReadingStatus(bookId, status);
  }

  listCollections(): Promise<CollectionDto[]> {
    return tauriClient.listCollections();
  }

  createCollection(payload: CreateCollectionInput): Promise<CollectionDto> {
    return bookUserState.createCollection(payload.name, payload.color);
  }

  deleteCollection(id: number): Promise<void> {
    return bookUserState.deleteCollection(id);
  }

  addBookToCollection(payload: BookCollectionInput): Promise<void> {
    return bookUserState.addBookToCollection(payload.bookId, payload.collectionId);
  }

  removeBookFromCollection(payload: BookCollectionInput): Promise<void> {
    return bookUserState.removeBookFromCollection(payload.bookId, payload.collectionId);
  }

  getBookCollections(bookId: string): Promise<CollectionDto[]> {
    return tauriClient.getBookCollections(bookId);
  }

  upsertBookCover(payload: UpsertBookCoverInput): Promise<void> {
    return tauriClient.upsertBookCover(payload);
  }

  deleteBookCover(bookId: string): Promise<void> {
    return tauriClient.deleteBookCover(bookId);
  }

  extractEpubCover(bookId: string, filePath: string): Promise<boolean> {
    return tauriClient.extractEpubCover(bookId, filePath);
  }

  getPerBookSizes(): Promise<PerBookSize[]> {
    return tauriClient.getPerBookSizes();
  }

  getFileBytes(filePath: string): Promise<Uint8Array> {
    return tauriClient.getFileBytes(filePath);
  }

  saveBookFile(id: string, data: number[], meta?: SaveBookFileMeta): Promise<void> {
    return tauriClient.saveBookFile(id, data, meta);
  }

  findLibraryBookForDownload(sourceItemId: string, filePath: string): Promise<string | null> {
    return tauriClient.findLibraryBookForDownload(sourceItemId, filePath);
  }

  fileExists(path: string): Promise<boolean> {
    return tauriClient.fileExists(path);
  }

  getFileSize(filePath: string): Promise<number> {
    return tauriClient.getFileSize(filePath);
  }

  updateBookProgress(bookId: string, currentPage: number): Promise<void> {
    return tauriClient.updateBookProgress(bookId, currentPage);
  }
}
