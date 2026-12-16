package com.nexo.presentation.screen.pdfjs

internal enum class PdfTapAction { PREVIOUS_PAGE, NEXT_PAGE, TOGGLE_CHROME, NONE }

private const val PAGE_EDGE_ZONE = 0.3f

internal fun pdfTapAction(
    x: Float,
    viewWidth: Float,
    paginated: Boolean,
    isLink: Boolean,
    selectionActive: Boolean,
): PdfTapAction =
    when {
        isLink -> PdfTapAction.NONE
        !paginated || selectionActive || viewWidth <= 0f -> PdfTapAction.TOGGLE_CHROME
        x < viewWidth * PAGE_EDGE_ZONE -> PdfTapAction.PREVIOUS_PAGE
        x > viewWidth * (1f - PAGE_EDGE_ZONE) -> PdfTapAction.NEXT_PAGE
        else -> PdfTapAction.TOGGLE_CHROME
    }
