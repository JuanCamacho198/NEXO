package com.nexo.presentation.notification

import androidx.annotation.StringRes
import com.nexo.R
import com.nexo.domain.event.NoticeTone
import com.nexo.domain.event.UiEvent
import com.nexo.domain.notification.NotificationErrorHygiene
import com.nexo.domain.notification.ToastRequest
import com.nexo.domain.notification.ToastSink
import com.nexo.domain.notification.ToastType

/**
 * Android glue for the pure [com.nexo.domain.notification.NotificationSurfaces].
 *
 * Maps a [ToastRequest] to a [UiEvent.ShowToast] whose message is the localized
 * text of the request's i18n key. The key is resolved through [resolveMessage]
 * so the domain layer keeps storing keys, never resolved strings; re-rendering a
 * history row (or the toast) after a language switch uses the same lookup.
 *
 * Guards user-facing toasts with raw technical-error hygiene and a short
 * deduplication window ([TOAST_DEDUP_WINDOW_MS]) matching Desktop's toast queue.
 */
class UiEventToastSink(
    private val emit: (UiEvent) -> Unit,
    private val resolveMessage: (ToastRequest) -> String,
    private val now: () -> Long = System::currentTimeMillis,
) : ToastSink {
    private val recentToasts = mutableMapOf<String, Long>()

    override fun push(request: ToastRequest) {
        if (NotificationErrorHygiene.containsRawTechnicalError(request.i18nParams)) return
        val message = resolveMessage(request).trim()
        if (message.isEmpty()) return
        if (request.type == ToastType.ERROR && NotificationErrorHygiene.isRawTechnicalErrorText(message)) {
            return
        }

        val timestamp = now()
        val dedupKey = "${request.type.name}::$message"
        val isDuplicate =
            synchronized(recentToasts) {
                recentToasts.entries.removeAll { (_, seenAt) -> timestamp - seenAt >= TOAST_DEDUP_WINDOW_MS }
                val previous = recentToasts[dedupKey]
                if (previous != null && timestamp - previous < TOAST_DEDUP_WINDOW_MS) {
                    recentToasts[dedupKey] = timestamp
                    true
                } else {
                    recentToasts[dedupKey] = timestamp
                    false
                }
            }
        if (isDuplicate) return

        val tone =
            when (request.type) {
                ToastType.INFO -> NoticeTone.INFO
                ToastType.SUCCESS -> NoticeTone.SUCCESS
                ToastType.ERROR -> NoticeTone.ERROR
            }
        emit(UiEvent.ShowToast(message = message, tone = tone))
    }

    companion object {
        /** Identical toasts within this window refresh their cooldown instead of stacking. */
        const val TOAST_DEDUP_WINDOW_MS: Long = 30_000L

        /**
         * Key -> string resource. Shared with [AndroidOsNotifier] so the toast
         * and the OS banner render the same message. Unknown keys degrade to
         * [R.string.notifications_empty] rather than crashing a delivery.
         */
        @StringRes
        fun stringResFor(i18nKey: String): Int =
            when (i18nKey) {
                "notifications.event.import.success" -> R.string.notifications_event_import_success
                "notifications.event.import.error" -> R.string.notifications_event_import_error
                "notifications.event.import.batch" -> R.string.notifications_event_import_batch
                "notifications.event.sync.success" -> R.string.notifications_event_sync_success
                "notifications.event.sync.error" -> R.string.notifications_event_sync_error
                "notifications.event.addons.success" -> R.string.notifications_event_addons_success
                "notifications.event.addons.error" -> R.string.notifications_event_addons_error
                "notifications.event.update.info" -> R.string.notifications_event_update_info
                "notifications.event.library.success" -> R.string.notifications_event_library_success
                "notifications.event.streak.success" -> R.string.notifications_event_streak_success
                "notifications.event.streak.warning" -> R.string.notifications_event_streak_warning
                "notifications.event.streak.error" -> R.string.notifications_event_streak_error
                "notifications.event.goal.success" -> R.string.notifications_event_goal_success
                "notifications.event.goal.info" -> R.string.notifications_event_goal_info
                "notifications.event.goal.warning" -> R.string.notifications_event_goal_warning
                "notifications.event.goal.error" -> R.string.notifications_event_goal_error
                "notifications.reminder.daily" -> R.string.notifications_reminder_daily
                "notifications.reminder.streak" -> R.string.notifications_reminder_streak
                "notifications.reminder.vocabulary" -> R.string.notifications_reminder_vocabulary
                "notifications.update.available" -> R.string.notifications_update_available
                else -> R.string.notifications_empty
            }

        /**
         * Resolves the key to its resource and formats any [params] using the
         * given [context]. Params are applied positionally in the order their
         * key names sort (so a caller supplies `p1`, `p2`, … and the string
         * declares `%1$s`, `%2$s`, …). A string with no placeholders ignores a
         * supplied param map, so a key can gain or lose params without breaking
         * an older stored entry; a formatting failure degrades to the raw text.
         */
        fun format(
            context: android.content.Context,
            i18nKey: String,
            params: Map<String, String>?,
        ): String {
            val res = stringResFor(i18nKey)
            if (params.isNullOrEmpty()) return context.getString(res)
            val ordered =
                params.entries
                    .sortedBy { (key, _) -> key.replace(Regex("[^0-9]"), "").toIntOrNull() ?: Int.MAX_VALUE }
                    .map { it.value }
                    .toTypedArray()
            return runCatching { context.getString(res, *ordered) }.getOrDefault(context.getString(res))
        }
    }
}
