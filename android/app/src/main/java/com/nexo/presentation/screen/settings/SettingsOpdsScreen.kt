package com.nexo.presentation.screen.settings

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.data.cbz.CbzArchive
import com.nexo.data.remote.catalog.CustomOpdsDataSource
import com.nexo.data.remote.catalog.CustomOpdsServer
import com.nexo.data.remote.catalog.CustomOpdsStore
import com.nexo.data.remote.catalog.OpdsAcquisitionLink
import com.nexo.data.remote.catalog.OpdsConnectionResult
import com.nexo.data.remote.catalog.OpdsEntry
import com.nexo.data.remote.catalog.OpdsFeed
import com.nexo.data.storage.AccountStorageLayout
import com.nexo.domain.model.BookImportRequest
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.feature.settings.R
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.nexo.R as AppR
import com.nexo.feature.reader.R as ReaderR

private val SAFE_FILENAME_REGEX = Regex("[^a-zA-Z0-9._-]+")

/**
 * Settings screen to manage, test, browse, and download from custom OPDS 1.2 servers
 * (Komga, Kavita, Calibre-Web, etc.).
 */
@Composable
fun SettingsOpdsScreen(
    store: CustomOpdsStore,
    dataSource: CustomOpdsDataSource,
    libraryRepository: LibraryRepository,
    activeUser: ActiveUserProvider,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val servers by store.servers.collectAsStateWithLifecycle()

    LaunchedEffect(store) { store.refresh() }

    var browsingServer by remember { mutableStateOf<CustomOpdsServer?>(null) }

    val activeServer = browsingServer
    if (activeServer != null) {
        OpdsServerBrowser(
            server = activeServer,
            dataSource = dataSource,
            libraryRepository = libraryRepository,
            activeUser = activeUser,
            snackbarHostState = snackbarHostState,
            onBack = { browsingServer = null },
            modifier = modifier,
        )
        return
    }

    var nameInput by remember { mutableStateOf("") }
    var urlInput by remember { mutableStateOf("") }
    var usernameInput by remember { mutableStateOf("") }
    var passwordInput by remember { mutableStateOf("") }
    var urlError by remember { mutableStateOf<String?>(null) }
    var isTestingDraft by remember { mutableStateOf(false) }
    var draftTestResult by remember { mutableStateOf<OpdsConnectionResult?>(null) }
    var testingServerId by remember { mutableStateOf<String?>(null) }
    var serverTestResults by remember { mutableStateOf<Map<String, OpdsConnectionResult>>(emptyMap()) }
    var deleteCandidate by remember { mutableStateOf<CustomOpdsServer?>(null) }

    val invalidUrlMsg = stringResource(R.string.settings_opds_invalid_url)

    Box(modifier = modifier.fillMaxSize()) {
        NexoSettingsSubPage(
            title = stringResource(R.string.settings_opds_title),
            onBack = onBack,
            backContentDescription = stringResource(R.string.settings_opds_back),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                NexoSettingsSection(
                    title = stringResource(R.string.settings_opds_add_section),
                    footer = stringResource(R.string.settings_opds_subtitle),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        NexoTextField(
                            value = nameInput,
                            onValueChange = { nameInput = it },
                            label = stringResource(R.string.settings_opds_name_label),
                            placeholder = stringResource(R.string.settings_opds_name_placeholder),
                            enabled = !isTestingDraft,
                        )
                        NexoTextField(
                            value = urlInput,
                            onValueChange = {
                                urlInput = it
                                urlError = null
                                draftTestResult = null
                            },
                            label = stringResource(R.string.settings_opds_url_label),
                            placeholder = stringResource(R.string.settings_opds_url_placeholder),
                            errorMessage = urlError,
                            enabled = !isTestingDraft,
                        )
                        NexoTextField(
                            value = usernameInput,
                            onValueChange = { usernameInput = it },
                            label = stringResource(R.string.settings_opds_username_label),
                            enabled = !isTestingDraft,
                        )
                        NexoTextField(
                            value = passwordInput,
                            onValueChange = { passwordInput = it },
                            label = stringResource(R.string.settings_opds_password_label),
                            visualTransformation = PasswordVisualTransformation(),
                            enabled = !isTestingDraft,
                        )

                        draftTestResult?.let { result ->
                            OpdsTestResultLabel(result = result)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val normalized =
                                        runCatching { CustomOpdsStore.normalizeOpdsUrl(urlInput) }.getOrNull()
                                    if (normalized == null) {
                                        urlError = invalidUrlMsg
                                        return@OutlinedButton
                                    }
                                    isTestingDraft = true
                                    draftTestResult = null
                                    val probe =
                                        CustomOpdsServer(
                                            id = "probe",
                                            name = nameInput.trim().ifEmpty { "OPDS" },
                                            url = normalized,
                                            username = usernameInput.trim().takeIf { it.isNotEmpty() },
                                            password = passwordInput.takeIf { it.isNotEmpty() },
                                        )
                                    scope.launch {
                                        draftTestResult = dataSource.testConnection(probe)
                                        isTestingDraft = false
                                    }
                                },
                                enabled = !isTestingDraft && urlInput.isNotBlank(),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    text =
                                        stringResource(
                                            if (isTestingDraft) R.string.settings_opds_testing else R.string.settings_opds_test,
                                        ),
                                )
                            }
                            NexoButton(
                                text = stringResource(R.string.settings_opds_save),
                                onClick = {
                                    val normalized =
                                        runCatching { CustomOpdsStore.normalizeOpdsUrl(urlInput) }.getOrNull()
                                    if (normalized == null) {
                                        urlError = invalidUrlMsg
                                        return@NexoButton
                                    }
                                    val cleanName =
                                        nameInput.trim().ifEmpty {
                                            draftTestResult?.feedTitle?.takeIf { it.isNotBlank() } ?: normalized
                                        }
                                    store.add(
                                        name = cleanName,
                                        url = normalized,
                                        username = usernameInput,
                                        password = passwordInput,
                                    )
                                    nameInput = ""
                                    urlInput = ""
                                    usernameInput = ""
                                    passwordInput = ""
                                    draftTestResult = null
                                },
                                enabled = !isTestingDraft && urlInput.isNotBlank(),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                NexoSettingsSection(title = stringResource(R.string.settings_opds_saved_section)) {
                    if (servers.isEmpty()) {
                        NexoSettingsNavRow(
                            label = stringResource(R.string.settings_opds_empty),
                            icon = NexoIcons.LibraryBooks,
                            accent = nexoColors.textSecondary,
                            onClick = null,
                        )
                    } else {
                        servers.forEachIndexed { index, server ->
                            if (index > 0) NexoSettingsDivider()
                            OpdsServerRow(
                                server = server,
                                isTesting = testingServerId == server.id,
                                testResult = serverTestResults[server.id],
                                onBrowse = { browsingServer = server },
                                onTest = {
                                    testingServerId = server.id
                                    scope.launch {
                                        val res = dataSource.testConnection(server)
                                        serverTestResults = serverTestResults + (server.id to res)
                                        testingServerId = null
                                    }
                                },
                                onDelete = { deleteCandidate = server },
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) { data ->
            NexoSnackbar(
                snackbarData = data,
                dismissContentDescription = stringResource(AppR.string.action_dismiss_snackbar),
            )
        }

        deleteCandidate?.let { target ->
            NexoDialog(
                title = stringResource(R.string.settings_opds_delete_confirm_title),
                body = stringResource(R.string.settings_opds_delete_confirm_body, target.name),
                confirmText = stringResource(R.string.settings_opds_delete),
                dismissText = stringResource(R.string.action_cancel),
                onConfirm = {
                    store.remove(target.id)
                    deleteCandidate = null
                },
                onDismiss = { deleteCandidate = null },
                variant = NexoDialogVariant.DESTRUCTIVE,
            )
        }
    }
}

@Composable
private fun OpdsServerRow(
    server: CustomOpdsServer,
    isTesting: Boolean,
    testResult: OpdsConnectionResult?,
    onBrowse: () -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = nexoColors
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = server.name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = server.url,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (server.hasCredentials) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = NexoIcons.Lock,
                    contentDescription = null,
                    tint = colors.accentGreen,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = stringResource(R.string.settings_opds_auth_configured),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.accentGreen,
                )
            }
        }
        testResult?.let { OpdsTestResultLabel(result = it) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(onClick = onBrowse) {
                Text(text = stringResource(R.string.settings_opds_browse))
            }
            TextButton(onClick = onTest, enabled = !isTesting) {
                Text(
                    text =
                        stringResource(
                            if (isTesting) R.string.settings_opds_testing else R.string.settings_opds_test,
                        ),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            TextButton(onClick = onDelete) {
                Text(
                    text = stringResource(R.string.settings_opds_delete),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun OpdsTestResultLabel(result: OpdsConnectionResult) {
    val text =
        if (result.success) {
            val title = result.feedTitle
            if (!title.isNullOrBlank()) {
                stringResource(R.string.settings_opds_test_success, title, result.entryCount)
            } else {
                stringResource(R.string.settings_opds_test_success_unnamed, result.entryCount)
            }
        } else {
            stringResource(R.string.settings_opds_test_failed, result.errorMessage.orEmpty())
        }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (result.success) nexoColors.accentGreen else MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun OpdsServerBrowser(
    server: CustomOpdsServer,
    dataSource: CustomOpdsDataSource,
    libraryRepository: LibraryRepository,
    activeUser: ActiveUserProvider,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val urlStack = remember(server.id) { mutableStateListOf(server.url) }
    var currentFeed by remember(server.id) { mutableStateOf<OpdsFeed?>(null) }
    var isLoading by remember(server.id) { mutableStateOf(true) }
    var loadError by remember(server.id) { mutableStateOf<String?>(null) }
    var searchQuery by remember(server.id) { mutableStateOf("") }
    var downloadingEntryId by remember(server.id) { mutableStateOf<String?>(null) }

    val accountRequiredMsg = stringResource(R.string.settings_opds_account_required)
    val downloadSuccessFmt = stringResource(R.string.settings_opds_download_success)
    val downloadFailedFmt = stringResource(R.string.settings_opds_download_failed)
    val unsupportedRarMsg = stringResource(ReaderR.string.cbz_unsupported_rar_error)

    val currentUrl = urlStack.lastOrNull() ?: server.url
    LaunchedEffect(server.id, currentUrl) {
        isLoading = true
        loadError = null
        runCatching { dataSource.browse(server, currentUrl) }
            .onSuccess { currentFeed = it }
            .onFailure { loadError = it.message ?: "Error" }
        isLoading = false
    }

    val handleBack: () -> Unit = {
        if (urlStack.size > 1) {
            urlStack.removeAt(urlStack.lastIndex)
        } else {
            onBack()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        NexoSettingsSubPage(
            title = currentFeed?.title?.takeIf { it.isNotBlank() } ?: server.name,
            onBack = handleBack,
            backContentDescription = stringResource(R.string.settings_opds_back),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NexoTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = stringResource(R.string.settings_opds_search_placeholder),
                        modifier = Modifier.weight(1f),
                    )
                    NexoButton(
                        text = stringResource(R.string.settings_opds_search_action),
                        onClick = {
                            scope.launch {
                                isLoading = true
                                loadError = null
                                runCatching {
                                    dataSource.search(server, searchQuery, currentFeed?.searchUrl)
                                }.onSuccess { currentFeed = it }
                                    .onFailure { loadError = it.message ?: "Error" }
                                isLoading = false
                            }
                        },
                        enabled = !isLoading,
                    )
                }

                when {
                    isLoading -> {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(text = stringResource(R.string.settings_opds_loading))
                        }
                    }
                    loadError != null -> {
                        Text(
                            text = stringResource(R.string.settings_opds_test_failed, loadError.orEmpty()),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    else -> {
                        val feed = currentFeed
                        val entries = feed?.entries.orEmpty()
                        if (entries.isEmpty()) {
                            Text(
                                text = stringResource(R.string.settings_opds_empty_feed),
                                color = nexoColors.textSecondary,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        } else {
                            NexoSettingsSection {
                                entries.forEachIndexed { index, entry ->
                                    if (index > 0) NexoSettingsDivider()
                                    OpdsEntryRow(
                                        entry = entry,
                                        isDownloading = downloadingEntryId == entry.id,
                                        onNavigate = { href -> urlStack.add(href) },
                                        onDownload = { link ->
                                            val userId = activeUser.currentUserId()
                                            if (userId == null) {
                                                scope.launch { snackbarHostState.showSnackbar(accountRequiredMsg) }
                                                return@OpdsEntryRow
                                            }
                                            downloadingEntryId = entry.id
                                            scope.launch {
                                                val result =
                                                    downloadAndImportOpdsEntry(
                                                        context = context,
                                                        userId = userId,
                                                        server = server,
                                                        entry = entry,
                                                        link = link,
                                                        dataSource = dataSource,
                                                        libraryRepository = libraryRepository,
                                                        unsupportedRarMsg = unsupportedRarMsg,
                                                    )
                                                downloadingEntryId = null
                                                result.fold(
                                                    onSuccess = { title ->
                                                        snackbarHostState.showSnackbar(
                                                            String.format(downloadSuccessFmt, title),
                                                        )
                                                    },
                                                    onFailure = { err ->
                                                        snackbarHostState.showSnackbar(
                                                            String.format(downloadFailedFmt, err.message.orEmpty()),
                                                        )
                                                    },
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        val nextUrl = feed?.nextPageUrl
                        if (!nextUrl.isNullOrBlank()) {
                            OutlinedButton(
                                onClick = { urlStack.add(nextUrl) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(text = stringResource(R.string.settings_opds_next_page))
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) { data ->
            NexoSnackbar(
                snackbarData = data,
                dismissContentDescription = stringResource(AppR.string.action_dismiss_snackbar),
            )
        }
    }
}

@Composable
private fun OpdsEntryRow(
    entry: OpdsEntry,
    isDownloading: Boolean,
    onNavigate: (String) -> Unit,
    onDownload: (OpdsAcquisitionLink) -> Unit,
) {
    val colors = nexoColors
    val downloadLinks = remember(entry) { CustomOpdsDataSource.extractDownloadableLinks(entry) }
    val primaryLink = downloadLinks.firstOrNull()
    val navHref = entry.navigationHref

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .then(
                    if (primaryLink == null && navHref != null) {
                        Modifier.clickable { onNavigate(navHref) }
                    } else {
                        Modifier
                    },
                ).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val authorText = entry.authors.joinToString(", ")
            if (authorText.isNotEmpty()) {
                Text(
                    text = authorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (primaryLink != null) {
            val ext = CustomOpdsDataSource.inferFileExtension(primaryLink)?.uppercase().orEmpty()
            TextButton(
                onClick = { onDownload(primaryLink) },
                enabled = !isDownloading,
            ) {
                Text(
                    text =
                        if (isDownloading) {
                            stringResource(R.string.settings_opds_downloading)
                        } else if (ext.isNotEmpty()) {
                            "${stringResource(R.string.settings_opds_download)} ($ext)"
                        } else {
                            stringResource(R.string.settings_opds_download)
                        },
                )
            }
        } else if (navHref != null) {
            Icon(
                imageVector = NexoIcons.ChevronRight,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private suspend fun downloadAndImportOpdsEntry(
    context: Context,
    userId: String,
    server: CustomOpdsServer,
    entry: OpdsEntry,
    link: OpdsAcquisitionLink,
    dataSource: CustomOpdsDataSource,
    libraryRepository: LibraryRepository,
    unsupportedRarMsg: String,
): Result<String> =
    runCatching {
        val ext = CustomOpdsDataSource.inferFileExtension(link) ?: "cbz"
        val layout = AccountStorageLayout(context.filesDir)
        val directory =
            when (ext) {
                "pdf" -> AccountStorageLayout.PDFS_DIR
                "epub" -> AccountStorageLayout.EPUBS_DIR
                else -> AccountStorageLayout.COMICS_DIR
            }
        val safeBase =
            entry.title
                .replace(SAFE_FILENAME_REGEX, "_")
                .trim('_')
                .ifEmpty { "opds_item" }
        val targetFile = layout.namedFile(directory, userId, "$safeBase.$ext")
        dataSource.downloadToFile(server, link.href, targetFile)

        if (ext in setOf("cbz", "cb7", "cbr")) {
            val isProprietaryRar = withContext(Dispatchers.IO) { CbzArchive.isProprietaryRarFile(targetFile) }
            if (isProprietaryRar) {
                withContext(Dispatchers.IO) { targetFile.delete() }
                throw IllegalArgumentException(unsupportedRarMsg)
            }
        }

        val request =
            BookImportRequest(
                sourcePath = targetFile.absolutePath,
                fallbackTitle = entry.title,
            )
        val imported =
            when (ext) {
                "epub" -> libraryRepository.importBookFromEpub(userId, request) { targetFile.inputStream() }
                "pdf" -> libraryRepository.importBookFromPdf(userId, request, targetFile)
                else -> libraryRepository.importBookFromCbz(userId, request, targetFile)
            }.getOrThrow()
        imported.title
    }
