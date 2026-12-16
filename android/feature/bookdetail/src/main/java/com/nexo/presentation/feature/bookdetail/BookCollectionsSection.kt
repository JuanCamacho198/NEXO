package com.nexo.presentation.feature.bookdetail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nexo.domain.model.BookCollection
import com.nexo.feature.bookdetail.R
import com.nexo.ui.components.molecules.NexoChip
import com.nexo.ui.icons.NexoIcons

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BookCollectionsSection(
    collections: List<BookCollection>,
    onAdd: () -> Unit,
) {
    DetailChipsSection(title = stringResource(R.string.book_detail_collections)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            collections.forEach { collection ->
                key(collection.id) {
                    NexoChip(label = collection.name, selected = false, onClick = onAdd)
                }
            }
            NexoChip(
                label = stringResource(R.string.book_detail_add_to_collection),
                selected = false,
                onClick = onAdd,
                icon = NexoIcons.Add,
            )
        }
    }
}
