package com.nexo.ui.components.molecules

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.domain.notification.Category
import com.nexo.domain.notification.Interruption
import com.nexo.domain.notification.Notification
import com.nexo.domain.notification.NotificationGroup
import com.nexo.domain.notification.NotificationRouteTarget
import com.nexo.domain.notification.NotificationSource
import com.nexo.domain.notification.NotificationTarget
import com.nexo.domain.notification.NotificationTimestamp
import com.nexo.domain.notification.Severity
import com.nexo.domain.notification.groupNotifications
import com.nexo.presentation.notification.UiEventToastSink
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.NexoTheme
import com.nexo.ui.theme.nexoColors

/**
 * Modal bottom sheet showing the real notification tray.
 *
 * Rows are grouped by `source::i18nKey` (see [groupNotifications]); the newest
 * entry of a group is the representative and the row shows the group's count.
 * Tapping a row marks the whole group read and, when the target resolves,
 * deep-links through [onOpen]; an unresolved target is a safe no-op that leaves
 * the row read on the tray.
 *
 * The message is rendered from the STORED `i18nKey` + `i18nParams` at display
 * time (never a resolved string), so a language switch re-renders history.
 *
 * @param groups Grouped tray entries, newest group first (the caller groups so
 *   the composable stays a pure renderer).
 * @param onOpen Invoked with the group's representative when its target
 *   resolves; the caller decides how to navigate.
 * @param onDismiss Invoked on swipe-down, scrim-tap, back-press or the close X.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationSheet(
    groups: List<NotificationGroup>,
    onOpen: (Notification) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val now = System.currentTimeMillis()
    val unreadCount = groups.count { it.isUnread }
    val brandOrange = nexoColors.accentOrange

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        },
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
                    .verticalScroll(rememberScrollState()),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.notifications_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (unreadCount > 0) {
                        Box(
                            modifier =
                                Modifier
                                    .clip(CircleShape)
                                    .background(brandOrange.copy(alpha = 0.16f))
                                    .padding(horizontal = 9.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = unreadCount.toString(),
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.Bold,
                                color = brandOrange,
                            )
                        }
                    }
                }
                IconButton(onClick = onDismiss) {
                    Box(
                        modifier =
                            Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.reader_settings_close),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (groups.isEmpty()) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(brandOrange.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = NexoIcons.Notifications,
                            contentDescription = null,
                            tint = brandOrange,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = stringResource(R.string.notifications_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    groups.forEach { group ->
                        NotificationRow(
                            group = group,
                            nowMs = now,
                            onClick = { if (group.representative.target != null) onOpen(group.representative) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationRow(
    group: NotificationGroup,
    nowMs: Long,
    onClick: () -> Unit,
) {
    val notification = group.representative
    val context = LocalContext.current
    val message =
        UiEventToastSink.format(
            context = context,
            i18nKey = notification.i18nKey,
            params = notification.i18nParams,
        )
    val interactive = notification.target != null
    val brandOrange = nexoColors.accentOrange
    val isError = notification.severity == Severity.ERROR
    val accentColor = if (isError) MaterialTheme.colorScheme.error else brandOrange
    val rowShape = RoundedCornerShape(14.dp)
    val rowContainer =
        if (group.isUnread) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    val rowBorder =
        if (group.isUnread) {
            accentColor.copy(alpha = 0.28f)
        } else {
            nexoColors.borderSubtle
        }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(rowShape)
                .background(rowContainer, rowShape)
                .border(1.dp, rowBorder, rowShape)
                .then(if (interactive) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
                .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accentColor.copy(alpha = if (group.isUnread) 0.18f else 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = iconFor(notification),
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (group.isUnread) FontWeight.SemiBold else FontWeight.Medium,
                color =
                    if (group.isUnread) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f)
                    },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = relativeLabel(notification.createdAt, nowMs),
                style = MaterialTheme.typography.labelMedium,
                color = if (group.isUnread) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (group.count > 1) {
                Box(
                    modifier =
                        Modifier
                            .clip(CircleShape)
                            .background(
                                if (group.isUnread) {
                                    accentColor.copy(alpha = 0.16f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                            ).padding(horizontal = 8.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.notifications_group_count, group.count),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold,
                        color = if (group.isUnread) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (group.isUnread) {
                Box(
                    modifier =
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(accentColor),
                )
            }

            if (interactive) {
                Icon(
                    imageVector = NexoIcons.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun relativeLabel(
    createdAt: Long,
    nowMs: Long,
): String {
    val relative = NotificationTimestamp.relative(createdAt, nowMs)
    return when (relative.bucket) {
        NotificationTimestamp.Bucket.JUST_NOW -> stringResource(R.string.notifications_time_now)
        NotificationTimestamp.Bucket.MINUTES -> stringResource(R.string.notifications_time_minutes, relative.amount.toInt())
        NotificationTimestamp.Bucket.HOURS -> stringResource(R.string.notifications_time_hours, relative.amount.toInt())
        NotificationTimestamp.Bucket.DAYS -> stringResource(R.string.notifications_time_days, relative.amount.toInt())
    }
}

private fun iconFor(notification: Notification): ImageVector =
    when (notification.source) {
        NotificationSource.IMPORT -> NexoIcons.CloudDownload
        NotificationSource.SYNC -> NexoIcons.Sync
        NotificationSource.STREAK, NotificationSource.GOAL -> NexoIcons.Trophy
        NotificationSource.LIBRARY, NotificationSource.ADDONS -> NexoIcons.LibraryBooks
        NotificationSource.UPDATE -> NexoIcons.Info
    }

@Preview(showBackground = true)
@Composable
private fun NotificationSheetDarkPreview() {
    NexoTheme(darkTheme = true) {
        NotificationSheet(
            groups =
                groupNotifications(
                    listOf(
                        Notification(
                            id = "1",
                            createdAt = System.currentTimeMillis() - 120_000,
                            source = NotificationSource.IMPORT,
                            category = Category.SYSTEM,
                            severity = Severity.SUCCESS,
                            interruption = Interruption.SILENT,
                            i18nKey = "notifications.event.import.success",
                            i18nParams = mapOf("p1" to "La Odisea"),
                        ),
                        Notification(
                            id = "2",
                            createdAt = System.currentTimeMillis() - 3_600_000,
                            source = NotificationSource.SYNC,
                            category = Category.SYSTEM,
                            severity = Severity.ERROR,
                            interruption = Interruption.IN_APP,
                            i18nKey = "notifications.event.sync.error",
                            i18nParams = mapOf("p1" to "offline"),
                            target = NotificationTarget.Route(NotificationRouteTarget.SYNC),
                        ),
                    ),
                ),
            onOpen = {},
            onDismiss = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun NotificationSheetEmptyPreview() {
    NexoTheme(darkTheme = false) {
        NotificationSheet(groups = emptyList(), onOpen = {}, onDismiss = {})
    }
}
