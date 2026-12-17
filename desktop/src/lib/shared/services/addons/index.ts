export {
  MAX_MANIFEST_BYTES,
  AddonFetchErrorCode,
  AddonFetchError,
  assertHttpsInstallUrl,
  validateManifest,
} from '@nexo/manifest-validator';
export type {
  AddonManifest,
  AddonCatalogEntry,
  AddonFetchErrorCode as AddonFetchErrorCodeValue,
} from '@nexo/manifest-validator';
export {
  AddonRegistry,
  DEFAULT_ADDON_TIMEOUT_MS,
  MAX_CONCURRENT_PER_HOST,
  createAddonResourceTransport,
  defaultAddonTransport,
  getAddonRegistry,
} from './AddonRegistry';
export type {
  AddonFetchOptions,
  AddonFetchResult,
  AddonRegistryStore,
  AddonResourceTransportOptions,
  AddonTransport,
  InstalledAddonRow,
  RegistryStoreRow,
} from './AddonRegistry';
export {
  ADDON_REFRESH_ERROR_MANIFEST_ID_CHANGED,
  ADDON_REFRESH_ERROR_NETWORK,
  ADDON_REFRESH_ERROR_TIMEOUT,
  MANIFEST_REFRESH_CONCURRENCY,
  MANIFEST_REFRESH_TTL_MS,
  isManifestRefreshDue,
  refreshErrorCode,
  runWithConcurrency,
} from './addonRefresh';
export type { AddonRefreshOptions, AddonRefreshSummary } from './addonRefresh';
export {
  ADDON_RESPONSE_DEFAULT_TTL_MS,
  AddonResponseCache,
  DEFAULT_ADDON_RESPONSE_TTL_MS,
  cachePolicyForBody,
  defaultAddonResponseTtlMs,
} from './addonResponseCache';
export type { CachedAddonResponse } from './addonResponseCache';
export { addonFailureReasonCode, deriveAddonHealth, normalizeAddonHealth } from './addonHealth';
export type { AddonHealth, AddonHealthFields } from './addonHealth';
export { addonIdFromUrl } from './addonId';
export {
  addonConfigureUrl,
  addonIsConfigurable,
  openAddonConfigureUrl,
  openConfigurePage,
} from './addonConfigure';
export {
  ADDON_ALLOW_LOCAL_NETWORK_KEY,
  getAddonAllowLocalNetwork,
  parseAddonAllowLocalNetwork,
  setAddonAllowLocalNetwork,
} from './addonNetworkPolicy';
export type { AddonNetworkPolicyDeps } from './addonNetworkPolicy';
export { CuratedCatalogProvider } from './CuratedCatalogProvider';
export {
  MAX_COLLECTION_ENTRIES,
  fetchCollection,
  installCollection,
  parseCollection,
  requestsStream,
  serializeCollection,
} from './collection';
export type {
  CollectionEntry,
  CollectionInstallRegistry,
  CollectionInstallResult,
  ParsedCollection,
} from './collection';
export { AddonFanoutCatalogProvider, visibleStreamOptions } from './AddonCatalogProvider';
export type {
  AddonFanoutCatalogOptions,
  AddonFailureListener,
  StreamVisibilityFlags,
} from './AddonCatalogProvider';
export {
  bindBackendTorrentTransferController,
  createBackendTorrentTransferController,
  isTorrentStopAllQueued,
  queuedTorrentWithdrawals,
  registerTorrentTransferController,
  stopAddonTorrents,
  stopAllTorrents,
} from './torrentTransfers';
export type {
  BackendTorrentTransferControllerDeps,
  TorrentTransferController,
  TorrentTransferInvoke,
  TorrentWithdrawalHook,
} from './torrentTransfers';
export {
  TORRENT_TRANSFER_EVENT,
  TORRENT_TRANSFER_POLL_MS,
  TorrentTransfersStore,
  isTorrentTransferActive,
  normalizeTorrentTransferList,
  parseTorrentTransferError,
  torrentTransferErrorMessageKey,
  torrentTransfersStore,
} from './torrentTransfersStore.svelte';
export type {
  StartTorrentTransferInput,
  TorrentTransfer,
  TorrentTransferErrorInfo,
  TorrentTransferListen,
  TorrentTransferStatus,
  TorrentTransfersDeps,
} from './torrentTransfersStore.svelte';
export {
  DEFAULT_TORRENT_SETTINGS,
  TORRENT_DEFAULT_BASE_PATH,
  TORRENT_DEFAULT_ENDPOINT,
  TORRENT_DEFAULT_HOST,
  TORRENT_DEFAULT_PORT,
  buildTorrentEndpoint,
  clearTorrentCredentials,
  getTorrentSettings,
  hydrateTorrentMasterSwitch,
  isTorrentMasterEnabled,
  normalizeConnectionResult,
  normalizeCredentialStatus,
  normalizeTorrentSettings,
  saveTorrentCredentials,
  saveTorrentSettings,
  testTorrentConnection,
  validateTorrentEndpoint,
} from './torrentSettings';
export type {
  TorrentConnectionResult,
  TorrentConnectionStatus,
  TorrentCredentialsInput,
  TorrentCredentialsStatus,
  TorrentEndpointValidationError,
  TorrentSettings,
  TorrentSettingsDeps,
  TorrentSettingsInput,
} from './torrentSettings';
export {
  LIBRARY_META_CACHE_TTL_MS,
  LibraryMetadataService,
  TauriLibraryMetadataPersistence,
  enrichLibraryBookAfterImport,
  libraryMetaCacheKey,
  libraryMetadata,
} from './libraryMetadata';
export type {
  LibraryCoverBytes,
  LibraryMetadataBook,
  LibraryMetadataOptions,
  LibraryMetadataPersistence,
  LibraryMetadataResult,
} from './libraryMetadata';
