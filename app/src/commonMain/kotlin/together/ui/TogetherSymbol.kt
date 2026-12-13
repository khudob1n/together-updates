package together.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

// Category art uses a 48-unit square. The parent control supplies its accessible name.
internal enum class TogetherSymbol { Profile, Bulb, Pin, Tasks, Document, Chat, Folder, Wallet, Gallery, Camera }

// Small labels need deeper shades than illuminated artwork on light panels.
internal fun TogetherSymbol.labelColor(dark: Boolean): Color = when (this) {
    TogetherSymbol.Profile -> if (dark) Color(0xFFD4B9FF) else Color(0xFF6436C9)
    TogetherSymbol.Bulb, TogetherSymbol.Folder -> if (dark) Color(0xFFFFDA75) else Color(0xFF895000)
    TogetherSymbol.Pin, TogetherSymbol.Camera -> if (dark) Color(0xFFFFACC0) else Color(0xFFBB1648)
    TogetherSymbol.Tasks, TogetherSymbol.Document -> if (dark) Color(0xFF9CCCFF) else Color(0xFF1E50C5)
    TogetherSymbol.Chat, TogetherSymbol.Wallet, TogetherSymbol.Gallery ->
        if (dark) Color(0xFF73EAD7) else Color(0xFF006B60)
}

@Composable
internal fun Symbol(symbol: TogetherSymbol, modifier: Modifier, monochrome: Color? = null) {
    val detail = if (monochrome == null) Color.White else MaterialTheme.colorScheme.surface
    Spacer(modifier.drawWithCache {
        val paint = symbol.painter(monochrome, detail)
        onDrawBehind {
            scale(size.width / 48f, size.height / 48f, Offset.Zero) { paint() }
        }
    })
}

private fun rounded(left: Float, top: Float, right: Float, bottom: Float, radius: Float) =
    Path().apply { addRoundRect(RoundRect(Rect(left, top, right, bottom), CornerRadius(radius))) }

private fun squircle(left: Float, top: Float, right: Float, bottom: Float, radius: Float) =
    SquircleShape.path(right - left, bottom - top, radius).apply { translate(Offset(left, top)) }

private fun tint(top: Long, bottom: Long) =
    Brush.verticalGradient(listOf(Color(top), Color(bottom)), startY = 3f, endY = 45f)

private fun glow(rgb: Long, x: Float, y: Float, radius: Float) = Brush.radialGradient(
    0f to Color(rgb), .28f to Color(rgb).copy(alpha = .92f), 1f to Color(rgb).copy(alpha = 0f),
    center = Offset(x, y), radius = radius,
)

