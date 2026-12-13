package together.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import together.ui.Symbol
import together.ui.TogetherSymbol

internal enum class ChatGlyph { Attach, Close, Down, Mic, Video, Send, Play, Pause, File, Gallery }

@Composable
internal fun ChatIcon(glyph: ChatGlyph, description: String?, ink: Color = LocalContentColor.current) {
    val modifier = if (description == null) Modifier else Modifier.semantics { contentDescription = description }
    if (glyph == ChatGlyph.File || glyph == ChatGlyph.Gallery) {
        Symbol(if (glyph == ChatGlyph.File) TogetherSymbol.Document else TogetherSymbol.Gallery, modifier.size(34.dp))
        return
    }
    Canvas(modifier.size(26.dp)) {
        scale(size.width / 24f, size.height / 24f, Offset.Zero) {
            val stroke = Stroke(width = 2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val path = Path()
            when (glyph) {
                ChatGlyph.Attach -> {
                    path.moveTo(20.5f, 11f)
                    path.lineTo(12f, 19.5f)
                    path.cubicTo(6.6f, 25f, -1.6f, 16.9f, 4f, 11.3f)
                    path.lineTo(12.4f, 3f)
                    path.cubicTo(16.2f, -.8f, 22.1f, 5f, 18.3f, 8.8f)
                    path.lineTo(10f, 17f)
                    path.cubicTo(7.9f, 19.1f, 5.2f, 16.2f, 7.2f, 14.2f)
                    path.lineTo(14.5f, 7f)
                }
                ChatGlyph.Close -> {
                    path.moveTo(5.5f, 5.5f)
                    path.lineTo(18.5f, 18.5f)
                    path.moveTo(5.5f, 18.5f)
                    path.lineTo(18.5f, 5.5f)
                }
                ChatGlyph.Down, ChatGlyph.Send -> {
                    val up = glyph == ChatGlyph.Send
                    val tip = if (up) 4f else 20f
                    val tail = 24f - tip
                    val wing = if (up) 11f else 13f
                    path.moveTo(5f, wing)
                    path.lineTo(12f, tip)
                    path.lineTo(19f, wing)
                    path.moveTo(12f, tip)
                    path.lineTo(12f, tail)
                }
                ChatGlyph.Mic -> {
                    drawRoundRect(ink, Offset(8f, 2f), Size(8f, 12.5f), CornerRadius(4f))
                    path.moveTo(4.5f, 10.5f)
                    path.cubicTo(4.5f, 20.5f, 19.5f, 20.5f, 19.5f, 10.5f)
                    path.moveTo(12f, 18f)
                    path.lineTo(12f, 22f)
                }
                ChatGlyph.Video -> {
                    drawRoundRect(ink, Offset(2f, 5f), Size(14f, 14f), CornerRadius(4f))
                    path.moveTo(18f, 10f)
                    path.lineTo(21f, 7.5f)
                    path.lineTo(21f, 16.5f)
                    path.lineTo(18f, 14f)
                    path.close()
                    drawPath(path, ink)
                }
                ChatGlyph.Play -> {
                    path.moveTo(6f, 5.5f)
                    path.quadraticTo(6f, 2.5f, 8.7f, 4f)
                    path.lineTo(19.6f, 10.3f)
                    path.quadraticTo(22.5f, 12f, 19.6f, 13.7f)
                    path.lineTo(8.7f, 20f)
                    path.quadraticTo(6f, 21.5f, 6f, 18.5f)
                    path.close()
                    drawPath(path, ink)
                    return@scale
                }
                ChatGlyph.Pause -> {
                    drawRoundRect(ink, Offset(5f, 4f), Size(5f, 16f), CornerRadius(2f))
                    drawRoundRect(ink, Offset(14f, 4f), Size(5f, 16f), CornerRadius(2f))
                }
                ChatGlyph.File, ChatGlyph.Gallery -> Unit
            }
            drawPath(path, ink, style = stroke)
        }
    }
}
