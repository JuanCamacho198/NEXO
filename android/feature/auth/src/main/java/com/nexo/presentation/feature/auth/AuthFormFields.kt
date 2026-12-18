package com.nexo.presentation.feature.auth

import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.nexo.feature.auth.R
import com.nexo.ui.tags.AuthTags

private val FieldMinHeight = 58.dp
private val FieldIconSize = 22.dp
private val FieldFill = Color(0xFFFFFDFB)
private val FieldHairline = Color(0xFFE8DED6)
private val FieldShadow = Color(0xFFC98A5E)

/**
 * Text field for the auth screens only: an opaque white pill with a hairline,
 * matching [AuthPillButton]. The label floats inside the pill, so the border
 * stays whole and the artwork never shows behind text.
 */
@Composable
internal fun AuthTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    leadingIcon: ImageVector,
    imeAction: ImeAction,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    hint: String? = null,
    errorMessage: String? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val isError = !errorMessage.isNullOrBlank()
    val borderColor =
        when {
            isError -> MaterialTheme.colorScheme.error
            focused -> AuthOrange
            else -> FieldHairline
        }

    Column(modifier = Modifier.fillMaxWidth()) {
        TextField(
            value = value,
            onValueChange = onValueChange,
            modifier =
                modifier
                    .fillMaxWidth()
                    .heightIn(min = FieldMinHeight)
                    .dropShadow(AuthPillShape) {
                        radius = 10.dp.toPx()
                        color = FieldShadow
                        offset = Offset(0f, 3.dp.toPx())
                        alpha = 0.16f
                    }.border(if (focused || isError) 1.75.dp else 1.dp, borderColor, AuthPillShape)
                    .semantics { if (isError) error(errorMessage.orEmpty()) },
            label = { Text(label) },
            placeholder = placeholder?.let { { Text(it) } },
            leadingIcon = {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    modifier = Modifier.padding(start = 8.dp).size(FieldIconSize),
                )
            },
            trailingIcon = trailingIcon,
            isError = isError,
            visualTransformation = visualTransformation,
            keyboardOptions = KeyboardOptions(imeAction = imeAction),
            singleLine = true,
            interactionSource = interactionSource,
            shape = AuthPillShape,
            colors =
                TextFieldDefaults.colors(
                    focusedContainerColor = FieldFill,
                    unfocusedContainerColor = FieldFill,
                    errorContainerColor = FieldFill,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    errorIndicatorColor = Color.Transparent,
                    focusedTextColor = AuthInk,
                    unfocusedTextColor = AuthInk,
                    cursorColor = AuthOrange,
                    // The plain accent is under 4.5:1 on white; text and icons take the deeper one.
                    focusedLabelColor = AuthLinkOrange,
                    unfocusedLabelColor = AuthInkSecondary,
                    focusedPlaceholderColor = AuthInkSecondary,
                    unfocusedPlaceholderColor = AuthInkSecondary,
                    focusedLeadingIconColor = AuthLinkOrange,
                    unfocusedLeadingIconColor = AuthInkSecondary,
                    focusedTrailingIconColor = AuthLinkOrange,
                    unfocusedTrailingIconColor = AuthInkSecondary,
                ),
        )
        val supportingText = if (isError) errorMessage else hint
        if (supportingText != null) {
            Text(
                text = supportingText,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp),
            )
        }
    }
}

@Composable
fun PasswordTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    hint: String? = null,
    errorMessage: String? = null,
) {
    var passwordVisible by remember { mutableStateOf(false) }
    AuthTextField(
        value = value,
        onValueChange = onValueChange,
        label = label,
        hint = hint,
        errorMessage = errorMessage,
        leadingIcon = AuthFieldIcons.Lock,
        imeAction = ImeAction.Done,
        trailingIcon = {
            IconButton(onClick = { passwordVisible = !passwordVisible }, modifier = Modifier.padding(end = 4.dp).size(48.dp)) {
                Icon(
                    imageVector = if (passwordVisible) AuthFieldIcons.EyeOff else AuthFieldIcons.Eye,
                    contentDescription =
                        stringResource(
                            if (passwordVisible) R.string.auth_password_hide else R.string.auth_password_show,
                        ),
                    modifier = Modifier.size(FieldIconSize),
                )
            }
        },
        visualTransformation =
            if (passwordVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
        modifier = Modifier.testTag(AuthTags.PASSWORD),
    )
}
