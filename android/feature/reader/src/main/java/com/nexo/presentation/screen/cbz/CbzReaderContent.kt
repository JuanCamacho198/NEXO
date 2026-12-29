package com.nexo.presentation.screen.cbz

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.transformations
import com.nexo.data.cbz.CbzPageRequest
import com.nexo.feature.reader.R
import com.nexo.presentation.viewmodel.reader.cbz.CbzAutoCropTransformation
import com.nexo.presentation.viewmodel.reader.cbz.CbzBookPrefs
import com.nexo.presentation.viewmodel.reader.cbz.CbzColorFilter
import com.nexo.presentation.viewmodel.reader.cbz.CbzPageDimensions
import com.nexo.presentation.viewmodel.reader.cbz.CbzReadingMode
import com.nexo.presentation.viewmodel.reader.cbz.CbzSpreadPlanner
import com.nexo.presentation.viewmodel.reader.cbz.CbzTapAction
import com.nexo.presentation.viewmodel.reader.cbz.CbzTapZones
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private val CBZ_BG = Color(0xFF0A0D14)
private val NEXT_VOLUME_SURFACE = Color(0xEE111827)
private const val PRELOAD_RADIUS = 2
private const val PRELOAD_DECODE_DIMENSION_PX = 2048
private const val DEFAULT_WEBTOON_ASPECT_RATIO = 0.7f

