export {
  BUILTIN_GUTENDEX,
  BUILTIN_GOOGLEBOOKS,
  BUILTIN_INTERNET_ARCHIVE,
  BUILTIN_LIBRIVOX,
  BUILTIN_OPENLIBRARY,
  BUILTIN_STANDARD_EBOOKS,
  addonSource,
  addonSourceIdOf,
  parseCatalogSource,
} from './CatalogProvider';
export type {
  CatalogAudioTrack,
  CatalogBook,
  CatalogFeaturedSort,
  CatalogFilterOptions,
  CatalogLanguageCode,
  CatalogProvider,
  CatalogSortOrder,
  CatalogSource,
  CatalogSourceInfo,
  CatalogSourceKind,
  DiscoverFormatFilter,
  DiscoverLanguageFilter,
  DownloadFormat,
  DownloadFormatOption,
  PagedResult,
  AddonAccessResolution,
  TorrentAccessOption,
} from './CatalogProvider';
export {
  CatalogError,
  catalogError,
  isCatalogError,
  isRetryableCatalogCode,
  mapHttpStatusToCode,
} from './errors';
export type { CatalogErrorCode } from './errors';
export { GutendexDataSource, GUTENDEX_BASE_URL } from './GutendexDataSource';
export {
  StandardEbooksDataSource,
  STANDARD_EBOOKS_ATOM_FEED_URL,
  STANDARD_EBOOKS_BASE_URL,
  STANDARD_EBOOKS_NEW_RELEASES,
  standardEbooksXmlParser,
} from './StandardEbooksDataSource';
export {
  LibriVoxDataSource,
  LIBRIVOX_API_BASE_URL,
  LIBRIVOX_ID_PREFIX,
  LIBRIVOX_LANGUAGES,
  librivoxCoverUrl,
  librivoxLanguageCode,
  librivoxXmlParser,
  mapLibriVoxBook,
  parseItunesDuration,
} from './LibriVoxDataSource';
export type {
  LibriVoxAuthorRecord,
  LibriVoxBookRecord,
  LibriVoxFeedResponse,
} from './LibriVoxDataSource';
export {
  InternetArchiveDataSource,
  INTERNET_ARCHIVE_ADVANCED_SEARCH_URL,
  INTERNET_ARCHIVE_COVER_BASE_URL,
  INTERNET_ARCHIVE_DOWNLOAD_BASE_URL,
  INTERNET_ARCHIVE_ID_PREFIX,
  INTERNET_ARCHIVE_LANGUAGES,
  INTERNET_ARCHIVE_METADATA_BASE_URL,
  INTERNET_ARCHIVE_SEARCH_FIELDS,
  archiveCoverUrl,
  archiveDownloadUrl,
  archiveLanguageCode,
  buildInternetArchiveQuery,
  buildInternetArchiveSearchUrl,
  cleanArchiveText,
  mapArchiveAudioFiles,
  mapArchiveMetadata,
  mapArchiveSearchDoc,
  parseArchiveLengthMs,
} from './InternetArchiveDataSource';
export type {
  ArchiveFileRecord,
  ArchiveMetadataResponse,
  ArchiveSearchDoc,
  ArchiveSearchResponse,
} from './InternetArchiveDataSource';
export {
  GoogleBooksDataSource,
  GOOGLE_BOOKS_BASE_URL,
  GOOGLE_BOOKS_MAX_START_INDEX,
  GOOGLE_BOOKS_VOLUME_FIELDS,
  buildGoogleBooksQuery,
} from './GoogleBooksDataSource';
export {
  GoogleBooksCatalogProvider,
  GutendexCatalogProvider,
  InternetArchiveCatalogProvider,
  LibriVoxCatalogProvider,
  StandardEbooksCatalogProvider,
  googleBooksKeyFromEnv,
  googleBooksProviderOrNull,
} from './BuiltInCatalogProviders';
export { resolveAccess, isHttpsUrl } from './accessResolver';
export type { AccessGroup, AccessOption, LegalAccess } from './accessResolver';
export {
  OpenLibraryDataSource,
  OPEN_LIBRARY_BASE_URL,
  OPEN_LIBRARY_ISBN_FIELDS,
} from './OpenLibraryDataSource';
export {
  authorityQuery,
  hasResolvedAuthorities,
  isbnOf,
  resolveBookAuthorities,
} from './bookAuthorityResolver';
export type { BookAuthorityLookups, OpenLibraryIdentity } from './bookAuthorityResolver';
export {
  CompositeCatalogProvider,
  createRebuildingCatalogProvider,
  defaultCatalogProviders,
} from './CompositeCatalogProvider';
export type { CatalogProviderSupplier, CompositeOptions } from './CompositeCatalogProvider';
export { liveCatalogProvider } from './liveComposite';
export {
  DETAIL_TTL_S,
  InMemoryDiscoverCache,
  PAGE_TTL_S,
  detailCacheKey,
  pageCacheKey,
} from './DiscoverCache';
export type { DiscoverCacheStore } from './DiscoverCache';
export {
  backoffDelayMs,
  clampPageSize,
  composeDeadline,
  createRateLimiter,
  createSearchDebouncer,
  fetchWithRetry,
  retryAfterMs,
  shouldRetryStatus,
  toCatalogError,
  buildUserAgent,
  DEBOUNCE_MS,
  DEFAULT_PAGE_SIZE,
  DESKTOP_USER_AGENT,
  DETAIL_DEADLINE_MS,
  MAX_DELAYED_RETRIES,
  MAX_PAGE_SIZE,
  MAX_RETRY_DELAY_MS,
  MIN_PAGE_SIZE,
  OL_MIN_GAP_MS,
  REQUEST_DEADLINE_MS,
  RETRY_BASE_DELAY_MS,
  SEARCH_DEADLINE_MS,
} from './policy';
export type { ComposedDeadline } from './policy';
export {
  ISO1_TO_ISO2_LANGUAGE,
  computeNextPage,
  firstIsbn10,
  firstIsbn13,
  googleBooksCoverUrl,
  googleIndustryIdentifier,
  isBookDownloadable,
  isGutendexPublicDomain,
  isOpenLibraryPublic,
  mapGoogleBooksVolume,
  mapGutendexBook,
  mapOpenLibraryDoc,
  mapStandardEbooksAtomFeed,
  matchesBookFormat,
  matchesBookLanguage,
  mergeResults,
  normalizeLanguageTag,
  normalizeMatchKey,
  openLibraryCoverUrl,
  primaryBookFormatLabel,
  primaryBookLanguageBadge,
  resolveDownloadOptions,
  resolveDownloadUrl,
  resolveTotalCount,
  standardEbooksSlugOf,
  toIso639_2,
  toPagedResult,
} from './mappers';
export type {
  GoogleBooksImageLinks,
  GoogleBooksIndustryIdentifier,
  GoogleBooksSearchResponse,
  GoogleBooksVolumeInfo,
  GoogleBooksVolumeItem,
  GutendexRecord,
  OpenLibraryDoc,
} from './mappers';
