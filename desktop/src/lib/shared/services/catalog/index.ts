export {
  BUILTIN_DOAB_OAPEN,
  BUILTIN_GUTENBERG_OPDS,
  BUILTIN_GUTENDEX,
  BUILTIN_GOOGLEBOOKS,
  BUILTIN_INTERNET_ARCHIVE,
  BUILTIN_INTERNET_ARCHIVE_EBOOKS,
  BUILTIN_LIBRIVOX,
  BUILTIN_OPENLIBRARY,
  BUILTIN_STANDARD_EBOOKS,
  BUILTIN_WIKISOURCE,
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
  ATOM_NS,
  DCTERMS_NS,
  DC_NS,
  OPENSEARCH_NS,
  OPDS_REL_ACQUISITION,
  OPDS_REL_IMAGE,
  OPDS_REL_OPEN_ACCESS,
  OPDS_REL_THUMBNAIL,
  extractOpdsFormats,
  isLocalOrLanOpdsHost,
  opdsXmlParser,
  parseOpdsFeed,
  resolveOpdsHref,
} from './OpdsCatalogParser';
export type { OpdsEntry, OpdsFeed, OpdsLink, ParseOpdsFeedOptions } from './OpdsCatalogParser';
export {
  CUSTOM_OPDS_STORAGE_KEY,
  createCustomOpdsStore,
  customOpdsStore,
  validateCustomOpdsUrl,
} from './CustomOpdsStore';
export type {
  CustomOpdsServer,
  CustomOpdsServerInput,
  CustomOpdsStorageLike,
  CustomOpdsStore,
  CustomOpdsUrlError,
  CustomOpdsUrlValidation,
} from './CustomOpdsStore';
export {
  CustomOpdsDataSource,
  buildCustomOpdsSearchUrl,
  downloadCustomOpdsBookToLibrary,
  extractCustomOpdsDownloads,
  tauriCustomOpdsFetch,
} from './CustomOpdsDataSource';
export type {
  CustomOpdsBook,
  CustomOpdsBrowseResult,
  CustomOpdsConnectionResult,
  CustomOpdsDownloadFormat,
  CustomOpdsDownloadOption,
  CustomOpdsFetchFn,
  CustomOpdsNavigationItem,
} from './CustomOpdsDataSource';
export {
  InternetArchiveEbooksDataSource,
  INTERNET_ARCHIVE_EBOOKS_BASE_QUERY,
  INTERNET_ARCHIVE_EBOOKS_ID_PREFIX,
  INTERNET_ARCHIVE_EBOOKS_SEARCH_FIELDS,
  buildInternetArchiveEbooksQuery,
  buildInternetArchiveEbooksSearchUrl,
  mapArchiveEbookMetadata,
  mapArchiveEbookSearchDoc,
  resolveArchiveEbookFiles,
} from './InternetArchiveEbooksDataSource';
export type {
  ArchiveEbookMetadataResponse,
  ArchiveEbookSearchDoc,
  ArchiveEbookSearchResponse,
} from './InternetArchiveEbooksDataSource';
export {
  ProjectGutenbergOpdsDataSource,
  GUTENBERG_OPDS_BOOK_BASE_URL,
  GUTENBERG_OPDS_CATALOG_URL,
  GUTENBERG_OPDS_ID_PREFIX,
  GUTENBERG_OPDS_SEARCH_URL,
  buildGutenbergOpdsSearchUrl,
  extractGutenbergOpdsId,
  mapGutenbergOpdsEntry,
} from './ProjectGutenbergOpdsDataSource';
export {
  WikisourceDataSource,
  WIKISOURCE_ID_PREFIX,
  WIKISOURCE_SUPPORTED_LANGS,
  WIKISOURCE_WS_EXPORT_URL,
  buildWikisourceCategoryUrl,
  buildWikisourceDetailUrl,
  buildWikisourceSearchUrl,
  mapWikisourcePage,
  parseWikisourceBookId,
  wikisourceApiUrl,
  wikisourceBookId,
  wsExportEpubUrl,
} from './WikisourceDataSource';
export type { MediaWikiPageRecord, MediaWikiQueryResponse } from './WikisourceDataSource';
export {
  DoabOapenDataSource,
  DOAB_BASE_URL,
  DOAB_OAPEN_ID_PREFIX,
  DOAB_REST_ITEMS_URL,
  DOAB_REST_SEARCH_URL,
  OAPEN_OPDS_URL,
  buildDoabSearchUrl,
  mapDoabItem,
  mapOapenOpdsEntry,
} from './DoabOapenDataSource';
export type { DoabBitstream, DoabItemRecord, DoabMetadataEntry } from './DoabOapenDataSource';
export {
  DoabOapenCatalogProvider,
  GoogleBooksCatalogProvider,
  GutendexCatalogProvider,
  InternetArchiveCatalogProvider,
  InternetArchiveEbooksCatalogProvider,
  LibriVoxCatalogProvider,
  ProjectGutenbergOpdsCatalogProvider,
  StandardEbooksCatalogProvider,
  WikisourceCatalogProvider,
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
