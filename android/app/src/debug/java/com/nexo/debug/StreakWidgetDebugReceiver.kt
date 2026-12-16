package com.nexo.debug

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.glance.appwidget.updateAll
import com.nexo.presentation.widget.StreakWidget
import com.nexo.presentation.widget.StreakWidgetData
import com.nexo.presentation.widget.StreakWidgetReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Debug builds only: drives the streak widget from `adb` for visual checks.
 *
 * ```
 * adb shell am broadcast -n com.nexo/.debug.StreakWidgetDebugReceiver -a com.nexo.debug.WIDGET_PIN
 * adb shell am broadcast -n com.nexo/.debug.StreakWidgetDebugReceiver -a com.nexo.debug.WIDGET_FORCE \
 *     --ei streak 12 --ei minutes 30 --ei goal 30 --ei hour 14
 * adb shell am broadcast -n com.nexo/.debug.StreakWidgetDebugReceiver -a com.nexo.debug.WIDGET_CLEAR
 * ```
 */
class StreakWidgetDebugReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        when (intent.action) {
            ACTION_PIN -> requestPin(context)
            ACTION_FORCE -> {
                prefs(context)
                    .edit()
                    .putInt(StreakWidgetData.DEBUG_KEY_STREAK, intent.getIntExtra("streak", 0))
                    .putInt(StreakWidgetData.DEBUG_KEY_MINUTES, intent.getIntExtra("minutes", 0))
                    .putInt(StreakWidgetData.DEBUG_KEY_GOAL, intent.getIntExtra("goal", 0))
                    .putInt(StreakWidgetData.DEBUG_KEY_HOUR, intent.getIntExtra("hour", 0))
                    .commit()
                redraw(context)
            }
            ACTION_CLEAR -> {
                prefs(context).edit().clear().commit()
                redraw(context)
            }
        }
    }

    private fun requestPin(context: Context) {
        val manager = context.getSystemService(AppWidgetManager::class.java)
        if (manager.isRequestPinAppWidgetSupported) {
            manager.requestPinAppWidget(ComponentName(context, StreakWidgetReceiver::class.java), null, null)
        }
    }

    private fun redraw(context: Context) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                StreakWidget().updateAll(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(StreakWidgetData.DEBUG_PREFS, Context.MODE_PRIVATE)

    private companion object {
        const val ACTION_PIN = "com.nexo.debug.WIDGET_PIN"
        const val ACTION_FORCE = "com.nexo.debug.WIDGET_FORCE"
        const val ACTION_CLEAR = "com.nexo.debug.WIDGET_CLEAR"
    }
}
