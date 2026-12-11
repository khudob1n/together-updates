package together.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import together.ControlShape

@Composable
internal fun SwipeToReply(enabled: Boolean, onReply: () -> Unit, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    val reply by rememberUpdatedState(onReply)
    val haptic = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val direction = if (rtl) 1f else -1f
    val threshold = with(LocalDensity.current) { 60.dp.toPx() }
    val limit = with(LocalDensity.current) { 80.dp.toPx() }
    var displacement by remember { mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf<Job?>(null) }
    val showHint by remember { derivedStateOf { displacement > 0f } }

    fun settle() {
        settling?.cancel()
        settling = scope.launch {
            Animatable(displacement).animateTo(0f, tween(190, easing = FastOutSlowInEasing)) {
                displacement = value
            }
        }
    }

    Box(modifier.pointerInput(enabled, haptic, direction, threshold, limit) {
        if (!enabled) return@pointerInput
        var crossedThreshold = false
        detectHorizontalDragGestures(
            onDragStart = {
                settling?.cancel()
                displacement = 0f
                crossedThreshold = false
            },
            onHorizontalDrag = { _, amount ->
                displacement = (displacement + amount * direction).coerceIn(0f, limit)
                if (!crossedThreshold && displacement >= threshold) {
                    crossedThreshold = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            },
            onDragCancel = ::settle,
            onDragEnd = {
                if (displacement >= threshold) reply()
                settle()
            },
        )
    }) {
        if (showHint) {
            val colors = MaterialTheme.colorScheme
            val ink = composerAccent()
            Canvas(
                Modifier.align(Alignment.CenterEnd).padding(end = 20.dp).size(34.dp)
                    .graphicsLayer {
                        alpha = (displacement / threshold).coerceIn(0f, 1f)
                        scaleX = if (rtl) -1f else 1f
                    }
                    .background(colors.secondaryContainer, ControlShape),
            ) {
                drawPath(Path().apply {
                    moveTo(size.width * .47f, size.height * .28f)
                    lineTo(size.width * .27f, size.height * .48f)
                    lineTo(size.width * .47f, size.height * .68f)
                    moveTo(size.width * .27f, size.height * .48f)
                    lineTo(size.width * .53f, size.height * .48f)
                    cubicTo(size.width * .67f, size.height * .48f, size.width * .74f, size.height * .57f,
                        size.width * .74f, size.height * .72f)
                }, ink, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        Box(Modifier.fillMaxWidth().graphicsLayer { translationX = displacement * direction }, content = content)
    }
}
