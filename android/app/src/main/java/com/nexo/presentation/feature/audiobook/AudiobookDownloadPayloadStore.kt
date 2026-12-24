package com.nexo.presentation.feature.audiobook

import android.content.Context
import com.nexo.domain.model.CatalogBook
import java.io.File
import java.security.MessageDigest

/**
 * Stores the full [CatalogBook] payload for a background download outside
 * WorkManager's input [androidx.work.Data], whose serialized size is capped at
 * 10 KB and cannot hold large multi-chapter manifests.
 */
internal class AudiobookDownloadPayloadStore(
    private val directory: File,
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, DIRECTORY_NAME))

    fun save(
        workName: String,
        catalogBook: CatalogBook,
    ): String {
        val key = fileNameFor(workName)
        if (!directory.exists()) directory.mkdirs()
        File(directory, key).writeText(AudiobookDownloadWork.encodeCatalogBook(catalogBook))
        return key
    }

    fun load(key: String?): CatalogBook? {
        val file = fileFor(key) ?: return null
        if (!file.isFile) return null
        val raw = runCatching { file.readText() }.getOrNull()
        return AudiobookDownloadWork.decodeCatalogBook(raw)
    }

    fun loadByWorkName(workName: String): CatalogBook? = load(fileNameFor(workName))

    fun delete(key: String?) {
        fileFor(key)?.delete()
    }

    fun deleteWork(workName: String) {
        delete(fileNameFor(workName))
    }

    private fun fileFor(key: String?): File? {
        if (key.isNullOrBlank() || key.contains('/') || key.contains('\\') || key.contains("..")) return null
        return File(directory, key)
    }

    companion object {
        const val DIRECTORY_NAME = "audiobook_downloads"

        private fun fileNameFor(workName: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(workName.toByteArray(Charsets.UTF_8))
            return digest.joinToString(separator = "") { byte -> "%02x".format(byte) } + ".json"
        }
    }
}
