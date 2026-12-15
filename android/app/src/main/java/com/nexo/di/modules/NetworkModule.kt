package com.nexo.di.modules

import android.content.Context
import com.nexo.BuildConfig
import com.nexo.data.remote.addons.AddonCatalogProvider
import com.nexo.data.remote.addons.AddonGuardedDns
import com.nexo.data.remote.addons.AddonHttpTransport
import com.nexo.data.remote.addons.AddonNetworkPolicyStore
import com.nexo.data.remote.addons.AddonProtocolTransport
import com.nexo.data.remote.addons.AddonRegistry
import com.nexo.data.remote.addons.CuratedCatalogProvider
import com.nexo.data.remote.addons.InstalledAddonRow
import com.nexo.data.remote.addons.KtorAddonHttpTransport
import com.nexo.data.remote.addons.LibraryMetadataService
import com.nexo.data.remote.addons.PersistentAddonConsentStore
import com.nexo.data.remote.addons.PersistentAddonNetworkPolicyStore
import com.nexo.data.remote.addons.catalogProvidersWithAddons
import com.nexo.data.remote.addons.protocol.AddonClient
import com.nexo.data.remote.addons.protocol.CircuitBreaker
import com.nexo.data.remote.addons.protocol.TtlCache
import com.nexo.data.remote.catalog.ANDROID_USER_AGENT
import com.nexo.data.remote.catalog.CatalogBook
import com.nexo.data.remote.catalog.CatalogFileDownloader
import com.nexo.data.remote.catalog.CatalogHttpTransport
import com.nexo.data.remote.catalog.CatalogProvider
import com.nexo.data.remote.catalog.CompositeCatalogProvider
import com.nexo.data.remote.catalog.GoogleBooksCatalogProvider
import com.nexo.data.remote.catalog.GoogleBooksDataSource
import com.nexo.data.remote.catalog.GutendexCatalogProvider
import com.nexo.data.remote.catalog.GutendexDataSource
import com.nexo.data.remote.catalog.KtorCatalogFileDownloader
import com.nexo.data.remote.catalog.KtorCatalogHttpTransport
import com.nexo.data.remote.catalog.LiveCatalogProvider
import com.nexo.data.remote.catalog.OpenLibraryCatalogProvider
import com.nexo.data.remote.catalog.OpenLibraryDataSource
import com.nexo.data.remote.catalog.RebuildingCatalogProvider
import com.nexo.data.remote.catalog.RoomDiscoverCache
import com.nexo.data.remote.catalog.androidAppIdentityOrNull
import com.nexo.data.remote.catalog.googleBooksProviderOrNull
import com.nexo.data.remote.drive.DriveCoordinator
import com.nexo.data.remote.drive.DriveOAuthSession
import com.nexo.data.remote.drive.DriveTokenApi
import com.nexo.data.remote.drive.DriveTokenStore
import com.nexo.data.remote.drive.EncryptedDriveTokenStore
import com.nexo.data.remote.drive.GoogleDriveAuthHelper
import com.nexo.data.remote.drive.InMemoryDriveTokenStore
import com.nexo.data.remote.drive.KtorAuthApi
import com.nexo.data.remote.drive.driveOAuthRedirectUri
import com.nexo.data.remote.supabase.SupabaseBookCatalogDataSource
import com.nexo.data.remote.supabase.SupabaseBookCatalogSync
import com.nexo.data.remote.supabase.SupabaseClientProvider
import com.nexo.data.remote.supabase.SupabaseProgressDataSource
import com.nexo.data.remote.supabase.SupabaseProgressSync
import com.nexo.data.remote.sync.DriveColdBackupService
import com.nexo.data.remote.sync.GoogleDriveSyncService
import com.nexo.data.remote.sync.OutboxCommit
import com.nexo.data.remote.sync.StorageSyncRemoteDataSource
import com.nexo.data.remote.sync.SyncService
import com.nexo.data.repository.SupabaseAuthRepository
import com.nexo.data.session.EncryptedSessionSettings
import com.nexo.data.session.InMemorySessionStore
import com.nexo.data.session.PreferencesSessionStore
import com.nexo.data.session.SessionManager
import com.nexo.data.session.SessionStore
import com.nexo.data.session.SupabaseSessionManager
import com.nexo.data.storage.AppInternalCoverStorage
import com.nexo.data.storage.CoverStorage
import com.nexo.data.sync.DictionarySyncService
import com.nexo.data.update.AndroidUpdateNetworkGate
import com.nexo.data.update.UpdateDownloader
import com.nexo.data.update.UpdateFeedService
import com.nexo.di.createConnectivityObserver
import com.nexo.domain.access.LegalAccess
import com.nexo.domain.connectivity.ConnectivityObserver
import com.nexo.domain.error.AppError
import com.nexo.domain.error.ErrorCategory
import com.nexo.domain.repository.AuthRepository
import io.github.jan.supabase.auth.MemorySessionManager
import io.github.jan.supabase.auth.SettingsSessionManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import io.github.jan.supabase.auth.SessionManager as SupabaseAuthSessionManager

