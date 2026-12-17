package com.nexo.presentation.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.data.remote.addons.AddonHealth
import com.nexo.data.remote.addons.AddonRegistryLike
import com.nexo.data.remote.addons.InstalledAddonRow
import com.nexo.feature.settings.R
import com.nexo.presentation.feature.discover.AddonCapabilityBadges
import com.nexo.presentation.feature.discover.AddonTrustNote
import com.nexo.presentation.feature.discover.DiscoverStringRes
import com.nexo.presentation.navigation.rememberAddonSettingsViewModel
import com.nexo.presentation.viewmodel.AddonSettingsUiState
import com.nexo.presentation.viewmodel.AddonSettingsViewModel
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoDialog
import com.nexo.ui.components.atoms.NexoDialogVariant
import com.nexo.ui.components.atoms.NexoSnackbar
import com.nexo.ui.components.atoms.NexoTextField
import com.nexo.ui.components.molecules.NexoSettingsDivider
import com.nexo.ui.components.molecules.NexoSettingsNavRow
import com.nexo.ui.components.molecules.NexoSettingsSection
import com.nexo.ui.components.molecules.NexoSettingsSubPage
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors
import java.text.DateFormat
import java.util.Date
import com.nexo.R as AppR

/**
 * Stateful host for [AddonManagementScreen].
 *
 * Owns the registry-backed [AddonSettingsViewModel] and the snackbar channel:
 * install errors surface through the ViewModel's `onError` callback and are
 * shown via [NexoSnackbar]. The registry is `refresh()`-ed exactly once per
 * composition entry.
 *
 * ViewModel resolution is single-sourced in
 * [com.nexo.presentation.navigation.rememberAddonSettingsViewModel], which
 * wraps the registry-backed factory; this route never calls `viewModel()`.
 */
@Composable
fun AddonManagementRoute(
    registry: AddonRegistryLike,
    onBack: () -> Unit,
    hasConsent: (String) -> Boolean = { false },
    onConsentChange: (String, Boolean) -> Unit = { _, _ -> },
    hasLibraryMetaConsent: (String) -> Boolean = { false },
    onLibraryMetaConsentChange: (String, Boolean) -> Unit = { _, _ -> },
    onNavigateToLegal: () -> Unit = {},
    onOpenCapabilities: (String) -> Unit = {},
    allowLocalNetwork: () -> Boolean = { false },
    onAllowLocalNetworkChange: (Boolean) -> Unit = {},
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val uriHandler = LocalUriHandler.current

    val viewModel: AddonSettingsViewModel =
        rememberAddonSettingsViewModel(
            registry = registry,
            onError = { errorMessage = it },
            hasConsent = hasConsent,
            onConsentChange = onConsentChange,
            hasLibraryMetaConsent = hasLibraryMetaConsent,
            onLibraryMetaConsentChange = onLibraryMetaConsentChange,
            allowLocalNetwork = allowLocalNetwork,
            onAllowLocalNetworkChange = onAllowLocalNetworkChange,
            openUrl = { url -> runCatching { uriHandler.openUri(url) } },
        )

    LaunchedEffect(viewModel) { viewModel.refresh() }
    LaunchedEffect(errorMessage) {
        errorMessage?.let { message ->
            snackbarHostState.showSnackbar(message)
            errorMessage = null
        }
    }

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    AddonManagementScreen(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onUrlChange = viewModel::onUrlChange,
        onInstall = viewModel::install,
        onToggle = viewModel::toggle,
        onUninstall = viewModel::uninstall,
        onMoveUp = viewModel::moveUp,
        onMoveDown = viewModel::moveDown,
        onConsentChange = viewModel::setConsent,
        onLibraryMetaConsentChange = viewModel::setLibraryMetaConsent,
        onAllowLocalNetworkChange = viewModel::setAllowLocalNetwork,
        onNavigateToLegal = onNavigateToLegal,
        onOpenCapabilities = onOpenCapabilities,
        onBack = onBack,
        onConfigureAddon = viewModel::configure,
        onOpenConfigurationRequired = viewModel::openConfigurationRequired,
        onDismissConfigurationRequired = viewModel::dismissConfigurationRequired,
        onRefresh = viewModel::refreshManifests,
    )
}

