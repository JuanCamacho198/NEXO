package com.nexo.presentation.feature.audiobook

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nexo.R
import com.nexo.ui.components.molecules.ColorSwatch
import com.nexo.ui.components.molecules.MenuAction
import com.nexo.ui.components.molecules.MenuDivider
import com.nexo.ui.components.molecules.MenuScrollRow
import com.nexo.ui.components.molecules.menuEntrance
import com.nexo.ui.components.molecules.rememberMenuEntrance
import com.nexo.ui.components.molecules.selectionMenuPill
import com.nexo.ui.components.molecules.swatchDescription
import com.nexo.ui.icons.NexoIcons

/**
 * NEXO's selection pill for the audiobook read-along transcript: the five
 * highlight colours, then Add note, Dictionary, Copy and Play this phrase.
 */
@Composable
internal fun AudiobookSelectionMenu(
    swatches: List<String>,
    onColorSelected: (String) -> Unit,
    onAddNote: () -> Unit,
    onDictionary: () -> Unit,
    onCopy: () -> Unit,
    onPlayPhrase: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val entrance = rememberMenuEntrance()
    MenuScrollRow(
        modifier = modifier.menuEntrance(entrance).selectionMenuPill(),
        leading = {
            swatches.forEach { hex ->
                ColorSwatch(
                    hex = hex,
                    contentDescription = swatchDescription(hex),
                    selected = false,
                    onClick = { onColorSelected(hex) },
                )
            }
            MenuDivider()
        },
        actions = {
            MenuAction(
                icon = NexoIcons.ReaderNote,
                contentDescription = stringResource(R.string.audiobook_selection_add_note),
                onClick = onAddNote,
            )
            MenuAction(
                icon = NexoIcons.ReaderDefine,
                contentDescription = stringResource(R.string.audiobook_selection_dictionary),
                onClick = onDictionary,
            )
            MenuAction(
                icon = NexoIcons.ReaderCopy,
                contentDescription = stringResource(R.string.text_selection_copy),
                onClick = onCopy,
            )
            MenuAction(
                icon = Icons.Rounded.PlayArrow,
                contentDescription = stringResource(R.string.audiobook_selection_play_phrase),
                onClick = onPlayPhrase,
            )
        },
    )
}
