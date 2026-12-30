package com.nexo.ui.components.molecules.reader.settings.sections

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.R
import com.nexo.domain.model.FontSizePreset
import com.nexo.domain.model.LayoutPreferences
import com.nexo.domain.model.LineHeightPreset
import com.nexo.domain.model.PdfFit
import com.nexo.domain.model.PdfViewSettings
import com.nexo.domain.model.ReaderSettings
import com.nexo.domain.model.ReaderTheme
import com.nexo.domain.model.ScrollMode
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.components.molecules.reader.ReaderSheetColors
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.motion.rememberAnimationsEnabled
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val ControlShape = RoundedCornerShape(14.dp)
private val ControlHeight = 48.dp
private val LocalSegmentedRowHasSlidingIndicator = compositionLocalOf { false }

@Composable
fun AppearanceSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = ReaderSheetColors.TextSecondary,
        modifier = modifier.padding(bottom = 10.dp),
    )
}

// ── Text size ──────────────────────────────────────────────────────

@Composable
fun TextSizeStepper(
    settings: ReaderSettings,
    onSettingsChanged: (ReaderSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val presets = FontSizePreset.entries
    val index = settings.fontSize.ordinal
    val sizeState = stringResource(R.string.reader_appearance_size_state, index + 1, presets.size)

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepButton(
            label = stringResource(R.string.reader_appearance_size_glyph),
            fontSize = 14.sp,
            contentDescription = stringResource(R.string.reader_appearance_smaller),
            enabled = index > 0,
            onClick = { onSettingsChanged(settings.copy(fontSize = presets[index - 1])) },
        )
        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp)
                    .semantics { stateDescription = sizeState },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            presets.forEachIndexed { i, _ ->
                val reached = i <= index
                Box(
                    modifier =
                        Modifier
                            .size(if (i == index) 10.dp else 6.dp)
                            .clip(CircleShape)
                            .background(if (reached) ReaderSheetColors.Accent else ReaderSheetColors.Outline),
                )
            }
        }
        StepButton(
            label = stringResource(R.string.reader_appearance_size_glyph),
            fontSize = 22.sp,
            contentDescription = stringResource(R.string.reader_appearance_larger),
            enabled = index < presets.lastIndex,
            onClick = { onSettingsChanged(settings.copy(fontSize = presets[index + 1])) },
        )
    }
}

@Composable
private fun StepButton(
    label: String,
    fontSize: TextUnit,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .size(width = 64.dp, height = ControlHeight)
                .alpha(if (enabled) 1f else 0.35f)
                .clip(ControlShape)
                .background(ReaderSheetColors.SurfaceRaised)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = fontSize,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.SemiBold,
            color = ReaderSheetColors.TextPrimary,
        )
    }
}

// ── Theme ──────────────────────────────────────────────────────────

@Composable
fun ThemeSwatches(
    settings: ReaderSettings,
    onSettingsChanged: (ReaderSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    ThemeSwatches(
        selectedTheme = settings.theme,
        onThemeSelected = { onSettingsChanged(settings.copy(theme = it)) },
        modifier = modifier,
    )
}

@Composable
fun ThemeSwatches(
    selectedTheme: ReaderTheme,
    onThemeSelected: (ReaderTheme) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val uiSoundPlayer = LocalUiSoundPlayer.current
    val animationsEnabled = rememberAnimationsEnabled()
    val scope = rememberCoroutineScope()
    val themes =
        listOf(
            ReaderTheme.LIGHT to stringResource(R.string.reader_theme_light),
            ReaderTheme.SEPIA to stringResource(R.string.reader_theme_sepia),
            ReaderTheme.DARK to stringResource(R.string.reader_theme_dark),
            ReaderTheme.OLED to stringResource(R.string.theme_oled),
        )
    Row(
        modifier = modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        themes.forEach { (theme, label) ->
            val selected = selectedTheme == theme
            val swatchScale = remember { Animatable(1f) }
            val border by animateColorAsState(
                if (selected) ReaderSheetColors.Accent else ReaderSheetColors.Outline,
                label = "themeBorder",
            )
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .selectable(
                            selected = selected,
                            role = Role.RadioButton,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                uiSoundPlayer.play(UiSound.PILL)
                                if (animationsEnabled) {
                                    scope.launch {
                                        swatchScale.snapTo(0.94f)
                                        swatchScale.animateTo(1.05f, tween(110, easing = FastOutSlowInEasing))
                                        swatchScale.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 500f))
                                    }
                                }
                                onThemeSelected(theme)
                            },
                        ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .graphicsLayer {
                                scaleX = swatchScale.value
                                scaleY = swatchScale.value
                            }.clip(ControlShape)
                            .background(hexColor(theme.bgHex))
                            .border(if (selected) 2.dp else 1.dp, border, ControlShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.reader_appearance_sample),
                        fontSize = 20.sp,
                        fontFamily = FontFamily.Serif,
                        color = hexColor(theme.textHex),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (selected) ReaderSheetColors.Accent else ReaderSheetColors.TextSecondary,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                )
            }
        }
    }
}

