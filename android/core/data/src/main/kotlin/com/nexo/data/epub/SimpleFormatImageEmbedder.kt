package com.nexo.data.epub

import org.jsoup.nodes.Element
import java.io.File
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

internal data class PackagedAsset(
    val id: String,
    val href: String,
    val mediaType: String,
    val bytes: ByteArray,
)

internal data class PackagedCover(
    val extension: String,
    val mediaType: String,
    val bytes: ByteArray,
)

/**
 * Resolves local relative images (safely confined to [baseDir]) and inline
 * `data:image/...;base64,...` URIs for `.md` and `.html` packaging.
 */
internal class SimpleFormatImageEmbedder(
    private val baseDir: File?,
) {
    private val canonicalBasePath: String? =
        baseDir?.let { runCatching { it.canonicalFile.path }.getOrNull() }
    private val assetsByContentKey = linkedMapOf<String, PackagedAsset>()
    private val embeddedAssets = mutableListOf<PackagedAsset>()

    val assets: List<PackagedAsset>
        get() = embeddedAssets.toList()

    /**
     * Rewrites all eligible `<img src="...">` elements inside [root] to
     * `images/img-NNN.<ext>` and collects their bytes for the EPUB manifest.
     */
    fun embedImagesInElement(root: Element) {
        for (img in root.select("img[src]")) {
            val rawSrc = img.attr("src").trim()
            if (rawSrc.isEmpty()) continue

            val resolved = resolveImageSource(rawSrc)
            if (resolved != null) {
                val asset = registerAsset(resolved)
                img.attr("src", asset.href)
            } else if (rawSrc.startsWith("data:", ignoreCase = true)) {
                // Strip non-image or malformed data: URIs so unsafe payloads never survive.
                img.removeAttr("src")
            }
        }
    }

    /**
     * Resolves a single cover candidate (local relative path or `data:image/...` URI).
     */
    fun resolveCover(source: String?): PackagedCover? {
        val trimmed = source?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val resolved = resolveImageSource(trimmed) ?: return null
        return PackagedCover(
            extension = resolved.extension,
            mediaType = resolved.mediaType,
            bytes = resolved.bytes,
        )
    }

    private data class ResolvedImage(
        val extension: String,
        val mediaType: String,
        val bytes: ByteArray,
    )

    private fun registerAsset(image: ResolvedImage): PackagedAsset {
        val contentKey = sha256Hex(image.bytes)
        assetsByContentKey[contentKey]?.let { return it }

        val index = embeddedAssets.size + 1
        val id = String.format(Locale.US, "img-%03d", index)
        val href = String.format(Locale.US, "images/img-%03d.%s", index, image.extension)
        val asset =
            PackagedAsset(
                id = id,
                href = href,
                mediaType = image.mediaType,
                bytes = image.bytes,
            )
        assetsByContentKey[contentKey] = asset
        embeddedAssets.add(asset)
        return asset
    }

    private fun resolveImageSource(rawSrc: String): ResolvedImage? {
        if (rawSrc.startsWith("data:", ignoreCase = true)) {
            return decodeDataUriImage(rawSrc)
        }
        if (isExternalOrNonFileUri(rawSrc)) {
            return null
        }
        return loadLocalRelativeImage(rawSrc)
    }

    private fun decodeDataUriImage(uri: String): ResolvedImage? {
        val match = DATA_IMAGE_URI_REGEX.matchEntire(uri) ?: return null
        val subtype = match.groupValues[1].lowercase(Locale.US)
        val base64Payload = match.groupValues[2].trim()
        val (extension, mediaType) = mimeInfoForSubtype(subtype) ?: return null
        val bytes =
            runCatching { Base64.getMimeDecoder().decode(base64Payload) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
        return ResolvedImage(extension = extension, mediaType = mediaType, bytes = bytes)
    }

    private fun loadLocalRelativeImage(rawSrc: String): ResolvedImage? {
        val rootDir = baseDir ?: return null
        val rootCanonical = canonicalBasePath ?: return null

        val stripped = rawSrc.substringBefore('#').substringBefore('?')
        val decodedPath =
            runCatching { URLDecoder.decode(stripped, Charsets.UTF_8.name()) }
                .getOrDefault(stripped)
                .trim()
        if (decodedPath.isEmpty()) return null

        val candidate = File(rootDir, decodedPath)
        val canonicalCandidate = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        val allowedPrefix =
            if (rootCanonical.endsWith(File.separator)) rootCanonical else "$rootCanonical${File.separator}"
        if (!canonicalCandidate.path.startsWith(allowedPrefix)) {
            return null
        }
        if (!canonicalCandidate.isFile || !canonicalCandidate.canRead()) {
            return null
        }

        val (extension, mediaType) = mimeInfoForExtension(canonicalCandidate.extension) ?: return null
        val bytes =
            runCatching { canonicalCandidate.readBytes() }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
        return ResolvedImage(extension = extension, mediaType = mediaType, bytes = bytes)
    }

    private fun isExternalOrNonFileUri(src: String): Boolean {
        val lower = src.lowercase(Locale.US)
        return lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("//") ||
            lower.startsWith("mailto:") ||
            lower.startsWith("javascript:") ||
            lower.startsWith("#") ||
            File(src).isAbsolute
    }

    private fun mimeInfoForSubtype(subtype: String): Pair<String, String>? =
        when (subtype) {
            "png" -> "png" to "image/png"
            "jpeg", "jpg" -> "jpg" to "image/jpeg"
            "gif" -> "gif" to "image/gif"
            "webp" -> "webp" to "image/webp"
            else -> null
        }

    private fun mimeInfoForExtension(extension: String): Pair<String, String>? = mimeInfoForSubtype(extension.lowercase(Locale.US))

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { b -> String.format(Locale.US, "%02x", b) }

    private companion object {
        val DATA_IMAGE_URI_REGEX =
            Regex("""^data:image/(png|jpeg|jpg|gif|webp);base64,(.+)$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    }
}
