package com.nexo.di.modules

import android.content.Context
import com.nexo.data.audiobook.AndroidAsrPluginClient
import com.nexo.data.audiobook.AsrPluginGateway
import com.nexo.data.audiobook.AsrPluginInstaller
import com.nexo.data.audiobook.AudiobookDownloader
import com.nexo.data.audiobook.ParakeetTranscriptionEngine
import com.nexo.data.audiobook.TinyAsrTranscriptionEngine
import com.nexo.data.audiobook.TranscriptionModelManager
import com.nexo.data.local.dao.AudiobookEpubLinkDao
import com.nexo.data.local.dao.AudiobookTrackDao
import com.nexo.data.remote.supabase.SupabaseAudiobookTranscriptSync
import com.nexo.data.remote.supabase.SupabaseProgressSync
import com.nexo.data.update.ApkDownloadEngine
import com.nexo.data.update.UpdateFeedService
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.repository.ReaderRepository
import com.nexo.domain.repository.ReadingStatsRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.presentation.feature.audiobook.AudiobookPlaybackEngine
import com.nexo.presentation.feature.audiobook.AudiobookPlayerController
import com.nexo.presentation.feature.audiobook.AudiobookRemoteProgressSource
import com.nexo.presentation.feature.audiobook.Media3PlaybackEngine
import com.nexo.presentation.feature.audiobook.SharedPreferencesAudiobookAudioSettingsStore
import com.nexo.presentation.feature.audiobook.SharedPreferencesAudiobookPlaybackSpeedStore
import com.nexo.presentation.feature.audiobook.SupabaseAudiobookRemoteProgressSource
import com.nexo.presentation.feature.audiobook.WorkManagerAudiobookDownloadManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AudiobookModule {
    @Provides
    @Singleton
    fun provideAsrPluginGateway(
        @ApplicationContext context: Context,
    ): AsrPluginGateway = AndroidAsrPluginClient(context)

    @Provides
    @Singleton
    fun provideParakeetTranscriptionEngine(
        pluginGateway: AsrPluginGateway,
    ): ParakeetTranscriptionEngine = ParakeetTranscriptionEngine(pluginGateway)

    @Provides
    @Singleton
    fun provideTinyAsrTranscriptionEngine(
        pluginGateway: AsrPluginGateway,
    ): TinyAsrTranscriptionEngine = TinyAsrTranscriptionEngine(pluginGateway)

    @Provides
    @Singleton
    fun provideAsrPluginInstaller(
        @ApplicationContext context: Context,
        @Named(NetworkModule.UPDATE_DOWNLOAD_HTTP_CLIENT) downloadClient: HttpClient,
        updateFeedService: UpdateFeedService,
    ): AsrPluginInstaller =
        AsrPluginInstaller(
            context = context,
            downloadEngine = ApkDownloadEngine(downloadClient),
            updateFeedService = updateFeedService,
        )

    @Provides
    @Singleton
    fun provideAudiobookPlaybackEngine(
        @ApplicationContext context: Context,
    ): AudiobookPlaybackEngine = Media3PlaybackEngine(context)

    @Provides
    @Singleton
    fun provideAudiobookRemoteProgressSource(
        sync: SupabaseProgressSync,
    ): AudiobookRemoteProgressSource = SupabaseAudiobookRemoteProgressSource(sync)

    @Provides
    @Singleton
    fun provideAudiobookPlayerController(
        @ApplicationContext context: Context,
        trackDao: AudiobookTrackDao,
        libraryRepository: LibraryRepository,
        readerRepository: ReaderRepository,
        readingStatsRepository: ReadingStatsRepository,
        activeUserProvider: ActiveUserProvider,
        remoteProgress: AudiobookRemoteProgressSource,
        engine: AudiobookPlaybackEngine,
        audiobookDownloader: AudiobookDownloader,
        transcriptionModelManager: TranscriptionModelManager,
        parakeetEngine: ParakeetTranscriptionEngine,
        tinyAsrEngine: TinyAsrTranscriptionEngine,
        transcriptSync: SupabaseAudiobookTranscriptSync,
        epubLinkDao: AudiobookEpubLinkDao,
    ): AudiobookPlayerController =
        AudiobookPlayerController(
            trackDao = trackDao,
            libraryRepository = libraryRepository,
            readerRepository = readerRepository,
            activeUserProvider = activeUserProvider,
            remoteProgress = remoteProgress,
            engine = engine,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            offlineDownloader = audiobookDownloader,
            audioSettingsStore = SharedPreferencesAudiobookAudioSettingsStore(context),
            readingStatsRepository = readingStatsRepository,
            transcriptionModelManager = transcriptionModelManager,
            parakeetEngine = parakeetEngine,
            tinyAsrEngine = tinyAsrEngine,
            transcriptSync = transcriptSync,
            playbackSpeedStore = SharedPreferencesAudiobookPlaybackSpeedStore(context),
            backgroundDownloads = WorkManagerAudiobookDownloadManager(context),
            epubLinkDao = epubLinkDao,
        )
}
