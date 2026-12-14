package together.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

// Observe unhandled taps after children, without consuming text selection, buttons or scrolling.
@Composable
internal fun Modifier.dismissKeyboardOnBackgroundTap(): Modifier {
    val focus = LocalFocusManager.current
    return pointerInput(focus) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.isConsumed) return@awaitEachGesture
            val up = waitForUpOrCancellation() ?: return@awaitEachGesture
            if ((up.position - down.position).getDistance() <= viewConfiguration.touchSlop) {
                focus.clearFocus()
            }
        }
    }
}

@Composable
internal fun keyboardDismissIcon(source: InteractionSource): (@Composable () -> Unit)? =
    if (source.collectIsFocusedAsState().value) ({ KeyboardDismissButton() }) else null

@Composable
internal fun KeyboardDismissButton() {
    val focus = LocalFocusManager.current
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    IconButton(
        onClick = { focus.clearFocus() },
        modifier = Modifier.semantics { contentDescription = "Скрыть клавиатуру" },
    ) {
        Canvas(Modifier.size(24.dp)) {
            scale(size.width / 24f, size.height / 24f, Offset.Zero) {
                val stroke = Stroke(width = 1.7f, cap = StrokeCap.Round)
                drawRoundRect(ink, Offset(1.5f, 3f), Size(21f, 13f), CornerRadius(3f), style = stroke)
                for (y in 6..9 step 3) {
                    for (x in 6..18 step 3) drawCircle(ink, .86f, Offset(x.toFloat(), y + .5f))
                }
                drawLine(ink, Offset(8f, 12.5f), Offset(16f, 12.5f), stroke.width, stroke.cap)
                drawLine(ink, Offset(8f, 19f), Offset(12f, 22f), stroke.width, stroke.cap)
                drawLine(ink, Offset(12f, 22f), Offset(16f, 19f), stroke.width, stroke.cap)
            }
        }
    }
}
