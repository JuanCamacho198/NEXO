package com.nexo.presentation.feature.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nexo.feature.discover.R
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors

/** EMPTY state: 120dp illustration, query echo and three suggestion chips. */
@Composable
fun DiscoverEmptyState(
    query: String,
    onSuggestionClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * U5: when true the search matched books but the active universal-source
     * filter narrowed them to zero — "sin coincidencias legales" in
     * [sourceName] instead of the generic "sin resultados" copy.
     */
    legalEmpty: Boolean = false,
    sourceName: String? = null,
    hasActiveFilters: Boolean = false,
    onClearFilters: (() -> Unit)? = null,
) {
    val colors = nexoColors
    if (hasActiveFilters && onClearFilters != null) {
        DiscoverFilteredEmptyState(
            onClearFilters = onClearFilters,
            modifier = modifier,
        )
        return
    }
    if (legalEmpty && sourceName != null) {
        DiscoverLegalEmptyState(
            query = query,
            sourceName = sourceName,
            onSuggestionClick = onSuggestionClick,
            modifier = modifier,
        )
        return
    }
    val suggestions =
        listOf(
            stringResource(R.string.discover_suggestion_1),
            stringResource(R.string.discover_suggestion_2),
            stringResource(R.string.discover_suggestion_3),
        )
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        DiscoverIllustration(icon = NexoIcons.Search, tint = colors.textSecondary)
        Spacer(modifier = Modifier.height(16.dp))
        DiscoverFeedbackTitle(stringResource(R.string.discover_empty_title))
        Spacer(modifier = Modifier.height(8.dp))
        DiscoverFeedbackBody(stringResource(R.string.discover_empty_body, query))
        Spacer(modifier = Modifier.height(20.dp))
        DiscoverChipRow(
            chips = suggestions.map { DiscoverChip(label = it) },
            onChipClick = { index -> onSuggestionClick(suggestions[index]) },
        )
    }
}

/** ERROR state: non-connectivity catalog failure with a retry action. */
@Composable
fun DiscoverErrorState(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    DiscoverFeedbackState(
        icon = NexoIcons.ErrorOutline,
        iconTint = colors.errorSoft,
        title = stringResource(R.string.discover_error_title),
        body = stringResource(R.string.discover_error_body),
        onRetry = onRetry,
        modifier = modifier,
    )
}

/**
 * OFFLINE state: pre-emptive connectivity failure with a retry action and, when
 * [onGoToLibrary] is given, a way back to the bookshelf that still works offline.
 */
@Composable
fun DiscoverOfflineState(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onGoToLibrary: (() -> Unit)? = null,
) {
    val colors = nexoColors
    DiscoverFeedbackState(
        icon = Icons.Rounded.Warning,
        iconTint = colors.accentYellow,
        title = stringResource(R.string.discover_offline_title),
        body = stringResource(R.string.discover_offline_body),
        onRetry = onRetry,
        modifier = modifier,
        onGoToLibrary = onGoToLibrary,
    )
}

@Composable
private fun DiscoverFeedbackState(
    icon: ImageVector,
    iconTint: androidx.compose.ui.graphics.Color,
    title: String,
    body: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onGoToLibrary: (() -> Unit)? = null,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        DiscoverIllustration(icon = icon, tint = iconTint)
        Spacer(modifier = Modifier.height(16.dp))
        DiscoverFeedbackTitle(title)
        Spacer(modifier = Modifier.height(8.dp))
        DiscoverFeedbackBody(body)
        Spacer(modifier = Modifier.height(20.dp))
        NexoButton(
            onClick = onRetry,
            variant = NexoButtonVariant.FILLED,
            modifier = Modifier.width(160.dp),
        ) {
            Text(text = stringResource(R.string.discover_retry))
        }
        if (onGoToLibrary != null) {
            Spacer(modifier = Modifier.height(12.dp))
            NexoButton(
                onClick = onGoToLibrary,
                variant = NexoButtonVariant.OUTLINED,
            ) {
                Text(text = stringResource(R.string.discover_offline_go_to_library))
            }
        }
    }
}

@Composable
private fun DiscoverIllustration(
    icon: ImageVector,
    tint: androidx.compose.ui.graphics.Color,
) {
    val colors = nexoColors
    Box(
        modifier =
            Modifier
                .size(120.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(colors.surface),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = tint,
        )
    }
}

@Composable
private fun DiscoverFeedbackTitle(text: String) {
    val colors = nexoColors
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = colors.textPrimary,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun DiscoverFeedbackBody(text: String) {
    val colors = nexoColors
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = colors.textSecondary,
        textAlign = TextAlign.Center,
    )
}

/**
 * Actionable empty state when active Discover filters narrow the catalog to
 * zero books: explains why nothing is shown and offers a 1-tap "Clear filters"
 * button.
 */
@Composable
fun DiscoverFilteredEmptyState(
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        DiscoverIllustration(icon = NexoIcons.FilterList, tint = colors.accentOrange)
        Spacer(modifier = Modifier.height(16.dp))
        DiscoverFeedbackTitle(stringResource(R.string.discover_filter_empty_title))
        Spacer(modifier = Modifier.height(8.dp))
        DiscoverFeedbackBody(stringResource(R.string.discover_filter_empty_body))
        Spacer(modifier = Modifier.height(20.dp))
        NexoButton(
            onClick = onClearFilters,
            variant = NexoButtonVariant.FILLED,
        ) {
            Text(text = stringResource(R.string.discover_filter_clear_all))
        }
    }
}

/**
 * U5 legal-empty state: the catalog matched books but the active
 * universal-source filter narrowed them to zero. Names the filtered source
 * so "sin coincidencias legales" never reads as "sin resultados".
 */
@Composable
private fun DiscoverLegalEmptyState(
    query: String,
    sourceName: String,
    onSuggestionClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val suggestions =
        listOf(
            stringResource(R.string.discover_suggestion_1),
            stringResource(R.string.discover_suggestion_2),
            stringResource(R.string.discover_suggestion_3),
        )
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        DiscoverIllustration(icon = NexoIcons.Search, tint = colors.textSecondary)
        Spacer(modifier = Modifier.height(16.dp))
        DiscoverFeedbackTitle(stringResource(R.string.discover_empty_legal_title))
        Spacer(modifier = Modifier.height(8.dp))
        DiscoverFeedbackBody(stringResource(R.string.discover_empty_legal_body, sourceName, query))
        Spacer(modifier = Modifier.height(20.dp))
        DiscoverChipRow(
            chips = suggestions.map { DiscoverChip(label = it) },
            onChipClick = { index -> onSuggestionClick(suggestions[index]) },
        )
    }
}
