package together.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp

@Composable
internal fun VideoNoteScrubber(
    modifier: Modifier,
    dual: Boolean,
    legacyDual: Boolean,
    duration: Long,
    position: Long,
    animatedProgress: State<Float>,
    tint: Color,
    onPreview: (Long?) -> Unit,
    onSeek: (Long) -> Unit,
) {
    val preview by rememberUpdatedState(onPreview)
    val seek by rememberUpdatedState(onSeek)
    val latestPosition by rememberUpdatedState(position)
    fun positionAt(fraction: Float) = (duration * fraction.coerceIn(0f, 1f)).toLong().coerceAtMost(duration - 1)

    Canvas(
        modifier
            .pointerInput(duration, dual, legacyDual) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val ring = videoNoteRing(Size(size.width.toFloat(), size.height.toFloat()), dual, legacyDual, 5.dp.toPx())
                    var fraction = ring.nearestFraction(down.position, 20.dp.toPx()) ?: return@awaitEachGesture
                    // The sides of the track belong to scrubbing. The center still opens or pauses the note.
                    down.consume()
                    var moved = false
                    val startedAtThumb = (ring.positionAt(latestPosition.fractionOf(duration)) - down.position)
                        .getDistance() <= 16.dp.toPx()
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            if (!change.pressed) {
                                change.consume()
                                if (moved || !startedAtThumb) seek(positionAt(fraction))
                                break
                            }
                            change.consume()
                            if (moved || (change.position - down.position).getDistance() >= viewConfiguration.touchSlop) {
                                moved = true
                                fraction = ring.nearestFraction(change.position) ?: fraction
                                preview(positionAt(fraction))
                            }
                        }
                    } finally {
                        preview(null)
                    }
                }
            }
            .semantics {
                contentDescription = "перемотка видеосообщения"
                progressBarRangeInfo = ProgressBarRangeInfo(position.fractionOf(duration), 0f..1f)
                setProgress { onSeek(positionAt(it)); true }
            }
            .drawWithCache {
                val ring = videoNoteRing(size, dual, legacyDual, 5.dp.toPx())
                val path = ring.path
                val length = PathMeasure().apply { setPath(path, forceClosed = true) }
                val played = Path()
                val stroke = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                onDrawBehind {
                    val fraction = animatedProgress.value
                    drawPath(path, Color.Black.copy(alpha = .35f), style = stroke)
                    played.reset()
                    if (length.getSegment(0f, length.length * fraction, played)) drawPath(played, tint, style = stroke)
                    val thumb = ring.positionAt(fraction)
                    drawCircle(Color.Black.copy(alpha = .32f), 5.dp.toPx(), thumb)
                    drawCircle(tint, 4.dp.toPx(), thumb)
                }
            },
    ) { }
}

private fun videoNoteRing(size: Size, dual: Boolean, legacyDual: Boolean, inset: Float): NoteRing {
    val frame = if (dual) MainVideoNoteCircle.bounds(size) else Rect(Offset.Zero, size)
    return NoteRing(noteContour(frame.deflate(inset.coerceAtMost(frame.width.coerceAtMost(frame.height) / 4f)), legacyDual))
}

private class NoteRing(private val points: List<Offset>) {
    private val distances = FloatArray(points.size + 1)
    private val total: Float
    val path = Path().apply {
        moveTo(points.first().x, points.first().y)
        for (i in points.indices) {
            val next = points[(i + 1) % points.size]
            distances[i + 1] = distances[i] + (next - points[i]).getDistance()
            lineTo(next.x, next.y)
        }
        close()
    }

    init { total = distances.last() }

    fun positionAt(fraction: Float): Offset {
        val distance = total * fraction.coerceIn(0f, 1f)
        val index = (distances.indexOfFirst { it >= distance } - 1).coerceIn(0, points.lastIndex)
        val segment = distances[index + 1] - distances[index]
        val progress = if (segment > 0) (distance - distances[index]) / segment else 0f
        return points[index] + (points[(index + 1) % points.size] - points[index]) * progress
    }

    fun nearestFraction(point: Offset, tolerance: Float = Float.POSITIVE_INFINITY): Float? {
        if (total <= 0f) return null
        var best = tolerance * tolerance
        var fraction: Float? = null
        for (i in points.indices) {
            val start = points[i]
            val edge = points[(i + 1) % points.size] - start
            val delta = point - start
            val squared = edge.getDistanceSquared()
            if (squared <= 0f) continue
            val along = ((delta.x * edge.x + delta.y * edge.y) / squared).coerceIn(0f, 1f)
            val distance = (delta - edge * along).getDistanceSquared()
            if (distance < best) {
                best = distance
                fraction = (distances[i] + (distances[i + 1] - distances[i]) * along) / total
            }
        }
        return fraction
    }
}
