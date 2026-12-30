package com.nexo.presentation.feature.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.domain.access.AccessGroup
import com.nexo.domain.access.AccessOption
import com.nexo.domain.access.LegalAccess
import com.nexo.domain.access.resolveAccess
import com.nexo.domain.model.CatalogBook
import com.nexo.feature.discover.R
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors

/** Group header order for the access section: free first, paid last. */
private val ACCESS_GROUP_ORDER = listOf(AccessGroup.FREE, AccessGroup.BUY, AccessGroup.SUBSCRIBE)

/** Localized label for an [AccessGroup] (reuses the U3 group strings). */
@Composable
internal fun accessGroupLabel(group: AccessGroup): String =
    stringResource(
        when (group) {
            AccessGroup.FREE -> R.string.access_group_free
            AccessGroup.BUY -> R.string.access_group_buy
            AccessGroup.SUBSCRIBE -> R.string.access_group_subscribe
        },
    )

/**
 * Availability badge for cards and rails (U5).
 *
 * Shows the free-download affordance when the book resolves to an in-app
 * public-domain download, else the first available paid/free group label.
 * Renders nothing when the book has no openable option at all.
 */
@Composable
fun AccessBadge(
    book: CatalogBook,
    modifier: Modifier = Modifier,
) {
    val access = remember(book) { resolveAccess(book) }
    AccessBadge(access = access, modifier = modifier)
}

/** Badge over an already-resolved [LegalAccess]. */
@Composable
fun AccessBadge(
    access: LegalAccess,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val label =
        when {
            access.canDownloadInApp -> stringResource(R.string.access_badge_download)
            else -> access.options.firstOrNull()?.let { firstGroupLabel(it.group) }
        } ?: return
    val icon = if (access.canDownloadInApp) Icons.Rounded.Download else null
    Row(
        modifier =
            modifier
                .clip(RoundedCornerShape(4.dp))
                .background(colors.backgroundGreenTransparent)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        icon?.let {
            Icon(
                imageVector = it,
                contentDescription = null,
                tint = colors.accentGreen,
                modifier = Modifier.size(12.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            fontWeight = FontWeight.Medium,
            color = colors.accentGreen,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun firstGroupLabel(group: AccessGroup): String = accessGroupLabel(group)

/**
 * Provider logo tile: the source's initial on the card surface, shared by
 * access rows so addon/builtin rows carry a stable visual anchor without
 * shipping per-provider drawables.
 */
@Composable
fun ProviderLogo(
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val initial =
        remember(label) {
            label.trim().firstOrNull()?.uppercase() ?: PROVIDER_LOGO_FALLBACK
        }
    Box(
        modifier =
            modifier
                .size(40.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(colors.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initial,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colors.accentOrange,
        )
    }
}

/**
 * Access CTA for one option: provider logo, option title and the trailing
 * action. A downloadable option (an addon direct-file stream) invokes
 * [onDownloadOption] when supplied and is never downloadable while [owned];
 * an owned downloadable row renders the neutral owned state instead. Every
 * other option keeps the web-only external-open behaviour.
 */
@Composable
fun AccessCtaButton(
    option: AccessOption,
    onOpenExternal: (String) -> Unit,
    modifier: Modifier = Modifier,
    onDownloadOption: ((String) -> Unit)? = null,
) {
    val colors = nexoColors
    val ownedDownload = option.downloadable && option.owned
    val downloadAction = if (option.downloadable && !ownedDownload) onDownloadOption else null
    val onClick: (() -> Unit)? =
        when {
            ownedDownload -> null
            downloadAction != null -> {
                { downloadAction(option.url) }
            }
            else -> {
                { onOpenExternal(option.url) }
            }
        }
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .then(
                    if (onClick != null) {
                        Modifier.clickable(onClick = onClick)
                    } else {
                        Modifier
                    },
                ).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProviderLogo(label = option.title)
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = option.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        when {
            ownedDownload ->
                Text(
                    text = stringResource(R.string.discover_imported),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
            downloadAction != null ->
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = stringResource(R.string.access_action_download),
                    tint = colors.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
            else ->
                Icon(
                    imageVector = Icons.Rounded.OpenInNew,
                    contentDescription = stringResource(R.string.read_access_open),
                    tint = colors.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
        }
    }
}

/**
 * Torrent access card: displays the provider tile, title, optional format and
 * source metadata, and explicit actions to hand the magnet URI off to an
 * external torrent app or copy it to the clipboard.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TorrentAccessRow(
    option: AccessOption,
    onOpenMagnet: (String) -> Unit,
    onCopyMagnet: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surfaceVariant.copy(alpha = 0.45f))
                .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProviderLogo(label = option.title)
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = option.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary,
                )
                option.subtitle?.takeIf { it.isNotBlank() }?.let { meta ->
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                }
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NexoButton(
                onClick = { onOpenMagnet(option.url) },
                variant = NexoButtonVariant.TONAL,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.addon_torrent_open_app),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            NexoButton(
                onClick = { onCopyMagnet(option.url) },
                variant = NexoButtonVariant.OUTLINED,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = NexoIcons.Copy,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.addon_torrent_copy_magnet),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

/**
 * Grouped access rows: FREE / BUY / SUBSCRIBE sections in that order, each
 * with its localized header and access rows. Groups without options are
 * skipped (no empty headers). [onDownloadOption] enables the in-app download
 * action for downloadable addon stream options; [onOpenMagnet] and
 * [onCopyMagnet] handle validated torrent magnet options.
 */
@Composable
fun BookAccessList(
    access: LegalAccess,
    onOpenExternal: (String) -> Unit,
    modifier: Modifier = Modifier,
    onDownloadOption: ((String) -> Unit)? = null,
    onOpenMagnet: ((String) -> Unit)? = null,
    onCopyMagnet: ((String) -> Unit)? = null,
) {
    val colors = nexoColors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ACCESS_GROUP_ORDER.forEach { group ->
            val rows = access.options.filter { it.group == group }
            if (rows.isNotEmpty()) {
                Text(
                    text = accessGroupLabel(group),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = colors.textSecondary,
                    modifier = Modifier.padding(top = 8.dp),
                )
                rows.forEach { option ->
                    if (option.isTorrent) {
                        TorrentAccessRow(
                            option = option,
                            onOpenMagnet = onOpenMagnet ?: onOpenExternal,
                            onCopyMagnet = onCopyMagnet ?: {},
                        )
                    } else {
                        AccessCtaButton(
                            option = option,
                            onOpenExternal = onOpenExternal,
                            onDownloadOption = onDownloadOption,
                        )
                    }
                }
            }
        }
        if (access.hasUnavailableTorrentOptions) {
            Text(
                text = stringResource(R.string.addon_torrent_unavailable),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = colors.textSecondary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/** Fallback glyph for a blank provider label (never a blank tile). */
private const val PROVIDER_LOGO_FALLBACK = "?"
