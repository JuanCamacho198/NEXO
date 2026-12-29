package com.nexo.presentation.navigation

import android.net.Uri
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.nexo.R
import com.nexo.data.cbz.CbzArchive
import com.nexo.data.epub.SimpleBookFormat
import com.nexo.data.epub.SimpleFormatEpubPackager
import com.nexo.data.storage.AccountStorageLayout
import com.nexo.domain.model.BookFormat
import com.nexo.domain.model.DrmProtectedBookException
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.presentation.util.getContentDisplayName
import com.nexo.presentation.viewmodel.LibraryViewModel
import com.nexo.presentation.viewmodel.library.BatchImportExecutor
import com.nexo.presentation.viewmodel.library.BatchImportOutcome
import com.nexo.presentation.viewmodel.library.classifyImportError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Hoists the OpenMultipleDocuments import launcher out of the Home composable.
 *
 * Files land in the active account's own subtree (`pdfs/{userId}/`,
 * `epubs/{userId}/`) via [AccountStorageLayout], so two accounts importing the
 * same filename never overwrite each other. Simple text formats (`.txt`, `.md`,
 * `.markdown`, `.html`, `.htm`) are packaged into canonical EPUB 3 archives on
 * [Dispatchers.IO] and imported through `libraryViewModel.importBookFromEpub`.
 * Audio selections (`.mp3` / `.m4b`) are copied into a temporary cache folder
 * and handed to `libraryViewModel.importLocalAudiobook`, which writes them as a
 * single audiobook. When no account is active (signed out, or the anonymous
 * local session of decision D5) the import is refused before any byte is
 * written to disk, and so is a file whose name and mime type name no supported
 * [ImportSourceFormat] (see [planImport]).
 */