class NetworkModule(
    private val context: Context,
    private val databaseModule: DatabaseModule,
    @Suppress("UNUSED_PARAMETER") private val preferencesModule: PreferencesModule,
    /**
     * Local-catalog lookup by `books.source_item_id`, used to flag an addon
     * option whose item is already on the shelf. Defaults to "owns nothing":
     * an unknown item must never hide a download.
     */
    private val ownedLookup: suspend (sourceItemId: String) -> Boolean = { false },
    /**
     * The same cover store import persists through, so a metadata-addon cover
     * lands in the same place as an EPUB one.
     */
    private val coverStorage: CoverStorage = AppInternalCoverStorage(context.applicationContext),
) {
    val driveTokenStore: DriveTokenStore by lazy {
        runCatching { EncryptedDriveTokenStore(context.applicationContext) }
            .getOrElse { InMemoryDriveTokenStore() }
    }

    val driveTokenApi: DriveTokenApi by lazy {
        KtorAuthApi(HttpClient())
    }

    val driveOAuthSession: DriveOAuthSession by lazy {
        DriveOAuthSession(
            clientId = BuildConfig.GOOGLE_OAUTH_ANDROID_CLIENT_ID,
            redirectUri = driveOAuthRedirectUri(BuildConfig.GOOGLE_OAUTH_ANDROID_CLIENT_ID),
            tokenStore = driveTokenStore,
            tokenApi = driveTokenApi,
        )
    }

    val googleDriveAuthHelper: GoogleDriveAuthHelper by lazy {
        GoogleDriveAuthHelper(
            context = context.applicationContext,
            session = driveOAuthSession,
        )
    }

    val driveCoordinator: DriveCoordinator by lazy {
        DriveCoordinator(
            context = context.applicationContext,
            tokenStore = driveTokenStore,
            tokenApi = driveTokenApi,
            clientId = BuildConfig.GOOGLE_OAUTH_ANDROID_CLIENT_ID,
        )
    }

    val driveRemoteDataSource: StorageSyncRemoteDataSource by lazy {
        driveCoordinator.buildDataSource()
    }

    val sessionManager: SessionManager by lazy {
        SupabaseSessionManager(sessionStore)
    }

    /**
     * Encrypted AuthSession metadata mirror (0.3.5 secrets encryption).
     * PreferencesSessionStore is EncryptedSharedPreferences-backed; the in-memory fallback preserves the
     * historical behavior on Keystore failure instead of crashing startup (same policy as [driveTokenStore]).
     */
    val sessionStore: SessionStore by lazy {
        runCatching { PreferencesSessionStore(context.applicationContext) }
            .getOrElse { InMemorySessionStore() }
    }

    /**
     * Encrypted supabase-kt token store (0.3.5 secrets encryption). The access/refresh pair supabase-kt
     * auto-persists now lands in EncryptedSharedPreferences instead of its plaintext SharedPreferences default.
     * Keystore failure degrades to process-memory storage (session lost on restart, app keeps working).
     */
    val supabaseTokenSessionManager: SupabaseAuthSessionManager by lazy {
        runCatching {
            SettingsSessionManager(
                EncryptedSessionSettings.create(context.applicationContext, BuildConfig.SUPABASE_URL),
            )
        }.getOrElse { MemorySessionManager() }
    }

    init {
        // Must run before the first SupabaseClientProvider.client access (AppContainer builds NetworkModule
        // first), otherwise token persistence silently stays plaintext.
        SupabaseClientProvider.configureSessionManager(supabaseTokenSessionManager)
    }

    val authRepository: AuthRepository by lazy {
        SupabaseAuthRepository(
            sessionManager = sessionManager,
        )
    }

    val syncService: SyncService by lazy {
        GoogleDriveSyncService(
            outboxDao = databaseModule.syncOutboxDao,
            bookDao = databaseModule.bookDao,
            mappingDao = databaseModule.syncFileMappingDao,
            highlightDao = databaseModule.highlightDao,
            bookmarkDao = databaseModule.bookmarkDao,
            sessionManager = sessionManager,
            remoteDataSource = driveRemoteDataSource,
            localBooksDir = context.applicationContext.filesDir.resolve("books"),
            isEnabled = driveCoordinator::isEnabled,
            tokenRefresher = { driveCoordinator.refreshAccessToken() },
            diagnosticError =
                AppError(
                    category = ErrorCategory.CONFIG_ERROR,
                    code = "SYNC_DRIVE_NOT_AUTHORIZED",
                    message = "Google Drive not authorized. Authorize in Settings → Data & Storage.",
                    component = "AppContainer",
                ),
        )
    }

    val supabaseProgressDataSource: SupabaseProgressDataSource by lazy {
        SupabaseProgressDataSource()
    }

    val supabaseProgressSync: SupabaseProgressSync by lazy {
        SupabaseProgressSync(
            outboxDao = databaseModule.syncOutboxDao,
            bookDao = databaseModule.bookDao,
            readingProgressDao = databaseModule.readingProgressDao,
            bookmarkDao = databaseModule.bookmarkDao,
            highlightDao = databaseModule.highlightDao,
            readingSessionDao = databaseModule.readingSessionDao,
            sessionManager = sessionManager,
            dataSource = supabaseProgressDataSource,
            outboxCommit = outboxCommit,
        )
    }

    /**
     * Dictionary push/pull (FR-09). Reuses the same session manager as the
     * other Supabase syncers; the remote default is the shared
     * `user_dictionary_words` contract.
     */
    val dictionarySyncService: DictionarySyncService by lazy {
        DictionarySyncService(
            dao = databaseModule.dictionaryWordDao,
            sessionManager = sessionManager,
        )
    }

    val supabaseBookCatalogDataSource: SupabaseBookCatalogDataSource by lazy {
        SupabaseBookCatalogDataSource()
    }

    val supabaseBookCatalogSync: SupabaseBookCatalogSync by lazy {
        SupabaseBookCatalogSync(
            outboxDao = databaseModule.syncOutboxDao,
            bookDao = databaseModule.bookDao,
            sessionManager = sessionManager,
            dataSource = supabaseBookCatalogDataSource,
            remoteDataSource = driveRemoteDataSource,
            driveTokenRefresher = { driveCoordinator.refreshAccessToken() },
            localBooksDir = context.applicationContext.filesDir.resolve("books"),
            progressDataSource = supabaseProgressDataSource,
            outboxCommit = outboxCommit,
        )
    }

    val driveColdBackupService: DriveColdBackupService by lazy {
        DriveColdBackupService(
            remoteDataSource = driveRemoteDataSource,
            bookDao = databaseModule.bookDao,
            readingProgressDao = databaseModule.readingProgressDao,
            highlightDao = databaseModule.highlightDao,
            bookmarkDao = databaseModule.bookmarkDao,
            readingSessionDao = databaseModule.readingSessionDao,
            bookCatalogDataSource = supabaseBookCatalogDataSource,
            progressDataSource = supabaseProgressDataSource,
            sessionManager = sessionManager,
        )
    }

    // ── sync-layer-split PR-1: OutboxCommit helper ────────────────────────
    // Centralised ack/increment/prune policy used by both Supabase syncers.
    // Lives in NetworkModule alongside the per-domain syncers that consume it.
    val outboxCommit: OutboxCommit by lazy { OutboxCommit(databaseModule.syncOutboxDao) }

    // ── discover-catalog PR-2: dedicated catalog client ───────────────
    // Separate OkHttp stack (timeouts, JSON, identified UA, HTTPS-only by
    // constant base URLs + network_security_config) so public catalog
    // traffic never shares the Drive/Supabase client. No user_books or
    // outbox writes pass through here — search/detail only.
    // Engine is OkHttp (not CIO): CIO failed to reach the catalog on real
    // devices while the OkHttp-backed Supabase/Drive clients worked, so the
    // catalog now uses the proven engine.
    val catalogHttpClient: HttpClient by lazy {
        HttpClient(OkHttp) {
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        isLenient = true
                    },
                )
            }
            install(HttpTimeout) {
                requestTimeoutMillis = 15_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 15_000
            }
            defaultRequest {
                header(HttpHeaders.UserAgent, ANDROID_USER_AGENT)
            }
        }
    }

    val catalogTransport: CatalogHttpTransport by lazy {
        KtorCatalogHttpTransport(catalogHttpClient)
    }

    // discover-screen U3a: binary catalog downloads reuse the catalog client
    // identity (UA + timeouts) but live on their own streaming port.
    val catalogFileDownloader: CatalogFileDownloader by lazy {
        KtorCatalogFileDownloader(catalogHttpClient)
    }

    /** Internal cache where catalog downloads stage before import (WU6). */
    val catalogTempDir: java.io.File by lazy {
        java.io.File(context.cacheDir, "catalog")
    }

    /** Internal target tree where imported book binaries are stored (WU6, FR-03). */
    val libraryBooksDir: java.io.File by lazy {
        java.io.File(context.filesDir, "books")
    }

    val gutendexDataSource: GutendexDataSource by lazy {
        GutendexDataSource(catalogTransport)
    }

    val openLibraryDataSource: OpenLibraryDataSource by lazy {
        OpenLibraryDataSource(catalogTransport)
    }

    /**
     * Google Books (U2, fail-closed): null when `GOOGLE_BOOKS_KEY` is
     * absent/blank (key not provided yet) so the composite fan-out — already
     * failure-isolated per provider (U1) — simply never sees the source and
     * the app keeps working on Open Library + Gutenberg.
     *
     * The key in `local.properties` is restricted to Android apps
     * (package + signing SHA-1), so the app identity headers travel with every
     * Google Books request; without them the API answers 403
     * `API_KEY_ANDROID_APP_BLOCKED` for an empty package.
     */
    val googleBooksDataSource: GoogleBooksDataSource? by lazy {
        BuildConfig.GOOGLE_BOOKS_KEY.trim().takeIf { it.isNotEmpty() }?.let {
            val identity = androidAppIdentityOrNull(context)
            GoogleBooksDataSource(
                catalogTransport,
                it,
                androidPackage = identity?.packageName,
                androidCert = identity?.certSha1,
            )
        }
    }

    val googleBooksCatalogProvider: GoogleBooksCatalogProvider? by lazy {
        val identity = androidAppIdentityOrNull(context)
        googleBooksProviderOrNull(
            catalogTransport,
            BuildConfig.GOOGLE_BOOKS_KEY,
            androidPackage = identity?.packageName,
            androidCert = identity?.certSha1,
        )
    }

    /**
     * Dedicated addon client. Mirrors the catalog client config (JSON,
     * timeouts, identified UA) but disables automatic redirect following at
     * both the Ktor and OkHttp layers so [KtorAddonHttpTransport] re-vets
     * every hop (SSRF guard) before sending the next request.
     */
    val addonHttpClient: HttpClient by lazy {
        HttpClient(OkHttp) {
            followRedirects = false
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        isLenient = true
                    },
                )
            }
            install(HttpTimeout) {
                requestTimeoutMillis = 15_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 15_000
            }
            defaultRequest {
                header(HttpHeaders.UserAgent, ANDROID_USER_AGENT)
            }
            engine {
                config {
                    followRedirects(false)
                    followSslRedirects(false)
                    dns(AddonGuardedDns(allowLocal = { addonNetworkPolicyStore.allowLocalNetwork() }))
                }
            }
        }
    }

    /** Durable opt-in for LAN/loopback addon endpoints; defaults to false. */
    private val addonNetworkPolicyStore: AddonNetworkPolicyStore by lazy {
        PersistentAddonNetworkPolicyStore(context)
    }

    /** The addon network layer, shared by the registry and the deep-link flows. */
    val addonHttpTransport: AddonHttpTransport by lazy {
        KtorAddonHttpTransport(
            client = addonHttpClient,
            allowLocal = { addonNetworkPolicyStore.allowLocalNetwork() },
        )
    }

    val addonRegistry: AddonRegistry by lazy {
        AddonRegistry(
            databaseModule.installedAddonDao,
            addonHttpTransport,
            // U5: durable consent (survives process restart); delivers the
            // persistence deferred from U4's in-memory default.
            PersistentAddonConsentStore(context),
        )
    }

    /**
     * U5: resolves one installed addon's reading links for [book] through the
     * v3 `stream` resource. Fail-closed: an unknown addon, a missing disclosure
     * consent, or an addon that declares no `stream` all resolve to an empty
     * [LegalAccess] with zero I/O (the fan-out re-checks consent itself, before
     * any transport call).
     */
    val addonResolveForBook: suspend (addonId: String, book: CatalogBook) -> LegalAccess =
        { addonId, book ->
            val row = addonRegistry.listInstalled().find { it.id == addonId }
            if (row == null) {
                LegalAccess(book.id, false, null, emptyList())
            } else {
                addonProvider(listOf(row)).resolveAccess(book)
            }
        }

    // ── addon-registry PR4: live composite ─────────────────────────────
    // The composite rebuilds from installed addon rows whenever the registry
    // mutates (install/enable/disable/uninstall), so addon sources stop or
    // start contributing immediately; rows are re-read after restart (A1/A4).
    val addonTransport: KtorAddonHttpTransport by lazy {
        KtorAddonHttpTransport(
            client = addonHttpClient,
            allowLocal = { addonNetworkPolicyStore.allowLocalNetwork() },
        )
    }

    // One response cache and one circuit breaker for the whole process: the
    // composite rebuilds on every registry mutation, and a fresh cache per
    // rebuild would defeat both the catalog ttl and the "3 consecutive failures"
    // rule.
    private val addonTtlCache: TtlCache by lazy { TtlCache() }
    private val addonCircuitBreaker: CircuitBreaker by lazy { CircuitBreaker() }

    private val addonProtocolTransport: AddonProtocolTransport by lazy {
        AddonProtocolTransport(addonTransport)
    }

    val addonClient: AddonClient by lazy {
        AddonClient(
            transport = addonProtocolTransport,
            cache = addonTtlCache,
            breaker = addonCircuitBreaker,
        )
    }

    /**
     * Library-side metadata enrichment (Task 19): asks the `meta` resource about
     * books the reader already owns, gated on the per-addon `library_meta`
     * consent. Reuses the shared response cache (24 h entries), the shared
     * circuit breaker, the shared transport and the same [CoverStorage] import
     * writes covers through.
     */
    val libraryMetadataService: LibraryMetadataService by lazy {
        LibraryMetadataService(
            installedAddons = { addonRegistry.listInstalled() },
            client = addonClient,
            consent = addonRegistry.consent,
            cache = addonTtlCache,
            coverStorage = coverStorage,
            fetchCover = { url ->
                val resource = addonTransport.fetch(url)
                if (resource.status in 200..299) resource.body else null
            },
        )
    }

    /** The v3 fan-out over [rows]; `isOwned` flags an item already on the shelf. */
    private fun addonProvider(rows: List<InstalledAddonRow>): AddonCatalogProvider =
        AddonCatalogProvider(
            addons = rows,
            client = addonClient,
            consent = addonRegistry.consent,
            isOwned = { sourceItemId -> ownedLookup(sourceItemId) },
        )

    val rebuildingCatalogProvider: RebuildingCatalogProvider by lazy {
        val provider =
            RebuildingCatalogProvider {
                CompositeCatalogProvider(
                    catalogProvidersWithAddons(
                        builtIns =
                            listOfNotNull(
                                GutendexCatalogProvider(gutendexDataSource),
                                OpenLibraryCatalogProvider(openLibraryDataSource),
                                // Fail-closed: absent/blank GOOGLE_BOOKS_KEY ⇒ null ⇒ omitted.
                                googleBooksCatalogProvider,
                            ),
                        curated = CuratedCatalogProvider(context),
                        installedAddons = addonRegistry.listInstalled(),
                        addonTransport = addonTransport,
                        // U4: providers share the registry consent store so a
                        // recorded disclosure consent unblocks the stream resource.
                        addonConsent = addonRegistry.consent,
                        // Shared across rebuilds, so ttl and breaker survive them.
                        addonClient = addonClient,
                        isOwned = { sourceItemId -> ownedLookup(sourceItemId) },
                    ),
                    cache = RoomDiscoverCache(databaseModule.discoverCacheDao),
                )
            }
        addonRegistry.addOnChangedListener { provider.invalidate() }
        provider
    }

    val catalogProvider: CatalogProvider by lazy { LiveCatalogProvider(rebuildingCatalogProvider) }

    // discover-screen U1: app-lifetime connectivity observer. Network callbacks
    // are process-global, so this singleton has no cleanup hook.
    // SDD android-tooling-hygiene WS2a slice 4: delegated to the shared factory
    // also used by HiltFoundationModule (Hilt graph + manual container agree).
    val connectivityObserver: ConnectivityObserver by lazy {
        createConnectivityObserver(context)
    }

    // ── app-auto-update PR2: Android self-check slice ───────────────────
    // Dedicated feed client (same OkHttp + timeouts + JSON shape as the
    // catalog client, separate instance so update traffic stays isolated).
    // Feed URL comes from BuildConfig.UPDATE_FEED_URL; empty = disabled.
    val updateHttpClient: HttpClient by lazy {
        HttpClient(OkHttp) {
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        isLenient = true
                    },
                )
            }
            install(HttpTimeout) {
                requestTimeoutMillis = 15_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 15_000
            }
            defaultRequest {
                header(HttpHeaders.UserAgent, ANDROID_USER_AGENT)
            }
        }
    }

    val updateFeedService: UpdateFeedService by lazy {
        UpdateFeedService(updateHttpClient, BuildConfig.UPDATE_FEED_URL)
    }

    val updateNetworkGate: AndroidUpdateNetworkGate by lazy {
        AndroidUpdateNetworkGate(context.applicationContext, connectivityObserver)
    }

    val updateDownloader: UpdateDownloader by lazy {
        UpdateDownloader(context.applicationContext)
    }
}
