package com.nexo.presentation.screen.cbz

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nexo.feature.reader.R
import com.nexo.presentation.viewmodel.reader.cbz.CbzBookPrefs
import com.nexo.presentation.viewmodel.reader.cbz.CbzColorFilter
import com.nexo.presentation.viewmodel.reader.cbz.CbzColorFilterPreset
import com.nexo.presentation.viewmodel.reader.cbz.CbzReadingDirection
import com.nexo.presentation.viewmodel.reader.cbz.CbzReadingMode
import com.nexo.ui.theme.nexoColors
import kotlin.math.roundToInt

private val SHEET_BG = Color(0xFF0D1322)
private val SHEET_FG = Color(0xFFDDE2F8)
private val SHEET_MUTED = Color(0xFF94A3B8)

/**
 * Bottom sheet for per-comic reading preferences:
 * - Reading mode: Single page / Double page (Spreads) / Webtoon
 * - Reading direction: LTR / Manga (RTL)
 * - Auto-split double-page spreads in portrait (single-page mode)
 * - Separate cover toggle (double-page spreads)
 * - Auto-crop white margins
 * - Night / B&W manga color filters + contrast slider (100%..150%)
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CbzSettingsSheet(
    prefs: CbzBookPrefs,
    onPrefsChanged: (CbzBookPrefs) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colors = nexoColors

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SHEET_BG,
        contentColor = SHEET_FG,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 32.dp),
        ) {
            Text(
                text = stringResource(R.string.cbz_settings_title),
                style = MaterialTheme.typography.titleLarge,
                color = SHEET_FG,
                modifier = Modifier.padding(bottom = 20.dp),
            )

            Text(
                text = stringResource(R.string.cbz_settings_mode_label),
                style = MaterialTheme.typography.labelLarge,
                color = SHEET_MUTED,
                modifier = Modifier.padding(bottom = 8.dp),
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                CbzOptionChip(
                    label = stringResource(R.string.cbz_mode_single),
                    selected = prefs.mode == CbzReadingMode.SINGLE_PAGE,
                    selectedContainer = colors.accentOrange,
                    selectedLabel = colors.onAccentOrange,
                    onClick = { onPrefsChanged(prefs.copy(mode = CbzReadingMode.SINGLE_PAGE)) },
                )
                CbzOptionChip(
                    label = stringResource(R.string.cbz_mode_spreads),
                    selected = prefs.mode == CbzReadingMode.DOUBLE_PAGE,
                    selectedContainer = colors.accentOrange,
                    selectedLabel = colors.onAccentOrange,
                    onClick = { onPrefsChanged(prefs.copy(mode = CbzReadingMode.DOUBLE_PAGE)) },
                )
                CbzOptionChip(
                    label = stringResource(R.string.cbz_mode_webtoon),
                    selected = prefs.mode == CbzReadingMode.WEBTOON,
                    selectedContainer = colors.accentOrange,
                    selectedLabel = colors.onAccentOrange,
                    onClick = { onPrefsChanged(prefs.copy(mode = CbzReadingMode.WEBTOON)) },
                )
            }

            if (prefs.mode != CbzReadingMode.WEBTOON) {
                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = stringResource(R.string.cbz_settings_direction_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = SHEET_MUTED,
                    modifier = Modifier.padding(bottom = 8.dp),
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    CbzOptionChip(
                        label = stringResource(R.string.cbz_direction_ltr),
                        selected = prefs.direction == CbzReadingDirection.LTR,
                        selectedContainer = colors.accentOrange,
                        selectedLabel = colors.onAccentOrange,
                        onClick = { onPrefsChanged(prefs.copy(direction = CbzReadingDirection.LTR)) },
                    )
                    CbzOptionChip(
                        label = stringResource(R.string.cbz_direction_rtl),
                        selected = prefs.direction == CbzReadingDirection.RTL,
                        selectedContainer = colors.accentOrange,
                        selectedLabel = colors.onAccentOrange,
                        onClick = { onPrefsChanged(prefs.copy(direction = CbzReadingDirection.RTL)) },
                    )
                }
            }

            if (prefs.mode == CbzReadingMode.SINGLE_PAGE) {
                Spacer(modifier = Modifier.height(20.dp))
                CbzToggleRow(
                    title = stringResource(R.string.cbz_settings_auto_split_title),
                    subtitle = stringResource(R.string.cbz_settings_auto_split_subtitle),
                    checked = prefs.autoSplitSpreads,
                    onCheckedChange = { checked -> onPrefsChanged(prefs.copy(autoSplitSpreads = checked)) },
                )
            }

            if (prefs.mode == CbzReadingMode.DOUBLE_PAGE) {
                Spacer(modifier = Modifier.height(20.dp))
                CbzToggleRow(
                    title = stringResource(R.string.cbz_settings_separate_cover_title),
                    subtitle = stringResource(R.string.cbz_settings_separate_cover_subtitle),
                    checked = prefs.separateCover,
                    onCheckedChange = { checked -> onPrefsChanged(prefs.copy(separateCover = checked)) },
                )
            }

            Spacer(modifier = Modifier.height(20.dp))
            CbzToggleRow(
                title = stringResource(R.string.cbz_settings_auto_crop_title),
                subtitle = stringResource(R.string.cbz_settings_auto_crop_subtitle),
                checked = prefs.autoCrop,
                onCheckedChange = { checked -> onPrefsChanged(prefs.copy(autoCrop = checked)) },
            )

            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = stringResource(R.string.cbz_settings_color_filter_label),
                style = MaterialTheme.typography.labelLarge,
                color = SHEET_MUTED,
                modifier = Modifier.padding(bottom = 8.dp),
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                CbzOptionChip(
                    label = stringResource(R.string.cbz_filter_none),
                    selected = prefs.colorFilter == CbzColorFilterPreset.NONE,
                    selectedContainer = colors.accentOrange,
                    selectedLabel = colors.onAccentOrange,
                    onClick = { onPrefsChanged(prefs.copy(colorFilter = CbzColorFilterPreset.NONE)) },
                )
                CbzOptionChip(
                    label = stringResource(R.string.cbz_filter_soft_ink),
                    selected = prefs.colorFilter == CbzColorFilterPreset.SOFT_INK,
                    selectedContainer = colors.accentOrange,
                    selectedLabel = colors.onAccentOrange,
                    onClick = { onPrefsChanged(prefs.copy(colorFilter = CbzColorFilterPreset.SOFT_INK)) },
                )
                CbzOptionChip(
                    label = stringResource(R.string.cbz_filter_night_dim),
                    selected = prefs.colorFilter == CbzColorFilterPreset.NIGHT_DIM,
                    selectedContainer = colors.accentOrange,
                    selectedLabel = colors.onAccentOrange,
                    onClick = { onPrefsChanged(prefs.copy(colorFilter = CbzColorFilterPreset.NIGHT_DIM)) },
                )
                CbzOptionChip(
                    label = stringResource(R.string.cbz_filter_invert_bw),
                    selected = prefs.colorFilter == CbzColorFilterPreset.INVERT_BW,
                    selectedContainer = colors.accentOrange,
                    selectedLabel = colors.onAccentOrange,
                    onClick = { onPrefsChanged(prefs.copy(colorFilter = CbzColorFilterPreset.INVERT_BW)) },
                )
            }

            Spacer(modifier = Modifier.height(20.dp))
            val contrastPercent = (CbzColorFilter.clampContrast(prefs.contrast) * 100f).roundToInt()
            Text(
                text = stringResource(R.string.cbz_settings_contrast_label, contrastPercent),
                style = MaterialTheme.typography.labelLarge,
                color = SHEET_MUTED,
            )
            Slider(
                value = CbzColorFilter.clampContrast(prefs.contrast),
                onValueChange = { value ->
                    onPrefsChanged(prefs.copy(contrast = CbzColorFilter.clampContrast(value)))
                },
                valueRange = CbzColorFilter.MIN_CONTRAST..CbzColorFilter.MAX_CONTRAST,
                steps = 9,
                colors =
                    SliderDefaults.colors(
                        thumbColor = colors.accentOrange,
                        activeTrackColor = colors.accentOrange,
                    ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun CbzToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = SHEET_FG,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = SHEET_MUTED,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun CbzOptionChip(
    label: String,
    selected: Boolean,
    selectedContainer: Color,
    selectedLabel: Color,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        shape = RoundedCornerShape(16.dp),
        colors =
            FilterChipDefaults.filterChipColors(
                selectedContainerColor = selectedContainer,
                selectedLabelColor = selectedLabel,
                labelColor = SHEET_FG,
            ),
    )
}
