package com.nexo.ui.components.molecules.reader.settings.sections

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.domain.model.PageTurnAnimation
import com.nexo.domain.model.ReaderSettings
import com.nexo.domain.model.ScrollMode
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
        SegmentedRow(modifier = Modifier.alpha(if (paginated) 1f else 0.55f)) {
            listOf(
                PageTurnAnimation.NONE to R.string.reader_page_turn_none,
                PageTurnAnimation.SLIDE to R.string.reader_page_turn_slide,
                PageTurnAnimation.FADE to R.string.reader_page_turn_fade,
            ).forEach { (animation, labelRes) ->
                TextSegment(
                    selected = settings.pageTurnAnimation == animation,
                    label = stringResource(labelRes),
                    onClick = { onSettingsChanged(settings.copy(pageTurnAnimation = animation)) },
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
    }
                    enabled = paginated,
}
