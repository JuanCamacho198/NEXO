package com.nexo.ui.components.molecules.reader.settings.sections

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.domain.model.PageTurnAnimation
import com.nexo.domain.model.ReaderColumns
import com.nexo.domain.model.ReaderSettings
import com.nexo.domain.model.ScrollMode
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.components.molecules.reader.ReaderSheetColors

/** "Reading" block of the appearance panel: how pages turn, not how text looks. */
@Composable
fun ReadingOptionsSection(
    settings: ReaderSettings,
    onSettingsChanged: (ReaderSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val paginated = !(settings.scrollMode == ScrollMode.VERTICAL || settings.verticalScroll)
    Column(modifier = modifier) {
        Text(
            text = stringResource(R.string.reader_appearance_reading),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = ReaderSheetColors.TextPrimary,
            modifier = Modifier.padding(bottom = 14.dp),
        )

        AppearanceSectionLabel(stringResource(R.string.reader_page_turn_animation))
        val pageTurnItems =
            listOf(
                PageTurnAnimation.NONE to R.string.reader_page_turn_none,
                PageTurnAnimation.SLIDE to R.string.reader_page_turn_slide,
                PageTurnAnimation.FADE to R.string.reader_page_turn_fade,
            )
        SegmentedRow(
            selectedIndex = pageTurnItems.indexOfFirst { it.first == settings.pageTurnAnimation }.takeIf { it >= 0 },
            segmentCount = pageTurnItems.size,
            modifier = Modifier.alpha(if (paginated) 1f else 0.55f),
        ) {
            pageTurnItems.forEach { (animation, labelRes) ->
                TextSegment(
                    selected = settings.pageTurnAnimation == animation,
                    label = stringResource(labelRes),
                    onClick = { onSettingsChanged(settings.copy(pageTurnAnimation = animation)) },
                    enabled = paginated,
                )
            }
        }
        if (!paginated) {
            Text(
                text = stringResource(R.string.reader_page_turn_pages_only),
                style = MaterialTheme.typography.bodySmall,
                color = ReaderSheetColors.TextSecondary,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        Spacer(Modifier.height(16.dp))
        AppearanceSectionLabel(stringResource(R.string.reader_columns))
        val columnItems =
            listOf(
                ReaderColumns.AUTO to R.string.reader_columns_auto,
                ReaderColumns.ONE to R.string.reader_columns_one,
                ReaderColumns.TWO to R.string.reader_columns_two,
            )
        SegmentedRow(
            selectedIndex = columnItems.indexOfFirst { it.first == settings.columns }.takeIf { it >= 0 },
            segmentCount = columnItems.size,
            modifier = Modifier.alpha(if (paginated) 1f else 0.55f),
        ) {
            columnItems.forEach { (columns, labelRes) ->
                TextSegment(
                    selected = settings.columns == columns,
                    label = stringResource(labelRes),
                    onClick = { onSettingsChanged(settings.copy(columns = columns)) },
                    enabled = paginated,
                )
            }
        }
        if (!paginated) {
            Text(
                text = stringResource(R.string.reader_page_turn_pages_only),
                style = MaterialTheme.typography.bodySmall,
                color = ReaderSheetColors.TextSecondary,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        Spacer(Modifier.height(16.dp))
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(ReaderSheetColors.SurfaceRaised)
                    .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            ReadingSwitchRow(
                title = stringResource(R.string.reader_page_turn_sound),
                hint =
                    stringResource(
                        if (paginated) R.string.reader_page_turn_sound_hint else R.string.reader_page_turn_pages_only,
                    ),
                checked = settings.pageTurnSound,
                onCheckedChange = { onSettingsChanged(settings.copy(pageTurnSound = it)) },
                enabled = paginated,
            )
            ReadingSwitchRow(
                title = stringResource(R.string.reader_volume_keys),
                hint = stringResource(R.string.reader_volume_keys_hint),
                checked = settings.volumeKeysTurnPages,
                onCheckedChange = { onSettingsChanged(settings.copy(volumeKeysTurnPages = it)) },
            )
            ReadingSwitchRow(
                title = stringResource(R.string.reader_hyphenation),
                hint = stringResource(R.string.reader_hyphenation_hint),
                checked = settings.hyphenation,
                onCheckedChange = { onSettingsChanged(settings.copy(hyphenation = it)) },
            )
        }
    }
}

/** Reading options that apply to PDF too (currently volume-key paging). */
@Composable
fun PdfReadingOptionsSection(
    settings: ReaderSettings,
    onSettingsChanged: (ReaderSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        AppearanceSectionLabel(stringResource(R.string.reader_appearance_reading))
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(ReaderSheetColors.SurfaceRaised)
                    .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            ReadingSwitchRow(
                title = stringResource(R.string.reader_volume_keys),
                hint = stringResource(R.string.reader_volume_keys_hint),
                checked = settings.volumeKeysTurnPages,
                onCheckedChange = { onSettingsChanged(settings.copy(volumeKeysTurnPages = it)) },
            )
        }
    }
}

@Composable
private fun ReadingSwitchRow(
    title: String,
    hint: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val uiSoundPlayer = LocalUiSoundPlayer.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .alpha(if (enabled) 1f else 0.55f)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = { next ->
                        uiSoundPlayer.play(if (next) UiSound.TAP else UiSound.TOGGLE_OFF)
                        onCheckedChange(next)
                    },
                ).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = ReaderSheetColors.TextPrimary,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = ReaderSheetColors.TextSecondary,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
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
}
