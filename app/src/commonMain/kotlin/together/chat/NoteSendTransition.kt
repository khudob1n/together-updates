package together.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal class NoteSendTransition(val message: ChatMessage, private val origin: Rect?) {
    val progress = Animatable(0f)
    var confirmedId by mutableStateOf<Long?>(null)
    var draft: ChatDraft? = null
    var preview by mutableStateOf<ChatAttachmentPreview?>(null)
    private var placed by mutableStateOf(false)

    suspend fun animate() {
        withTimeoutOrNull(150) { snapshotFlow { placed }.first { it } }
        progress.animateTo(1f, tween(385, easing = FastOutSlowInEasing))
    }

    fun motion(modifier: Modifier): Modifier = modifier.composed {
        var target by remember { mutableStateOf<Rect?>(null) }
        onGloballyPositioned { coordinates ->
            val point = coordinates.positionInRoot()
            val size = coordinates.size
            target = Rect(point.x, point.y, point.x + size.width, point.y + size.height)
            if (size.width > 0 && size.height > 0) placed = true
        }.graphicsLayer {
            val bounds = target
            val remaining = 1f - progress.value
            if (origin != null && bounds != null && bounds.width > 0f && bounds.height > 0f) {
                translationX = (origin.center.x - bounds.center.x) * remaining
                translationY = (origin.center.y - bounds.center.y) * remaining
                scaleX = 1f + (origin.width / bounds.width - 1f) * remaining
                val heightScale = if (message.attachment?.isVideoNote == true) {
                    origin.width / bounds.width
                } else origin.height / bounds.height
                scaleY = 1f + (heightScale - 1f) * remaining
            } else {
                translationY = 18.dp.toPx() * remaining
                scaleX = 1f - .12f * remaining
                scaleY = scaleX
            }
            alpha = if (origin != null && bounds == null) 0f else 1f - .75f * remaining
        }
    }
}
