package com.nexo.presentation.feature.discover

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nexo.feature.discover.R
import com.nexo.ui.theme.nexoColors

/**
 * Capability chips for an installed addon manifest (U5).
 *
 * Known capability ids (`search`, `details`, `resolve`) render localized
 * labels; unknown ids render raw so a manifest the app predates still
 * discloses exactly what it declares (never silently dropped).
 */
@Composable
fun AddonCapabilityBadges(
    capabilities: List<String>,
    strings: DiscoverStringRes,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    if (capabilities.isEmpty()) return
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(strings.capabilitiesTitle),
            style = MaterialTheme.typography.labelSmall,
            color = colors.textSecondary,
        )
        DiscoverChipRow(
            chips = capabilities.map { DiscoverChip(label = capabilityLabel(it)) },
            onChipClick = { },
        )
    }
}

/**
 * Trust note shown under the capability chips: addons run outside NEXO,
 * so consent belongs only to sources the user trusts. Links to the full
 * legal page through [onViewPolicy].
 */
@Composable
fun AddonTrustNote(
    onViewPolicy: () -> Unit,
    strings: DiscoverStringRes,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(strings.consentTrustNote),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = stringResource(strings.viewPolicyLabel),
            style = MaterialTheme.typography.labelMedium,
            color = colors.accentOrange,
            modifier =
                Modifier
                    .padding(top = 2.dp)
                    .clickable(onClick = onViewPolicy),
        )
    }
}

/**
 * Localized label for a known capability id; unknown ids render raw.
 *
 * A v3 manifest declares resources (`catalog` / `meta` / `stream`) instead of
 * v2 capabilities, so the v3 name is the alias of the v2 disclosure it enables
 * and the same three labels keep working.
 */
@Composable
internal fun capabilityLabel(capability: String): String =
    when (capability.trim().lowercase()) {
        CAPABILITY_SEARCH, CAPABILITY_CATALOG -> stringResource(R.string.addon_capability_search)
        CAPABILITY_DETAILS, CAPABILITY_META -> stringResource(R.string.addon_capability_details)
        CAPABILITY_RESOLVE, CAPABILITY_STREAM -> stringResource(R.string.addon_capability_resolve)
        else -> capability
    }

/** Manifest capability: the addon serves catalog search results. */
private const val CAPABILITY_SEARCH = "search"

/** Manifest capability: the addon serves per-book detail payloads. */
private const val CAPABILITY_DETAILS = "details"

/** Manifest capability: the addon resolves "where to read" links. */
private const val CAPABILITY_RESOLVE = "resolve"

/** v3 resource: catalog pages (the v2 `search` capability). */
private const val CAPABILITY_CATALOG = "catalog"

/** v3 resource: per-book detail payloads (the v2 `details` capability). */
private const val CAPABILITY_META = "meta"

/** v3 resource: reading links (the v2 `resolve` capability). */
private const val CAPABILITY_STREAM = "stream"
