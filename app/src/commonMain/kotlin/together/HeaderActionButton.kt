package together

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import together.ui.SquircleShape

internal enum class HeaderGlyph { Back, Add, AddFolder, Home, Confirm, Locate, SoundOn, SoundOff, Collapse }

@Composable
internal fun HeaderActionButton(
    modifier: Modifier,
    glyph: HeaderGlyph,
    label: String,
    dark: Boolean,
    enabled: Boolean = true,
    prominent: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val filled = prominent && enabled
    val tint = when {
        filled -> colors.onPrimary
        dark -> colors.onPrimaryContainer
        else -> colors.primary
    }
    val mirrorArrow = glyph == HeaderGlyph.Back && LocalLayoutDirection.current == LayoutDirection.Rtl
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(48.dp).semantics {
            contentDescription = label
            role = Role.Button
        },
        shape = SquircleShape(16.dp),
        color = if (filled) colors.primary else colors.secondaryContainer,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(24.dp)) {
                scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
                    scale(scaleX = if (mirrorArrow) -1f else 1f, scaleY = 1f, pivot = Offset(12f, 12f)) {
                        val icon = Path().apply {
                            when (glyph) {
                                HeaderGlyph.Back -> {
                                    moveTo(11f, 5f)
                                    lineTo(4f, 12f)
                                    lineTo(11f, 19f)
                                    moveTo(4f, 12f)
                                    lineTo(20f, 12f)
                                }
                                HeaderGlyph.Collapse -> {
                                    moveTo(5f, 9f)
                                    lineTo(12f, 16f)
                                    lineTo(19f, 9f)
                                }
                                HeaderGlyph.Add -> {
                                    moveTo(12f, 5f)
                                    lineTo(12f, 19f)
                                    moveTo(5f, 12f)
                                    lineTo(19f, 12f)
                                }
                                HeaderGlyph.AddFolder -> {
                                    moveTo(4f, 5f)
                                    lineTo(9f, 5f)
                                    lineTo(12f, 8f)
                                    lineTo(20f, 8f)
                                    quadraticTo(22f, 8f, 22f, 10f)
                                    lineTo(22f, 18f)
                                    quadraticTo(22f, 20f, 20f, 20f)
                                    lineTo(4f, 20f)
                                    quadraticTo(2f, 20f, 2f, 18f)
                                    lineTo(2f, 7f)
                                    quadraticTo(2f, 5f, 4f, 5f)
                                    moveTo(12f, 11.5f)
                                    lineTo(12f, 16.5f)
                                    moveTo(9.5f, 14f)
                                    lineTo(14.5f, 14f)
                                }
                                HeaderGlyph.SoundOn, HeaderGlyph.SoundOff -> {
                                    moveTo(4f, 9f)
                                    lineTo(8f, 9f)
                                    lineTo(13f, 5f)
                                    lineTo(13f, 19f)
                                    lineTo(8f, 15f)
                                    lineTo(4f, 15f)
                                    close()
                                    if (glyph == HeaderGlyph.SoundOn) {
                                        moveTo(16f, 9f)
                                        quadraticTo(19f, 12f, 16f, 15f)
                                        moveTo(19f, 6f)
                                        quadraticTo(25f, 12f, 19f, 18f)
                                    } else {
                                        moveTo(16f, 10f)
                                        lineTo(20f, 14f)
                                        moveTo(20f, 10f)
                                        lineTo(16f, 14f)
                                    }
                                }
                                HeaderGlyph.Locate -> {
                                    addOval(Rect(5f, 5f, 19f, 19f))
                                    addOval(Rect(10f, 10f, 14f, 14f))
                                    moveTo(12f, 2f)
                                    lineTo(12f, 5f)
                                    moveTo(12f, 19f)
                                    lineTo(12f, 22f)
                                    moveTo(2f, 12f)
                                    lineTo(5f, 12f)
                                    moveTo(19f, 12f)
                                    lineTo(22f, 12f)
                                }
                                HeaderGlyph.Home -> {
                                    moveTo(2.5f, 10.5f)
                                    lineTo(10f, 4f)
                                    quadraticTo(12f, 2.2f, 14f, 4f)
                                    lineTo(21.5f, 10.5f)
                                    moveTo(5f, 8.5f)
                                    lineTo(5f, 18f)
                                    quadraticTo(5f, 21f, 8f, 21f)
                                    lineTo(16f, 21f)
                                    quadraticTo(19f, 21f, 19f, 18f)
                                    lineTo(19f, 8.5f)
                                    moveTo(12f, 20f)
                                    lineTo(12f, 15f)
                                }
                                HeaderGlyph.Confirm -> {
                                    moveTo(5f, 12f)
                                    lineTo(10f, 17f)
                                    lineTo(19f, 7f)
                                }
                            }
                        }
                        drawPath(icon, if (enabled) tint else colors.onSurfaceVariant.copy(alpha = .45f),
                            style = Stroke(width = 2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
            }
        }
    }
}