@Composable
fun rememberImportLauncher(
    libraryViewModel: LibraryViewModel,
    activeUser: ActiveUserProvider,
): ManagedActivityResultLauncher<Array<String>, List<Uri>> {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val layout = AccountStorageLayout(context.filesDir)
    val refusedMessage = stringResource(R.string.import_requires_account)
    val failedMessageTemplate = stringResource(R.string.import_failed)
    val drmProtectedMessage = stringResource(R.string.import_drm_protected)
    val unsupportedMessage = stringResource(R.string.import_unsupported_format, supportedImportFormatsLabel())
    val unsupportedRarMessage = stringResource(com.nexo.feature.reader.R.string.cbz_unsupported_rar_error)

    return rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
        onResult = { uris: List<Uri> ->
            if (uris.isEmpty()) return@rememberLauncherForActivityResult
            val userId = activeUser.currentUserId()

            scope.launch {
                runCatching {
                    val picked =
                        uris.map { uri ->
                            val fileName =
                                getContentDisplayName(context, uri)
                                    ?: uri.lastPathSegment
                                    ?: "imported_book"
                            val mimeType = context.contentResolver.getType(uri)
                            PickedImport(
                                uri = uri,
                                fileName = fileName,
                                mimeType = mimeType,
                                format = importFormatOf(fileName, mimeType),
                            )
                        }
                    val audioPicked = picked.filter { it.format == ImportSourceFormat.MP3 || it.format == ImportSourceFormat.M4B }
                    if (audioPicked.isNotEmpty()) {
                        if (userId == null) {
                            showToast(context, refusedMessage)
                        } else if (audioPicked.size != picked.size) {
                            showToast(context, unsupportedMessage)
                        } else {
                            importAudioPicked(libraryViewModel, context, audioPicked)
                        }
                        return@runCatching
                    }

                    if (picked.size > 1) {
                        if (userId == null) {
                            showToast(context, refusedMessage)
                        } else {
                            val tasks =
                                picked.map { item ->
                                    buildBatchImportTask(
                                        context = context,
                                        layout = layout,
                                        userId = userId,
                                        item = item,
                                    )
                                }
                            libraryViewModel.importBatch(tasks)
                        }
                        return@runCatching
                    }

                    val item = picked.first()
                    when (val plan = planImport(layout, userId, item.fileName, item.mimeType)) {
                        ImportPlan.SignedOut -> showToast(context, refusedMessage)
                        ImportPlan.Unsupported, is ImportPlan.LocalAudiobook -> showToast(context, unsupportedMessage)
                        is ImportPlan.Copy -> {
                            val bookFile = plan.target
                            bookFile.parentFile?.mkdirs()
                            withContext(Dispatchers.IO) {
                                copyInto(context, item.uri, bookFile)
                            }
                            when (plan.format) {
                                BookFormat.PDF ->
                                    libraryViewModel.importPdfBook(
                                        sourcePath = bookFile.absolutePath,
                                        fallbackTitle = plan.fallbackTitle,
                                        pdfFile = bookFile,
                                    )
                                BookFormat.EPUB ->
                                    libraryViewModel.importBookFromEpub(
                                        sourcePath = bookFile.absolutePath,
                                        fallbackTitle = plan.fallbackTitle,
                                        inputStreamProvider = { bookFile.inputStream() },
                                    )
                                BookFormat.CBZ -> {
                                    val isProprietaryRar = withContext(Dispatchers.IO) { CbzArchive.isProprietaryRarFile(bookFile) }
                                    if (isProprietaryRar) {
                                        withContext(Dispatchers.IO) { bookFile.delete() }
                                        showToast(context, unsupportedRarMessage)
                                    } else {
                                        libraryViewModel.importCbzBook(
                                            sourcePath = bookFile.absolutePath,
                                            fallbackTitle = plan.fallbackTitle,
                                            cbzFile = bookFile,
                                        )
                                    }
                                }
                                BookFormat.AUDIOBOOK -> showToast(context, unsupportedMessage)
                            }
                        }
                        is ImportPlan.PackageToEpub -> {
                            val bookFile = plan.target
                            bookFile.parentFile?.mkdirs()
                            try {
                                withContext(Dispatchers.IO) {
                                    packageIntoEpub(
                                        context = context,
                                        uri = item.uri,
                                        sourceFormat = plan.sourceFormat,
                                        fallbackTitle = plan.fallbackTitle,
                                        target = bookFile,
                                    )
                                }
                            } catch (err: Throwable) {
                                bookFile.delete()
                                throw err
                            }
                            libraryViewModel.importBookFromEpub(
                                sourcePath = bookFile.absolutePath,
                                fallbackTitle = plan.fallbackTitle,
                                inputStreamProvider = { bookFile.inputStream() },
                            )
                        }
                    }
                }.onFailure { error ->
                    if (error is DrmProtectedBookException || error.cause is DrmProtectedBookException) {
                        showToast(context, drmProtectedMessage)
                    } else {
                        android.widget.Toast
                            .makeText(
                                context,
                                String.format(
                                    java.util.Locale.getDefault(),
                                    failedMessageTemplate,
                                    error.message.orEmpty(),
                                ),
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                    }
                }
            }
        },
    )
}

private data class PickedImport(
    val uri: Uri,
    val fileName: String,
    val mimeType: String?,
    val format: ImportSourceFormat?,
)

private fun buildBatchImportTask(
    context: android.content.Context,
    layout: AccountStorageLayout,
    userId: String,
    item: PickedImport,
): suspend (BatchImportExecutor) -> BatchImportOutcome =
    { executor ->
        when (val plan = planImport(layout, userId, item.fileName, item.mimeType)) {
            ImportPlan.SignedOut,
            ImportPlan.Unsupported,
            is ImportPlan.LocalAudiobook,
            -> BatchImportOutcome.FAILED
            is ImportPlan.Copy -> runCopyBatchItem(context, item, plan, executor)
            is ImportPlan.PackageToEpub -> runPackagedBatchItem(context, item, plan, executor)
        }
    }

