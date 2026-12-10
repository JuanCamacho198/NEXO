package com.nexo.data.remote.supabase

import android.content.Context

class ClockOffsetPreferences(
    context: Context,
) : ClockOffsetSampleStore {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(): List<Long> =
        prefs
            .getString(KEY_SAMPLES, null)
            .orEmpty()
            .split(',')
            .mapNotNull { it.toLongOrNull() }

    override fun save(samples: List<Long>) {
        prefs.edit().putString(KEY_SAMPLES, samples.joinToString(",")).apply()
    }

    private companion object {
        const val FILE = "nexo_clock_offset"
        const val KEY_SAMPLES = "samples"
    }
}
