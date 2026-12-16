package com.nexo.presentation.screen.settings

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.domain.model.AuthSession
import com.nexo.feature.settings.R
import com.nexo.ui.components.atoms.NexoAvatar
import com.nexo.ui.components.atoms.NexoLogoutDialog
import com.nexo.ui.components.molecules.NexoSettingsSubPage
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.motion.pressScaleClickable
import com.nexo.ui.theme.NexoTheme
import com.nexo.ui.theme.nexoColors

@Composable
fun SettingsAccountScreen(
    authSession: AuthSession?,
    onLogout: () -> Unit,
    onBack: () -> Unit,
    isDriveConnected: Boolean = true,
    onConnectDrive: () -> Unit = {},
) {
    var showLogoutDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // Resolved in composition for the same reason as SyncScreen: the Toast fires
    // from a click lambda, where `context.getString` trips
    // `LocalContextGetResourceValueCall`.
    val exportSuccess = stringResource(R.string.settings_account_export_success)

    if (showLogoutDialog) {
        NexoLogoutDialog(
            title = stringResource(R.string.settings_logout_title),
            body = stringResource(R.string.settings_logout_message),
            confirmText = stringResource(R.string.settings_logout_confirm),
            dismissText = stringResource(R.string.reader_cancel),
            onConfirm = {
                showLogoutDialog = false
                onLogout()
            },
            onDismiss = { showLogoutDialog = false },
        )
    }

    NexoSettingsSubPage(
        title = stringResource(R.string.settings_account_title),
        onBack = onBack,
    ) {
        // Card with 24dp padding, avatar 56dp, email, chip Conectado Drive
        Surface(
            modifier = Modifier.fillMaxWidth().border(1.dp, nexoColors.borderSubtle, RoundedCornerShape(18.dp)),
            shape = RoundedCornerShape(18.dp),
            color = nexoColors.surface,
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NexoAvatar(
                    imageUrl = authSession?.photoUrl,
                    initials =
                        (authSession?.displayName ?: stringResource(R.string.settings_user_default))
                            .take(2)
                            .uppercase(),
                    size = 56.dp,
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = authSession?.displayName ?: stringResource(R.string.settings_user_default),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = authSession?.email ?: stringResource(R.string.settings_email_placeholder),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    AssistChip(
                        onClick = { if (!isDriveConnected) onConnectDrive() },
                        label = {
                            Text(
                                text =
                                    stringResource(
                                        if (isDriveConnected) {
                                            R.string.settings_account_connected_drive
                                        } else {
                                            R.string.settings_account_drive_not_connected
                                        },
                                    ),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = NexoIcons.CloudSync,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                        },
                        colors =
                            if (isDriveConnected) {
                                AssistChipDefaults.assistChipColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    labelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    leadingIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            } else {
                                AssistChipDefaults.assistChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    leadingIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        border = null,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Lista con 2 filas: 16dp horizontal, 12dp entre filas, 24dp antes de Cerrar sesión
        Column(
            modifier =
                Modifier
                    .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Exportar mis datos
            Surface(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .pressScaleClickable(shape = RoundedCornerShape(16.dp)) {
                            Toast
                                .makeText(
                                    context,
                                    exportSuccess,
                                    Toast.LENGTH_SHORT,
                                ).show()
                        },
                shape = RoundedCornerShape(16.dp),
                color = nexoColors.surface,
                border = BorderStroke(1.dp, nexoColors.borderSubtle),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(
                        imageVector = NexoIcons.Upload,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(24.dp),
                    )
                    Text(
                        text = stringResource(R.string.settings_account_export_data),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp),
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = NexoIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // 24dp before Cerrar sesión: spacedBy 12dp + extra 12dp padding
            Surface(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .pressScaleClickable(shape = RoundedCornerShape(16.dp)) { showLogoutDialog = true },
                // Outlined, not filled: red text on a dark-red container failed
                // contrast. The red stays in the text, icon and hairline.
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.08f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(
                        imageVector = NexoIcons.SignOut,
                        contentDescription = stringResource(R.string.settings_logout),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(24.dp),
                    )
                    Text(
                        text = stringResource(R.string.settings_logout),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

// ─── Previews ─────────────────────────────────────────────────────────

@Preview(showBackground = true)
@Composable
private fun SettingsAccountScreenDarkPreview() {
    NexoTheme(darkTheme = true) {
        SettingsAccountScreen(
            authSession = null,
            onLogout = {},
            onBack = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun SettingsAccountScreenLightPreview() {
    NexoTheme(darkTheme = false) {
        SettingsAccountScreen(
            authSession = null,
            onLogout = {},
            onBack = {},
        )
    }
}
