package com.nexo.data.remote.addons.protocol

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.json.JSONObject

/** 24 hours: the upper bound every response cache hint is clamped to. */
const val MAX_CACHE_HINT_SECONDS: Int = 86_400

/**
 * Top-level response cache hints, in seconds. Each field is `null` when absent
 * or invalid; `cacheMaxAge = 0.0` is valid and means "do not cache".
 */
data class CacheHints(
    val cacheMaxAge: Double? = null,
    val staleRevalidate: Double? = null,
)

private fun readHintValue(value: Any?): Double? {
    val number =
        when (value) {
            is Number -> value.toDouble()
            is JsonPrimitive -> {
                if (value is JsonNull || value.isString) return null
                if (value.content == "true" || value.content == "false") return null
                value.doubleOrNull ?: return null
            }
            else -> return null
        }
    if (!number.isFinite() || number < 0.0) return null
    return if (number > MAX_CACHE_HINT_SECONDS) MAX_CACHE_HINT_SECONDS.toDouble() else number
}

private fun readField(
    raw: Any,
    key: String,
): Any? =
    when (raw) {
        is JSONObject -> if (raw.has(key)) raw.opt(key) else null
        is Map<*, *> -> raw[key]
        is JsonObject -> raw[key]
        else -> null
    }

/**
 * Parses `cacheMaxAge` and `staleRevalidate` from a top-level response envelope.
 * Non-object values and non-numeric / negative / non-finite values yield `null`.
 */
fun readCacheHints(parsedJson: Any?): CacheHints {
    val raw =
        when (parsedJson) {
            is JSONObject, is Map<*, *>, is JsonObject -> parsedJson
            else -> return CacheHints()
        }
    return CacheHints(
        cacheMaxAge = readHintValue(readField(raw, "cacheMaxAge")),
        staleRevalidate = readHintValue(readField(raw, "staleRevalidate")),
    )
}
