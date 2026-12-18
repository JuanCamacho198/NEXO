package com.nexo.presentation.feature.auth

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** One outlined set for the auth fields, so mail, lock and eye share weight, caps and optical size. */
internal object AuthFieldIcons {
    private const val EYE = "M2.5,12C4.5,8 8,5.8 12,5.8C16,5.8 19.5,8 21.5,12C19.5,16 16,18.2 12,18.2C8,18.2 4.5,16 2.5,12Z"
    private const val PUPIL = "M12,9A3,3 0 1 1 12,15A3,3 0 1 1 12,9Z"

    val Mail =
        outlined(
            "Mail",
            "M6,4.5H18A3,3 0 0 1 21,7.5V16.5A3,3 0 0 1 18,19.5H6A3,3 0 0 1 3,16.5V7.5A3,3 0 0 1 6,4.5Z",
            "M3.8,6.6L10.3,12.4A2.5,2.5 0 0 0 13.7,12.4L20.2,6.6",
        )
    val Lock =
        outlined(
            "Lock",
            "M7.5,10.5H16.5A3,3 0 0 1 19.5,13.5V18A3,3 0 0 1 16.5,21H7.5A3,3 0 0 1 4.5,18V13.5A3,3 0 0 1 7.5,10.5Z",
            "M8,10.5V7A4,4 0 0 1 16,7V10.5",
            "M12,14.8V16.7",
        )
    val Person =
        outlined(
            "Person",
            "M12,3.5A4,4 0 1 1 12,11.5A4,4 0 1 1 12,3.5Z",
            "M4.5,20.5C4.8,17 8,15 12,15C16,15 19.2,17 19.5,20.5",
        )
    val Eye = outlined("Eye", EYE, PUPIL)
    val EyeOff = outlined("EyeOff", EYE, PUPIL, "M4.5,4.5L19.5,19.5")

    private fun outlined(
        name: String,
        vararg paths: String,
    ): ImageVector =
        ImageVector
            .Builder("AuthFieldIcons.$name", 24.dp, 24.dp, 24f, 24f)
            .apply {
                paths.forEach { path ->
                    addPath(
                        pathData = addPathNodes(path),
                        stroke = SolidColor(Color.Black),
                        strokeLineWidth = 1.8f,
                        strokeLineCap = StrokeCap.Round,
                        strokeLineJoin = StrokeJoin.Round,
                    )
                }
            }.build()
}