/**
 * Native Compose comic/manga reader supporting:
 * - [CbzReadingMode.SINGLE_PAGE]: `HorizontalPager` with `reverseLayout = prefs.isRtl` and
 *   optional portrait auto-split for wide double-page spreads
 * - [CbzReadingMode.DOUBLE_PAGE]: spread planner with solo cover + automatic wide-splash detection
 * - [CbzReadingMode.WEBTOON]: continuous `0.dp`-gap vertical `LazyColumn`
 * - Auto-crop white margins, night/B&W color filters + contrast boost, and a 1-tap
 *   "Next volume" floating banner on the final page when the next volume is in the library.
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
    nextVolumeTitle: String? = null,
    onOpenNextVolume: (() -> Unit)? = null,
) {
    if (totalPages <= 0 || filePath.isBlank()) {
        Box(modifier = modifier.fillMaxSize().background(CBZ_BG))
        return
    }

    val colorFilter =
        remember(prefs.colorFilter, prefs.contrast) {
            CbzColorFilter.toComposeColorFilter(prefs.colorFilter, prefs.contrast)
        }

    val context = LocalContext.current
    LaunchedEffect(filePath, fileModifiedMs, currentPage, totalPages, prefs.autoCrop) {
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
                    .apply {
                        if (prefs.autoCrop) {
                            allowHardware(false)
                            transformations(CbzAutoCropTransformation())
                        }
                    }.build()
            loader.enqueue(req)
        }
    }

    var isOnFinalViewport by remember(filePath, prefs.mode) {
        mutableStateOf(currentPage >= totalPages - 1)
    }

    Box(modifier = modifier.fillMaxSize().background(CBZ_BG)) {
        when (prefs.mode) {
            CbzReadingMode.SINGLE_PAGE ->
                SinglePageCbzPager(
                    filePath = filePath,
                    fileModifiedMs = fileModifiedMs,
                    totalPages = totalPages,
                    currentPage = currentPage,
                    prefs = prefs,
                    pageDimensions = pageDimensions,
                    colorFilter = colorFilter,
                    onPageChanged = onPageChanged,
                    onFinalViewportChanged = { isOnFinalViewport = it },
                    onToggleChrome = onToggleChrome,
                    modifier = Modifier.fillMaxSize(),
                )
            CbzReadingMode.DOUBLE_PAGE ->
                DoublePageCbzPager(
                    filePath = filePath,
                    fileModifiedMs = fileModifiedMs,
                    totalPages = totalPages,
                    currentPage = currentPage,
                    prefs = prefs,
                    pageDimensions = pageDimensions,
                    colorFilter = colorFilter,
                    onPageChanged = onPageChanged,
                    onFinalViewportChanged = { isOnFinalViewport = it },
                    onToggleChrome = onToggleChrome,
                    modifier = Modifier.fillMaxSize(),
                )
            CbzReadingMode.WEBTOON ->
                WebtoonCbzList(
                    filePath = filePath,
                    fileModifiedMs = fileModifiedMs,
                    totalPages = totalPages,
                    currentPage = currentPage,
                    autoCrop = prefs.autoCrop,
                    colorFilter = colorFilter,
                    pageDimensions = pageDimensions,
                    onPageChanged = onPageChanged,
                    onFinalViewportChanged = { isOnFinalViewport = it },
                    onToggleChrome = onToggleChrome,
                    modifier = Modifier.fillMaxSize(),
                )
        }

        val showNextVolume = isOnFinalViewport && !nextVolumeTitle.isNullOrBlank() && onOpenNextVolume != null
        AnimatedVisibility(
            visible = showNextVolume,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 72.dp),
        ) {
            NextVolumeBanner(
                title = nextVolumeTitle.orEmpty(),
                onClick = { onOpenNextVolume?.invoke() },
            )
        }
    }
}

@Composable
private fun NextVolumeBanner(
    title: String,
    onClick: () -> Unit,
) {
    val colors = nexoColors
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        color = NEXT_VOLUME_SURFACE,
        contentColor = Color(0xFFF1F5F9),
        border = BorderStroke(1.dp, colors.accentOrange.copy(alpha = 0.7f)),
        shadowElevation = 8.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.cbz_next_volume_banner, title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                imageVector = NexoIcons.ArrowForward,
                contentDescription = null,
                tint = colors.accentOrange,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SinglePageCbzPager(
    filePath: String,
    fileModifiedMs: Long,
    totalPages: Int,
    currentPage: Int,
    prefs: CbzBookPrefs,
    pageDimensions: Map<Int, CbzPageDimensions>,
    colorFilter: ColorFilter?,
    onPageChanged: (Int) -> Unit,
    onFinalViewportChanged: (Boolean) -> Unit,
    onToggleChrome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isPortrait = LocalConfiguration.current.orientation != Configuration.ORIENTATION_LANDSCAPE
    val virtualPages =
        remember(totalPages, prefs.direction, prefs.autoSplitSpreads, isPortrait, pageDimensions) {
            CbzSpreadPlanner.planSinglePages(
                totalPages = totalPages,
                direction = prefs.direction,
                autoSplitSpreads = prefs.autoSplitSpreads && isPortrait,
                dimensions = pageDimensions,
            )
        }
    val initialVirtual =
        remember(virtualPages.size) {
            CbzSpreadPlanner.virtualIndexForPage(virtualPages, currentPage)
        }
    val pagerState = rememberPagerState(initialPage = initialVirtual, pageCount = { virtualPages.size })
    val scope = rememberCoroutineScope()

    LaunchedEffect(currentPage, virtualPages) {
        val currentVirtual = virtualPages.getOrNull(pagerState.currentPage)
        if (currentVirtual?.pageIndex != currentPage && !pagerState.isScrollInProgress) {
            val target = CbzSpreadPlanner.virtualIndexForPage(virtualPages, currentPage)
            pagerState.scrollToPage(target)
        }
    }

    LaunchedEffect(pagerState, virtualPages) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { settledVirtual ->
                onFinalViewportChanged(settledVirtual >= virtualPages.lastIndex)
                val logicalPage = CbzSpreadPlanner.pageIndexForVirtual(virtualPages, settledVirtual)
                onPageChanged(logicalPage)
            }
    }

    HorizontalPager(
        state = pagerState,
        reverseLayout = prefs.isRtl,
        beyondViewportPageCount = PRELOAD_RADIUS,
        modifier = modifier.fillMaxSize().background(CBZ_BG),
    ) { virtualIndex ->
        val virtualPage = virtualPages[virtualIndex]
        CbzZoomablePage(
            filePath = filePath,
            pageIndex = virtualPage.pageIndex,
            fileModifiedMs = fileModifiedMs,
            half = virtualPage.half,
            autoCrop = prefs.autoCrop,
            colorFilter = colorFilter,
            onTapNormalizedX = { normalizedX ->
                when (CbzTapZones.resolve(normalizedX, prefs.direction, prefs.mode)) {
                    CbzTapAction.PREVIOUS ->
                        if (pagerState.currentPage > 0) {
                            scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                        }
                    CbzTapAction.NEXT ->
                        if (pagerState.currentPage < virtualPages.lastIndex) {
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
    colorFilter: ColorFilter?,
    onPageChanged: (Int) -> Unit,
    onFinalViewportChanged: (Boolean) -> Unit,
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
                onFinalViewportChanged(settledSpread >= spreads.lastIndex)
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
                    autoCrop = prefs.autoCrop,
                    colorFilter = colorFilter,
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
                        autoCrop = prefs.autoCrop,
                        colorFilter = colorFilter,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    CbzPageImage(
                        filePath = filePath,
                        pageIndex = ordered[1],
                        fileModifiedMs = fileModifiedMs,
                        contentScale = ContentScale.Fit,
                        autoCrop = prefs.autoCrop,
                        colorFilter = colorFilter,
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
    autoCrop: Boolean,
    colorFilter: ColorFilter?,
    pageDimensions: Map<Int, CbzPageDimensions>,
    onPageChanged: (Int) -> Unit,
    onFinalViewportChanged: (Boolean) -> Unit,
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

    LaunchedEffect(listState, totalPages) {
        snapshotFlow {
            val lastVisible =
                listState.layoutInfo.visibleItemsInfo
                    .lastOrNull()
                    ?.index ?: 0
            listState.firstVisibleItemIndex to (lastVisible >= totalPages - 1)
        }.distinctUntilChanged()
            .collect { (visibleIndex, reachedEnd) ->
                onFinalViewportChanged(reachedEnd)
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
                autoCrop = autoCrop,
                colorFilter = colorFilter,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(ratio),
            )
        }
    }
}