private suspend fun runCopyBatchItem(
    context: android.content.Context,
    item: PickedImport,
    plan: ImportPlan.Copy,
    executor: BatchImportExecutor,
): BatchImportOutcome {
    val bookFile = plan.target
    val existedBefore = bookFile.exists()
    bookFile.parentFile?.mkdirs()
    try {
        withContext(Dispatchers.IO) {
            copyInto(context, item.uri, bookFile)
        }
        val result =
            when (plan.format) {
                BookFormat.PDF ->
                    executor.importPdf(
                        sourcePath = bookFile.absolutePath,
                        fallbackTitle = plan.fallbackTitle,
                        pdfFile = bookFile,
                    )
                BookFormat.EPUB ->
                    executor.importEpub(
                        sourcePath = bookFile.absolutePath,
                        fallbackTitle = plan.fallbackTitle,
                        inputStreamProvider = { bookFile.inputStream() },
                    )
                BookFormat.CBZ -> {
                    val isProprietaryRar = withContext(Dispatchers.IO) { CbzArchive.isProprietaryRarFile(bookFile) }
                    if (isProprietaryRar) {
                        if (!existedBefore) withContext(Dispatchers.IO) { bookFile.delete() }
                        return BatchImportOutcome.FAILED
                    }
                    executor.importCbz(
                        sourcePath = bookFile.absolutePath,
                        fallbackTitle = plan.fallbackTitle,
                        cbzFile = bookFile,
                    )
                }
                BookFormat.AUDIOBOOK -> return BatchImportOutcome.FAILED
            }
        return result.fold(
            onSuccess = { BatchImportOutcome.IMPORTED },
            onFailure = { error ->
                if (!existedBefore) bookFile.delete()
                classifyImportError(error)
            },
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        if (!existedBefore) bookFile.delete()
        return classifyImportError(error)
    }
}

private suspend fun runPackagedBatchItem(
    context: android.content.Context,
    item: PickedImport,
    plan: ImportPlan.PackageToEpub,
    executor: BatchImportExecutor,
): BatchImportOutcome {
    val bookFile = plan.target
    val existedBefore = bookFile.exists()
    bookFile.parentFile?.mkdirs()
    try {
        withContext(Dispatchers.IO) {
            packageIntoEpub(
                context = context,
                uri = item.uri,
                sourceFormat = plan.sourceFormat,
                fallbackTitle = plan.fallbackTitle,
                target = bookFile,
            )
        }
        val result =
            executor.importEpub(
                sourcePath = bookFile.absolutePath,
                fallbackTitle = plan.fallbackTitle,
                inputStreamProvider = { bookFile.inputStream() },
            )
        return result.fold(
            onSuccess = { BatchImportOutcome.IMPORTED },
            onFailure = { error ->
                if (!existedBefore) bookFile.delete()
                classifyImportError(error)
            },
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        if (!existedBefore) bookFile.delete()
        return classifyImportError(error)
    }
}

private suspend fun importAudioPicked(
    libraryViewModel: LibraryViewModel,
    context: android.content.Context,
    picked: List<PickedImport>,
) {
    val tempDir = File(context.cacheDir, "audiobook-import/${UUID.randomUUID()}").apply { mkdirs() }
    try {
        val tempFiles =
            picked.mapIndexed { index, item ->
                val safeName =
                    item.fileName
                        .substringAfterLast('/')
                        .substringAfterLast('\\')
                        .ifBlank { "track_${index + 1}.mp3" }
                var target = File(tempDir, safeName)
                if (target.exists()) {
                    target = File(tempDir, "${index + 1}_$safeName")
                }
                withContext(Dispatchers.IO) {
                    copyInto(context, item.uri, target)
                }
                target
            }
        val fallbackTitle =
            tempFiles
                .firstOrNull()
                ?.name
                ?.substringBeforeLast('.')
                ?.trim()
                ?.ifEmpty { null }
        libraryViewModel.importLocalAudiobook(tempFiles, fallbackTitle) {
            tempDir.deleteRecursively()
        }
    } catch (err: Throwable) {
        tempDir.deleteRecursively()
        throw err
    }
}

/** What a picked file becomes: refused, rejected, copied, or packaged into an EPUB. */
internal sealed interface ImportPlan {
    data object SignedOut : ImportPlan

    data object Unsupported : ImportPlan

    data class Copy(
        val format: BookFormat,
        val target: File,
        val fallbackTitle: String,
    ) : ImportPlan

    data class PackageToEpub(
        val sourceFormat: SimpleBookFormat,
        val target: File,
        val fallbackTitle: String,
    ) : ImportPlan

    data class LocalAudiobook(
        val fallbackTitle: String,
    ) : ImportPlan
}

internal fun planImport(
    layout: AccountStorageLayout,
    userId: String?,
    fileName: String,
    mimeType: String?,
): ImportPlan {
    if (userId == null) return ImportPlan.SignedOut
    val sourceFormat = importFormatOf(fileName, mimeType) ?: return ImportPlan.Unsupported
    val fallbackTitle = stripKnownExtension(fileName, sourceFormat)

    val nativeFormat = sourceFormat.toNativeBookFormat()
    if (nativeFormat != null) {
        val directory =
            when (nativeFormat) {
                BookFormat.PDF -> AccountStorageLayout.PDFS_DIR
                BookFormat.EPUB -> AccountStorageLayout.EPUBS_DIR
                BookFormat.CBZ -> AccountStorageLayout.COMICS_DIR
                BookFormat.AUDIOBOOK -> return ImportPlan.LocalAudiobook(fallbackTitle)
            }
        return ImportPlan.Copy(
            format = nativeFormat,
            target = layout.namedFile(directory, userId, fileName),
            fallbackTitle = fallbackTitle,
        )
    }

    val simpleFormat = sourceFormat.toSimpleBookFormat(fileName) ?: return ImportPlan.Unsupported
    return ImportPlan.PackageToEpub(
        sourceFormat = simpleFormat,
        target = layout.namedFile(AccountStorageLayout.EPUBS_DIR, userId, "$fallbackTitle.epub"),
        fallbackTitle = fallbackTitle,
    )
}

/**
 * Fallback MIME types passed to Android's SAF document picker so `.fb2`,
 * `.fb2.zip`, `.mobi`, `.azw3`, and `.prc` files remain selectable when a
 * storage provider classifies them generically; [importFormatOf] still rejects
 * generic `.zip` and `.xml` files after selection.
 */
private val PICKER_FALLBACK_MIME_TYPES =
    listOf(
        "application/octet-stream",
        "application/zip",
        "application/x-zip-compressed",
        "text/xml",
        "application/xml",
    )

/** The picker's mime list: every MIME type accepted by [ImportSourceFormat] plus SAF fallbacks. */
fun importMimeTypes(): Array<String> =
    (ImportSourceFormat.entries.flatMap { it.mimeTypes } + PICKER_FALLBACK_MIME_TYPES)
        .distinct()
        .toTypedArray()

private fun showToast(
    context: android.content.Context,
    message: String,
) {
    android.widget.Toast
        .makeText(context, message, android.widget.Toast.LENGTH_SHORT)
        .show()
}

private fun copyInto(
    context: android.content.Context,
    uri: Uri,
    target: File,
) {
    context.contentResolver.openInputStream(uri)?.use { input ->
        target.outputStream().use { output ->
            input.copyTo(output)
        }
    }
}

private fun packageIntoEpub(
    context: android.content.Context,
    uri: Uri,
    sourceFormat: SimpleBookFormat,
    fallbackTitle: String,
    target: File,
) {
    val input =
        context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Could not open selected file")
    SimpleFormatEpubPackager.packageToFile(
        inputStream = input,
        format = sourceFormat,
        fallbackTitle = fallbackTitle,
        outputFile = target,
    )
}
