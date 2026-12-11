package together.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.sqrt
import together.ControlShape

@Composable
internal fun VoiceNoteWidget(
    preview: ChatAttachmentPreview?,
    playing: Boolean,
    loading: Boolean,
    positionMillis: Long,
    onSeek: ((Long) -> Unit)?,
    rate: NotePlaybackRate,
    onRateChange: ((NotePlaybackRate) -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val accent = composerAccent()
    val duration = preview?.durationMillis ?: 0L
    val progress = positionMillis.fractionOf(duration)
    val animatedProgress = rememberPlaybackProgress(positionMillis, duration, playing && !loading, rate)
    val wave = preview?.waveform.orEmpty()
    val canSeek = duration > 0 && onSeek != null
    val seek by rememberUpdatedState(onSeek)

    Row(
        Modifier.widthIn(max = 246.dp).fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(Modifier.size(42.dp), shape = ControlShape, color = colors.primary, contentColor = colors.onPrimary) {
            Box(contentAlignment = Alignment.Center) {
                Crossfade(
                    targetState = if (loading) null else if (playing) ChatGlyph.Pause else ChatGlyph.Play,
                    animationSpec = tween(160),
                    label = "Voice playback action",
                ) { glyph ->
                    Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                        if (glyph == null) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = colors.onPrimary, strokeWidth = 2.dp)
                        } else ChatIcon(glyph, null)
                    }
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            var waveformModifier = Modifier.fillMaxWidth().height(26.dp)
            if (canSeek) {
                waveformModifier = waveformModifier
                    .pointerInput(duration) {
                        detectTapGestures { point ->
                            val percent = (point.x / size.width).coerceIn(0f, 1f)
                            seek?.invoke((duration * percent).toLong())
                        }
                    }
                    .semantics {
                        contentDescription = "позиция воспроизведения"
                        progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
                        setProgress {
                            seek?.invoke((duration * it.coerceIn(0f, 1f)).toLong())
                            true
                        }
                    }
            }
            Canvas(waveformModifier) {
                val count = wave.size.takeIf { it > 0 } ?: VoiceWaveformBars
                val step = size.width / count
                val stroke = (step * .56f).coerceAtMost(3.dp.toPx())
                val filled = animatedProgress.value * count
                val track = colors.onSurface.copy(alpha = .31f)
                for (bar in 0 until count) {
                    val peak = wave.getOrNull(bar)?.coerceIn(0f, 1f) ?: 0f
                    val height = size.height * (.10f + .78f * sqrt(peak))
                    val center = (bar + .5f) * step
                    val color = lerp(track, accent, (filled - bar).coerceIn(0f, 1f))
                    drawLine(color, Offset(center, (size.height - height) / 2f),
                        Offset(center, (size.height + height) / 2f), stroke, StrokeCap.Round)
                }
            }
            Text(
                when {
                    duration <= 0 -> "голосовое сообщение"
                    positionMillis > 0 -> "${noteTime(positionMillis)} / ${noteTime(duration)}"
                    else -> noteTime(duration)
                },
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }
        if (onRateChange != null) NoteSpeedButton(rate, onRateChange)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun VideoNoteWidget(
    preview: ChatAttachmentPreview?,
    active: Boolean,
    paused: Boolean,
    loading: Boolean,
    positionMillis: Long,
    open: (() -> Unit)?,
    onReaction: (() -> Unit)?,
    rate: NotePlaybackRate,
    onRateChange: ((NotePlaybackRate) -> Unit)?,
    dual: Boolean = false,
    legacyDual: Boolean = false,
    visualModifier: Modifier = Modifier,
    video: @Composable BoxScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = composerAccent()
    val duration = preview?.durationMillis ?: 0L
    val animatedProgress = rememberPlaybackProgress(positionMillis, duration, active && !paused && !loading, rate)
    val frame = preview?.frame
    val coverAlpha = animateFloatAsState(if (frame != null) 1f else 0f, tween(180), label = "Video cover")
    val noteSize by animateDpAsState(
        targetValue = if (dual) {
            if (active) 320.dp else 274.dp
        } else if (active) 296.dp else 228.dp,
        animationSpec = tween(280, easing = FastOutSlowInEasing),
        label = "Video note size",
    )
    val playbackActions = if (open == null) Modifier else Modifier.combinedClickable(
        interactionSource = null,
        indication = null,
        onClickLabel = if (active && !paused) "приостановить видеосообщение" else "воспроизвести видеосообщение",
        onLongClickLabel = "действия с сообщением",
        onLongClick = onReaction,
        onClick = open,
    )
    val shape = when {
        legacyDual -> LegacyDualVideoNoteShape
        dual -> DualVideoNoteShape
        else -> VideoNoteSquircleShape
    }
    Box(
        Modifier.size(noteSize).then(playbackActions).semantics { contentDescription = "видеосообщение" },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(noteSize - 12.dp).then(visualModifier).clip(shape).background(colors.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            if (frame != null) {
                Image(
                    frame,
                    contentDescription = null,
                    modifier = Modifier.matchParentSize().graphicsLayer { alpha = coverAlpha.value },
                    contentScale = ContentScale.Crop,
                )
            }
            video()
            if (active && !paused) {
                Box(Modifier.matchParentSize().drawWithCache {
                    val width = 2.5.dp.toPx()
                    val inset = width / 2f + 1.dp.toPx()
                    val frameBounds = if (dual) MainVideoNoteCircle.bounds(size) else Rect(Offset.Zero, size)
                    val bounds = frameBounds.deflate(inset)
                    val path = Path().apply {
                        if (legacyDual) {
                            addArc(bounds, -90f, 360f)
                            close()
                        } else {
                            addNoteSquircle(bounds)
                        }
                    }
                    val measure = PathMeasure().apply { setPath(path, forceClosed = false) }
                    val progressPath = Path()
                    onDrawBehind {
                        progressPath.reset()
                        if (measure.getSegment(0f, animatedProgress.value * measure.length, progressPath)) {
                            drawPath(progressPath, accent, style = Stroke(width, cap = StrokeCap.Round))
                        }
                    }
                })
            }
            AnimatedVisibility(
                visible = !active || paused || loading,
                enter = fadeIn(tween(160)) + scaleIn(tween(160), initialScale = .9f),
                exit = fadeOut(tween(150)) + scaleOut(tween(150), targetScale = .9f),
            ) {
                Surface(
                    Modifier.size(46.dp),
                    shape = ControlShape,
                    color = if (frame != null || active) Color.Black.copy(alpha = .55f) else colors.primary,
                    contentColor = Color.White,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Crossfade(loading, animationSpec = tween(140), label = "Video playback action") { waiting ->
                            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                                if (waiting) {
                                    CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                                } else ChatIcon(ChatGlyph.Play, null)
                            }
                        }
                    }
                }
            }
            if (duration > 0) {
                Surface(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp),
                    shape = CircleShape,
                    color = if (frame != null || active) Color.Black.copy(alpha = .66f) else colors.surface,
                    contentColor = if (frame != null || active) Color.White else colors.onSurface,
                ) {
                    Text(
                        noteTime(if (active) (duration - positionMillis).coerceAtLeast(0) else duration),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        if (onRateChange != null) {
            NoteSpeedButton(rate, onRateChange, Modifier.align(Alignment.TopEnd))
        }
    }
}

@Composable
private fun rememberPlaybackProgress(
    positionMillis: Long, duration: Long, playing: Boolean, rate: NotePlaybackRate,
): State<Float> {
    val target = positionMillis.fractionOf(duration)
    val progress = remember(duration) { Animatable(target) }
    var previousPosition by remember(duration) { mutableLongStateOf(positionMillis) }
    LaunchedEffect(playing, positionMillis, progress) {
        val step = positionMillis - previousPosition
        previousPosition = positionMillis
        if (playing && step in 1..(NotePositionIntervalMillis * 2 * rate.multiplier).toLong()) {
            progress.animateTo(target, tween(NotePositionIntervalMillis.toInt(), easing = LinearEasing))
        } else {
            progress.snapTo(target)
        }
    }
    return progress.asState()
}

@Composable
private fun NoteSpeedButton(rate: NotePlaybackRate, select: (NotePlaybackRate) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val rates = NotePlaybackRate.entries
    Surface(
        onClick = { select(rates[(rate.ordinal + 1) % rates.size]) },
        modifier = modifier.semantics { contentDescription = "сменить скорость. Сейчас ${rate.label}" },
        shape = ControlShape,
        color = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer,
    ) {
        Box(Modifier.padding(horizontal = 8.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
            Text(rate.label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        }
    }
}

private fun Long.fractionOf(duration: Long): Float =
    if (duration > 0) (toFloat() / duration).coerceIn(0f, 1f) else 0f

internal fun noteTime(millis: Long): String {
    val seconds = ((millis + 500) / 1_000).coerceAtLeast(0)
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
