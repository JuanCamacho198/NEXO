package com.nexo.di.modules

import com.nexo.data.remote.catalog.KtorRemoteCoverDownloader
import com.nexo.data.remote.catalog.OpenLibraryCoverEnricher
import com.nexo.data.remote.catalog.OpenLibraryDataSource
import com.nexo.data.session.UpdatePrefs
import com.nexo.data.storage.CoverStorage
import com.nexo.data.update.ApkDownloadEngine
import com.nexo.data.update.UpdateDownloadCoordinator
import com.nexo.data.update.UpdateDownloader
import com.nexo.data.update.UpdateFeedService
import com.nexo.domain.cover.BookCoverEnricher
import com.nexo.domain.repository.HomeRepository
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.repository.ReaderRepository
import com.nexo.domain.repository.ReadingStatsRepository
import com.nexo.domain.update.CheckForUpdatesUseCase
import com.nexo.domain.update.UpdateNetworkGate
import com.nexo.domain.update.UpdateSettingsStore
import com.nexo.domain.usecase.GetBookProgressUseCase
import com.nexo.domain.usecase.GetStatisticsUseCase
import com.nexo.domain.usecase.UpdateReadingProgressUseCase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.time.ZoneId
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object UseCaseModule {
    @Provides
    @Singleton
    fun provideBookCoverEnricher(
        openLibraryDataSource: OpenLibraryDataSource,
        @javax.inject.Named(NetworkModule.CATALOG_HTTP_CLIENT) client: io.ktor.client.HttpClient,
        coverStorage: CoverStorage,
        libraryRepository: LibraryRepository,
    ): BookCoverEnricher =
        OpenLibraryCoverEnricher(
            openLibraryDataSource = openLibraryDataSource,
            downloader = KtorRemoteCoverDownloader(client),
            coverStorage = coverStorage,
            libraryRepository = libraryRepository,
        )

    @Provides
    @Singleton
    fun provideUpdateReadingProgressUseCase(
        readerRepository: ReaderRepository,
    ): UpdateReadingProgressUseCase = UpdateReadingProgressUseCase(readerRepository)

    @Provides
    @Singleton
    fun provideGetStatisticsUseCase(
        readingStatsRepository: ReadingStatsRepository,
        homeRepository: HomeRepository,
        dailyGoalProvider: () -> Int,
    ): GetStatisticsUseCase =
        GetStatisticsUseCase(
            readingStatsRepository = readingStatsRepository,
            homeRepository = homeRepository,
            dailyGoalProvider = dailyGoalProvider,
            zoneId = ZoneId.systemDefault(),
        )

    @Provides
    @Singleton
    fun provideGetBookProgressUseCase(
        readerRepository: ReaderRepository,
    ): GetBookProgressUseCase = GetBookProgressUseCase(readerRepository)

    @Provides
    @Singleton
    fun provideCheckForUpdatesUseCase(
        fetcher: UpdateFeedService,
        suppression: UpdatePrefs,
        networkGate: UpdateNetworkGate,
        installSource: com.nexo.domain.update.UpdateInstallSourceReader,
    ): CheckForUpdatesUseCase =
        CheckForUpdatesUseCase(
            fetcher = fetcher,
            suppression = suppression,
            networkGate = networkGate,
            installSource = installSource,
        )

    /**
     * Kept apart from [provideCheckForUpdatesUseCase] so the downloader is only
     * built when the update dialog actually installs something.
     */
    @Provides
    @Singleton
    fun provideUpdateDownloader(
        @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
        coordinator: UpdateDownloadCoordinator,
    ): UpdateDownloader = UpdateDownloader(context, coordinator)

    @Provides
    @Singleton
    fun provideUpdateDownloadCoordinator(): UpdateDownloadCoordinator = UpdateDownloadCoordinator()

    @Provides
    @Singleton
    fun provideApkDownloadEngine(
        @javax.inject.Named(NetworkModule.UPDATE_DOWNLOAD_HTTP_CLIENT) client: io.ktor.client.HttpClient,
    ): ApkDownloadEngine = ApkDownloadEngine(client)

    @Provides
    @Singleton
    fun provideUpdateSettingsStore(prefs: UpdatePrefs): UpdateSettingsStore = prefs

    /**
     * Reads the installer package of the running build. Bound unconditionally:
     * the startup update check asks it on every cold start.
     */
    @Provides
    @Singleton
    fun provideUpdateInstallSourceReader(
        @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
    ): com.nexo.domain.update.UpdateInstallSourceReader =
        com.nexo.data.update
            .AndroidUpdateInstallSourceReader(context)
}
