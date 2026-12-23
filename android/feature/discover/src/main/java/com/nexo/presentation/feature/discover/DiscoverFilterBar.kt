package com.nexo.presentation.feature.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.data.remote.catalog.CatalogSourceInfo
import com.nexo.domain.discover.DiscoverFilters
import com.nexo.domain.discover.DiscoverFormatFilter
import com.nexo.domain.discover.DiscoverLanguageFilter
import com.nexo.domain.discover.DiscoverMediaTypeFilter
import com.nexo.domain.discover.DiscoverSortOrder
import com.nexo.domain.discover.DiscoverSourceFilter
import com.nexo.feature.discover.R
import com.nexo.ui.components.molecules.NexoChip
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors
import java.util.Locale

private val FilterChipHorizontalPadding = 12.dp
private val FilterChipVerticalPadding = 7.dp
private val FilterChipIconSize = 14.dp
private val FilterChipGap = 5.dp

/**
 * Single horizontally scrollable compact filter chip row shown below the
 * Discover search bar (and inside section views).
 *
 * Order:
 * 1. Language dropdown chip (Español first when device locale is Spanish)
 * 2. Media-type dropdown chip (All / Books / Audiobooks) when [onMediaTypeChange] is provided
 * 3. Source dropdown chip (when [sources] is non-empty and [onSourceChange] is provided)
 * 4. 1-tap "Downloadable only" toggle chip
 * 5. Format dropdown chip (All / EPUB / PDF / HTML / TXT)
 * 6. Sort dropdown chip (Relevance / Popular / Newest) — ONLY when [showSort] is true
 * 7. Discreet "Clear" chip — ONLY when [activeFilterCount] > 0
 */
