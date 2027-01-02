package com.nexo.presentation.feature.discover

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.nexo.feature.discover.R
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors

/**
 * Discover search field: 48dp-minimum surface field with a search icon that
 * tints `primary` while a fetch is in flight. While searching, the trailing
 * slot shows a 16dp spinner; otherwise a clear button appears when text is
 * present.
 *
 * Implemented with [BasicTextField] + [OutlinedTextFieldDefaults.DecorationBox]
 * and zero vertical `contentPadding` so a 48dp field never clips font
 * descenders (`g`, `j`, `p`, `q`, `y`) as M3's default 16dp vertical padding
 * does when forced into 48dp.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverSearchField(
    query: String,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val shape = RoundedCornerShape(12.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val fieldColors =
        OutlinedTextFieldDefaults.colors(
            focusedContainerColor = colors.surface,
            unfocusedContainerColor = colors.surface,
            focusedBorderColor = colors.accentOrange,
            unfocusedBorderColor = colors.borderSubtle,
            cursorColor = colors.accentOrange,
        )
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.textPrimary),
        cursorBrush = SolidColor(colors.accentOrange),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        interactionSource = interactionSource,
        decorationBox = { innerTextField ->
            OutlinedTextFieldDefaults.DecorationBox(
                value = query,
                innerTextField = innerTextField,
                enabled = true,
                singleLine = true,
                visualTransformation = VisualTransformation.None,
                interactionSource = interactionSource,
                placeholder = {
                    Text(
                        text = stringResource(R.string.discover_search_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = NexoIcons.Search,
                        contentDescription = stringResource(R.string.discover_search_hint),
                        modifier = Modifier.size(20.dp),
                        tint = if (isSearching) colors.accentOrange else colors.textSecondary,
                    )
                },
                trailingIcon = {
                    when {
                        isSearching ->
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.accentOrange,
                            )
                        query.isNotEmpty() ->
                            IconButton(
                                onClick = onClear,
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = NexoIcons.Close,
                                    contentDescription = stringResource(R.string.discover_clear_content_desc),
                                    modifier = Modifier.size(16.dp),
                                    tint = colors.textSecondary,
                                )
                            }
                    }
                },
                colors = fieldColors,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                container = {
                    OutlinedTextFieldDefaults.Container(
                        enabled = true,
                        isError = false,
                        interactionSource = interactionSource,
                        colors = fieldColors,
                        shape = shape,
                    )
                },
            )
        },
    )
}