/** Factory wiring [AddonSettingsViewModel] to the app-scoped addon registry. */
class AddonSettingsViewModelFactory(
    private val registry: AddonRegistryLike,
    private val onError: (String) -> Unit,
    private val hasConsent: (String) -> Boolean = { false },
    private val onConsentChange: (String, Boolean) -> Unit = { _, _ -> },
    private val hasLibraryMetaConsent: (String) -> Boolean = { false },
    private val onLibraryMetaConsentChange: (String, Boolean) -> Unit = { _, _ -> },
    private val allowLocalNetwork: () -> Boolean = { false },
    private val onAllowLocalNetworkChange: (Boolean) -> Unit = {},
    private val openUrl: (String) -> Unit = {},
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(AddonSettingsViewModel::class.java)) {
            return AddonSettingsViewModel(
                registry,
                onError,
                hasConsent,
                onConsentChange,
                hasLibraryMetaConsent,
                onLibraryMetaConsentChange,
                allowLocalNetwork,
                onAllowLocalNetworkChange,
                openUrl,
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}

/**
 * Stateless addon management surface: URL install field, installed-addon rows
 * with enable/disable switches, and a destructive uninstall confirm per row.
 * All controls are disabled while [AddonSettingsUiState.isBusy] is true.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddonManagementScreen(
    uiState: AddonSettingsUiState,
    onUrlChange: (String) -> Unit,
    onInstall: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onUninstall: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onMoveUp: (String) -> Unit = {},
    onMoveDown: (String) -> Unit = {},
    onConsentChange: (String, Boolean) -> Unit = { _, _ -> },
    onLibraryMetaConsentChange: (String, Boolean) -> Unit = { _, _ -> },
    onNavigateToLegal: () -> Unit = {},
    onOpenCapabilities: (String) -> Unit = {},
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onAllowLocalNetworkChange: (Boolean) -> Unit = {},
    onConfigureAddon: (String) -> Unit = {},
    onOpenConfigurationRequired: () -> Unit = {},
    onDismissConfigurationRequired: () -> Unit = {},
    onRefresh: () -> Unit = {},
) {
    Box(modifier = modifier.fillMaxSize()) {
        NexoSettingsSubPage(
            title = stringResource(R.string.settings_addons_title),
            onBack = onBack,
            backContentDescription = stringResource(R.string.settings_addons_back),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                // Install from URL: the field and its action in one card.
                NexoSettingsSection(footer = stringResource(R.string.settings_addons_description)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        NexoTextField(
                            value = uiState.url,
                            onValueChange = onUrlChange,
                            label = stringResource(R.string.settings_addons_url_label),
                            placeholder = stringResource(R.string.settings_addons_url_placeholder),
                            enabled = !uiState.isBusy,
                        )
                        NexoButton(
                            text =
                                stringResource(
                                    if (uiState.isBusy) {
                                        R.string.settings_addons_installing
                                    } else {
                                        R.string.settings_addons_install
                                    },
                                ),
                            onClick = onInstall,
                            enabled = !uiState.isBusy && uiState.url.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                LocalNetworkPolicyCard(
                    allowLocalNetwork = uiState.allowLocalNetwork,
                    enabled = !uiState.isBusy,
                    onAllowLocalNetworkChange = onAllowLocalNetworkChange,
                )

                BuiltInSourcesSection()

                if (uiState.installed.isEmpty()) {
                    NexoSettingsSection {
                        NexoSettingsNavRow(
                            label = stringResource(R.string.settings_addons_empty),
                            icon = NexoIcons.GridView,
                            accent = nexoColors.textSecondary,
                            onClick = null,
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(
                            onClick = onRefresh,
                            enabled = !uiState.isBusy && !uiState.isRefreshing,
                        ) {
                            Text(
                                text =
                                    stringResource(
                                        if (uiState.isRefreshing) {
                                            R.string.settings_addons_refreshing
                                        } else {
                                            R.string.settings_addons_refresh
                                        },
                                    ),
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        uiState.installed.forEachIndexed { index, row ->
                            AddonRow(
                                row = row,
                                isBusy = uiState.isBusy,
                                canMoveUp = index > 0,
                                canMoveDown = index < uiState.installed.lastIndex,
                                hasConsent = row.id in uiState.consentedIds,
                                hasLibraryMetaConsent = row.id in uiState.libraryMetaIds,
                                configureUrl = uiState.configureUrls[row.id],
                                onToggle = onToggle,
                                onUninstall = onUninstall,
                                onMoveUp = onMoveUp,
                                onMoveDown = onMoveDown,
                                onConsentChange = onConsentChange,
                                onLibraryMetaConsentChange = onLibraryMetaConsentChange,
                                onOpenCapabilities = onOpenCapabilities,
                                onConfigure = onConfigureAddon,
                            )
                        }
                    }
                }

                AddonTrustNote(
                    onViewPolicy = onNavigateToLegal,
                    strings =
                        DiscoverStringRes(
                            capabilitiesTitle = AppR.string.addon_capabilities_title,
                            consentTrustNote = AppR.string.addon_consent_trust_note,
                            viewPolicyLabel = AppR.string.legal_disclaimer_view_policy,
                        ),
                )
                Spacer(Modifier.height(24.dp))
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) { data ->
            NexoSnackbar(
                snackbarData = data,
                dismissContentDescription = stringResource(com.nexo.R.string.action_dismiss_snackbar),
            )
        }
        if (uiState.configurationRequiredUrl != null) {
            NexoDialog(
                title = stringResource(R.string.addon_configure_required_title),
                body = stringResource(R.string.addon_configure_required_body),
                confirmText = stringResource(R.string.addon_configure_action),
                dismissText = stringResource(R.string.action_cancel),
                onConfirm = onOpenConfigurationRequired,
                onDismiss = onDismissConfigurationRequired,
                variant = NexoDialogVariant.INFO,
            )
        }
    }
}

/** Opt-in card allowing addon transports to reach LAN/loopback endpoints. */
@Composable
private fun LocalNetworkPolicyCard(
    allowLocalNetwork: Boolean,
    enabled: Boolean,
    onAllowLocalNetworkChange: (Boolean) -> Unit,
) {
    val toggleDescription = stringResource(R.string.settings_addons_local_network_label)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp).fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = toggleDescription,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.settings_addons_local_network_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = allowLocalNetwork,
                    onCheckedChange = onAllowLocalNetworkChange,
                    enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = toggleDescription },
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.settings_addons_local_network_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/**
 * U4: read-only built-in sources section, rendered above managed addons.
 *
 * Zero state writes; rows carry no clickable, toggle, Switch, or onClick.
 */
