package com.nexo.data.remote.addons

import com.nexo.data.remote.catalog.ANDROID_USER_AGENT
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.URI

/**
 * Thin addon fetch boundary (design A2). Every addon resource — manifest,
 * catalog, meta, stream, template endpoints — goes through this single choke
 * point, which enforces the SSRF guard per hop (https only, literal/localhost
 * classification, DNS resolution vetting, manual redirect re-vetting).
 * Sends the catalog UA; no cookies; failures surface as ADDON_FETCH_NETWORK
 * (or the specific guard code). HTTP status and content-type pass through
 * verbatim for ManifestValidator.
 *
 * The injected [HttpClient] must NOT auto-follow redirects; the transport
 * handles 301/302/303/307/308 itself so each hop re-enters the guard.
 */
interface AddonHttpTransport {
    suspend fun fetch(
        url: String,
        ifNoneMatch: String? = null,
    ): AddonResource
}

data class AddonResource(
    val status: Int,
    val contentType: String?,
    val body: ByteArray,
    /** Upstream `Cache-Control`, so a `max-age` can shorten the client ttl. */
    val cacheControl: String? = null,
    /** Upstream `Location` header when present (redirects are followed by the transport). */
    val location: String? = null,
    /** Upstream `ETag` header when present, for conditional manifest refreshes. */
    val etag: String? = null,
)

class KtorAddonHttpTransport(
    private val client: HttpClient,
    private val userAgent: String = ANDROID_USER_AGENT,
    private val allowLocal: () -> Boolean = { false },
    private val resolveHost: suspend (host: String) -> List<InetAddress> = { host ->
        withContext(Dispatchers.IO) { InetAddress.getAllByName(host).toList() }
    },
) : AddonHttpTransport {
    override suspend fun fetch(
        url: String,
        ifNoneMatch: String?,
    ): AddonResource =
        try {
            fetchGuarded(url, ifNoneMatch)
        } catch (err: Throwable) {
            if (err is AddonFetchException) throw err
            throw AddonFetchException(AddonFetchErrorCode.NETWORK, "addon request failed")
        }

    private suspend fun fetchGuarded(
        initialUrl: String,
        ifNoneMatch: String?,
    ): AddonResource {
        var currentUrl = initialUrl
        var redirectsFollowed = 0
        while (true) {
            guardHop(currentUrl)
            val response =
                client.get(currentUrl) {
                    header(HttpHeaders.UserAgent, userAgent)
                    header(HttpHeaders.Accept, "application/json")
                    if (ifNoneMatch != null) header(HttpHeaders.IfNoneMatch, ifNoneMatch)
                }
            val status = response.status.value
            if (status in REDIRECT_STATUSES) {
                if (redirectsFollowed >= MAX_REDIRECTS) {
                    throw AddonFetchException(AddonFetchErrorCode.NETWORK, "too many redirects")
                }
                val location =
                    response.headers[HttpHeaders.Location]
                        ?: throw AddonFetchException(AddonFetchErrorCode.NETWORK, "redirect without location")
                response.bodyAsBytes()
                currentUrl = resolveNextHop(currentUrl, location)
                redirectsFollowed++
                continue
            }
            return AddonResource(
                status = status,
                contentType = response.headers[HttpHeaders.ContentType],
                body = response.bodyAsBytes(),
                cacheControl = response.headers[HttpHeaders.CacheControl],
                location = response.headers[HttpHeaders.Location],
                etag = response.headers[HttpHeaders.ETag],
            )
        }
    }

    private suspend fun guardHop(url: String) {
        val uri = parseHttpsUri(url)
        val host = hostOf(uri) ?: throw AddonFetchException(AddonFetchErrorCode.NETWORK, "URL has no host")
        val allowLocalNow = allowLocal()
        val literalClass = AddonNetworkGuard.classifyHostLiteral(host)
        if (literalClass != null) {
            if (!AddonNetworkGuard.isAllowedClass(literalClass, allowLocalNow)) {
                throw AddonFetchException(AddonFetchErrorCode.BLOCKED_ADDRESS, "blocked address: $host")
            }
            return
        }
        val addresses = resolveHost(host)
        if (addresses.isEmpty()) {
            throw AddonFetchException(AddonFetchErrorCode.BLOCKED_ADDRESS, "no addresses resolved for $host")
        }
        for (address in addresses) {
            val addressClass = AddonNetworkGuard.classifyIp(address)
            if (!AddonNetworkGuard.isAllowedClass(addressClass, allowLocalNow)) {
                throw AddonFetchException(AddonFetchErrorCode.BLOCKED_ADDRESS, "blocked address: $host")
            }
        }
    }

    /**
     * Java's [URI.host] is null for authorities it cannot parse as a server
     * authority (e.g. malformed numeric literals like `300.1.1.1`). Fall back
     * to the raw authority so the host still reaches the literal classifier
     * instead of silently becoming a generic network error.
     */
    private fun hostOf(uri: URI): String? {
        uri.host?.let { return it }
        val authority = uri.rawAuthority ?: return null
        if (authority.isEmpty()) return null
        val afterUserInfo = authority.substringAfterLast('@')
        if (afterUserInfo.isEmpty()) return null
        val host =
            if (afterUserInfo.startsWith("[")) {
                val end = afterUserInfo.indexOf(']')
                if (end == -1) afterUserInfo else afterUserInfo.substring(0, end + 1)
            } else {
                afterUserInfo.substringBefore(':')
            }
        return host.ifEmpty { null }
    }

    private fun parseHttpsUri(url: String): URI {
        val uri =
            try {
                URI(url)
            } catch (_: Exception) {
                throw AddonFetchException(AddonFetchErrorCode.HTTPS_REQUIRED, "install URL must be https: $url")
            }
        if (!uri.scheme.equals("https", ignoreCase = true)) {
            throw AddonFetchException(AddonFetchErrorCode.HTTPS_REQUIRED, "install URL must be https: $url")
        }
        return uri
    }

    private fun resolveNextHop(
        currentUrl: String,
        location: String,
    ): String {
        val base =
            try {
                URI(currentUrl)
            } catch (_: Exception) {
                throw AddonFetchException(AddonFetchErrorCode.HTTPS_REQUIRED, "install URL must be https: $currentUrl")
            }
        val resolved =
            try {
                base.resolve(location)
            } catch (_: Exception) {
                throw AddonFetchException(AddonFetchErrorCode.NETWORK, "invalid redirect location: $location")
            }
        return resolved.toString()
    }

    private companion object {
        const val MAX_REDIRECTS = 5
        val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
    }
}

/** Fake for offline tests: returns canned results or throws the given error. */
class FakeAddonHttpTransport(
    private val result: AddonResource? = null,
    private val error: Exception? = null,
) : AddonHttpTransport {
    var calls = 0
        private set
    var lastIfNoneMatch: String? = null
        private set

    override suspend fun fetch(
        url: String,
        ifNoneMatch: String?,
    ): AddonResource {
        calls++
        lastIfNoneMatch = ifNoneMatch
        val failure = error
        if (failure != null) {
            if (failure is AddonFetchException) throw failure
            throw AddonFetchException(AddonFetchErrorCode.NETWORK, failure.message ?: "transport failure")
        }
        return result ?: throw AddonFetchException(AddonFetchErrorCode.NETWORK, "no result configured")
    }
}