// ── PDF ────────────────────────────────────────────────────────────

@Composable
fun PdfZoomControls(
    pdf: PdfViewSettings,
    onPdfChanged: (PdfViewSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val steps = PdfViewSettings.ZOOM_STEPS
    val lower = steps.lastOrNull { it < pdf.zoomPercent }
    val higher = steps.firstOrNull { it > pdf.zoomPercent }
    Column(modifier = modifier.fillMaxWidth()) {
        SegmentedRow(selectedIndex = if (pdf.fit == PdfFit.TEXT) 0 else 1, segmentCount = 2) {
            TextSegment(
                selected = pdf.fit == PdfFit.TEXT,
                label = stringResource(R.string.pdf_fit_text),
                onClick = { onPdfChanged(pdf.copy(fit = PdfFit.TEXT, zoomPercent = 100)) },
            )
            TextSegment(
                selected = pdf.fit == PdfFit.WIDTH,
                label = stringResource(R.string.pdf_fit_width),
                onClick = { onPdfChanged(pdf.copy(fit = PdfFit.WIDTH, zoomPercent = 100)) },
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepButton(
                label = stringResource(R.string.pdf_zoom_glyph_minus),
                fontSize = 22.sp,
                contentDescription = stringResource(R.string.pdf_zoom_out),
                enabled = lower != null,
                onClick = { lower?.let { onPdfChanged(pdf.copy(zoomPercent = it)) } },
            )
            Text(
                text = stringResource(R.string.pdf_zoom_value, pdf.zoomPercent),
                style = MaterialTheme.typography.titleMedium,
                color = ReaderSheetColors.TextPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            StepButton(
                label = stringResource(R.string.pdf_zoom_glyph_plus),
                fontSize = 22.sp,
                contentDescription = stringResource(R.string.pdf_zoom_in),
                enabled = higher != null,
                onClick = { higher?.let { onPdfChanged(pdf.copy(zoomPercent = it)) } },
            )
        }
    }
}

@Composable
fun PdfReadingModeChoices(
    pdf: PdfViewSettings,
    onPdfChanged: (PdfViewSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    SegmentedRow(
        modifier = modifier,
        selectedIndex = if (pdf.scrollMode == ScrollMode.PAGINATED) 0 else 1,
        segmentCount = 2,
    ) {
        TextSegment(
            selected = pdf.scrollMode == ScrollMode.PAGINATED,
            label = stringResource(R.string.reader_layout_pages),
            onClick = { onPdfChanged(pdf.copy(scrollMode = ScrollMode.PAGINATED)) },
        )
        TextSegment(
            selected = pdf.scrollMode == ScrollMode.VERTICAL,
            label = stringResource(R.string.reader_layout_scroll),
            onClick = { onPdfChanged(pdf.copy(scrollMode = ScrollMode.VERTICAL)) },
        )
    }
}

@Composable
fun PdfBrightnessSlider(
    pdf: PdfViewSettings,
    onPdfChanged: (PdfViewSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val valueText = stringResource(R.string.pdf_brightness_value, pdf.brightnessPercent)
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Slider(
            value = pdf.brightnessPercent.toFloat(),
            onValueChange = { onPdfChanged(pdf.copy(brightnessPercent = it.roundToInt())) },
            valueRange = PdfViewSettings.BRIGHTNESS_MIN.toFloat()..PdfViewSettings.BRIGHTNESS_MAX.toFloat(),
            colors =
                SliderDefaults.colors(
                    thumbColor = ReaderSheetColors.Accent,
                    activeTrackColor = ReaderSheetColors.Accent,
                    inactiveTrackColor = ReaderSheetColors.Outline,
                ),
            modifier = Modifier.weight(1f).semantics { stateDescription = valueText },
        )
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelLarge,
            color = ReaderSheetColors.TextSecondary,
            modifier = Modifier.padding(start = 12.dp).width(56.dp),
            textAlign = TextAlign.End,
        )
    }
}

// ── Font ───────────────────────────────────────────────────────────

@Composable
fun FontChoices(
    settings: ReaderSettings,
    onSettingsChanged: (ReaderSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val current =
        when (settings.fontName) {
            ReaderSettings.FONT_ORIGINAL -> ReaderSettings.FONT_ORIGINAL
            ReaderSettings.FONT_SANS -> ReaderSettings.FONT_SANS
            ReaderSettings.FONT_LITERATA -> ReaderSettings.FONT_LITERATA
            ReaderSettings.FONT_ATKINSON -> ReaderSettings.FONT_ATKINSON
            ReaderSettings.FONT_OPENDYSLEXIC -> ReaderSettings.FONT_OPENDYSLEXIC
            else -> ReaderSettings.FONT_SERIF
        }
    val row1Index =
        when (current) {
            ReaderSettings.FONT_ORIGINAL -> 0
            ReaderSettings.FONT_SERIF -> 1
            ReaderSettings.FONT_SANS -> 2
            else -> null
        }
    val row2Index =
        when (current) {
            ReaderSettings.FONT_LITERATA -> 0
            ReaderSettings.FONT_ATKINSON -> 1
            ReaderSettings.FONT_OPENDYSLEXIC -> 2
            else -> null
        }
    Column(
        modifier = modifier.fillMaxWidth().selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SegmentedRow(height = 64.dp, selectedIndex = row1Index, segmentCount = 3) {
            FontSegment(
                selected = current == ReaderSettings.FONT_ORIGINAL,
                label = stringResource(R.string.reader_font_original),
                onClick = { onSettingsChanged(settings.copy(fontName = ReaderSettings.FONT_ORIGINAL)) },
            ) { tint ->
                Icon(NexoIcons.BookOpen, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
            }
            FontSegment(
                selected = current == ReaderSettings.FONT_SERIF,
                label = stringResource(R.string.reader_font_serif),
                onClick = { onSettingsChanged(settings.copy(fontName = ReaderSettings.FONT_SERIF)) },
            ) { tint ->
                Text(stringResource(R.string.reader_appearance_sample), fontSize = 20.sp, fontFamily = FontFamily.Serif, color = tint)
            }
            FontSegment(
                selected = current == ReaderSettings.FONT_SANS,
                label = stringResource(R.string.reader_font_sans),
                onClick = { onSettingsChanged(settings.copy(fontName = ReaderSettings.FONT_SANS)) },
            ) { tint ->
                Text(stringResource(R.string.reader_appearance_sample), fontSize = 20.sp, fontFamily = FontFamily.SansSerif, color = tint)
            }
        }
        SegmentedRow(height = 64.dp, selectedIndex = row2Index, segmentCount = 3) {
            FontSegment(
                selected = current == ReaderSettings.FONT_LITERATA,
                label = stringResource(R.string.reader_font_literata),
                onClick = { onSettingsChanged(settings.copy(fontName = ReaderSettings.FONT_LITERATA)) },
            ) { tint ->
                Text(stringResource(R.string.reader_appearance_sample), fontSize = 20.sp, fontFamily = FontFamily.Serif, color = tint)
            }
            FontSegment(
                selected = current == ReaderSettings.FONT_ATKINSON,
                label = stringResource(R.string.reader_font_atkinson),
                onClick = { onSettingsChanged(settings.copy(fontName = ReaderSettings.FONT_ATKINSON)) },
            ) { tint ->
                Text(stringResource(R.string.reader_appearance_sample), fontSize = 20.sp, fontFamily = FontFamily.SansSerif, color = tint)
            }
            FontSegment(
                selected = current == ReaderSettings.FONT_OPENDYSLEXIC,
                label = stringResource(R.string.reader_font_opendyslexic),
                onClick = { onSettingsChanged(settings.copy(fontName = ReaderSettings.FONT_OPENDYSLEXIC)) },
            ) { tint ->
                Text(stringResource(R.string.reader_appearance_sample), fontSize = 20.sp, fontFamily = FontFamily.SansSerif, color = tint)
            }
        }
    }
}

@Composable
private fun RowScope.FontSegment(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    glyph: @Composable (Color) -> Unit,
) {
    Segment(selected = selected, onClick = onClick) { tint ->
        Column(
            modifier = Modifier.padding(horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.height(26.dp), contentAlignment = Alignment.Center) { glyph(tint) }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = tint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ── Reading mode ───────────────────────────────────────────────────

@Composable
fun ReadingModeChoices(
    settings: ReaderSettings,
    onSettingsChanged: (ReaderSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrolling = settings.scrollMode == ScrollMode.VERTICAL || settings.verticalScroll
    SegmentedRow(
        modifier = modifier,
        selectedIndex = if (scrolling) 1 else 0,
        segmentCount = 2,
    ) {
        TextSegment(
            selected = !scrolling,
            label = stringResource(R.string.reader_layout_pages),
            onClick = { onSettingsChanged(settings.copy(scrollMode = ScrollMode.PAGINATED, verticalScroll = false)) },
        )
        TextSegment(
            selected = scrolling,
            label = stringResource(R.string.reader_layout_scroll),
            onClick = { onSettingsChanged(settings.copy(scrollMode = ScrollMode.VERTICAL, verticalScroll = true)) },
        )
    }
}

// ── Layout group: publisher styles, spacing, alignment ─────────────

/**
 * Line spacing and alignment only take effect once the book's own styles are
 * off (the EPUB engine ignores them otherwise). Instead of disabling them, a
 * tap on either turns the book's style off for the reader, so no control is
 * ever dead; the switch shows what happened and undoes it.
 */
@Composable
fun TextLayoutGroup(
    settings: ReaderSettings,
    onSettingsChanged: (ReaderSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val custom = !settings.editorValues
    val uiSoundPlayer = LocalUiSoundPlayer.current
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(ReaderSheetColors.SurfaceRaised)
                .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = stringResource(R.string.reader_appearance_publisher_styles),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ReaderSheetColors.TextPrimary,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text =
                        stringResource(
                            if (custom) R.string.reader_appearance_publisher_off else R.string.reader_appearance_publisher_on,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = ReaderSheetColors.TextSecondary,
                )
            }
            Switch(
                checked = settings.editorValues,
                onCheckedChange = {
                    uiSoundPlayer.play(if (it) UiSound.TAP else UiSound.TOGGLE_OFF)
                    onSettingsChanged(settings.copy(editorValues = it))
                },
                colors =
                    SwitchDefaults.colors(
                        checkedThumbColor = ReaderSheetColors.Surface,
                        checkedTrackColor = ReaderSheetColors.Accent,
                        uncheckedThumbColor = ReaderSheetColors.TextSecondary,
                        uncheckedTrackColor = ReaderSheetColors.Surface,
                        uncheckedBorderColor = ReaderSheetColors.Outline,
                    ),
            )
        }

        Spacer(Modifier.height(16.dp))
        AppearanceSectionLabel(stringResource(R.string.reader_appearance_line_spacing))
        val spacingLabels =
            listOf(
                stringResource(R.string.reader_line_spacing_tight),
                stringResource(R.string.reader_line_spacing_normal),
                stringResource(R.string.reader_line_spacing_comfortable),
                stringResource(R.string.reader_line_spacing_wide),
            )
        SegmentedRow(
            containerColor = ReaderSheetColors.Surface,
            selectedIndex = if (custom) settings.lineHeight.ordinal else null,
            segmentCount = LineHeightPreset.entries.size,
            modifier = Modifier.alpha(if (custom) 1f else 0.55f),
        ) {
            LineHeightPreset.entries.forEachIndexed { i, preset ->
                Segment(
                    selected = custom && settings.lineHeight == preset,
                    contentDescription = spacingLabels[i],
                    onClick = { onSettingsChanged(settings.copy(lineHeight = preset, editorValues = false)) },
                ) { tint -> LineSpacingGlyph(gap = (2.5f + i * 1.5f).dp, tint = tint) }
            }
        }

        Spacer(Modifier.height(16.dp))
        AppearanceSectionLabel(stringResource(R.string.reader_appearance_alignment))
        val justified = settings.layoutPrefs.alignment == LayoutPreferences.Alignment.JUSTIFY
        SegmentedRow(
            containerColor = ReaderSheetColors.Surface,
            selectedIndex = if (custom) (if (justified) 1 else 0) else null,
            segmentCount = 2,
            modifier = Modifier.alpha(if (custom) 1f else 0.55f),
        ) {
            listOf(
                Triple(LayoutPreferences.Alignment.LEFT, NexoIcons.AlignLeft, R.string.reader_align_left),
                Triple(LayoutPreferences.Alignment.JUSTIFY, NexoIcons.AlignJustify, R.string.reader_align_justify),
            ).forEach { (alignment, icon, labelRes) ->
                val selected = custom && (if (alignment == LayoutPreferences.Alignment.JUSTIFY) justified else !justified)
                Segment(
                    selected = selected,
                    onClick = {
                        onSettingsChanged(
                            settings.copy(
                                layoutPrefs = settings.layoutPrefs.copy(alignment = alignment),
                                editorValues = false,
                            ),
                        )
                    },
                ) { tint ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(labelRes), style = MaterialTheme.typography.labelLarge, color = tint)
                    }
                }
            }
        }
    }
}

// ── Building blocks ────────────────────────────────────────────────

@Composable
internal fun SegmentedRow(
    modifier: Modifier = Modifier,
    height: Dp = ControlHeight,
    containerColor: Color = ReaderSheetColors.SurfaceRaised,
    selectedIndex: Int? = null,
    segmentCount: Int = 0,
    content: @Composable RowScope.() -> Unit,
) {
    val animationsEnabled = rememberAnimationsEnabled()
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val hasSlider = selectedIndex != null && segmentCount > 0 && selectedIndex in 0 until segmentCount
    val animatedIndex by animateFloatAsState(
        targetValue = (selectedIndex ?: 0).toFloat(),
        animationSpec = if (animationsEnabled) spring(dampingRatio = 0.85f, stiffness = 500f) else tween(0),
        label = "segmentedIndicatorIndex",
    )
    CompositionLocalProvider(LocalSegmentedRowHasSlidingIndicator provides hasSlider) {
        Row(
            modifier =
                modifier
                    .fillMaxWidth()
                    .height(height)
                    .clip(ControlShape)
                    .background(containerColor)
                    .padding(4.dp)
                    .drawBehind {
                        if (!hasSlider || segmentCount <= 0) return@drawBehind
                        val gapPx = 4.dp.toPx()
                        val slotWidth = (size.width - gapPx * (segmentCount - 1)) / segmentCount
                        val left =
                            if (isRtl) {
                                size.width - slotWidth - animatedIndex * (slotWidth + gapPx)
                            } else {
                                animatedIndex * (slotWidth + gapPx)
                            }
                        drawRoundRect(
                            color = ReaderSheetColors.SurfaceSelected,
                            topLeft = Offset(left, 0f),
                            size = Size(slotWidth, size.height),
                            cornerRadius = CornerRadius(11.dp.toPx()),
                        )
                    }.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            content = content,
        )
    }
}

@Composable
internal fun RowScope.TextSegment(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Segment(selected = selected, onClick = onClick, enabled = enabled) { tint ->
        Text(text = label, style = MaterialTheme.typography.labelLarge, color = tint, maxLines = 1)
    }
}

@Composable
private fun RowScope.Segment(
    selected: Boolean,
    onClick: () -> Unit,
    contentDescription: String? = null,
    enabled: Boolean = true,
    content: @Composable (Color) -> Unit,
) {
    val uiSoundPlayer = LocalUiSoundPlayer.current
    val parentDrawsSlider = LocalSegmentedRowHasSlidingIndicator.current
    val background by animateColorAsState(
        if (selected && !parentDrawsSlider) ReaderSheetColors.SurfaceSelected else Color.Transparent,
        label = "segmentBackground",
    )
    val tint by animateColorAsState(
        if (selected) ReaderSheetColors.Accent else ReaderSheetColors.TextPrimary,
        label = "segmentTint",
    )
    Box(
        modifier =
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .clip(RoundedCornerShape(11.dp))
                .background(background)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = {
                        uiSoundPlayer.play(UiSound.PILL)
                        onClick()
                    },
                ).then(
                    if (contentDescription != null) {
                        Modifier.semantics { this.contentDescription = contentDescription }
                    } else {
                        Modifier
                    },
                ),
        contentAlignment = Alignment.Center,
    ) {
        content(tint)
    }
}

@Composable
private fun LineSpacingGlyph(
    gap: Dp,
    tint: Color,
) {
    Canvas(modifier = Modifier.size(width = 22.dp, height = 20.dp)) {
        val stroke = 1.8.dp.toPx()
        val step = gap.toPx() + stroke
        val top = (size.height - step * 2) / 2
        repeat(3) { line ->
            val y = top + step * line
            drawLine(tint, Offset(0f, y), Offset(size.width, y), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

private fun hexColor(hex: String): Color =
    runCatching {
        val clean = hex.removePrefix("#")
        Color((if (clean.length == 6) "FF$clean" else clean).toLong(16))
    }.getOrDefault(Color.Gray)
