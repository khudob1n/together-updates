package together.chat

import androidx.compose.foundation.shape.GenericShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import together.ui.SquircleShape
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

internal data class VideoNoteCircle(val x: Float, val y: Float, val radius: Float) {
    fun bounds(size: Size): Rect = Rect(Offset(size.width * x, size.height * y), size.minDimension * radius)
}

internal val MainVideoNoteCircle = VideoNoteCircle(.405f, .607f, .39f)
internal val SecondaryVideoNoteCircle = VideoNoteCircle(.73f, .273f, .258f)
internal val VideoNoteSquircleShape = SquircleShape(200.dp)
internal val DualVideoNoteShape = GenericShape { size, _ ->
    addNoteSquircle(MainVideoNoteCircle.bounds(size))
    addNoteSquircle(SecondaryVideoNoteCircle.bounds(size))
}
internal val LegacyDualVideoNoteShape = GenericShape { size, _ ->
    addOval(MainVideoNoteCircle.bounds(size))
    addOval(SecondaryVideoNoteCircle.bounds(size))
}

internal fun recordingVideoNoteShape(dual: Float): Shape {
    if (dual <= 0f) return VideoNoteSquircleShape
    if (dual >= 1f) return DualVideoNoteShape
    return GenericShape { size, _ ->
        val main = VideoNoteCircle(
            .5f + (MainVideoNoteCircle.x - .5f) * dual,
            .5f + (MainVideoNoteCircle.y - .5f) * dual,
            .5f + (MainVideoNoteCircle.radius - .5f) * dual,
        )
        addNoteSquircle(main.bounds(size))
        val reveal = ((dual - .2f) / .8f).coerceIn(0f, 1f)
        if (reveal > 0f) {
            addNoteSquircle(SecondaryVideoNoteCircle.copy(radius = SecondaryVideoNoteCircle.radius * reveal).bounds(size))
        }
    }
}

private val circlePoints = List(128) { index ->
    val angle = 2 * PI * index / 128 - PI / 2
    Offset(cos(angle).toFloat(), sin(angle).toFloat())
}
private val squirclePoints = circlePoints.map { (x, y) ->
    Offset(sign(x) * sqrt(abs(x)), sign(y) * sqrt(abs(y)))
}

internal fun noteContour(bounds: Rect, circle: Boolean = false): List<Offset> =
    (if (circle) circlePoints else squirclePoints).map {
        Offset(bounds.center.x + it.x * bounds.width / 2f, bounds.center.y + it.y * bounds.height / 2f)
    }

internal fun Path.addNoteSquircle(bounds: Rect) {
    for ((index, point) in noteContour(bounds).withIndex()) {
        if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y)
    }
    close()
}

internal fun videoNoteStartupCover(image: ImageBitmap, dual: Boolean): ImageBitmap {
    val size = Size(image.width.toFloat(), image.height.toFloat())
    val circle = if (dual) MainVideoNoteCircle else VideoNoteCircle(.5f, .5f, .5f)
    val bounds = circle.bounds(size)
    // Sample inside the main circle to avoid bringing black margins into the cover.
    val side = (bounds.width * .66f).roundToInt().coerceIn(1, minOf(image.width, image.height))
    val offset = IntOffset(
        (bounds.center.x - side / 2f).roundToInt().coerceIn(0, image.width - side),
        (bounds.center.y - side / 2f).roundToInt().coerceIn(0, image.height - side),
    )
    val cover = ImageBitmap(14, 14)
    Canvas(cover).drawImageRect(
        image, srcOffset = offset, srcSize = IntSize(side, side),
        dstSize = IntSize(cover.width, cover.height), paint = Paint().apply { filterQuality = FilterQuality.High },
    )
    return cover
}
