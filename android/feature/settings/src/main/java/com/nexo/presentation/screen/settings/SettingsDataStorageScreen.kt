package com.nexo.presentation.screen.settings

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.nexo.data.remote.drive.DriveAuthResult
import com.nexo.data.remote.drive.DriveOAuthSession
import com.nexo.data.remote.drive.DriveTokenApi
import com.nexo.data.remote.drive.DriveTokenPair
import com.nexo.data.remote.drive.GoogleDriveAuthHelper
import com.nexo.data.remote.drive.InMemoryDriveTokenStore
import com.nexo.data.remote.drive.driveOAuthRedirectUri
import com.nexo.data.remote.sync.CatalogSyncStatus
import com.nexo.data.remote.sync.DriveColdBackupService
import com.nexo.domain.error.AppError
import com.nexo.domain.error.ErrorCategory
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.repository.ReaderRepository
import com.nexo.feature.settings.BuildConfig
import com.nexo.feature.settings.R
import com.nexo.ui.components.molecules.ExportBookChoice
import com.nexo.ui.components.molecules.ExportHighlightsBottomSheet
import com.nexo.ui.components.molecules.HighlightExportHelper
import com.nexo.ui.components.molecules.NexoSettingsDivider
import com.nexo.ui.components.molecules.NexoSettingsIcon
import com.nexo.ui.components.molecules.NexoSettingsNavRow
import com.nexo.ui.components.molecules.NexoSettingsSection
import com.nexo.ui.components.molecules.NexoSettingsSubPage
import com.nexo.ui.components.molecules.rememberExportColorLabels
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.NexoTheme
import com.nexo.ui.theme.nexoColors
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Data & Storage settings: Google Drive authorization via the PKCE browser flow.
 *
 * The flow is driven by the [GoogleDriveAuthHelper] singleton (see [driveAuthHelper]):
 * the authorize button launches the browser intent; the redirect arrives through
 * `MainActivity.onNewIntent` → helper, and the outcome is observed on
 * [GoogleDriveAuthHelper.authResult]. Per spec, **cancellation is silent** — the
 * spinner stops and NO toast is shown — while failures surface an actionable toast.
 */
