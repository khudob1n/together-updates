package together.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A symmetric rectangle with superelliptic corners. [cornerRadius] sets the
 * distance each corner extends along its adjacent edges.
 */
data class SquircleShape(val cornerRadius: Dp) : Shape {
    init {
        require(cornerRadius.value.isFinite() && cornerRadius.value >= 0f) {
            "Corner radius must be finite and non-negative."
        }
    }

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val width = size.width
        val height = size.height
        val radius = with(density) { cornerRadius.toPx() }
            .coerceAtMost(size.minDimension / 2f)
        if (radius == 0f) return Outline.Rectangle(Rect(0f, 0f, width, height))

        return Outline.Generic(path(width, height, radius))
    }

    companion object {
        private const val CORNER_SEGMENTS = 32

        // Symbols use the same curve as Compose surfaces, in their own 48-unit coordinate space.
        internal fun path(width: Float, height: Float, corner: Float) = Path().apply {
            val radius = corner.coerceIn(0f, minOf(width, height) / 2f)
            moveTo(radius, 0f)
            lineTo(width - radius, 0f)
            for ((x, y) in quarterCurve) {
                lineTo(width - radius + x * radius, radius - y * radius)
            }
            lineTo(width, height - radius)
            for ((x, y) in quarterCurve) {
                lineTo(width - radius + y * radius, height - radius + x * radius)
            }
            lineTo(radius, height)
            for ((x, y) in quarterCurve) {
                lineTo(radius - x * radius, height - radius + y * radius)
            }
            lineTo(0f, radius)
            for ((x, y) in quarterCurve) {
                lineTo(radius - y * radius, radius - x * radius)
            }
            close()
        }

        // Sample one quadrant of x⁴ + y⁴ = 1, then rotate it for each corner.
        private val quarterCurve = (1..CORNER_SEGMENTS).map { step ->
            if (step == CORNER_SEGMENTS) {
                1f to 0f
            } else {
                val angle = step * PI / (2 * CORNER_SEGMENTS)
                sqrt(sin(angle)).toFloat() to sqrt(cos(angle)).toFloat()
            }
        }
    }
}
