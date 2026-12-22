package com.nexo.data.pdf

data class PdfMetadata(
    val title: String?,
    val author: String?,
    val pageCount: Int,
    val fileSizeBytes: Long,
    val coverBytes: ByteArray? = null,
    val description: String? = null,
    val language: String? = null,
    val tags: List<String> = emptyList(),
    val isbn13: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PdfMetadata) return false
        return title == other.title &&
            author == other.author &&
            pageCount == other.pageCount &&
            fileSizeBytes == other.fileSizeBytes &&
            coverBytes.contentEquals(other.coverBytes) &&
            description == other.description &&
            language == other.language &&
            tags == other.tags &&
            isbn13 == other.isbn13
    }

    override fun hashCode(): Int {
        var result = title?.hashCode() ?: 0
        result = 31 * result + (author?.hashCode() ?: 0)
        result = 31 * result + pageCount
        result = 31 * result + (fileSizeBytes xor (fileSizeBytes ushr 32)).toInt()
        result = 31 * result + (coverBytes?.contentHashCode() ?: 0)
        result = 31 * result + (description?.hashCode() ?: 0)
        result = 31 * result + (language?.hashCode() ?: 0)
        result = 31 * result + tags.hashCode()
        result = 31 * result + (isbn13?.hashCode() ?: 0)
        return result
    }
}
