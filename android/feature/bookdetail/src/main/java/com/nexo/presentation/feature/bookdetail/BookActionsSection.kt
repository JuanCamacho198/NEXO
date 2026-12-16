package com.nexo.presentation.feature.bookdetail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nexo.feature.bookdetail.R
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant

@Composable
internal fun BookActionsSection(
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        NexoButton(
            text = stringResource(R.string.library_menu_edit_metadata),
            onClick = onEdit,
            variant = NexoButtonVariant.OUTLINED,
            modifier = Modifier.fillMaxWidth(),
        )
        NexoButton(
            text = stringResource(R.string.book_detail_action_share),
            onClick = onShare,
            variant = NexoButtonVariant.OUTLINED,
            modifier = Modifier.fillMaxWidth(),
        )
        NexoButton(
            text = stringResource(R.string.book_detail_action_remove),
            onClick = onRemove,
            variant = NexoButtonVariant.TEXT,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun RemoveBookDialog(
    title: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        shape = MaterialTheme.shapes.extraLarge,
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.book_detail_remove_title)) },
        text = { Text(text = stringResource(R.string.book_detail_remove_message, title)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(R.string.book_detail_remove_confirm), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(text = stringResource(R.string.reader_cancel)) }
        },
    )
}
