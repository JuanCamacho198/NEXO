package com.nexo.data.remote.addons

import com.nexo.data.local.dao.AddonDao

/** Health derived from local timestamps: an error at the same millisecond as the last ok wins. */
fun deriveAddonHealth(
    lastOkAt: Long,
    lastErrorAt: Long,
): AddonHealth =
    when {
        lastOkAt == 0L && lastErrorAt == 0L -> AddonHealth.UNKNOWN
        lastErrorAt >= lastOkAt -> AddonHealth.ERROR
        else -> AddonHealth.OK
    }

/** Stable local health error codes, mirrored with desktop (never synced). */
object AddonHealthCodes {
    const val TIMEOUT = "TIMEOUT"
    const val NETWORK = "NETWORK"
    const val MANIFEST_ID_CHANGED = "MANIFEST_ID_CHANGED"
    const val REQUEST_TIMEOUT = "ADDON_TIMEOUT"
    const val REQUEST_NETWORK = "ADDON_NETWORK"
    const val REQUEST_STATUS = "ADDON_STATUS"
    const val REQUEST_PAYLOAD = "ADDON_PAYLOAD"
    const val REQUEST_ERROR = "ADDON_ERROR"

    fun refreshStatus(status: Int): String = "HTTP_$status"

    fun requestFailure(reason: String): String =
        when (reason) {
            "TIMEOUT" -> REQUEST_TIMEOUT
            "NETWORK" -> REQUEST_NETWORK
            "STATUS" -> REQUEST_STATUS
            "PAYLOAD" -> REQUEST_PAYLOAD
            else -> REQUEST_ERROR
        }
}

/** Records per-addon request health transitions into the local registry row. */
interface AddonHealthRecorder {
    suspend fun recordSuccess(addonId: String)

    suspend fun recordFailure(
        addonId: String,
        code: String,
    )
}

/**
 * Local-only health transitions. Steady-state ok or a repeat of the same error
 * code writes nothing, so a busy fan-out cannot turn every request into a row
 * update; only the ok→error and error→ok transitions (and code changes) persist.
 */
class AddonHealthStore(
    private val dao: AddonDao,
    private val now: () -> Long = { System.currentTimeMillis() },
) : AddonHealthRecorder {
    override suspend fun recordSuccess(addonId: String) {
        dao.applyHealthSuccess(addonId, now())
    }

    override suspend fun recordFailure(
        addonId: String,
        code: String,
    ) {
        dao.applyHealthFailure(addonId, code, now())
    }
}
