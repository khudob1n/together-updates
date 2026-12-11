package together.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.lerp

/** Maps grayscale lighting to accent-colored shadows and highlights, retaining alpha. */
internal fun accentIconTint(accent: Color, vivid: Boolean = false): ColorFilter {
    val shadow = lerp(accent, Color.Black, if (vivid) .27f else .48f)
    val highlight = lerp(accent, Color.White, if (vivid) .37f else .67f)

    fun channel(shadowComponent: Float, highlightComponent: Float): FloatArray {
        val range = highlightComponent - shadowComponent
        return floatArrayOf(.2126f * range, .7152f * range, .0722f * range, 0f, shadowComponent * 255f)
    }

    return ColorFilter.colorMatrix(
        ColorMatrix(
            channel(shadow.red, highlight.red) +
                channel(shadow.green, highlight.green) +
                channel(shadow.blue, highlight.blue) +
                floatArrayOf(0f, 0f, 0f, 1f, 0f),
        ),
    )
}
