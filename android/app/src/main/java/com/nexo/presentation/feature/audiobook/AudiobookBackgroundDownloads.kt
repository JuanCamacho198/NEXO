package com.nexo.presentation.feature.audiobook

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.nexo.data.audiobook.AudiobookDownloadState
import com.nexo.domain.model.CatalogBook
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull

/** App-side seam over WorkManager for background audiobook downloads. */
interface AudiobookBackgroundDownloadManager {
    fun enqueue(
        userId: String,
        catalogBook: CatalogBook,
    )

    /** Reactive state for one catalog book's unique download work. */
    fun observe(catalogBookId: String): Flow<AudiobookDownloadState>

    fun cancel(catalogBookId: String)
}

class WorkManagerAudiobookDownloadManager(
    private val context: Context,
    private val workManager: WorkManager? = null,
) : AudiobookBackgroundDownloadManager {
    override fun enqueue(
        userId: String,
        catalogBook: CatalogBook,
    ) {
        if (userId.isBlank()) return
        val workName = AudiobookDownloadWork.uniqueWorkName(catalogBook.id)
        val request =
            OneTimeWorkRequestBuilder<AudiobookDownloadWorker>()
                .setInputData(AudiobookDownloadWork.inputData(userId, catalogBook, workName))
                .setConstraints(
                    Constraints
                        .Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                ).build()
        workManager().enqueueUniqueWork(workName, ExistingWorkPolicy.REPLACE, request)
    }

    override fun observe(catalogBookId: String): Flow<AudiobookDownloadState> =
        workManager()
            .getWorkInfosForUniqueWorkFlow(AudiobookDownloadWork.uniqueWorkName(catalogBookId))
            .mapNotNull { infos: List<WorkInfo> -> infos.lastOrNull()?.let(AudiobookDownloadWork::mapWorkInfo) }
            .distinctUntilChanged()

    override fun cancel(catalogBookId: String) {
        workManager().cancelUniqueWork(AudiobookDownloadWork.uniqueWorkName(catalogBookId))
    }

    private fun workManager(): WorkManager = workManager ?: WorkManager.getInstance(context.applicationContext)
}
