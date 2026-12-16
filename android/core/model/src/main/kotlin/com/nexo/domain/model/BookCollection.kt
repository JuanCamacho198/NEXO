package com.nexo.domain.model

data class BookCollection(
    val id: String,
    val name: String,
    val color: String? = null,
    val bookCount: Int = 0,
) {
    companion object {
        const val MAX_NAME_LENGTH = 80

        fun normalizeName(raw: String): String? =
            raw
                .trim()
                .take(MAX_NAME_LENGTH)
                .trim()
                .takeIf { it.isNotEmpty() }
    }
}