private fun TogetherSymbol.painter(ink: Color?, detail: Color): DrawScope.() -> Unit {
    val secondary = ink?.let { lerp(it, detail, .34f) }
    fun DrawScope.body(path: Path, fill: Brush, highlight: Brush) {
        if (ink != null) {
            drawPath(path, ink)
        } else {
            drawPath(path, fill)
            clipPath(path) { drawRect(highlight, size = Size(48f, 48f)) }
        }
    }

    fun DrawScope.dash(x: Float, y: Float, width: Float, height: Float) {
        drawRoundRect(detail, Offset(x, y), Size(width, height), CornerRadius(height / 2f))
    }

    when (this) {
        TogetherSymbol.Bulb -> {
            val glass = Path().apply { addOval(Rect(7f, 2.5f, 41f, 36.5f)) }
            val gold = tint(0xFFFFC400, 0xFFFFFC66)
            val blush = glow(0xFFFFBCE2, 24f, 31.5f, 11f)
            val base = rounded(16.2f, 26f, 31.8f, 45.5f, 7.8f)
            return {
                drawPath(base, secondary ?: Color(0xFFF5A400))
                clipPath(glass) {
                    if (ink != null) drawRect(ink, size = Size(48f, 34.6f))
                    else {
                        drawRect(gold, size = Size(48f, 34.6f))
                        drawRect(blush, size = Size(48f, 34.6f))
                    }
                }
                dash(19.7f, 28.5f, 8.6f, 6.1f)
            }
        }
        TogetherSymbol.Tasks -> {
            val board = squircle(6f, 6f, 42f, 45f, 15f)
            val clip = squircle(15f, 2f, 33f, 12f, 5f)
            val check = Path().apply {
                moveTo(15f, 26f)
                lineTo(21.3f, 32.5f)
                lineTo(33.5f, 19.8f)
            }
            val azure = tint(0xFF168DFF, 0xFF3956F9)
            val bloom = glow(0xFFACB0FF, 13f, 44f, 21f)
            val stroke = Stroke(width = 4.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            return {
                body(board, azure, bloom)
                drawPath(clip, secondary ?: Color(0xFF91D8FF))
                drawPath(check, detail, style = stroke)
            }
        }
        TogetherSymbol.Document -> {
            val page = Path().apply {
                moveTo(13f, 3f)
                lineTo(25f, 3f)
                lineTo(38.1f, 16.1f)
                quadraticTo(39.5f, 17.5f, 39.5f, 20f)
                lineTo(39.5f, 40f)
                quadraticTo(39.5f, 45f, 34.5f, 45f)
                lineTo(13.5f, 45f)
                quadraticTo(8.5f, 45f, 8.5f, 40f)
                lineTo(8.5f, 8f)
                quadraticTo(8.5f, 3f, 13f, 3f)
                close()
            }
            val fold = Path().apply {
                moveTo(25f, 3f)
                lineTo(25f, 13f)
                quadraticTo(25f, 15.8f, 28f, 15.8f)
                lineTo(36.3f, 15.8f)
                quadraticTo(38f, 15.8f, 38.8f, 17f)
                close()
            }
            val blue = tint(0xFF2C89FF, 0xFF358BFC)
            val lilac = glow(0xFFB7AFFF, 18f, 45f, 21f)
            return {
                body(page, blue, lilac)
                drawPath(fold, secondary ?: Color(0xFF7DC5FF))
                dash(16.5f, 28f, 15f, 3.2f)
                dash(16.5f, 35f, 11.5f, 3.2f)
            }
        }
        TogetherSymbol.Pin -> {
            val drop = Path().apply {
                moveTo(24f, 3f)
                cubicTo(14f, 3f, 6.5f, 10.4f, 6.5f, 20f)
                cubicTo(6.5f, 30f, 16.5f, 39.6f, 21.3f, 44f)
                quadraticTo(24f, 46.5f, 26.7f, 44f)
                cubicTo(31.5f, 39.6f, 41.5f, 30f, 41.5f, 20f)
                cubicTo(41.5f, 10.4f, 34f, 3f, 24f, 3f)
                close()
            }
            val coral = tint(0xFFFF5063, 0xFFFF326F)
            val peach = glow(0xFFFFC269, 16f, 36f, 18f)
            return {
                body(drop, coral, peach)
                drawCircle(detail, 7.4f, Offset(24f, 20f))
            }
        }
        TogetherSymbol.Chat -> {
            val bubble = Path().apply {
                moveTo(21f, 5f)
                lineTo(27f, 5f)
                cubicTo(39f, 5f, 45.5f, 12f, 45.5f, 22.8f)
                cubicTo(45.5f, 34f, 38f, 40f, 27f, 40f)
                lineTo(20f, 40f)
                lineTo(10f, 44.5f)
                quadraticTo(7f, 45.5f, 7.5f, 42f)
                lineTo(8.6f, 35.6f)
                quadraticTo(2.5f, 31f, 2.5f, 22.8f)
                cubicTo(2.5f, 12f, 9.5f, 5f, 21f, 5f)
                close()
            }
            val teal = tint(0xFF00D6AB, 0xFF00AA9C)
            val aqua = glow(0xFF80F5FF, 34f, 39f, 20f)
            return {
                body(bubble, teal, aqua)
                repeat(3) { drawCircle(detail, 2.7f, Offset(14.8f + 9.2f * it, 23f)) }
            }
        }
        TogetherSymbol.Profile -> {
            val head = squircle(13f, 2.5f, 35f, 24.5f, 11f)
            val shoulders = Path().apply {
                moveTo(10f, 45f)
                quadraticTo(3f, 45f, 5.5f, 37f)
                cubicTo(10f, 23f, 38f, 23f, 42.5f, 37f)
                quadraticTo(45f, 45f, 38f, 45f)
                close()
            }
            val violet = tint(0xFF976EFF, 0xFF6946FA)
            val blush = glow(0xFFFFA8EB, 15f, 45f, 21f)
            val iris = glow(0xFFDEC0FF, 29f, 25f, 13f)
            return {
                body(head, violet, iris)
                body(shoulders, violet, blush)
            }
        }
        TogetherSymbol.Folder -> {
            val tab = Path().apply {
                moveTo(3f, 13f)
                quadraticTo(3f, 6f, 10f, 6f)
                lineTo(17f, 6f)
                cubicTo(21f, 6f, 22f, 11f, 26f, 11f)
                lineTo(38f, 11f)
                quadraticTo(45f, 11f, 45f, 18f)
                lineTo(45f, 32f)
                lineTo(3f, 32f)
                close()
            }
            val front = rounded(3f, 18f, 45f, 42f, 7f)
            val yellow = tint(0xFFFFE34E, 0xFFFFAC00)
            val apricot = glow(0xFFFFE3B1, 13f, 41f, 20f)
            return {
                drawPath(tab, secondary ?: Color(0xFFF99A03))
                dash(8f, 14f, 32f, 10f)
                body(front, yellow, apricot)
            }
        }
        TogetherSymbol.Wallet -> {
            val back = rounded(3f, 6f, 40f, 38f, 7f)
            val front = rounded(3f, 12f, 45f, 42f, 7f)
            val green = tint(0xFF4DD778, 0xFF15B58D)
            val lime = glow(0xFFCCFF87, 11f, 40f, 20f)
            return {
                drawPath(back, secondary ?: Color(0xFF10946F))
                dash(9f, 9f, 27f, 6f)
                body(front, green, lime)
                dash(28f, 21f, 17f, 12f)
                drawCircle(ink ?: Color(0xFF11B282), 2.5f, Offset(34.5f, 27f))
            }
        }
        TogetherSymbol.Gallery -> {
            val frame = rounded(4f, 4f, 44f, 44f, 10f)
            val mountains = Path().apply {
                moveTo(4f, 35f)
                lineTo(13f, 25f)
                quadraticTo(16f, 22f, 19f, 25f)
                lineTo(22f, 28f)
                lineTo(30f, 19f)
                quadraticTo(33f, 16f, 36f, 19f)
                lineTo(44f, 28f)
                lineTo(44f, 44f)
                lineTo(4f, 44f)
                close()
            }
            val sky = tint(0xFF24B1FF, 0xFF91F8FC)
            val meadows = tint(0xFF0ACC91, 0xFF2CD797)
            val sun = glow(0xFFF3FF81, 14f, 45f, 19f)
            return {
                if (secondary != null) drawPath(frame, secondary) else drawPath(frame, sky)
                drawCircle(detail, 4.5f, Offset(15f, 15f))
                clipPath(frame) { body(mountains, meadows, sun) }
            }
        }
        TogetherSymbol.Camera -> {
            val housing = rounded(2f, 10f, 46f, 42f, 9f)
            val lens = rounded(14f, 5f, 34f, 19f, 6f)
            val pink = tint(0xFFFF5787, 0xFFFF6B40)
            val apricot = glow(0xFFFFC657, 14f, 41f, 23f)
            return {
                if (ink != null) drawPath(lens, ink) else drawPath(lens, pink)
                body(housing, pink, apricot)
                drawCircle(detail, 10f, Offset(24f, 25.5f))
                drawCircle(ink ?: Color(0xFFFF7777), 5.6f, Offset(24f, 25.5f))
                drawCircle(detail, 1.8f, Offset(37f, 17f))
            }
        }
    }
}

@Composable
internal fun EmptyState(symbol: TogetherSymbol, title: String, hint: String?, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Symbol(symbol, Modifier.padding(bottom = 8.dp).size(76.dp))
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        if (hint != null) Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
    }
}
