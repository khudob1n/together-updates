package together.chat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@Composable
internal fun RecordingControl(
    video: Boolean,
    active: Boolean,
    locked: Boolean,
    enabled: Boolean,
    onSwitch: () -> Unit,
    onStart: (Boolean) -> Unit,
    onLock: () -> Unit,
    onCancel: () -> Unit,
    onRelease: () -> Unit,
    onStop: () -> Unit,
) {
    val tap by rememberUpdatedState { if (enabled) { if (locked) onStop() else if (!active) onSwitch() } }
    val hold by rememberUpdatedState { if (enabled && !active) onStart(false) }
    val lock by rememberUpdatedState(onLock)
    val cancel by rememberUpdatedState(onCancel)
    val release by rememberUpdatedState(onRelease)
    val acceptingGestures by rememberUpdatedState(enabled)
    val canStart by rememberUpdatedState(enabled && !active)
    val haptic = LocalHapticFeedback.current
    val colors = MaterialTheme.colorScheme

    Surface(
        modifier = Modifier.padding(vertical = 4.dp).size(48.dp)
            .semantics {
                role = Role.Button
                contentDescription = if (locked) "завершить запись" else if (video) "видеокружок" else "голосовое сообщение"
                if (enabled) {
                    onClick(label = if (locked) "завершить запись" else "переключить голос и видео") { tap(); true }
                    if (!active) onLongClick("начать запись без удержания") { onStart(true); true }
                }
            }
            .pointerInput(haptic) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (!acceptingGestures) return@awaitEachGesture
                    down.consume()
                    val tapped = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                            if (change == null || change.isConsumed) return@withTimeoutOrNull false
                            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                return@withTimeoutOrNull false
                            }
                            if (!change.pressed) {
                                change.consume()
                                return@withTimeoutOrNull true
                            }
                        }
                        @Suppress("UNREACHABLE_CODE")
                        false
                    }
                    if (tapped != null) {
                        if (tapped) tap()
                        return@awaitEachGesture
                    }
                    if (!canStart) return@awaitEachGesture
                    hold()
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    val cancelDistance = 72.dp.toPx()
                    val lockDistance = 60.dp.toPx()
                    var displacement = Offset.Zero
                    var completed = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            displacement += change.position - change.previousPosition
                            change.consume()
                            when {
                                displacement.x <= -cancelDistance && abs(displacement.x) >= abs(displacement.y) -> {
                                    cancel()
                                    completed = true
                                    break
                                }
                                displacement.y <= -lockDistance && abs(displacement.y) > abs(displacement.x) -> {
                                    lock()
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    completed = true
                                    break
                                }
                                !change.pressed -> {
                                    release()
                                    completed = true
                                    break
                                }
                            }
                        }
                    } finally {
                        if (!completed) cancel()
                    }
                }
            },
        shape = CircleShape,
        color = if (active) colors.error else if (video) colors.secondaryContainer else colors.surface,
        contentColor = if (active) colors.onError else if (video) colors.onSecondaryContainer else colors.onSurface,
    ) {
        Box(contentAlignment = Alignment.Center) {
            ChatIcon(if (locked) ChatGlyph.Stop else if (video) ChatGlyph.Video else ChatGlyph.Mic, null)
        }
    }
}
