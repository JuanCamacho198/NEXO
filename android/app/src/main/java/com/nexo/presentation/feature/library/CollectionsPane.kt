package com.nexo.presentation.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookCollection
import com.nexo.ui.components.atoms.NexoDialog
import com.nexo.ui.components.atoms.NexoDialogVariant
import com.nexo.ui.components.atoms.NexoTextField
import com.nexo.ui.components.molecules.NexoDropdownMenu
import com.nexo.ui.components.molecules.NexoDropdownMenuItem
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.motion.pressScaleClickable
import com.nexo.ui.theme.NexoTheme
import com.nexo.ui.theme.nexoColors

internal const val COLLECTIONS_TAB_ID = "collections"

@Composable
internal fun CollectionsPane(
    collections: List<BookCollection>,
    openCollection: BookCollection?,
    openBooks: List<Book>,
    onOpen: (BookCollection) -> Unit,
    onClose: () -> Unit,
    onCreate: (String) -> Unit,
    onRequestRename: (BookCollection) -> Unit,
    onRequestDelete: (BookCollection) -> Unit,
    booksContent: @Composable (List<Book>, @Composable () -> Unit) -> Unit,
    bottomInset: Dp = 0.dp,
) {
    var showCreate by remember { mutableStateOf(false) }
    if (openCollection == null) {
        CollectionList(collections = collections, onOpen = onOpen, onNew = { showCreate = true }, bottomInset = bottomInset)
    } else {
        Column(modifier = Modifier.fillMaxSize()) {
            OpenCollectionHeader(
                collection = openCollection,
                onBack = onClose,
                onRename = { onRequestRename(openCollection) },
                onDelete = { onRequestDelete(openCollection) },
            )
            booksContent(openBooks) { CollectionEmptyBooks() }
        }
    }
    if (showCreate) {
        CollectionNameDialog(
            title = stringResource(R.string.library_collection_create_title),
            confirmText = stringResource(R.string.library_collection_create_confirm),
            initialName = "",
            onConfirm = {
                showCreate = false
                onCreate(it)
            },
            onDismiss = { showCreate = false },
        )
    }
}

@Composable
private fun CollectionList(
    collections: List<BookCollection>,
    onOpen: (BookCollection) -> Unit,
    onNew: () -> Unit,
    bottomInset: Dp = 0.dp,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding =
            androidx.compose.foundation.layout
                .PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 4.dp + bottomInset),
    ) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .pressScaleClickable(onClick = onNew)
                        .padding(vertical = 12.dp),
            ) {
                Icon(NexoIcons.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    text = stringResource(R.string.library_collections_new),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (collections.isEmpty()) {
            item { CollectionsEmpty() }
        }
        items(collections, key = { it.id }) { collection ->
            CollectionRow(collection = collection, onClick = { onOpen(collection) })
        }
    }
}

@Composable
private fun CollectionRow(
    collection: BookCollection,
    onClick: () -> Unit,
) {
    val colors = nexoColors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surface)
                .pressScaleClickable(shape = RoundedCornerShape(12.dp), onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = collection.name,
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = pluralStringResource(R.plurals.library_collection_book_count, collection.bookCount, collection.bookCount),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
            )
        }
        Icon(NexoIcons.ChevronRight, contentDescription = null, tint = colors.textSecondary)
    }
}

@Composable
private fun CollectionsEmpty() {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 16.dp),
    ) {
        Text(
            text = stringResource(R.string.library_collections_empty_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.library_collections_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = nexoColors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun CollectionEmptyBooks() {
    Box(modifier = Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            text = stringResource(R.string.library_collection_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = nexoColors.textSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun OpenCollectionHeader(
    collection: BookCollection,
    onBack: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
    ) {
        IconButton(onClick = onBack) {
            Icon(NexoIcons.ArrowBack, contentDescription = stringResource(R.string.library_collection_back))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = collection.name,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = pluralStringResource(R.plurals.library_collection_book_count, collection.bookCount, collection.bookCount),
                style = MaterialTheme.typography.bodySmall,
                color = nexoColors.textSecondary,
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(NexoIcons.MoreVert, contentDescription = stringResource(R.string.library_collection_options))
            }
            NexoDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                NexoDropdownMenuItem(
                    text = stringResource(R.string.library_collection_rename),
                    icon = NexoIcons.Pencil,
                    onClick = {
                        menuOpen = false
                        onRename()
                    },
                )
                NexoDropdownMenuItem(
                    text = stringResource(R.string.library_collection_delete),
                    icon = NexoIcons.Trash,
                    destructive = true,
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
internal fun CollectionNameDialog(
    title: String,
    confirmText: String,
    initialName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    val valid = BookCollection.normalizeName(name) != null
    AlertDialog(
        shape = MaterialTheme.shapes.extraLarge,
        onDismissRequest = onDismiss,
        title = { Text(text = title) },
        text = {
            NexoTextField(
                value = name,
                onValueChange = { name = it.take(BookCollection.MAX_NAME_LENGTH) },
                placeholder = stringResource(R.string.library_collection_name_hint),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }, enabled = valid) { Text(text = confirmText) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(text = stringResource(R.string.reader_cancel)) }
        },
    )
}

@Composable
internal fun CollectionDeleteDialog(
    collection: BookCollection,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    NexoDialog(
        title = stringResource(R.string.library_collection_delete_title),
        body = stringResource(R.string.library_collection_delete_message, collection.name),
        confirmText = stringResource(R.string.library_collection_delete),
        dismissText = stringResource(R.string.reader_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        variant = NexoDialogVariant.DESTRUCTIVE,
    )
}

@Preview(showBackground = true)
@Composable
private fun CollectionsPaneDarkPreview() {
    NexoTheme(darkTheme = true) {
        CollectionsPane(
            collections = listOf(BookCollection("1", "Clásicos", null, 12), BookCollection("2", "Para el verano", null, 1)),
            openCollection = null,
            openBooks = emptyList(),
            onOpen = {},
            onClose = {},
            onCreate = {},
            onRequestRename = {},
            onRequestDelete = {},
            booksContent = { _, _ -> },
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun CollectionsPaneLightPreview() {
    NexoTheme(darkTheme = false) {
        CollectionsPane(
            collections = emptyList(),
            openCollection = null,
            openBooks = emptyList(),
            onOpen = {},
            onClose = {},
            onCreate = {},
            onRequestRename = {},
            onRequestDelete = {},
            booksContent = { _, _ -> },
        )
    }
}
