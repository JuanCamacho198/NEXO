package com.nexo.data.remote.supabase

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.json.JSONObject
import java.time.Instant

private const val MAX_ADDON_ID_CHARS = 64
private const val MAX_ADDON_URL_CHARS = 2048

/** A full `user_addons` write as queued in the outbox; every field is the full row. */
data class AddonPush(
    val addonId: String,
    val url: String,
    val manifestJson: String,
    val enabled: Boolean,
    val position: Int,
    val streamConsent: Boolean,
    val libraryMetaConsent: Boolean,
    val updatedAt: String,
    val deletedAt: String? = null,
)

fun isoTimestamp(epochMillis: Long): String = Instant.ofEpochMilli(epochMillis).toString()

/** Parses a stored manifest string only when it is a JSON object. */
fun parseManifestJsonObject(raw: String): JSONObject? = runCatching { JSONObject(raw) }.getOrNull()

internal fun parseManifestKotlinJsonObject(raw: String): JsonObject? =
    runCatching {
        Json.parseToJsonElement(raw) as? JsonObject
    }.getOrNull()

fun AddonPush.toPayload(): String {
    val manifest = parseManifestJsonObject(manifestJson) ?: JSONObject()
    return JSONObject()
        .put("addonId", addonId)
        .put("url", url)
        .put("manifestJson", manifest)
        .put("enabled", enabled)
        .put("position", position)
        .put("streamConsent", streamConsent)
        .put("libraryMetaConsent", libraryMetaConsent)
        .put("updatedAt", updatedAt)
        .put("deletedAt", deletedAt ?: JSONObject.NULL)
        .toString()
}

private fun JSONObject.optNullableString(key: String): String? = if (isNull(key)) null else optString(key, null)

fun parseAddonPush(payload: String): AddonPush? =
    runCatching {
        val json = JSONObject(payload)
        val addonId = json.optString("addonId", json.optString("addon_id", ""))
        if (addonId.isEmpty() || addonId.length > MAX_ADDON_ID_CHARS) return null
        val url = json.optString("url", "")
        if (url.isEmpty() || url.length > MAX_ADDON_URL_CHARS) return null
        val manifest =
            json.optJSONObject("manifestJson")
                ?: json.optJSONObject("manifest_json")
                ?: json.optJSONObject("manifest")
                ?: return null
        val updatedAt = json.optString("updatedAt", json.optString("updated_at", ""))
        if (remoteStampMillis(updatedAt) == null) return null
        val enabled = json.optBoolean("enabled", true)
        val position = json.optInt("position", 0)
        val streamConsent = json.optBoolean("streamConsent", json.optBoolean("stream_consent", false))
        val libraryMetaConsent =
            json.optBoolean("libraryMetaConsent", json.optBoolean("library_meta_consent", false))
        val deletedAt = json.optNullableString("deletedAt") ?: json.optNullableString("deleted_at")
        AddonPush(
            addonId = addonId,
            url = url,
            manifestJson = manifest.toString(),
            enabled = enabled,
            position = position,
            streamConsent = streamConsent,
            libraryMetaConsent = libraryMetaConsent,
            updatedAt = updatedAt,
            deletedAt = deletedAt,
        )
    }.getOrNull()

/** Upsert body for `user_addons`, explicit nulls so restore clears `deleted_at`. */
fun AddonPush.toRow(userId: String): JsonObject =
    buildJsonObject {
        val manifest = parseManifestKotlinJsonObject(manifestJson) ?: throw IllegalArgumentException("manifestJson must be a JSON object")
        put("user_id", JsonPrimitive(userId))
        put("addon_id", JsonPrimitive(addonId))
        put("url", JsonPrimitive(url))
        put("manifest_json", manifest)
        put("enabled", JsonPrimitive(enabled))
        put("position", JsonPrimitive(position))
        put("stream_consent", JsonPrimitive(streamConsent))
        put("library_meta_consent", JsonPrimitive(libraryMetaConsent))
        put("updated_at", JsonPrimitive(updatedAt))
        put("deleted_at", deletedAt?.let(::JsonPrimitive) ?: JsonNull)
    }

@Serializable
data class RemoteAddonRow(
    @SerialName("addon_id") val addonId: String,
    val url: String = "",
    @SerialName("manifest_json") val manifestJson: JsonElement? = null,
    val enabled: Boolean = true,
    val position: Int = 0,
    @SerialName("stream_consent") val streamConsent: Boolean = false,
    @SerialName("library_meta_consent") val libraryMetaConsent: Boolean = false,
    @SerialName("updated_at") val updatedAt: String,
    @SerialName("deleted_at") val deletedAt: String? = null,
    @SerialName("synced_at") val syncedAt: String? = null,
)

data class AddonChanges(
    val rows: List<RemoteAddonRow>,
)
