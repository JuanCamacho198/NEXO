package com.nexo.presentation.screen.cbz

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import com.nexo.data.cbz.CbzPageRequest
import com.nexo.presentation.viewmodel.reader.cbz.CbzBookPrefs
import com.nexo.presentation.viewmodel.reader.cbz.CbzPageDimensions
import com.nexo.presentation.viewmodel.reader.cbz.CbzReadingMode
import com.nexo.presentation.viewmodel.reader.cbz.CbzSpreadPlanner
import com.nexo.presentation.viewmodel.reader.cbz.CbzTapAction
import com.nexo.presentation.viewmodel.reader.cbz.CbzTapZones
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private val CBZ_BG = Color(0xFF0A0D14)
private const val PRELOAD_RADIUS = 2
private const val PRELOAD_DECODE_DIMENSION_PX = 2048
private const val DEFAULT_WEBTOON_ASPECT_RATIO = 0.7f

/**
 * Native Compose comic/manga reader supporting:
 * - [CbzReadingMode.SINGLE_PAGE]: `HorizontalPager` with `reverseLayout = prefs.isRtl`
 * - [CbzReadingMode.DOUBLE_PAGE]: spread planner with solo cover + automatic wide-splash detection
 * - [CbzReadingMode.WEBTOON]: continuous `0.dp`-gap vertical `LazyColumn`
 *
 * Preloads `current ± 1..2` pages via Coil's `ImageLoader` so page turns feel instantaneous.
 */
@Composable
fun CbzReaderContent(
    filePath: String,
    fileModifiedMs: Long,
    totalPages: Int,
    currentPage: Int,
    prefs: CbzBookPrefs,
    pageDimensions: Map<Int, CbzPageDimensions>,
    onPageChanged: (Int) -> Unit,
    onToggleChrome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (totalPages <= 0 || filePath.isBlank()) {
        Box(modifier = modifier.fillMaxSize().background(CBZ_BG))
        return
    }

    val context = LocalContext.current
    LaunchedEffect(filePath, fileModifiedMs, currentPage, totalPages) {
        val loader = SingletonImageLoader.get(context)
        val start = (currentPage - PRELOAD_RADIUS).coerceAtLeast(0)
        val end = (currentPage + PRELOAD_RADIUS).coerceAtMost(totalPages - 1)
        for (idx in start..end) {
            if (idx == currentPage) continue
            val req =
                ImageRequest
                    .Builder(context)
                    .data(CbzPageRequest(filePath = filePath, pageIndex = idx, fileModifiedMs = fileModifiedMs))
                    .size(PRELOAD_DECODE_DIMENSION_PX)
                    .build()
            loader.enqueue(req)
        }
    }

    when (prefs.mode) {
        CbzReadingMode.SINGLE_PAGE ->
            SinglePageCbzPager(
                filePath = filePath,
                fileModifiedMs = fileModifiedMs,
                totalPages = totalPages,
                currentPage = currentPage,
                prefs = prefs,
                onPageChanged = onPageChanged,
                onToggleChrome = onToggleChrome,
                modifier = modifier,
            )
        CbzReadingMode.DOUBLE_PAGE ->
            DoublePageCbzPager(
                filePath = filePath,
                fileModifiedMs = fileModifiedMs,
                totalPages = totalPages,
                currentPage = currentPage,
                prefs = prefs,
                pageDimensions = pageDimensions,
                onPageChanged = onPageChanged,
                onToggleChrome = onToggleChrome,
                modifier = modifier,
            )
        CbzReadingMode.WEBTOON ->
            WebtoonCbzList(
                filePath = filePath,
                fileModifiedMs = fileModifiedMs,
                totalPages = totalPages,
                currentPage = currentPage,
                pageDimensions = pageDimensions,
                onPageChanged = onPageChanged,
                onToggleChrome = onToggleChrome,
                modifier = modifier,
            )
    }
}

