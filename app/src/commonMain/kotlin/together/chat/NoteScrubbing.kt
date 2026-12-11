package together.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@Composable
internal fun Modifier.noteScrubbing(
    position: Long,
    duration: Long,
    onPreview: (Long?) -> Unit,
    onSeek: ((Long) -> Unit)?,
): Modifier {
    if (duration <= 0 || onSeek == null) return this
    val preview by rememberUpdatedState(onPreview)
    val seek by rememberUpdatedState(onSeek)
    fun Long.positionAt(fraction: Float) = (this * fraction.coerceIn(0f, 1f)).toLong().coerceAtMost(this - 1)

    return pointerInput(duration) {
        awaitEachGesture {
            val down = awaitFirstDown()
            var dragging = false
            fun target(x: Float) = duration.positionAt(x / size.width.coerceAtLeast(1))
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed) break
                    if (!change.pressed) {
                        if (dragging || change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                            change.consume()
                            seek(target(change.position.x))
                        }
                        break
                    }
                    if (!dragging) {
                        val delta = change.position - down.position
                        val horizontal = abs(delta.x)
                        val vertical = abs(delta.y)
                        if (vertical > viewConfiguration.touchSlop && vertical >= horizontal) break
                        dragging = horizontal > viewConfiguration.touchSlop
                    }
                    if (dragging) {
                        change.consume()
                        preview(target(change.position.x))
                    }
                }
            } finally {
                preview(null)
            }
        }
    }.semantics {
        contentDescription = "перемотка"
        progressBarRangeInfo = ProgressBarRangeInfo(position.fractionOf(duration), 0f..1f)
        setProgress {
            onSeek(duration.positionAt(it))
            true
        }
    }
}

@Composable
internal fun NoteSeekBar(
    position: Long,
    duration: Long,
    tint: Color,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var preview by remember(duration) { mutableStateOf<Long?>(null) }
    val displayed = preview ?: position
    Canvas(modifier.height(36.dp).noteScrubbing(displayed, duration, { preview = it }, onSeek)) {
        val inset = 5.dp.toPx()
        val start = Offset(inset, center.y)
        val end = Offset((size.width - inset).coerceAtLeast(inset), center.y)
        val played = Offset(start.x + (end.x - start.x) * displayed.fractionOf(duration), center.y)
        val stroke = 3.dp.toPx()
        drawLine(tint.copy(alpha = .24f), start, end, stroke, StrokeCap.Round)
        if (played.x > start.x) drawLine(tint, start, played, stroke, StrokeCap.Round)
        drawCircle(tint, radius = 4.dp.toPx(), center = played)
    }
}

internal fun Long.fractionOf(duration: Long): Float =
    if (duration > 0) (toFloat() / duration).coerceIn(0f, 1f) else 0f
