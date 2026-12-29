package com.nexo.data.webarticle

import com.nexo.data.epub.PackagedAsset
import com.nexo.data.epub.PackagedChapter
import com.nexo.data.epub.PackagedCover
import com.nexo.data.epub.PackagedDocument
import com.nexo.data.epub.SimpleBookFormat
import com.nexo.data.epub.SimpleFormatEpubPackager
import com.nexo.data.epub.TocEntry
import com.nexo.data.epub.XhtmlSanitizer
import com.nexo.data.epub.chapterFileName
import com.nexo.data.epub.escapeXml
import com.nexo.data.epub.escapeXmlAttr
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/**
 * Packages an [ExtractedWebArticle] (and optional offline image assets) into a
 * canonical EPUB 3 archive using [SimpleFormatEpubPackager] with
 * [SimpleBookFormat.WEB].
 */
object WebArticleEpubPackager {
    fun packageToBytes(
        article: ExtractedWebArticle,
        downloadedImages: Map<String, FetchedImageAsset> = emptyMap(),
        coverImage: FetchedImageAsset? = null,
    ): ByteArray {
        val bodyDoc = XhtmlSanitizer.parseCleanedBody(article.bodyXhtml)
        val bodyEl = bodyDoc.body()

        val assetsByHash = linkedMapOf<String, PackagedAsset>()
        val assets = mutableListOf<PackagedAsset>()

        for (img in bodyEl.select("img")) {
            val src = img.attr("src").trim()
            val fetched = downloadedImages[src]
            if (fetched != null && fetched.bytes.isNotEmpty()) {
                val asset = registerAsset(fetched, assetsByHash, assets)
                img.attr("src", asset.href)
            } else {
                // Never leave external or broken image references in the offline EPUB.
                val parent = img.parent()
                img.remove()
                if (parent != null &&
                    parent.tagName().equals("figure", ignoreCase = true) &&
                    parent.text().isBlank() &&
                    parent.select("img").isEmpty()
                ) {
                    parent.remove()
                }
            }
        }

        val headerXhtml = buildArticleHeaderXhtml(article)
        bodyEl.prepend(headerXhtml)

        val chapterName = chapterFileName(0)
        val indexed = XhtmlSanitizer.indexHeadingsInBody(bodyEl, chapterName, linkFirstH1ToFile = true)

        val packagedCover =
            coverImage
                ?.takeIf { it.bytes.isNotEmpty() }
                ?.let {
                    PackagedCover(
                        extension = it.extension,
                        mediaType = it.mediaType,
                        bytes = it.bytes,
                    )
                }

        val document =
            PackagedDocument(
                title = article.title,
                author = article.author ?: article.siteName,
                language = article.language,
                description = article.description,
                publisher = article.siteName ?: extractDisplayHost(article.sourceUrl),
                publishedDate = article.publishedDate,
                sourceUrl = article.sourceUrl,
                chapters =
                    listOf(
                        PackagedChapter(
                            fileName = chapterName,
                            title = article.title,
                            bodyXhtml = indexed.bodyXhtml,
                        ),
                    ),
                tocEntries = indexed.tocEntries.ifEmpty { listOf(TocEntry(article.title, chapterName)) },
                assets = assets,
                cover = packagedCover,
            )

        val uidSeed = "${article.sourceUrl}\n${article.title}".toByteArray(Charsets.UTF_8)
        return SimpleFormatEpubPackager.packageDocumentToBytes(
            document = document,
            format = SimpleBookFormat.WEB,
            uidSeed = uidSeed,
        )
    }

    private fun buildArticleHeaderXhtml(article: ExtractedWebArticle): String {
        val metaParts = mutableListOf<String>()
        article.author?.takeIf { it.isNotBlank() }?.let { metaParts.add(escapeXml(it)) }
        article.siteName?.takeIf { it.isNotBlank() }?.let { metaParts.add(escapeXml(it)) }
        article.publishedDate?.takeIf { it.isNotBlank() }?.let { metaParts.add(escapeXml(it)) }

        val displayHost = extractDisplayHost(article.sourceUrl)
        val sourceLink = """<a href="${escapeXmlAttr(article.sourceUrl)}">${escapeXml(displayHost)}</a>"""
        metaParts.add(sourceLink)

        return buildString {
            append("""<header class="web-article-header">""")
            append("""<h1>${escapeXml(article.title)}</h1>""")
            if (metaParts.isNotEmpty()) {
                append("""<p class="web-article-meta">${metaParts.joinToString(" · ")}</p>""")
            }
            append("""<hr/>""")
            append("""</header>""")
        }
    }

    private fun extractDisplayHost(url: String): String =
        runCatching { URI(url).host?.removePrefix("www.") }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: url

    private fun registerAsset(
        fetched: FetchedImageAsset,
        assetsByHash: MutableMap<String, PackagedAsset>,
        assets: MutableList<PackagedAsset>,
    ): PackagedAsset {
        val key = sha256Hex(fetched.bytes)
        assetsByHash[key]?.let { return it }

        val index = assets.size + 1
        val asset =
            PackagedAsset(
                id = String.format(Locale.US, "img-%03d", index),
                href = String.format(Locale.US, "images/img-%03d.%s", index, fetched.extension),
                mediaType = fetched.mediaType,
                bytes = fetched.bytes,
            )
        assetsByHash[key] = asset
        assets.add(asset)
        return asset
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { byte -> String.format(Locale.US, "%02x", byte) }
}