@Composable
private fun SinglePageCbzPager(
    filePath: String,
    fileModifiedMs: Long,
    totalPages: Int,
    currentPage: Int,
    prefs: CbzBookPrefs,
    onPageChanged: (Int) -> Unit,
    onToggleChrome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeInitial = currentPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
    val pagerState = rememberPagerState(initialPage = safeInitial, pageCount = { totalPages })
    val scope = rememberCoroutineScope()

    LaunchedEffect(currentPage, totalPages) {
        val target = currentPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        if (pagerState.currentPage != target && !pagerState.isScrollInProgress) {
            pagerState.scrollToPage(target)
        }
    }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { settled ->
                onPageChanged(settled)
            }
    }

    HorizontalPager(
        state = pagerState,
        reverseLayout = prefs.isRtl,
        beyondViewportPageCount = PRELOAD_RADIUS,
        modifier = modifier.fillMaxSize().background(CBZ_BG),
    ) { pageIndex ->
        CbzZoomablePage(
            filePath = filePath,
            pageIndex = pageIndex,
            fileModifiedMs = fileModifiedMs,
            onTapNormalizedX = { normalizedX ->
                when (CbzTapZones.resolve(normalizedX, prefs.direction, prefs.mode)) {
                    CbzTapAction.PREVIOUS ->
                        if (pagerState.currentPage > 0) {
                            scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                        }
                    CbzTapAction.NEXT ->
                        if (pagerState.currentPage < totalPages - 1) {
                            scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                        }
                    CbzTapAction.TOGGLE_CHROME -> onToggleChrome()
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun DoublePageCbzPager(
    filePath: String,
    fileModifiedMs: Long,
    totalPages: Int,
    currentPage: Int,
    prefs: CbzBookPrefs,
    pageDimensions: Map<Int, CbzPageDimensions>,
    onPageChanged: (Int) -> Unit,
    onToggleChrome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spreads =
        remember(totalPages, prefs.separateCover, pageDimensions) {
            CbzSpreadPlanner.planSpreads(
                totalPages = totalPages,
                separateCover = prefs.separateCover,
                dimensions = pageDimensions,
            )
        }
    val initialSpread = remember(spreads.size) { CbzSpreadPlanner.spreadIndexForPage(spreads, currentPage) }
    val pagerState = rememberPagerState(initialPage = initialSpread, pageCount = { spreads.size })
    val scope = rememberCoroutineScope()

    LaunchedEffect(currentPage, spreads) {
        val targetSpread = CbzSpreadPlanner.spreadIndexForPage(spreads, currentPage)
        if (pagerState.currentPage != targetSpread && !pagerState.isScrollInProgress) {
            pagerState.scrollToPage(targetSpread)
        }
    }

    LaunchedEffect(pagerState, spreads) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { settledSpread ->
                val primaryPage = CbzSpreadPlanner.pageIndexForSpread(spreads, settledSpread)
                onPageChanged(primaryPage)
            }
    }

    HorizontalPager(
        state = pagerState,
        reverseLayout = prefs.isRtl,
        beyondViewportPageCount = PRELOAD_RADIUS,
        modifier = modifier.fillMaxSize().background(CBZ_BG),
    ) { spreadIndex ->
        val spread = spreads[spreadIndex]
        val ordered = spread.orderedForDisplay(prefs.direction)
        CbzZoomableContainer(
            resetKey = "$filePath:spread:$spreadIndex:${prefs.direction}",
            onTapNormalizedX = { normalizedX ->
                when (CbzTapZones.resolve(normalizedX, prefs.direction, prefs.mode)) {
                    CbzTapAction.PREVIOUS ->
                        if (pagerState.currentPage > 0) {
                            scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                        }
                    CbzTapAction.NEXT ->
                        if (pagerState.currentPage < spreads.lastIndex) {
                            scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                        }
                    CbzTapAction.TOGGLE_CHROME -> onToggleChrome()
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            if (ordered.size == 1) {
                CbzPageImage(
                    filePath = filePath,
                    pageIndex = ordered[0],
                    fileModifiedMs = fileModifiedMs,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CbzPageImage(
                        filePath = filePath,
                        pageIndex = ordered[0],
                        fileModifiedMs = fileModifiedMs,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    CbzPageImage(
                        filePath = filePath,
                        pageIndex = ordered[1],
                        fileModifiedMs = fileModifiedMs,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun WebtoonCbzList(
    filePath: String,
    fileModifiedMs: Long,
    totalPages: Int,
    currentPage: Int,
    pageDimensions: Map<Int, CbzPageDimensions>,
    onPageChanged: (Int) -> Unit,
    onToggleChrome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeInitial = currentPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = safeInitial)

    LaunchedEffect(currentPage, totalPages) {
        val target = currentPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        if (listState.firstVisibleItemIndex != target && !listState.isScrollInProgress) {
            listState.scrollToItem(target)
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { visibleIndex ->
                onPageChanged(visibleIndex)
            }
    }

    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(0.dp),
        modifier =
            modifier
                .fillMaxSize()
                .background(CBZ_BG)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { onToggleChrome() },
                    )
                },
    ) {
        items(
            count = totalPages,
            key = { index -> index },
        ) { pageIndex ->
            val dims = pageDimensions[pageIndex]
            val ratio =
                if (dims != null && dims.width > 0 && dims.height > 0) {
                    (dims.width.toFloat() / dims.height.toFloat()).coerceIn(0.15f, 4f)
                } else {
                    DEFAULT_WEBTOON_ASPECT_RATIO
                }
            CbzPageImage(
                filePath = filePath,
                pageIndex = pageIndex,
                fileModifiedMs = fileModifiedMs,
                contentScale = ContentScale.FillWidth,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(ratio),
            )
        }
    }
}
