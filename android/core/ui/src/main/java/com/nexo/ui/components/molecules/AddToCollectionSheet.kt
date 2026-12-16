package com.nexo.ui.components.molecules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.nexo.domain.model.BookCollection
import com.nexo.ui.R
import com.nexo.ui.components.atoms.NexoTextField
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.NexoTheme
import com.nexo.ui.theme.nexoColors

/**
 * Bottom sheet that files one book into any number of collections.
 *
 * Stateless: [memberOf] holds the ids of the collections the book is already in. A tap on a
 * row reports the wanted membership through [onToggle]; the inline field reports a new name
 * through [onCreate] (the host creates it and files the book in it).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToCollectionSheet(
    collections: List<BookCollection>,
    memberOf: Set<String>,
    onToggle: (collection: BookCollection, add: Boolean) -> Unit,
    onCreate: (name: String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = modifier,
    ) {
        AddToCollectionContent(collections = collections, memberOf = memberOf, onToggle = onToggle, onCreate = onCreate)
    }
}

@Composable
internal fun AddToCollectionContent(
    collections: List<BookCollection>,
    memberOf: Set<String>,
    onToggle: (BookCollection, Boolean) -> Unit,
    onCreate: (String) -> Unit,
) {
    var creating by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(creating) { if (creating) focusRequester.requestFocus() }
    val submit = {
        val name = BookCollection.normalizeName(draft)
        if (name != null) {
            onCreate(name)
            draft = ""
            creating = false
        }
    }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
        Text(
            text = stringResource(R.string.collections_add_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
        )
        if (collections.isEmpty()) {
            Text(
                text = stringResource(R.string.collections_picker_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = nexoColors.textSecondary,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        } else {
            Column(modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                collections.forEach { collection ->
                    val selected = collection.id in memberOf
                    CollectionPickRow(collection = collection, selected = selected, onClick = { onToggle(collection, !selected) })
                }
            }
        }
        if (creating) {
            NexoTextField(
                value = draft,
                onValueChange = { draft = it.take(BookCollection.MAX_NAME_LENGTH) },
                placeholder = stringResource(R.string.collections_name_hint),
                trailingIcon = NexoIcons.Check,
                trailingIconContentDescription = stringResource(R.string.collections_create),
                trailingIconOnClick = { submit() },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.padding(top = 8.dp).focusRequester(focusRequester),
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { creating = true }.padding(vertical = 14.dp),
            ) {
                Icon(NexoIcons.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    text = stringResource(R.string.collections_new),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun CollectionPickRow(
    collection: BookCollection,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics { this.selected = selected }
                .clickable(role = Role.Checkbox, onClick = onClick)
                .padding(vertical = 14.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = collection.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = pluralStringResource(R.plurals.collections_book_count, collection.bookCount, collection.bookCount),
                style = MaterialTheme.typography.bodySmall,
                color = nexoColors.textSecondary,
            )
        }
        if (selected) {
            Icon(
                imageVector = NexoIcons.Check,
                contentDescription = stringResource(R.string.collections_in_collection),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AddToCollectionContentDarkPreview() {
    NexoTheme(darkTheme = true) {
        AddToCollectionContent(
            collections = listOf(BookCollection("1", "Clásicos", null, 12), BookCollection("2", "Para el verano", null, 1)),
            memberOf = setOf("1"),
            onToggle = { _, _ -> },
            onCreate = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun AddToCollectionContentLightPreview() {
    NexoTheme(darkTheme = false) {
        AddToCollectionContent(collections = emptyList(), memberOf = emptySet(), onToggle = { _, _ -> }, onCreate = {})
    }
}
