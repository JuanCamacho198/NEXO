package com.nexo.presentation.feature.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.presentation.screen.HomeTags
import com.nexo.ui.components.molecules.NexoCardSurface
import com.nexo.ui.motion.pressScaleClickable
import com.nexo.ui.theme.NexoDimens
import com.nexo.ui.theme.nexoColors

private val ButtonMinHeight = 48.dp

/**
 * Single card that replaces the empty "continue reading" and shelf sections for a
 * reader whose library holds no book yet.
 */
@Composable
fun HomeWelcomeCard(
    onImportBook: () -> Unit,
    onOpenSampleBook: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    NexoCardSurface(
        modifier = modifier.fillMaxWidth().testTag(HomeTags.WELCOME_CARD),
        contentPadding = PaddingValues(NexoDimens.spacingMd),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(NexoDimens.spacingSm),
        ) {
            Text(
                text = stringResource(R.string.home_welcome_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.home_welcome_body),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            WelcomeButton(
                label = stringResource(R.string.home_welcome_import),
                filled = true,
                onClick = onImportBook,
                modifier = Modifier.testTag(HomeTags.WELCOME_IMPORT),
            )
            WelcomeButton(
                label = stringResource(R.string.home_welcome_sample),
                filled = false,
                onClick = onOpenSampleBook,
                modifier = Modifier.testTag(HomeTags.WELCOME_SAMPLE),
            )
        }
    }
}

@Composable
private fun WelcomeButton(
    label: String,
    filled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = ButtonMinHeight)
                .pressScaleClickable(shape = CircleShape, onClickLabel = label, onClick = onClick)
                .then(
                    if (filled) {
                        Modifier.background(colors.accentYellow)
                    } else {
                        Modifier.border(BorderStroke(1.dp, colors.borderSubtle), CircleShape)
                    },
                ).padding(horizontal = NexoDimens.spacingMd, vertical = NexoDimens.spacingSm),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = if (filled) colors.background else colors.textPrimary,
        )
    }
}
