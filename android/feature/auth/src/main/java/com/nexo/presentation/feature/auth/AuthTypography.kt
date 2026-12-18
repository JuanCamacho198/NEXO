package com.nexo.presentation.feature.auth

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.nexo.feature.auth.R

/** Google Sans, OFL 1.1; licence text in `:app` `res/raw/google_sans_ofl.txt`. */
private val GoogleSans =
    FontFamily(
        Font(R.font.google_sans_regular, FontWeight.Normal),
        Font(R.font.google_sans_medium, FontWeight.Medium),
        Font(R.font.google_sans_semibold, FontWeight.SemiBold),
        Font(R.font.google_sans_bold, FontWeight.Bold),
    )

internal fun Typography.withAuthFont(): Typography =
    copy(
        displayLarge = displayLarge.copy(fontFamily = GoogleSans),
        displayMedium = displayMedium.copy(fontFamily = GoogleSans),
        displaySmall = displaySmall.copy(fontFamily = GoogleSans),
        headlineLarge = headlineLarge.copy(fontFamily = GoogleSans),
        headlineMedium = headlineMedium.copy(fontFamily = GoogleSans),
        headlineSmall = headlineSmall.copy(fontFamily = GoogleSans),
        titleLarge = titleLarge.copy(fontFamily = GoogleSans),
        titleMedium = titleMedium.copy(fontFamily = GoogleSans),
        titleSmall = titleSmall.copy(fontFamily = GoogleSans),
        bodyLarge = bodyLarge.copy(fontFamily = GoogleSans),
        bodyMedium = bodyMedium.copy(fontFamily = GoogleSans),
        bodySmall = bodySmall.copy(fontFamily = GoogleSans),
        labelLarge = labelLarge.copy(fontFamily = GoogleSans),
        labelMedium = labelMedium.copy(fontFamily = GoogleSans),
        labelSmall = labelSmall.copy(fontFamily = GoogleSans),
    )

internal object AuthText {
    val Title = style(FontWeight.Bold, size = 31f, lineHeight = 39f)
    val Subtitle = style(FontWeight.Normal, size = 13.5f, lineHeight = 20f)
    val Code = style(FontWeight.SemiBold, size = 24f, lineHeight = 30f)
    val Button = style(FontWeight.SemiBold, size = 16f, lineHeight = 21f)
    val Footer = style(FontWeight.Normal, size = 13.75f, lineHeight = 20f)
    val Divider = style(FontWeight.Normal, size = 13f, lineHeight = 18f)
    val Legal = style(FontWeight.Normal, size = 11f, lineHeight = 16f)

    private fun style(
        weight: FontWeight,
        size: Float,
        lineHeight: Float,
    ) = TextStyle(fontFamily = GoogleSans, fontWeight = weight, fontSize = size.sp, lineHeight = lineHeight.sp)
}