@Composable
fun SettingsDataStorageScreen(
    driveAuthHelper: GoogleDriveAuthHelper,
    onNavigateToStatistics: () -> Unit,
    onBack: () -> Unit,
    onNavigateToStorage: () -> Unit = {},
    driveColdBackupService: DriveColdBackupService? = null,
    userId: String? = null,
    readerRepository: ReaderRepository? = null,
    libraryRepository: LibraryRepository? = null,
    exportUserId: String? = userId,
) {
    val context = LocalContext.current
    // Resolved in composition: the export Toast fires from a Button click lambda,
    // where `context.getString` trips `LocalContextGetResourceValueCall`.
    val coldExportSuccess = stringResource(R.string.settings_drive_cold_export_success)
    val coldExportError = stringResource(R.string.settings_drive_cold_export_error)
    val coldReconnect = stringResource(R.string.settings_drive_cold_reconnect)
    val exportHighlightsEmpty = stringResource(R.string.settings_export_highlights_empty)
    var isAuthorizing by remember { mutableStateOf(false) }
    var driveAuthorized by remember { mutableStateOf(driveAuthHelper.isAuthorized()) }
    var isExporting by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }
    var showExportHighlightsSheet by remember { mutableStateOf(false) }
    var selectedExportBookId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val effectiveExportUserId = exportUserId.orEmpty()
    val allHighlights by
        remember(readerRepository, effectiveExportUserId) {
            readerRepository?.observeAllHighlights(effectiveExportUserId) ?: flowOf(emptyList())
        }.collectAsState(initial = emptyList())
    val allBooks by
        remember(libraryRepository, effectiveExportUserId) {
            libraryRepository?.observeLibrary(effectiveExportUserId) ?: flowOf(emptyList())
        }.collectAsState(initial = emptyList())
    val activeHighlights =
        remember(allHighlights) {
            allHighlights.filter { it.deletedAtEpochMillis == null && it.textContent.isNotBlank() }
        }
    val coldBackupAvailable = driveColdBackupService != null && userId != null && driveAuthorized
    val coldBackupBlockedReason =
        when {
            !driveAuthorized -> stringResource(R.string.settings_drive_cold_needs_authorization)
            !coldBackupAvailable -> stringResource(R.string.settings_drive_cold_needs_sign_in)
            else -> null
        }
    val catalogFailure by CatalogSyncStatus.report.collectAsState()

    val oauthErrorText = stringResource(R.string.settings_drive_error_oauth)
    // Resolved during composition with stringResource, not read from
    // LocalContext.current inside the click lambdas, so configuration changes are
    // tracked and the Compose lint rule LocalContextGetResourceValueCall stays clean.
    val importSuccessText = stringResource(R.string.settings_drive_cold_import_success)
    val importErrorText = stringResource(R.string.settings_drive_cold_import_error)
    val importPartialTemplate = stringResource(R.string.settings_drive_cold_import_partial)

    // Redirect-driven outcome (browser → MainActivity.onNewIntent → helper.onRedirect):
    // Success → authorized; Failure → actionable toast; Canceled → silent (no toast).
    LifecycleResumeEffect(driveAuthHelper) {
        driveAuthorized = driveAuthHelper.isAuthorized()
        onPauseOrDispose {}
    }

    LaunchedEffect(driveAuthHelper) {
        driveAuthHelper.authResult.collect { result ->
            if (result != null) {
                isAuthorizing = false
                driveAuthorized = driveAuthHelper.isAuthorized()
                when (result) {
                    is DriveAuthResult.Success -> driveAuthorized = true
                    is DriveAuthResult.Failure ->
                        Toast
                            .makeText(
                                context,
                                oauthErrorText,
                                Toast.LENGTH_SHORT,
                            ).show()
                    DriveAuthResult.Canceled -> Unit // cancellation is not an error — no toast
                }
                driveAuthHelper.consumeResult()
            }
        }
    }

    val signInLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            // The browser task closed without a redirect (user pressed back) — canceled.
            // Spinner off, NO toast. Redirect results arrive through driveAuthHelper.authResult.
            if (result.resultCode != Activity.RESULT_OK) {
                isAuthorizing = false
            }
        }

    NexoSettingsSubPage(
        title = stringResource(R.string.settings_data_storage_title),
        onBack = onBack,
    ) {
        val colors = nexoColors
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            NexoSettingsSection {
                NexoSettingsNavRow(
                    icon = NexoIcons.Storage,
                    label = stringResource(R.string.settings_storage),
                    onClick = onNavigateToStorage,
                )
                NexoSettingsDivider()
                NexoSettingsNavRow(
                    icon = NexoIcons.CloudSync,
                    accent = colors.accentGreen,
                    label = stringResource(R.string.settings_sync),
                    onClick = {},
                )
                NexoSettingsDivider()
                NexoSettingsNavRow(
                    icon = NexoIcons.Statistics,
                    accent = colors.accentOrange,
                    label = stringResource(R.string.settings_statistics_title),
                    onClick = onNavigateToStatistics,
                )
                NexoSettingsDivider()
                NexoSettingsNavRow(
                    icon = NexoIcons.Share,
                    accent = colors.primary,
                    label = stringResource(R.string.settings_export_highlights_title),
                    onClick = {
                        if (activeHighlights.isEmpty()) {
                            Toast.makeText(context, exportHighlightsEmpty, Toast.LENGTH_SHORT).show()
                        } else {
                            selectedExportBookId = null
                            showExportHighlightsSheet = true
                        }
                    },
                )
            }

            // ── Google Drive Section ─────────────────────────────────────
            NexoSettingsSection(title = stringResource(R.string.settings_drive_section)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        NexoSettingsIcon(icon = NexoIcons.CloudSync, accent = if (driveAuthorized) colors.accentGreen else colors.primary)
                        Text(
                            text = stringResource(R.string.settings_drive_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    when {
                        isAuthorizing -> {
                            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                            }
                        }
                        driveAuthorized -> {
                            OutlinedButton(
                                onClick = {
                                    driveAuthHelper.disconnect()
                                    driveAuthorized = false
                                },
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text(text = stringResource(R.string.settings_drive_disconnect), fontWeight = FontWeight.SemiBold)
                            }
                        }
                        else -> {
                            val errorConfigText = stringResource(R.string.settings_drive_error_config)
                            Button(
                                onClick = {
                                    val clientId = BuildConfig.GOOGLE_OAUTH_ANDROID_CLIENT_ID
                                    if (clientId.isBlank()) {
                                        Toast
                                            .makeText(
                                                context,
                                                errorConfigText,
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        return@Button
                                    }

                                    isAuthorizing = true
                                    signInLauncher.launch(driveAuthHelper.beginAuth())
                                },
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                shape = RoundedCornerShape(14.dp),
                                enabled = !isAuthorizing,
                            ) {
                                Text(
                                    text =
                                        if (isAuthorizing) {
                                            stringResource(R.string.settings_drive_authorizing)
                                        } else {
                                            stringResource(R.string.settings_drive_authorize)
                                        },
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }

            // ── Cold Backup Section (PR3) — Settings-only, no hot path ─────────
            NexoSettingsSection(
                title = stringResource(R.string.settings_drive_cold_backup_section),
                footer = stringResource(R.string.settings_drive_cold_backup_description),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Export button — writes JSON+bin via GDrive parents-fix, chunk 100 not needed for export
                    Button(
                        onClick = {
                            if (!coldBackupAvailable || isExporting || isImporting) return@Button
                            scope.launch {
                                isExporting = true
                                try {
                                    val result = driveColdBackupService!!.exportColdBackup(userId!!)
                                    val msg =
                                        when {
                                            result.isSuccess -> coldExportSuccess
                                            result.exceptionOrNull().isDriveAuthFailure() -> coldReconnect
                                            else -> coldExportError
                                        }
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                } catch (e: Exception) {
                                    Toast.makeText(context, e.message ?: coldExportError, Toast.LENGTH_SHORT).show()
                                } finally {
                                    isExporting = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        enabled = coldBackupAvailable && !isExporting && !isImporting,
                    ) {
                        if (isExporting) CircularProgressIndicator(modifier = Modifier.padding(end = 8.dp).size(18.dp), strokeWidth = 2.dp)
                        Icon(imageVector = NexoIcons.Upload, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
                        Text(text = stringResource(if (isExporting) R.string.settings_drive_cold_exporting else R.string.settings_drive_cold_export), fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = {
                            if (!coldBackupAvailable || isExporting || isImporting) return@OutlinedButton
                            scope.launch {
                                isImporting = true
                                try {
                                    val result = driveColdBackupService!!.importColdBackup(userId!!)
                                    val failures = result.getOrNull()?.failures.orEmpty()
                                    val msg =
                                        when {
                                            result.exceptionOrNull().isDriveAuthFailure() -> coldReconnect
                                            result.isFailure -> importErrorText
                                            failures.isNotEmpty() ->
                                                String.format(
                                                    java.util.Locale.getDefault(),
                                                    importPartialTemplate,
                                                    failures.size,
                                                    failures.map { it.error.code }.distinct().joinToString(", "),
                                                )
                                            else -> importSuccessText
                                        }
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                } catch (e: Exception) {
                                    Toast.makeText(context, e.message ?: importErrorText, Toast.LENGTH_SHORT).show()
                                } finally {
                                    isImporting = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        enabled = coldBackupAvailable && !isExporting && !isImporting,
                    ) {
                        if (isImporting) CircularProgressIndicator(modifier = Modifier.padding(end = 8.dp).size(18.dp), strokeWidth = 2.dp)
                        Icon(imageVector = NexoIcons.CloudDownload, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
                        Text(text = stringResource(if (isImporting) R.string.settings_drive_cold_importing else R.string.settings_drive_cold_import), fontWeight = FontWeight.SemiBold)
                    }
                    coldBackupBlockedReason?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // Background catalog sync status: aggregated per-book failures, silent
            // when nothing failed, cleared when a later sync succeeds. Never a toast.
            catalogFailure?.let { failure ->
                Text(
                    text =
                        stringResource(
                            R.string.settings_catalog_sync_partial,
                            failure.failedCount,
                            failure.codes.joinToString(", "),
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showExportHighlightsSheet && activeHighlights.isNotEmpty()) {
        val exportColorLabels = rememberExportColorLabels()
        val exportPageTemplate = stringResource(com.nexo.ui.R.string.export_highlights_page_label)
        val fallbackTitle = stringResource(com.nexo.ui.R.string.export_highlights_default_title)
        val booksById = remember(allBooks) { allBooks.associateBy { it.id } }
        val bookChoices =
            remember(activeHighlights, booksById, fallbackTitle) {
                activeHighlights
                    .groupBy { it.bookId }
                    .map { (bookId, list) ->
                        ExportBookChoice(
                            id = bookId,
                            title = booksById[bookId]?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle,
                            highlightCount = list.size,
                        )
                    }.sortedBy { it.title.lowercase() }
            }
        val filteredForExport =
            remember(activeHighlights, selectedExportBookId) {
                val filterId = selectedExportBookId
                if (filterId == null) activeHighlights else activeHighlights.filter { it.bookId == filterId }
            }
        val exportableBooks =
            remember(filteredForExport, booksById, exportColorLabels, exportPageTemplate, fallbackTitle) {
                HighlightExportHelper.toExportableBooks(
                    highlights = filteredForExport,
                    booksById = booksById,
                    colorLabelProvider = { exportColorLabels[it].orEmpty() },
                    pageLabelProvider = { page ->
                        String.format(java.util.Locale.getDefault(), exportPageTemplate, page)
                    },
                    defaultBookTitle = fallbackTitle,
                )
            }
        ExportHighlightsBottomSheet(
            books = exportableBooks,
            bookChoices = if (bookChoices.size > 1) bookChoices else emptyList(),
            selectedBookId = selectedExportBookId,
            onSelectedBookIdChange = { selectedExportBookId = it },
            onDismiss = { showExportHighlightsSheet = false },
        )
    }
}

// ─── Previews ─────────────────────────────────────────────────────────

@Composable
private fun previewDriveAuthHelper(): GoogleDriveAuthHelper =
    GoogleDriveAuthHelper(
        context = LocalContext.current,
        session =
            DriveOAuthSession(
                clientId = BuildConfig.GOOGLE_OAUTH_ANDROID_CLIENT_ID,
                redirectUri = driveOAuthRedirectUri(BuildConfig.GOOGLE_OAUTH_ANDROID_CLIENT_ID),
                tokenStore = InMemoryDriveTokenStore(),
                tokenApi =
                    object : DriveTokenApi {
                        override suspend fun exchange(
                            clientId: String,
                            authCode: String,
                            redirectUri: String?,
                            codeVerifier: String?,
                        ): Result<DriveTokenPair> = Result.failure(IllegalStateException("Preview stub"))

                        override suspend fun refresh(
                            clientId: String,
                            refreshToken: String,
                        ): Result<DriveTokenPair> = Result.failure(IllegalStateException("Preview stub"))
                    },
            ),
    )

@Preview(showBackground = true)
@Composable
private fun SettingsDataStorageScreenDarkPreview() {
    NexoTheme(darkTheme = true) {
        SettingsDataStorageScreen(
            driveAuthHelper = previewDriveAuthHelper(),
            onNavigateToStatistics = {},
            onBack = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun SettingsDataStorageScreenLightPreview() {
    NexoTheme(darkTheme = false) {
        SettingsDataStorageScreen(
            driveAuthHelper = previewDriveAuthHelper(),
            onNavigateToStatistics = {},
            onBack = {},
        )
    }
}

private fun Throwable?.isDriveAuthFailure(): Boolean = this is AppError && category == ErrorCategory.AUTH
