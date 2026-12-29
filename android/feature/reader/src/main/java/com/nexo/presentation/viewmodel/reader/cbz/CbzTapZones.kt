package com.nexo.presentation.viewmodel.reader.cbz

/** Action produced by tapping on the CBZ reader canvas. */
enum class CbzTapAction {
    PREVIOUS,
    TOGGLE_CHROME,
    NEXT,
}

/**
 * Maps a normalized horizontal tap position (`0f` = left edge, `1f` = right edge) to a
 * direction-aware navigation or chrome toggle action.
 *
 * - In [CbzReadingMode.WEBTOON] (vertical scroll), any tap toggles chrome so vertical
 *   reading is never interrupted by horizontal page jumps.
 * - In [CbzReadingMode.SINGLE_PAGE] and [CbzReadingMode.DOUBLE_PAGE]:
 *   - Left zone (`< 0.30f`): [CbzTapAction.PREVIOUS] in LTR, [CbzTapAction.NEXT] in RTL.
 *   - Right zone (`> 0.70f`): [CbzTapAction.NEXT] in LTR, [CbzTapAction.PREVIOUS] in RTL.
 *   - Center zone (`0.30f..0.70f`): [CbzTapAction.TOGGLE_CHROME].
 */
object CbzTapZones {
    const val LEFT_ZONE_END = 0.30f
    const val RIGHT_ZONE_START = 0.70f

    fun resolve(
        normalizedX: Float,
        direction: CbzReadingDirection,
        mode: CbzReadingMode,
    ): CbzTapAction {
        if (mode == CbzReadingMode.WEBTOON) {
            return CbzTapAction.TOGGLE_CHROME
        }
        val x = normalizedX.coerceIn(0f, 1f)
        return when {
            x < LEFT_ZONE_END -> if (direction == CbzReadingDirection.RTL) CbzTapAction.NEXT else CbzTapAction.PREVIOUS
            x > RIGHT_ZONE_START -> if (direction == CbzReadingDirection.RTL) CbzTapAction.PREVIOUS else CbzTapAction.NEXT
            else -> CbzTapAction.TOGGLE_CHROME
        }
    }
}
