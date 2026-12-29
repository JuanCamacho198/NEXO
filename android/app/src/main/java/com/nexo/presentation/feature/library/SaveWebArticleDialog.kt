package com.nexo.presentation.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.R
import com.nexo.domain.webarticle.WebArticleErrorCode
import com.nexo.domain.webarticle.WebArticleUrlNormalizer
import com.nexo.presentation.viewmodel.LibraryViewModel
import com.nexo.presentation.viewmodel.library.SaveWebArticleUiState
import com.nexo.ui.components.atoms.NexoTextField
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors

@Composable
fun SaveWebArticleDialogHost(libraryViewModel: LibraryViewModel) {
    val state by libraryViewModel.webArticleState.collectAsStateWithLifecycle()
    if (state is SaveWebArticleUiState.Hidden) return

    SaveWebArticleDialog(
        state = state,
        onUrlChanged = libraryViewModel::onWebArticleUrlChanged,
        onIncludeImagesChanged = libraryViewModel::onWebArticleIncludeImagesChanged,
        onSave = libraryViewModel::submitSaveWebArticle,
        onDismiss = libraryViewModel::dismissSaveWebArticleDialog,
    )
}

@Composable
fun SaveWebArticleDialog(
    state: SaveWebArticleUiState,
    onUrlChanged: (String) -> Unit,
    onIncludeImagesChanged: (Boolean) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    val isSaving = state is SaveWebArticleUiState.Saving
    val url =
        when (state) {
            is SaveWebArticleUiState.Editing -> state.url
            is SaveWebArticleUiState.Saving -> state.url
            SaveWebArticleUiState.Hidden -> ""
        }
    val includeImages =
        when (state) {
            is SaveWebArticleUiState.Editing -> state.includeImages
            is SaveWebArticleUiState.Saving -> state.includeImages
            SaveWebArticleUiState.Hidden -> true
        }
    val errorCode = (state as? SaveWebArticleUiState.Editing)?.errorCode
    val errorMessage = errorCode?.let { webArticleErrorMessage(it) }
    val canSubmit = !isSaving && url.isNotBlank() && WebArticleUrlNormalizer.isValidInput(url)

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(DialogShape)
                    .background(colors.surface)
                    .border(1.dp, colors.borderSubtle, DialogShape)
                    .padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = NexoIcons.Language,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp),
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.web_article_dialog_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.ExtraBold,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.web_article_dialog_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(20.dp))
            NexoTextField(
                value = url,
                onValueChange = onUrlChanged,
                label = stringResource(R.string.web_article_url_label),
                placeholder = stringResource(R.string.web_article_url_placeholder),
                errorMessage = errorMessage,
                leadingIcon = NexoIcons.Language,
                singleLine = true,
                enabled = !isSaving,
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                keyboardActions =
                    KeyboardActions(
                        onDone = {
                            if (canSubmit) onSave()
                        },
                    ),
            )
            Spacer(modifier = Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.web_article_include_images_label),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = stringResource(R.string.web_article_include_images_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                }
                Switch(
                    checked = includeImages,
                    onCheckedChange = onIncludeImagesChanged,
                    enabled = !isSaving,
                )
            }
            if (isSaving) {
                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.web_article_saving_status),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).height(DialogButtonHeight),
                    shape = DialogButtonShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = colors.surfaceVariant,
                            contentColor = colors.textPrimary,
                        ),
                    elevation = null,
                ) {
                    Text(
                        text = stringResource(R.string.action_cancel),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                Button(
                    onClick = onSave,
                    enabled = canSubmit,
                    modifier = Modifier.weight(1f).height(DialogButtonHeight),
                    shape = DialogButtonShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                ) {
                    Text(
                        text = stringResource(R.string.web_article_save_action),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
internal fun webArticleErrorMessage(code: WebArticleErrorCode): String =
    stringResource(
        when (code) {
            WebArticleErrorCode.INVALID_URL -> R.string.web_article_error_invalid_url
            WebArticleErrorCode.BLOCKED_ADDRESS -> R.string.web_article_error_blocked_address
            WebArticleErrorCode.NETWORK -> R.string.web_article_error_network
            WebArticleErrorCode.NOT_HTML -> R.string.web_article_error_not_html
            WebArticleErrorCode.TOO_LARGE -> R.string.web_article_error_too_large
            WebArticleErrorCode.NO_READABLE_CONTENT -> R.string.web_article_error_no_content
            WebArticleErrorCode.ALREADY_SAVED -> R.string.web_article_error_already_saved
            WebArticleErrorCode.IMPORT_FAILED -> R.string.web_article_error_import_failed
            WebArticleErrorCode.ANONYMOUS_USER -> R.string.web_article_error_sign_in_required
        },
    )

private val DialogShape = RoundedCornerShape(28.dp)
private val DialogButtonShape = RoundedCornerShape(14.dp)
private val DialogButtonHeight = 48.dp
