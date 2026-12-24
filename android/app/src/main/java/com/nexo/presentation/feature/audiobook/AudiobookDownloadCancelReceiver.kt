package com.nexo.presentation.feature.audiobook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.WorkManager

/** Handles the notification's Cancel action by cancelling the unique download work. */
class AudiobookDownloadCancelReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != ACTION_CANCEL_AUDIOBOOK_DOWNLOAD) return
        val workName = intent.getStringExtra(EXTRA_WORK_NAME)?.takeIf { it.isNotBlank() } ?: return
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(workName)
        AudiobookDownloadPayloadStore(context).deleteWork(workName)
    }

    companion object {
        const val ACTION_CANCEL_AUDIOBOOK_DOWNLOAD = "com.nexo.action.CANCEL_AUDIOBOOK_DOWNLOAD"
        const val EXTRA_WORK_NAME = "work_name"
    }
}
