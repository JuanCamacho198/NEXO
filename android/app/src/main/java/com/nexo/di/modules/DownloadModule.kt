package com.nexo.di.modules

import android.content.Context
import com.nexo.data.download.AndroidEbookDownloadNotifier
import com.nexo.data.download.EbookBackgroundDownloadManager
import com.nexo.data.download.EbookBackgroundDownloader
import com.nexo.data.remote.supabase.SupabaseBookCatalogSync
import com.nexo.domain.usecase.DownloadAndImportBookUseCase
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
interface EbookDownloadEntryPoint {
    fun ebookBackgroundDownloader(): EbookBackgroundDownloader
}

@Module
@InstallIn(SingletonComponent::class)
object DownloadModule {
    @Provides
    @Singleton
    fun provideEbookBackgroundDownloader(
        @ApplicationContext context: Context,
        downloadAndImportBookUseCase: DownloadAndImportBookUseCase,
        catalogSync: SupabaseBookCatalogSync,
    ): EbookBackgroundDownloader =
        EbookBackgroundDownloadManager(
            downloadAndImportBookUseCase = downloadAndImportBookUseCase,
            catalogSync = catalogSync,
            notifier = AndroidEbookDownloadNotifier(context.applicationContext),
        )
}
