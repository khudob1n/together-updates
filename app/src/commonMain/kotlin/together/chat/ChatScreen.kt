package together.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import together.ControlShape

@OptIn(ExperimentalUuidApi::class)
internal class ChatComposer {
    var text by mutableStateOf("")
        private set
    var attachment by mutableStateOf<ChatDraft?>(null)
        private set
    var requestId = Uuid.random().toString()
        private set
    var videoMode by mutableStateOf(false)

    fun updateText(value: String) {
        text = value.take(500)
        requestId = Uuid.random().toString()
    }

    fun attach(value: ChatDraft?) {
        attachment = value
        requestId = Uuid.random().toString()
    }
}

@Composable
internal fun ChatScreen(
    messages: List<ChatMessage>,
    topSpace: Dp,
    composer: ChatComposer,
    media: ChatMedia,
    shared: Boolean,
    send: suspend (String, ChatDraft?, String) -> Boolean,
    load: suspend (ChatMessage) -> ChatDraft,
    react: suspend (Long, String?) -> Boolean,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val scroll = rememberLazyListState()
    var sources by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Long?>(null) }
    var playing by remember { mutableStateOf<Long?>(null) }
    var opening by remember { mutableStateOf<Long?>(null) }
    var operation by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val videoMode = composer.videoMode
    var capture by remember { mutableStateOf<ChatCapture?>(null) }
    var captureJob by remember { mutableStateOf<Job?>(null) }
    var recordedSeconds by remember { mutableIntStateOf(0) }
    var videoPlayback by remember { mutableStateOf<Pair<Long, ChatDraft>?>(null) }

    fun cancelRecording() {
        val active = capture ?: return
        capture = null
        captureJob?.cancel()
        if (active.video) media.cancelVideoNote() else media.cancelVoice()
    }

    suspend fun sendDraft() {
        val text = composer.text.trim()
        val draft = composer.attachment
        if (draft != null) {
            media.stopVoice()
            playing = null
            videoPlayback = null
        }
        if (send(text, draft, composer.requestId)) {
            composer.updateText("")
            composer.attach(null)
        }
    }

    fun saveMessage() {
        operation = "отправляем…"
        error = null
        scope.launch {
            try {
                sendDraft()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.chatDescription("не удалось отправить сообщение")
            } finally {
                operation = null
            }
        }
    }

    fun startRecording(locked: Boolean) {
        if (capture != null || operation != null || opening != null) return
        val active = ChatCapture(videoMode, locked)
        error = null
        focus.clearFocus()
        media.stopVoice()
        playing = null
        videoPlayback = null
        recordedSeconds = 0
        capture = active
        captureJob = scope.launch {
            try {
                if (active.video) media.startVideoNote() else media.startVoice()
                active.started = TimeSource.Monotonic.markNow()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                cancelRecording()
                error = failure.chatDescription("не удалось начать запись")
            }
        }
    }

    fun stopRecording(sendImmediately: Boolean) {
        val active = capture ?: return
        val started = active.started
        if (started == null || started.elapsedNow().inWholeMilliseconds < 450) {
            cancelRecording()
            if (started != null) error = "запиши хотя бы полсекунды"
            return
        }
        capture = null
        operation = "сохраняем запись…"
        scope.launch {
            try {
                composer.attach(if (active.video) media.finishVideoNote() else media.finishVoice())
                if (sendImmediately) {
                    operation = "отправляем…"
                    sendDraft()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.chatDescription("не удалось сохранить запись")
            } finally {
                operation = null
            }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        cancelRecording()
        playing = null
        videoPlayback = null
        media.stopVoice()
    }
    DisposableEffect(media) {
        onDispose {
            media.cancelVoice()
            media.cancelVideoNote()
            media.stopVoice()
        }
    }
    val startTime = capture?.started
    val timeLimit = if (capture?.video == true) VideoNoteSecondsLimit else VoiceSecondsLimit
    LaunchedEffect(startTime) {
        if (startTime != null) {
            while (recordedSeconds < timeLimit) {
                delay(200)
                recordedSeconds = startTime.elapsedNow().inWholeSeconds.toInt().coerceAtMost(timeLimit)
            }
            stopRecording(sendImmediately = false)
        }
    }
    LaunchedEffect(messages.lastOrNull()?.id) {
        if (messages.isNotEmpty()) scroll.scrollToItem(messages.lastIndex)
    }

    fun choose(source: ChatMediaSource) {
        sources = false
        error = null
        operation = "открываем вложения…"
        focus.clearFocus()
        scope.launch {
            try {
                media.pick(source)?.let(composer::attach)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.chatDescription("не удалось открыть вложение")
            } finally {
                operation = null
            }
        }
    }

    fun open(draftId: Long, getDraft: suspend () -> ChatDraft) {
        if (opening != null || capture != null || operation != null) return
        val stop = playing == draftId || videoPlayback?.first == draftId
        media.stopVoice()
        playing = null
        videoPlayback = null
        if (stop) return
        error = null
        opening = draftId
        scope.launch {
            try {
                val draft = getDraft()
                if (draft.attachment.isVideoNote) {
                    videoPlayback = draftId to draft
                } else if (draft.attachment.kind == ChatMediaKind.Voice) {
                    playing = draftId
                    media.playVoice(draft) { playing = null }
                } else media.preview(draft)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                playing = null
                error = failure.chatDescription("не удалось открыть вложение")
            } finally {
                opening = null
            }
        }
    }

    fun setReaction(message: ChatMessage, emoji: String?) {
        selected = null
        scope.launch { react(message.id, emoji) }
    }

    fun videoFinished(id: Long, success: Boolean) {
        if (videoPlayback?.first != id) return
        videoPlayback = null
        if (!success) error = "не удалось воспроизвести видео"
    }

    val disabled = operation != null || capture != null
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty()) {
                Text(
                    if (shared) "пока нет сообщений" else "подключи партнёра, чтобы переписываться",
                    Modifier.align(Alignment.Center).padding(start = 24.dp, end = 24.dp, top = topSpace),
                    color = colors.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(), state = scroll,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topSpace, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
                ) {
                    items(messages, key = { it.id }) { message ->
                        val video = videoPlayback?.takeIf { it.first == message.id }?.second
                        ChatBubble(message, selected == message.id, playing == message.id, opening == message.id,
                            onOpen = { open(message.id) { load(message) } },
                            onSelect = { selected = message.id },
                            onDismiss = { selected = null },
                            react = { setReaction(message, it) },
                            video = {
                                if (video != null) {
                                    media.VideoNotePlayer(video, Modifier.matchParentSize()) {
                                        videoFinished(message.id, it)
                                    }
                                }
                            },
                        )
                    }
                }
            }
            capture?.takeIf { it.video }?.let { active ->
                Surface(
                    Modifier.align(Alignment.Center).padding(top = topSpace)
                        .size(192.dp).clip(CircleShape),
                    shape = CircleShape,
                    color = colors.secondaryContainer,
                    shadowElevation = 4.dp,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        media.VideoNoteCamera(Modifier.matchParentSize())
                        if (active.started == null) CircularProgressIndicator(Modifier.size(28.dp))
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val active = capture
            val status = when {
                active != null && active.started == null -> if (active.video) "включаем камеру…" else "включаем микрофон…"
                operation != null -> operation
                error != null -> error
                active == null && videoMode && composer.text.isBlank() && composer.attachment == null ->
                    "видеокружок · удерживай для записи"
                active == null && !shared && messages.isNotEmpty() -> "сообщения в этом чате видны только тебе"
                else -> null
            }
            status?.let {
                Text(it, Modifier.padding(horizontal = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (error == null) colors.onSurfaceVariant else colors.error,
                    style = MaterialTheme.typography.labelMedium)
            }
            composer.attachment?.let { draft ->
                val playingDraft = playing == DraftVoiceId || videoPlayback?.first == DraftVoiceId
                val openDraft: () -> Unit = { open(DraftVoiceId) { draft } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (draft.attachment.isVideoNote) {
                        VideoNote(open = openDraft, loading = opening == DraftVoiceId, onReaction = null) {
                            if (playingDraft) {
                                media.VideoNotePlayer(draft, Modifier.matchParentSize()) {
                                    videoFinished(DraftVoiceId, it)
                                }
                            }
                        }
                    } else {
                        AttachmentButton(draft.attachment, playingDraft, opening == DraftVoiceId,
                            Modifier.weight(1f), enabled = !disabled, open = openDraft)
                    }
                    ChatButton(ChatGlyph.Close, "убрать вложение", !disabled) {
                        if (playingDraft) {
                            media.stopVoice()
                            playing = null
                            videoPlayback = null
                        }
                        composer.attach(null)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (active != null) {
                    if (active.locked) {
                        ChatButton(ChatGlyph.Close, "отменить запись", enabled = true, onClick = ::cancelRecording)
                    }
                    Column(Modifier.weight(1f).padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            if (active.locked) "запись зафиксирована" else "свайп влево — отменить, вверх — закрепить",
                            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
                        )
                        Text(
                            "${recordedSeconds / 60}:${(recordedSeconds % 60).toString().padStart(2, '0')}",
                            style = MaterialTheme.typography.titleMedium, color = colors.error,
                        )
                    }
                } else {
                    Box {
                        ChatButton(ChatGlyph.Plus, "прикрепить файл", !disabled) { sources = true }
                        DropdownMenu(expanded = sources, onDismissRequest = { sources = false }) {
                            DropdownMenuItem(text = { Text("Фото и видео") }, onClick = { choose(ChatMediaSource.Library) })
                            DropdownMenuItem(text = { Text("Документ") }, onClick = { choose(ChatMediaSource.Documents) })
                        }
                    }
                    OutlinedTextField(
                        value = composer.text,
                        onValueChange = composer::updateText,
                        enabled = !disabled,
                        modifier = Modifier.weight(1f),
                        placeholder = { Text(if (composer.attachment == null) "сообщение" else "подпись") },
                        maxLines = 4,
                        shape = ControlShape,
                    )
                }
                if (composer.text.isBlank() && composer.attachment == null) {
                    RecordingControl(
                        video = videoMode,
                        active = active != null,
                        locked = active?.locked == true,
                        enabled = operation == null,
                        onSwitch = { composer.videoMode = !videoMode; error = null },
                        onStart = ::startRecording,
                        onLock = { capture?.locked = true },
                        onCancel = { if (capture?.locked != true) cancelRecording() },
                        onRelease = { if (capture?.locked != true) stopRecording(sendImmediately = true) },
                        onStop = { stopRecording(sendImmediately = false) },
                    )
                } else {
                    FilledIconButton(enabled = !disabled, onClick = ::saveMessage) {
                        ChatIcon(ChatGlyph.Send, "отправить")
                    }
                }
            }
        }
    }
}

private class ChatCapture(val video: Boolean, locked: Boolean) {
    var locked by mutableStateOf(locked)
    var started by mutableStateOf<TimeMark?>(null)
}

private const val DraftVoiceId = Long.MIN_VALUE

private fun Exception.chatDescription(fallback: String) = (this as? ChatMediaFailure)?.message ?: fallback

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatBubble(
    message: ChatMessage,
    selected: Boolean,
    playing: Boolean,
    loading: Boolean,
    onOpen: () -> Unit,
    onSelect: () -> Unit,
    onDismiss: () -> Unit,
    react: (String?) -> Unit,
    video: @Composable BoxScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ownReaction = message.reactions.firstOrNull { it.mine }?.emoji
    Box(Modifier.fillMaxWidth()) {
        Column(Modifier.align(if (message.mine) Alignment.CenterEnd else Alignment.CenterStart).widthIn(max = 295.dp)) {
            val videoNote = message.attachment?.isVideoNote == true
            if (videoNote) VideoNote(onOpen, loading, onSelect, video)
            if (!videoNote || message.text.isNotEmpty()) Surface(shape = ControlShape,
                color = if (message.mine) colors.secondaryContainer else colors.surface) {
                Column(Modifier.combinedClickable(
                    onClickLabel = if (message.attachment == null) "выбрать реакцию" else "открыть вложение",
                    onLongClickLabel = "выбрать реакцию",
                    onClick = if (message.attachment == null) onSelect else onOpen,
                    onLongClick = onSelect,
                )) {
                    if (!videoNote) message.attachment?.let { AttachmentLabel(it, playing, loading) }
                    if (message.text.isNotEmpty()) {
                        Text(message.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                    }
                }
            }
            if (message.reactions.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    message.reactions.forEach { reaction ->
                        FilterChip(
                            selected = reaction.mine,
                            onClick = { react(reaction.emoji.takeUnless { reaction.mine }) },
                            label = { Text("${reaction.emoji}  ${reaction.count}") },
                            modifier = Modifier.semantics {
                                contentDescription = "${chatReactions[reaction.emoji] ?: reaction.emoji}, ${reaction.count}"
                            },
                        )
                    }
                }
            }
            DropdownMenu(expanded = selected, onDismissRequest = onDismiss) {
                Row(Modifier.padding(horizontal = 6.dp)) {
                    chatReactions.forEach { (emoji, name) ->
                        IconButton(onClick = { react(emoji.takeUnless { ownReaction == it }) },
                            modifier = Modifier.semantics {
                                contentDescription = if (ownReaction == emoji) "убрать реакцию $name" else "реакция $name"
                            }) {
                            Text(emoji, style = MaterialTheme.typography.titleLarge)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoNote(
    open: () -> Unit,
    loading: Boolean,
    onReaction: (() -> Unit)?,
    video: @Composable BoxScope.() -> Unit,
) {
    Box(
        Modifier.size(156.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer)
            .combinedClickable(
                onClickLabel = "воспроизвести или остановить видеокружок",
                onLongClickLabel = "выбрать реакцию",
                onLongClick = onReaction,
                onClick = open,
            ).semantics { contentDescription = "видеокружок" },
        contentAlignment = Alignment.Center,
    ) {
        if (loading) CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
        else ChatIcon(ChatGlyph.Play, null)
        video()
    }
}

@Composable
private fun AttachmentButton(
    attachment: ChatAttachment, playing: Boolean, loading: Boolean, modifier: Modifier, enabled: Boolean, open: () -> Unit,
) {
    Surface(onClick = open, enabled = enabled, modifier = modifier, color = MaterialTheme.colorScheme.secondaryContainer) {
        AttachmentLabel(attachment, playing, loading)
    }
}

@Composable
private fun AttachmentLabel(attachment: ChatAttachment, playing: Boolean, loading: Boolean) {
    val voice = attachment.kind == ChatMediaKind.Voice
    Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            val glyph = when (attachment.kind) {
                ChatMediaKind.Voice -> if (playing) ChatGlyph.Stop else ChatGlyph.Play
                ChatMediaKind.Video -> ChatGlyph.Play
                ChatMediaKind.Photo, ChatMediaKind.Document -> ChatGlyph.File
            }
            ChatIcon(glyph, if (voice) if (playing) "остановить" else "воспроизвести" else null)
        }
        Column {
            Text(
                if (voice) attachment.kind.label else attachment.name,
                maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge,
            )
            if (!voice) {
                val size = (attachment.size + 1023) / 1024
                Text("${attachment.kind.label} · $size КБ", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun ChatButton(glyph: ChatGlyph, description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.padding(bottom = 4.dp)) {
        ChatIcon(glyph, description)
    }
}

internal enum class ChatGlyph { Plus, Close, Mic, Video, Send, Play, Stop, File }

@Composable
internal fun ChatIcon(glyph: ChatGlyph, description: String?) {
    val ink = LocalContentColor.current
    Canvas(Modifier.size(22.dp).semantics { if (description != null) contentDescription = description }) {
        val unit = size.width / 24
        val stroke = 2 * unit
        fun point(x: Int, y: Int) = Offset(x * unit, y * unit)
        fun line(x: Int, y: Int, endX: Int, endY: Int) =
            drawLine(ink, point(x, y), point(endX, endY), stroke, StrokeCap.Round)
        when (glyph) {
            ChatGlyph.Plus -> { line(5, 12, 19, 12); line(12, 5, 12, 19) }
            ChatGlyph.Close -> { line(6, 6, 18, 18); line(18, 6, 6, 18) }
            ChatGlyph.Send -> { line(12, 20, 12, 4); line(6, 10, 12, 4); line(12, 4, 18, 10) }
            ChatGlyph.Mic -> {
                drawRoundRect(ink, point(9, 2), Size(6 * unit, 12 * unit), CornerRadius(3 * unit))
                drawArc(ink, 0f, 180f, false, point(5, 5), Size(14 * unit, 14 * unit),
                    style = Stroke(stroke, cap = StrokeCap.Round))
                line(12, 19, 12, 22)
            }
            ChatGlyph.Video -> {
                drawRoundRect(ink, point(3, 6), Size(13 * unit, 12 * unit), CornerRadius(2 * unit), style = Stroke(stroke))
                line(16, 10, 21, 7)
                line(21, 7, 21, 17)
                line(21, 17, 16, 14)
            }
            ChatGlyph.Play -> drawPath(Path().apply {
                moveTo(7 * unit, 4 * unit); lineTo(21 * unit, 12 * unit); lineTo(7 * unit, 20 * unit); close()
            }, ink)
            ChatGlyph.Stop -> drawRoundRect(ink, point(5, 5), Size(14 * unit, 14 * unit), CornerRadius(2 * unit))
            ChatGlyph.File -> {
                drawRoundRect(ink, point(5, 3), Size(14 * unit, 18 * unit), CornerRadius(2 * unit), style = Stroke(stroke))
                line(9, 10, 15, 10); line(9, 15, 15, 15)
            }
        }
    }
}
