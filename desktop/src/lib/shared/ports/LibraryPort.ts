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

export type PerBookSize = {
  id: string;
  title: string;
  bytes: number;
};

export type UpsertBookInput = {
  id: string;
  title: string;
  author: string;
  filePath?: string;
  format?: string;
  syncStatus?: string;
  currentPage?: number;
  totalPages?: number;
  createdAt: string;
  updatedAt: string;
  genre?: string | null;
  language?: string | null;
  publicationDate?: string | null;
  sourceAddonId?: string | null;
  sourceItemId?: string | null;
};

export type ImportWebArticleInput = {
  url: string;
  includeImages?: boolean;
};

export interface LibraryPort {
  listLibraryBooks(responseVersion?: number): Promise<LibraryBookDto[]>;
  listBooks(): Promise<BookDto[]>;
  scanFolder(path: string): Promise<ScanFolderResult>;
  importWebArticle(input: ImportWebArticleInput): Promise<BookDto>;
  fetchRssFeed(url: string): Promise<RssFeedDto>;
  upsertBook(book: UpsertBookInput): Promise<void>;
  hideBook(bookId: string): Promise<void>;
  updateBookDescriptiveMetadata(
    bookId: string,
    input: { description: string | null; publisher: string | null; tags: string[] },
  ): Promise<void>;
  setReadingStatus(bookId: string, status: string | null): Promise<void>;
  listCollections(): Promise<CollectionDto[]>;
  createCollection(payload: CreateCollectionInput): Promise<CollectionDto>;
  deleteCollection(id: number): Promise<void>;
  addBookToCollection(payload: BookCollectionInput): Promise<void>;
  removeBookFromCollection(payload: BookCollectionInput): Promise<void>;
  getBookCollections(bookId: string): Promise<CollectionDto[]>;
  upsertBookCover(payload: UpsertBookCoverInput): Promise<void>;
  deleteBookCover(bookId: string): Promise<void>;
  extractEpubCover(bookId: string, filePath: string): Promise<boolean>;
  getPerBookSizes(): Promise<PerBookSize[]>;
  getFileBytes(filePath: string): Promise<Uint8Array>;
  saveBookFile(id: string, data: number[], meta?: SaveBookFileMeta): Promise<void>;
  /**
   * The row a finished catalog download belongs in, hidden rows included: the
   * one holding `sourceItemId`, else one with the same bytes as `filePath`.
   */
  findLibraryBookForDownload(sourceItemId: string, filePath: string): Promise<string | null>;
  fileExists(path: string): Promise<boolean>;
  getFileSize(filePath: string): Promise<number>;
  updateBookProgress(bookId: string, currentPage: number): Promise<void>;
}
