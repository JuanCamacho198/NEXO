package com.nexo.presentation.feature.audiobook

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.ui.components.molecules.AnchoredDefinitionPanel
import com.nexo.ui.components.molecules.AnchoredTranslationPanel
import com.nexo.ui.components.molecules.LookupMode
import com.nexo.ui.components.molecules.LookupPillButton
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudiobookLookupSheet(
    controller: AudiobookLookupController,
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (controller.mode) {
                LookupMode.DEFINE ->
                    AnchoredDefinitionPanel(
                        sourceWord = controller.sourceText,
                        state = controller.definitionPanelState,
                        onDismiss = onDismiss,
                        definitionLanguage = controller.definitionLanguage,
                        onDefinitionLanguageChosen = controller::onDefinitionLanguageChosen,
                        onAddToDictionary = controller::saveToDictionary,
                        onSwitchToTranslate = controller::showTranslate,
                    )
                LookupMode.TRANSLATE ->
                    AnchoredTranslationPanel(
                        sourceWord = controller.sourceText,
                        state = controller.translationPanelState,
                        onDismiss = onDismiss,
                        onSourceChosen = controller::onTranslationSourceChosen,
                        onTargetChosen = controller::onTranslationTargetChosen,
                        onSwitchToDefine = controller::showDefine,
                    )
            }
            Spacer(modifier = Modifier.height(12.dp))
            LookupPillButton(
                label = stringResource(R.string.definition_add_to_dictionary),
                icon = NexoIcons.ReaderSaveWord,
                onClick = controller::saveToDictionary,
                emphasized = true,
            )
        }
    }
}

@Composable
internal fun AudiobookNoteDialog(
    quote: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    var note by remember(quote) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        title = {
            Text(
                text = stringResource(R.string.audiobook_selection_note_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.dictionary_detail_quote_format, quote),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(text = stringResource(R.string.audiobook_selection_note_hint)) },
                    maxLines = 4,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(note) }) {
                Text(text = stringResource(R.string.audiobook_selection_note_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.audiobook_selection_note_cancel))
            }
        },
    )
}
