package com.nexo.presentation.viewmodel.reader.cbz

/**
 * Display modes supported by the native CBZ comic/manga reader.
 */
enum class CbzReadingMode {
    /** One page per viewport in a horizontal pager (LTR or Manga RTL). */
    SINGLE_PAGE,

    /** Two-page spreads with solo cover and automatic wide-splash detection. */
    DOUBLE_PAGE,

    /** Continuous 0dp-gap vertical scrolling strip for webtoons/manhwa. */
    WEBTOON,
}

/**
 * Horizontal page progression direction for [CbzReadingMode.SINGLE_PAGE] and [CbzReadingMode.DOUBLE_PAGE].
 */
enum class CbzReadingDirection {
    /** Western comic order (left to right). */
    LTR,

    /** Manga order (right to left; auto-enabled when `ComicInfo.xml` sets `Manga="Yes"`). */
    RTL,
}

/**
 * Per-comic reader preferences persisted in [CbzPrefsStore].
 */
data class CbzBookPrefs(
    val mode: CbzReadingMode = CbzReadingMode.SINGLE_PAGE,
    val direction: CbzReadingDirection = CbzReadingDirection.LTR,
    val separateCover: Boolean = true,
) {
    val isRtl: Boolean
        get() = direction == CbzReadingDirection.RTL
}
