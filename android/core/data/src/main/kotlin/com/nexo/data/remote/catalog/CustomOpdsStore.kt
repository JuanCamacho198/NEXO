package com.nexo.data.remote.catalog

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.nexo.data.session.AccountPreferences
import com.nexo.domain.session.ActiveUserProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.URISyntaxException
import java.util.UUID

/**
 * User-configured OPDS 1.2 server (Komga, Kavita, Calibre-Web, etc.).
 */
@Serializable
data class CustomOpdsServer(
    val id: String,
    val name: String,
    val url: String,
    val username: String? = null,
    val password: String? = null,
) {
    val hasCredentials: Boolean
        get() = !username.isNullOrBlank() || !password.isNullOrBlank()

    /** Returns an RFC 7617 `Basic <base64>` Authorization header when credentials are set, else `null`. */
    fun basicAuthHeader(): String? {
        if (!hasCredentials) return null
        val raw = "${username.orEmpty()}:${password.orEmpty()}"
        return "Basic ${encodeBase64Utf8(raw)}"
    }
}

/**
 * Persists custom OPDS 1.2 servers (name, catalog URL, optional Basic Auth credentials)
 * in account-scoped encrypted preferences (with fallback to account SharedPreferences
 * if Android Keystore is unavailable in test environments).
 */
class CustomOpdsStore private constructor(
    private val prefsProvider: () -> SharedPreferences?,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _servers = MutableStateFlow<List<CustomOpdsServer>>(emptyList())
    val servers: StateFlow<List<CustomOpdsServer>> = _servers.asStateFlow()

    constructor(
        context: Context,
        activeUser: ActiveUserProvider,
    ) : this(
        prefsProvider = {
            val fileName = AccountPreferences.fileNameFor(PREFS_NAME, activeUser)
            if (fileName == null) {
                null
            } else {
                openEncryptedOrFallback(context.applicationContext, fileName)
            }
        },
    )

    internal constructor(sharedPreferences: SharedPreferences) : this(prefsProvider = { sharedPreferences })

    init {
        refresh()
    }

    /** Reloads the server list from the active account's store. */
    fun refresh(): List<CustomOpdsServer> {
        val loaded = readAll()
        _servers.value = loaded
        return loaded
    }

    fun list(): List<CustomOpdsServer> = readAll().also { _servers.value = it }

    fun add(
        name: String,
        url: String,
        username: String? = null,
        password: String? = null,
    ): CustomOpdsServer {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "OPDS server name must not be blank" }
        val normalizedUrl = normalizeOpdsUrl(url)
        val server =
            CustomOpdsServer(
                id = UUID.randomUUID().toString(),
                name = cleanName,
                url = normalizedUrl,
                username = username?.trim()?.takeIf { it.isNotEmpty() },
                password = password?.takeIf { it.isNotEmpty() },
            )
        val updated = readAll() + server
        writeAll(updated)
        return server
    }

    fun update(server: CustomOpdsServer): CustomOpdsServer {
        val cleanName = server.name.trim()
        require(cleanName.isNotEmpty()) { "OPDS server name must not be blank" }
        val normalized =
            server.copy(
                name = cleanName,
                url = normalizeOpdsUrl(server.url),
                username = server.username?.trim()?.takeIf { it.isNotEmpty() },
                password = server.password?.takeIf { it.isNotEmpty() },
            )
        val updated = readAll().map { if (it.id == normalized.id) normalized else it }
        writeAll(updated)
        return normalized
    }

    fun remove(id: String) {
        val updated = readAll().filterNot { it.id == id }
        writeAll(updated)
    }

    private fun readAll(): List<CustomOpdsServer> {
        val prefs = prefsProvider() ?: return emptyList()
        val raw = prefs.getString(KEY_SERVERS, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<CustomOpdsServer>>(raw)
        }.getOrDefault(emptyList())
    }

    private fun writeAll(servers: List<CustomOpdsServer>) {
        val prefs = prefsProvider()
        if (prefs != null) {
            prefs.edit().putString(KEY_SERVERS, json.encodeToString(servers)).apply()
        }
        _servers.value = servers
    }

    companion object {
        const val PREFS_NAME = "nexo_custom_opds_servers"
        private const val KEY_SERVERS = "servers_v1"

        /**
         * Validates and normalizes a custom OPDS catalog URL (`http://` or `https://` with host).
         *
         * @throws IllegalArgumentException if the URL is blank, malformed, or uses a disallowed scheme.
         */
        fun normalizeOpdsUrl(raw: String): String {
            val trimmed = raw.trim()
            require(trimmed.isNotEmpty()) { "OPDS URL must not be blank" }
            val uri =
                try {
                    URI(trimmed)
                } catch (err: URISyntaxException) {
                    throw IllegalArgumentException("Invalid OPDS URL: $trimmed", err)
                } catch (err: IllegalArgumentException) {
                    throw IllegalArgumentException("Invalid OPDS URL: $trimmed", err)
                }
            val scheme = uri.scheme?.lowercase()
            require(scheme == "http" || scheme == "https") {
                "OPDS URL must start with http:// or https://"
            }
            require(!uri.host.isNullOrBlank()) { "OPDS URL must include a host" }
            return trimmed
        }

        private fun openEncryptedOrFallback(
            appContext: Context,
            fileName: String,
        ): SharedPreferences =
            runCatching {
                val masterKey =
                    MasterKey
                        .Builder(appContext)
                        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                        .build()
                EncryptedSharedPreferences.create(
                    appContext,
                    fileName,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                )
            }.getOrElse {
                appContext.getSharedPreferences(fileName, Context.MODE_PRIVATE)
            }
    }
}

private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
private const val BYTE_MASK = 0xFF
private const val SIX_BIT_MASK = 0x3F
private const val SHIFT_18 = 18
private const val SHIFT_16 = 16
private const val SHIFT_12 = 12
private const val SHIFT_8 = 8
private const val SHIFT_6 = 6

/** Pure-JVM RFC 4648 Base64 encoder (works on all Android API levels and JVM unit tests). */
internal fun encodeBase64Utf8(value: String): String {
    val bytes = value.toByteArray(Charsets.UTF_8)
    if (bytes.isEmpty()) return ""
    val out = StringBuilder(((bytes.size + 2) / 3) * 4)
    var index = 0
    while (index < bytes.size) {
        val b0 = bytes[index].toInt() and BYTE_MASK
        val hasB1 = index + 1 < bytes.size
        val hasB2 = index + 2 < bytes.size
        val b1 = if (hasB1) bytes[index + 1].toInt() and BYTE_MASK else 0
        val b2 = if (hasB2) bytes[index + 2].toInt() and BYTE_MASK else 0

        val triple = (b0 shl SHIFT_16) or (b1 shl SHIFT_8) or b2
        out.append(BASE64_ALPHABET[(triple ushr SHIFT_18) and SIX_BIT_MASK])
        out.append(BASE64_ALPHABET[(triple ushr SHIFT_12) and SIX_BIT_MASK])
        out.append(if (hasB1) BASE64_ALPHABET[(triple ushr SHIFT_6) and SIX_BIT_MASK] else '=')
        out.append(if (hasB2) BASE64_ALPHABET[triple and SIX_BIT_MASK] else '=')
        index += 3
    }
    return out.toString()
}
