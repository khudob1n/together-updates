package together.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import together.ControlShape
import together.screenEdgeFade
import together.ui.SquircleShape

@Composable
internal fun ChatPhotoAlbum(
    photos: List<ChatAttachment>,
    preview: (Int) -> ChatAttachmentPreview?,
    prepare: suspend (Int) -> ChatAttachmentPreview,
    open: (Int) -> Unit,
    react: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.widthIn(max = 264.dp).fillMaxWidth().padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        photos.indices.chunked(2).forEach { positions ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                positions.forEach { position ->
                    val frame by produceState(preview(position)?.frame, photos[position], position) {
                        try {
                            if (value == null) value = prepare(position).frame
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // Tapping the photo can retry a failed thumbnail download.
                        }
                    }
                    Box(
                        Modifier.weight(1f).height(if (positions.size == 1) 146.dp else 118.dp)
                            .clip(SquircleShape(12.dp))
                            .background(colors.secondaryContainer)
                            .combinedClickable(
                                onClickLabel = "открыть фото ${position + 1}",
                                onLongClickLabel = "выбрать реакцию",
                                onClick = { open(position) },
                                onLongClick = react,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        val photo = frame
                        if (photo == null) ChatIcon(ChatGlyph.Gallery, "фото ${position + 1}", composerAccent())
                        else Image(photo, "фото ${position + 1}", Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ChatVisualCard(
    attachment: ChatAttachment,
    preview: ChatAttachmentPreview?,
    opening: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val video = attachment.kind == ChatMediaKind.Video
    val frame = preview?.frame
    val aspect = frame?.let { it.width.toFloat() / it.height }?.coerceIn(.85f, 1.8f)
        ?: if (video) 16f / 9f else 4f / 3f
    Box(
        Modifier.widthIn(max = 264.dp).fillMaxWidth().then(modifier)
            .aspectRatio(aspect).background(colors.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (frame != null) {
            Image(frame, attachment.kind.label, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        }
        when {
            opening -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            video -> Surface(Modifier.size(46.dp), shape = CircleShape, color = Color.Black.copy(alpha = .58f),
                contentColor = Color.White) {
                Box(contentAlignment = Alignment.Center) { ChatIcon(ChatGlyph.Play, null) }
            }
            frame == null -> ChatIcon(ChatGlyph.Gallery, attachment.kind.label, composerAccent())
        }
        if (video && preview != null && preview.durationMillis > 0) {
            Surface(
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
                shape = CircleShape,
                color = Color.Black.copy(alpha = .65f),
                contentColor = Color.White,
            ) {
                Text(noteTime(preview.durationMillis), Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
internal fun ChatVisualViewer(
    draft: ChatDraft,
    initialPreview: ChatAttachmentPreview?,
    media: ChatMedia,
    close: () -> Unit,
    openFile: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val viewerBackground = lerp(Color(0xFF15161A), colors.primary, .09f)
    val video = draft.attachment.kind == ChatMediaKind.Video
    var preview by remember(draft) { mutableStateOf(initialPreview) }
    var loadingPhoto by remember(draft) { mutableStateOf(!video && initialPreview?.frame == null) }
    var failed by remember(draft) { mutableStateOf(false) }
    var paused by remember(draft) { mutableStateOf(false) }
    var ended by remember(draft) { mutableStateOf(false) }
    var position by remember(draft) { mutableLongStateOf(0) }
    var seek by remember(draft) { mutableStateOf<NoteSeekRequest?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { paused = true }
    LaunchedEffect(draft) {
        if (video && initialPreview != null) return@LaunchedEffect
        try {
            val detailed = media.inspectAttachment(draft, photoMaxDimension = 1600)
            if (detailed.frame != null || video) preview = detailed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Leave an existing thumbnail visible if loading a larger image fails.
        } finally {
            loadingPhoto = false
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(viewerBackground).safeDrawingPadding()) {
            Box(
                Modifier.fillMaxWidth().background(screenEdgeFade(viewerBackground))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Surface(
                    shape = ControlShape, color = Color.White.copy(alpha = .12f), contentColor = Color.White,
                ) {
                    IconButton(onClick = close) { ChatIcon(ChatGlyph.Close, "закрыть просмотр", Color.White) }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val frame = preview?.frame
                if (frame != null) {
                    if (video) Image(frame, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    else ZoomableChatPhoto(frame)
                }
                if (video && !ended && !failed) {
                    media.VideoNotePlayer(
                        draft, Modifier.matchParentSize(), paused, 1f,
                        position = { position = it },
                        finished = { if (it) ended = true else failed = true },
                        circle = false,
                        seek = seek,
                    )
                }
                if (loadingPhoto) CircularProgressIndicator(color = Color.White)
                if (failed || (!video && frame == null && !loadingPhoto)) {
                    TextButton(onClick = openFile) { Text("открыть файл", color = Color.White) }
                }
            }
            if (video && !failed) {
                val duration = preview?.durationMillis ?: 0L
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                        .background(Color.White.copy(alpha = .12f), ControlShape).padding(end = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = {
                        if (ended) {
                            position = 0
                            seek = null
                            paused = false
                            ended = false
                        } else paused = !paused
                    }) {
                        val playing = !paused && !ended
                        ChatIcon(if (playing) ChatGlyph.Pause else ChatGlyph.Play,
                            if (playing) "приостановить видео" else "воспроизвести видео", Color.White)
                    }
                    if (duration > 0) {
                        NoteSeekBar(
                            position = if (ended) duration else position,
                            duration = duration,
                            tint = Color.White,
                            onSeek = { point ->
                                if (ended) paused = true
                                position = point
                                seek = NoteSeekRequest(point)
                                ended = false
                            },
                            modifier = Modifier.weight(1f),
                        )
                        Text(noteTime(duration), color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomableChatPhoto(frame: ImageBitmap) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.fillMaxSize().clipToBounds()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, scale, _ ->
                    zoom = (zoom * scale).coerceIn(1f, 4f)
                    val xLimit = size.width * (zoom - 1f) / 2f
                    val yLimit = size.height * (zoom - 1f) / 2f
                    offset = Offset((offset.x + pan.x).coerceIn(-xLimit, xLimit),
                        (offset.y + pan.y).coerceIn(-yLimit, yLimit))
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    zoom = if (zoom == 1f) 2f else 1f
                    offset = Offset.Zero
                })
            },
    ) {
        Image(frame, "фото", Modifier.matchParentSize().graphicsLayer {
            scaleX = zoom
            scaleY = zoom
            translationX = offset.x
            translationY = offset.y
        }, contentScale = ContentScale.Fit)
    }
}