@Composable
fun DiscoverFilterBar(
    filters: DiscoverFilters,
    onLanguageChange: (DiscoverLanguageFilter) -> Unit,
    onToggleDownloadableOnly: () -> Unit,
    onFormatChange: (DiscoverFormatFilter) -> Unit,
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier,
    sources: List<CatalogSourceInfo> = emptyList(),
    sourceFilter: DiscoverSourceFilter = DiscoverSourceFilter.AllSources,
    onSourceChange: ((DiscoverSourceFilter) -> Unit)? = null,
    showSort: Boolean = false,
    onSortChange: ((DiscoverSortOrder) -> Unit)? = null,
    activeFilterCount: Int = filters.activeCount + if (sourceFilter is DiscoverSourceFilter.Source) 1 else 0,
    onMediaTypeChange: ((DiscoverMediaTypeFilter) -> Unit)? = null,
) {
    val colors = nexoColors
    LazyRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item(key = "filter_language") {
            LanguageFilterChip(
                selected = filters.language,
                onSelect = onLanguageChange,
            )
        }

        if (onMediaTypeChange != null) {
            item(key = "filter_media_type") {
                MediaTypeFilterChip(
                    selected = filters.mediaType,
                    onSelect = onMediaTypeChange,
                )
            }
        }

        if (sources.isNotEmpty() && onSourceChange != null) {
            item(key = "filter_source") {
                SourceFilterChip(
                    sources = sources,
                    selected = sourceFilter,
                    onSelect = onSourceChange,
                )
            }
        }

        item(key = "filter_downloadable") {
            NexoChip(
                label = stringResource(R.string.discover_filter_downloadable_only),
                selected = filters.downloadableOnly,
                onClick = onToggleDownloadableOnly,
                icon = Icons.Rounded.Download,
            )
        }

        item(key = "filter_format") {
            FormatFilterChip(
                selected = filters.format,
                onSelect = onFormatChange,
            )
        }

        if (showSort && onSortChange != null) {
            item(key = "filter_sort") {
                SortFilterChip(
                    selected = filters.sort,
                    onSelect = onSortChange,
                )
            }
        }

        if (activeFilterCount > 0) {
            item(key = "filter_clear") {
                NexoChip(
                    label = stringResource(R.string.discover_filter_clear),
                    selected = false,
                    onClick = onClearFilters,
                    icon = NexoIcons.Close,
                    containerColor = colors.surfaceVariant.copy(alpha = 0.6f),
                    iconTint = colors.textSecondary,
                    labelColor = colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun LanguageFilterChip(
    selected: DiscoverLanguageFilter,
    onSelect: (DiscoverLanguageFilter) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val active = selected != DiscoverLanguageFilter.ALL
    val label =
        if (active) {
            stringResource(R.string.discover_filter_language_prefix, languageNativeName(selected))
        } else {
            stringResource(R.string.discover_filter_language_all)
        }
    val orderedLanguages = remember { orderedLanguageFilters(Locale.getDefault()) }

    Box {
        DropdownFilterChip(
            label = label,
            selected = active,
            leadingIcon = NexoIcons.Language,
            onClick = { expanded = true },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            FilterDropdownItem(
                label = stringResource(R.string.discover_filter_language_option_all),
                checked = selected == DiscoverLanguageFilter.ALL,
                onClick = {
                    expanded = false
                    onSelect(DiscoverLanguageFilter.ALL)
                },
            )
            orderedLanguages.forEach { lang ->
                FilterDropdownItem(
                    label = languageNativeName(lang),
                    checked = selected == lang,
                    onClick = {
                        expanded = false
                        onSelect(lang)
                    },
                )
            }
        }
    }
}

@Composable
private fun MediaTypeFilterChip(
    selected: DiscoverMediaTypeFilter,
    onSelect: (DiscoverMediaTypeFilter) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val active = selected != DiscoverMediaTypeFilter.ALL
    val label =
        if (active) {
            stringResource(R.string.discover_filter_media_prefix, mediaTypeDisplayLabel(selected))
        } else {
            stringResource(R.string.discover_filter_media_all)
        }
    Box {
        DropdownFilterChip(
            label = label,
            selected = active,
            leadingIcon = NexoIcons.Book,
            onClick = { expanded = true },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            FilterDropdownItem(
                label = stringResource(R.string.discover_filter_media_option_all),
                checked = selected == DiscoverMediaTypeFilter.ALL,
                onClick = {
                    expanded = false
                    onSelect(DiscoverMediaTypeFilter.ALL)
                },
            )
            DiscoverMediaTypeFilter.entries
                .filter { it != DiscoverMediaTypeFilter.ALL }
                .forEach { mediaType ->
                    FilterDropdownItem(
                        label = mediaTypeDisplayLabel(mediaType),
                        checked = selected == mediaType,
                        onClick = {
                            expanded = false
                            onSelect(mediaType)
                        },
                    )
                }
        }
    }
}

@Composable
private fun SourceFilterChip(
    sources: List<CatalogSourceInfo>,
    selected: DiscoverSourceFilter,
    onSelect: (DiscoverSourceFilter) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedSource =
        (selected as? DiscoverSourceFilter.Source)?.let { filter ->
            sources.firstOrNull { it.sourceId == filter.sourceId }
        }
    val active = selectedSource != null
    val label = selectedSource?.name ?: stringResource(R.string.discover_filter_source_all)

    Box {
        DropdownFilterChip(
            label = label,
            selected = active,
            leadingIcon = NexoIcons.FilterList,
            onClick = { expanded = true },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            FilterDropdownItem(
                label = stringResource(R.string.discover_source_filter_all),
                checked = !active,
                onClick = {
                    expanded = false
                    onSelect(DiscoverSourceFilter.AllSources)
                },
            )
            sources.forEach { source ->
                FilterDropdownItem(
                    label = source.name,
                    checked = selectedSource?.sourceId == source.sourceId,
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
private fun FormatFilterChip(
    selected: DiscoverFormatFilter,
    onSelect: (DiscoverFormatFilter) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val active = selected != DiscoverFormatFilter.ALL
    val label =
        if (active) {
            stringResource(R.string.discover_filter_format_prefix, formatDisplayLabel(selected))
        } else {
            stringResource(R.string.discover_filter_format_all)
        }

    Box {
        DropdownFilterChip(
            label = label,
            selected = active,
            leadingIcon = null,
            onClick = { expanded = true },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            FilterDropdownItem(
                label = stringResource(R.string.discover_filter_format_option_all),
                checked = selected == DiscoverFormatFilter.ALL,
                onClick = {
                    expanded = false
                    onSelect(DiscoverFormatFilter.ALL)
                },
            )
            DiscoverFormatFilter.entries
                .filter { it != DiscoverFormatFilter.ALL }
                .forEach { format ->
                    FilterDropdownItem(
                        label = formatDisplayLabel(format),
                        checked = selected == format,
                        onClick = {
                            expanded = false
                            onSelect(format)
                        },
                    )
                }
        }
    }
}

@Composable
private fun SortFilterChip(
    selected: DiscoverSortOrder,
    onSelect: (DiscoverSortOrder) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val active = selected != DiscoverSortOrder.RELEVANCE
    val label = stringResource(R.string.discover_filter_sort_prefix, sortDisplayLabel(selected))

    Box {
        DropdownFilterChip(
            label = label,
            selected = active,
            leadingIcon = null,
            onClick = { expanded = true },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DiscoverSortOrder.entries.forEach { order ->
                FilterDropdownItem(
                    label = sortDisplayLabel(order),
                    checked = selected == order,
                    onClick = {
                        expanded = false
                        onSelect(order)
                    },
                )
            }
        }
    }
}

@Composable
private fun DropdownFilterChip(
    label: String,
    selected: Boolean,
    leadingIcon: ImageVector?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val containerColor: Color = if (selected) colors.accentOrange else colors.surface
    val contentColor: Color = if (selected) colors.onAccentOrange else colors.textPrimary
    val iconTint: Color = if (selected) colors.onAccentOrange else colors.textSecondary

    Row(
        modifier =
            modifier
                .clip(CircleShape)
                .background(containerColor)
                .clickable(onClickLabel = label, onClick = onClick)
                .padding(horizontal = FilterChipHorizontalPadding, vertical = FilterChipVerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FilterChipGap),
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                modifier = Modifier.size(FilterChipIconSize),
                tint = if (selected) colors.onAccentOrange else colors.accentOrange,
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = contentColor,
        )
        Icon(
            imageVector = NexoIcons.ChevronDown,
            contentDescription = null,
            modifier = Modifier.size(FilterChipIconSize),
            tint = iconTint,
        )
    }
}

@Composable
private fun FilterDropdownItem(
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

/**
 * Orders selectable languages with Español first when the device locale is
 * Spanish, otherwise English first, followed by the remaining supported
 * languages.
 */
internal fun orderedLanguageFilters(locale: Locale): List<DiscoverLanguageFilter> =
    if (locale.language.equals("es", ignoreCase = true)) {
        listOf(
            DiscoverLanguageFilter.ES,
            DiscoverLanguageFilter.EN,
            DiscoverLanguageFilter.FR,
            DiscoverLanguageFilter.DE,
            DiscoverLanguageFilter.PT,
            DiscoverLanguageFilter.IT,
        )
    } else {
        listOf(
            DiscoverLanguageFilter.EN,
            DiscoverLanguageFilter.ES,
            DiscoverLanguageFilter.FR,
            DiscoverLanguageFilter.DE,
            DiscoverLanguageFilter.PT,
            DiscoverLanguageFilter.IT,
        )
    }

private fun languageNativeName(filter: DiscoverLanguageFilter): String =
    when (filter) {
        DiscoverLanguageFilter.ALL -> ""
        DiscoverLanguageFilter.ES -> "Español"
        DiscoverLanguageFilter.EN -> "English"
        DiscoverLanguageFilter.FR -> "Français"
        DiscoverLanguageFilter.DE -> "Deutsch"
        DiscoverLanguageFilter.PT -> "Português"
        DiscoverLanguageFilter.IT -> "Italiano"
    }

@Composable
private fun mediaTypeDisplayLabel(mediaType: DiscoverMediaTypeFilter): String =
    when (mediaType) {
        DiscoverMediaTypeFilter.ALL -> stringResource(R.string.discover_filter_media_option_all)
        DiscoverMediaTypeFilter.BOOKS -> stringResource(R.string.discover_media_books)
        DiscoverMediaTypeFilter.AUDIOBOOKS -> stringResource(R.string.discover_media_audiobooks)
    }

@Composable
private fun formatDisplayLabel(format: DiscoverFormatFilter): String =
    when (format) {
        DiscoverFormatFilter.ALL -> stringResource(R.string.discover_filter_format_option_all)
        DiscoverFormatFilter.EPUB -> stringResource(R.string.discover_format_epub)
        DiscoverFormatFilter.PDF -> stringResource(R.string.discover_format_pdf)
        DiscoverFormatFilter.HTML -> stringResource(R.string.discover_format_html)
        DiscoverFormatFilter.TXT -> stringResource(R.string.discover_format_txt)
    }

@Composable
private fun sortDisplayLabel(sort: DiscoverSortOrder): String =
    when (sort) {
        DiscoverSortOrder.RELEVANCE -> stringResource(R.string.discover_filter_sort_relevance)
        DiscoverSortOrder.POPULAR -> stringResource(R.string.discover_filter_sort_popular)
        DiscoverSortOrder.NEWEST -> stringResource(R.string.discover_filter_sort_newest)
    }
