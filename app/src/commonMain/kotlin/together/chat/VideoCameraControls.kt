package together.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import together.ControlShape

internal enum class VideoCameraGlyph { Switch, Torch, Dual }

@Composable
internal fun VideoCameraButton(
    glyph: VideoCameraGlyph,
    description: String,
    enabled: Boolean,
    checked: Boolean? = null,
    flat: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = composerAccent()
    val selected = checked == true
    val ink = when {
        flat -> Color.White.copy(alpha = if (enabled) 1f else .44f)
        !enabled -> colors.onSurface.copy(alpha = .44f)
        selected -> colors.onPrimary
        else -> accent
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(44.dp).semantics {
            role = Role.Button
            contentDescription = description
            if (checked != null) stateDescription = if (checked) "включено" else "выключено"
        },
        shape = ControlShape,
        color = when {
            flat -> Color.Transparent
            selected && enabled -> colors.primary
            else -> colors.secondaryContainer
        },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(24.dp)) {
                val unit = size.width / 24f
                val stroke = Stroke(width = 1.8f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
                fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
                fun scaledSize(width: Float, height: Float) = Size(width * unit, height * unit)
                when (glyph) {
                    VideoCameraGlyph.Switch -> {
                        drawArc(ink, 205f, 148f, false, point(4f, 4f), scaledSize(16f, 16f), style = stroke)
                        drawArc(ink, 25f, 148f, false, point(4f, 4f), scaledSize(16f, 16f), style = stroke)
                        drawPath(Path().apply {
                            moveTo(20.3f * unit, 6.1f * unit)
                            lineTo(20.3f * unit, 11f * unit)
                            lineTo(15.6f * unit, 9.7f * unit)
                            moveTo(3.7f * unit, 17.9f * unit)
                            lineTo(3.7f * unit, 13f * unit)
                            lineTo(8.4f * unit, 14.3f * unit)
                        }, ink, style = stroke)
                    }
                    VideoCameraGlyph.Torch -> drawPath(Path().apply {
                        moveTo(13.7f * unit, 2.4f * unit)
                        lineTo(5.5f * unit, 13.3f * unit)
                        lineTo(11f * unit, 13.3f * unit)
                        lineTo(10.3f * unit, 21.6f * unit)
                        lineTo(18.5f * unit, 10.7f * unit)
                        lineTo(13f * unit, 10.7f * unit)
                        close()
                    }, ink, style = stroke)
                    VideoCameraGlyph.Dual -> {
                        drawRoundRect(ink, point(3f, 4.5f), scaledSize(18f, 15f), CornerRadius(3.1f * unit), style = stroke)
                        drawRoundRect(ink, point(12f, 11.5f), scaledSize(6f, 4.5f), CornerRadius(1f * unit))
                    }
                }
            }
        }
    }
}