@Composable
fun BuiltInSourcesSection(
    modifier: Modifier = Modifier,
    sources: List<BuiltInSource> = builtInSources,
) {
    NexoSettingsSection(
        modifier = modifier,
        title = stringResource(R.string.settings_addons_builtin_title),
    ) {
        sources.forEachIndexed { index, source ->
            if (index > 0) NexoSettingsDivider()
            NexoSettingsNavRow(
                label = source.name,
                supporting = stringResource(source.roleResId),
                icon = NexoIcons.LibraryBooks,
                accent = nexoColors.accentGreen,
                onClick = null,
            )
        }
    }
}

private fun formatHealthTime(epochMillis: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(epochMillis))

@Composable
private fun AddonRow(
    row: InstalledAddonRow,
    isBusy: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    hasConsent: Boolean,
    hasLibraryMetaConsent: Boolean,
    configureUrl: String?,
    onToggle: (String, Boolean) -> Unit,
    onUninstall: (String) -> Unit,
    onMoveUp: (String) -> Unit,
    onMoveDown: (String) -> Unit,
    onConsentChange: (String, Boolean) -> Unit,
    onLibraryMetaConsentChange: (String, Boolean) -> Unit,
    onOpenCapabilities: (String) -> Unit,
    onConfigure: (String) -> Unit,
) {
    var showUninstallDialog by remember { mutableStateOf(false) }
    val toggleDescription =
        stringResource(
            if (row.enabled) R.string.settings_addons_disable else R.string.settings_addons_enable,
        )
    val stateCaption =
        stringResource(
            if (row.enabled) R.string.settings_addons_state_enabled else R.string.settings_addons_state_disabled,
        )
    val consentCaption =
        stringResource(
            if (hasConsent) {
                R.string.addon_consent_state_granted
            } else {
                R.string.addon_consent_state_missing
            },
        )
    val libraryMetaCaption =
        stringResource(
            if (hasLibraryMetaConsent) {
                R.string.addon_library_meta_state_granted
            } else {
                R.string.addon_library_meta_state_missing
            },
        )
    val healthLabel =
        stringResource(
            when (row.health) {
                AddonHealth.OK -> R.string.settings_addons_health_active
                AddonHealth.ERROR -> R.string.settings_addons_health_error
                AddonHealth.UNKNOWN -> R.string.settings_addons_health_unknown
            },
        )
    val lastErrorCode = row.lastErrorCode
    val lastErrorText =
        if (row.health == AddonHealth.ERROR && lastErrorCode != null) {
            stringResource(
                R.string.settings_addons_health_last_error,
                lastErrorCode,
                formatHealthTime(row.lastErrorAt),
            )
        } else {
            null
        }

    NexoSettingsSection {
        Column(modifier = Modifier.padding(16.dp).fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = row.manifest.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "v${row.manifest.version} \u00B7 $stateCaption",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = healthLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color =
                            when (row.health) {
                                AddonHealth.OK -> nexoColors.accentGreen
                                AddonHealth.ERROR -> MaterialTheme.colorScheme.error
                                AddonHealth.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                    if (lastErrorText != null) {
                        Text(
                            text = lastErrorText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Spacer(Modifier.width(12.dp))

                Switch(
                    checked = row.enabled,
                    onCheckedChange = { checked -> onToggle(row.id, checked) },
                    enabled = !isBusy,
                    modifier = Modifier.semantics { contentDescription = toggleDescription },
                )

                Spacer(Modifier.width(8.dp))

                TextButton(
                    onClick = { showUninstallDialog = true },
                    enabled = !isBusy,
                ) {
                    Text(
                        text = stringResource(R.string.settings_addons_uninstall),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val moveUpLabel = stringResource(R.string.settings_addons_move_up)
                val moveDownLabel = stringResource(R.string.settings_addons_move_down)
                IconButton(
                    onClick = { onMoveUp(row.id) },
                    enabled = !isBusy && canMoveUp,
                    modifier = Modifier.semantics { contentDescription = moveUpLabel },
                ) {
                    Icon(
                        imageVector = NexoIcons.ChevronUp,
                        contentDescription = moveUpLabel,
                    )
                }
                IconButton(
                    onClick = { onMoveDown(row.id) },
                    enabled = !isBusy && canMoveDown,
                    modifier = Modifier.semantics { contentDescription = moveDownLabel },
                ) {
                    Icon(
                        imageVector = NexoIcons.ChevronDown,
                        contentDescription = moveDownLabel,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            if (configureUrl != null) {
                TextButton(
                    onClick = { onConfigure(row.id) },
                    enabled = !isBusy,
                ) {
                    Text(text = stringResource(R.string.settings_addons_configure))
                }
                Spacer(Modifier.height(8.dp))
            }

            AddonCapabilityBadges(
                capabilities = row.manifest.resources.map { it.name },
                strings =
                    DiscoverStringRes(
                        capabilitiesTitle = AppR.string.addon_capabilities_title,
                        consentTrustNote = AppR.string.addon_consent_trust_note,
                        viewPolicyLabel = AppR.string.legal_disclaimer_view_policy,
                    ),
            )

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Switch(
                    checked = hasConsent,
                    onCheckedChange = { granted -> onConsentChange(row.id, granted) },
                    enabled = !isBusy,
                    modifier = Modifier.semantics { contentDescription = consentCaption },
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = consentCaption,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { onOpenCapabilities(row.id) },
                    enabled = !isBusy,
                ) {
                    Text(text = stringResource(R.string.addon_capabilities_title))
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Switch(
                    checked = hasLibraryMetaConsent,
                    onCheckedChange = { granted -> onLibraryMetaConsentChange(row.id, granted) },
                    enabled = !isBusy,
                    modifier = Modifier.semantics { contentDescription = libraryMetaCaption },
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = libraryMetaCaption,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (showUninstallDialog) {
        NexoDialog(
            title = stringResource(R.string.settings_addons_uninstall_confirm),
            body = stringResource(R.string.settings_addons_uninstall_confirm_body),
            confirmText = stringResource(R.string.settings_addons_uninstall_confirm_action),
            dismissText = stringResource(R.string.settings_addons_uninstall_confirm_cancel),
            onConfirm = {
                onUninstall(row.id)
                showUninstallDialog = false
            },
            onDismiss = { showUninstallDialog = false },
            variant = NexoDialogVariant.DESTRUCTIVE,
        )
    }
}
