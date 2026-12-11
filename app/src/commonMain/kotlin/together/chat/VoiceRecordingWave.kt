package together.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive
import together.screenEdgeFade
import kotlin.math.sqrt

@Composable
internal fun RecordingWave(media: ChatMedia, video: Boolean, started: Boolean, seconds: Int, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val accent = composerAccent()
    val fade = remember(colors.background) { screenEdgeFade(colors.background, horizontal = true) }
    val offset = remember { Animatable(0f) }
    val bars = 32
    var peaks by remember { mutableStateOf(List(bars + 1) { 0f }) }
    LaunchedEffect(media, video, started) {
        while (started && isActive) {
            val level = if (video) media.videoNoteRecordingLevel() else media.voiceRecordingLevel()
            peaks = peaks.drop(1) + (level.takeIf(Float::isFinite) ?: 0f).coerceIn(0f, 1f)
            offset.snapTo(0f)
            offset.animateTo(1f, tween(56, easing = LinearEasing))
        }
    }

    Box(modifier.height(48.dp)) {
        Canvas(Modifier.matchParentSize().padding(vertical = 5.dp)) {
            val step = size.width / bars
            val stroke = (step * .56f).coerceAtMost(3.dp.toPx())
            for ((index, peak) in peaks.withIndex()) {
                val x = (index + .5f - offset.value) * step
                if (x < 0 || x > size.width) continue
                val half = size.height * (.035f + .43f * sqrt(peak))
                drawLine(accent, Offset(x, center.y - half), Offset(x, center.y + half), stroke, StrokeCap.Round)
            }
        }
        Text(
            noteTime(seconds * 1_000L),
            Modifier.align(Alignment.CenterStart).background(fade).padding(start = 4.dp, end = 26.dp, top = 7.dp, bottom = 7.dp),
            style = MaterialTheme.typography.titleMedium,
            color = colors.error,
        )
    }
}
