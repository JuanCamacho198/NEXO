package com.nexo.presentation.feature.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.nexo.domain.auth.EMAIL_CODE_LENGTH
import com.nexo.domain.auth.nextEmailCode
import com.nexo.feature.auth.R
import com.nexo.ui.tags.AuthTags

private val CellGap = 8.dp
private val CellMinHeight = 58.dp
private val CodeMaxWidth = 360.dp
private val CellShape = RoundedCornerShape(16.dp)

private val OneTimeCode = ContentType.SmsOtpCode + ContentType("emailOTPCode")

/**
 * The emailed code: one text field that looks like [EMAIL_CODE_LENGTH] cells. Being a
 * single field is what lets paste, autofill, backspace and TalkBack work as usual.
 */
@Composable
internal fun AuthCodeField(
    code: String,
    onCodeChange: (String) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    errorMessage: String? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val label = stringResource(R.string.auth_code_label, EMAIL_CODE_LENGTH)

    // The caret always sits after the last digit, so its handle and the selection have nothing to show.
    val noHandles = remember { TextSelectionColors(handleColor = Color.Transparent, backgroundColor = Color.Transparent) }
    CompositionLocalProvider(LocalTextSelectionColors provides noHandles) {
        BasicTextField(
            value = TextFieldValue(code, selection = TextRange(code.length)),
            onValueChange = { typed -> nextEmailCode(code, typed.text).let { if (it != code) onCodeChange(it) } },
            modifier =
                modifier
                    .widthIn(max = CodeMaxWidth)
                    .fillMaxWidth()
                    .testTag(AuthTags.CODE)
                    .semantics {
                        contentType = OneTimeCode
                        if (errorMessage != null) error(errorMessage)
                    },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            singleLine = true,
            interactionSource = interactionSource,
            cursorBrush = SolidColor(Color.Transparent),
            decorationBox = { innerTextField ->
                Box {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(CellGap),
                        modifier = Modifier.clearAndSetSemantics { text = AnnotatedString(label) },
                    ) {
                        repeat(EMAIL_CODE_LENGTH) { index ->
                            CodeCell(digit = code.getOrNull(index), active = focused && index == code.length, isError = errorMessage != null)
                        }
                    }
                    Box(modifier = Modifier.matchParentSize().alpha(0f)) { innerTextField() }
                }
            },
        )
    }
}

@Composable
private fun RowScope.CodeCell(
    digit: Char?,
    active: Boolean,
    isError: Boolean,
) {
    val borderColor =
        when {
            isError -> MaterialTheme.colorScheme.error
            active || digit != null -> AuthOrange
            else -> AuthFieldHairline
        }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .weight(1f)
                .heightIn(min = CellMinHeight)
                .dropShadow(CellShape) {
                    radius = 10.dp.toPx()
                    color = AuthFieldShadow
                    offset = Offset(0f, 3.dp.toPx())
                    alpha = 0.16f
                }.background(AuthFieldFill, CellShape)
                .border(if (active || isError) 1.75.dp else 1.dp, borderColor, CellShape),
    ) {
        when {
            digit != null -> Text(text = digit.toString(), style = AuthText.Code, color = AuthInk)
            active -> Box(modifier = Modifier.width(2.dp).height(24.dp).background(AuthOrange))
        }
    }
}
