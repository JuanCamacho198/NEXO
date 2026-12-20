package com.nexo.presentation.feature.discover

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nexo.data.remote.catalog.CatalogSourceInfo
import com.nexo.domain.discover.DiscoverSourceFilter
import com.nexo.feature.discover.R
import com.nexo.ui.components.atoms.NexoIconButton
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.NexoDimens
import com.nexo.ui.theme.nexoColors

/**
 * Source filter as a top-bar action: a funnel button that opens a menu with
 * "All" followed by [sources] in provider order. It replaces a second row of
 * chips under the topic chips, since narrowing by source is the rarer choice.
 *
 * While a single source is selected the funnel is tinted with the accent, so
 * a narrowed screen never looks like the full catalogue.
 *
 * @param selected Active filter; [DiscoverSourceFilter.AllSources] checks "All".
 * @param onSelect Emitted with the chosen entry's filter.
 */
@Composable
fun DiscoverSourceFilterMenu(
    sources: List<CatalogSourceInfo>,
    selected: DiscoverSourceFilter,
    onSelect: (DiscoverSourceFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    var expanded by remember { mutableStateOf(false) }
    val narrowed = selected is DiscoverSourceFilter.Source
    Box(modifier = modifier) {
        NexoIconButton(
            icon = NexoIcons.FilterList,
            contentDescription = stringResource(R.string.discover_source_filter_label),
            onClick = { expanded = true },
            size = NexoDimens.topBarActionTarget,
            iconSize = NexoDimens.topBarActionIcon,
            iconTint = if (narrowed) colors.accentOrange else MaterialTheme.colorScheme.onSurface,
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SourceMenuItem(
                label = stringResource(R.string.discover_source_filter_all),
                checked = !narrowed,
                onClick = {
                    expanded = false
                    onSelect(DiscoverSourceFilter.AllSources)
                },
            )
            sources.forEach { source ->
                SourceMenuItem(
                    label = source.name,
                    checked = narrowed && (selected as DiscoverSourceFilter.Source).sourceId == source.sourceId,
                    onClick = {
                        expanded = false
                        onSelect(DiscoverSourceFilter.Source(source.sourceId))
                    },
                )
            }
        }
    }
}

@Composable
private fun SourceMenuItem(
    label: String,
    checked: Boolean,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(text = label, style = MaterialTheme.typography.bodyMedium) },
        onClick = onClick,
        trailingIcon = {
            if (checked) {
                Icon(
                    imageVector = NexoIcons.Check,
                    contentDescription = null,
                    tint = nexoColors.accentOrange,
                    modifier = Modifier.size(18.dp),
                )
            }
        },
    )
}
