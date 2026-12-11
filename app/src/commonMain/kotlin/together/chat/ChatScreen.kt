package together.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    var recording by remember { mutableStateOf(false) }
    var recordedSeconds by remember { mutableIntStateOf(0) }

    fun stopRecording() {
        recording = false
        operation = "сохраняем запись…"
        scope.launch {
            try {
                composer.attach(media.finishVoice())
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
        if (recording) {
            recording = false
            media.cancelVoice()
        }
        playing = null
        media.stopVoice()
    }
    DisposableEffect(media) {
        onDispose {
            media.cancelVoice()
            media.stopVoice()
        }
    }
    LaunchedEffect(recording) {
        if (recording) {
            recordedSeconds = 0
            repeat(VoiceSecondsLimit) {
                delay(1_000)
                recordedSeconds++
            }
            stopRecording()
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

    fun open(draftId: Long, voice: Boolean, getDraft: suspend () -> ChatDraft) {
        if (opening != null || recording || operation != null) return
        val stop = playing == draftId
        media.stopVoice()
        playing = null
        if (stop) return
        error = null
        opening = draftId
        scope.launch {
            try {
                val draft = getDraft()
                if (voice) {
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

    val disabled = operation != null || recording
    Column(Modifier.fillMaxSize().imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (messages.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(top = topSpace)) {
                Text(
                    if (shared) "пока нет сообщений" else "подключи партнёра, чтобы переписываться",
                    Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), state = scroll,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topSpace, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
            ) {
                items(messages, key = { it.id }) { message ->
                    ChatBubble(message, selected == message.id, playing == message.id, opening == message.id,
                        onOpen = { open(message.id, message.attachment?.kind == ChatMediaKind.Voice) { load(message) } },
                        onSelect = { selected = message.id },
                        onDismiss = { selected = null },
                        react = { setReaction(message, it) })
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val status = when {
                recording -> "запись ${recordedSeconds / 60}:${(recordedSeconds % 60).toString().padStart(2, '0')}"
                operation != null -> operation
                error != null -> error
                !shared && messages.isNotEmpty() -> "сообщения в этом чате видны только тебе"
                else -> null
            }
            status?.let {
                Text(it, Modifier.padding(horizontal = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (error == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelMedium)
            }
            composer.attachment?.let { draft ->
                Surface(shape = ControlShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AttachmentButton(draft.attachment, playing == DraftVoiceId, opening == DraftVoiceId,
                            Modifier.weight(1f), enabled = !disabled) {
                            open(DraftVoiceId, draft.attachment.kind == ChatMediaKind.Voice) { draft }
                        }
                        ChatButton(ChatGlyph.Close, "убрать вложение", !disabled) {
                            if (playing == DraftVoiceId) {
                                media.stopVoice()
                                playing = null
                            }
                            composer.attach(null)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                if (recording) {
                    TextButton(onClick = {
                        recording = false
                        media.cancelVoice()
                    }) { Text("отменить") }
                    Spacer(Modifier.weight(1f))
                    FilledTonalButton(onClick = ::stopRecording, shape = ControlShape) { Text("завершить запись") }
                } else {
                    Box {
                        ChatButton(ChatGlyph.Plus, "прикрепить файл", !disabled) { sources = true }
                        DropdownMenu(expanded = sources, onDismissRequest = { sources = false }) {
                            DropdownMenuItem(text = { Text("Фото и видео") }, onClick = { choose(ChatMediaSource.Library) })
                            DropdownMenuItem(text = { Text("Записать видео") }, onClick = { choose(ChatMediaSource.Camera) })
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
                    if (composer.text.isBlank() && composer.attachment == null) {
                        ChatButton(ChatGlyph.Mic, "записать голосовое сообщение", !disabled) {
                            error = null
                            operation = "включаем микрофон…"
                            focus.clearFocus()
                            media.stopVoice()
                            playing = null
                            scope.launch {
                                try {
                                    media.startVoice()
                                    recordedSeconds = 0
                                    recording = true
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (failure: Exception) {
                                    error = failure.chatDescription("не удалось включить микрофон")
                                } finally {
                                    operation = null
                                }
                            }
                        }
                    } else {
                        FilledIconButton(
                            enabled = !disabled,
                            onClick = {
                                val text = composer.text.trim()
                                val draft = composer.attachment
                                operation = "отправляем…"
                                error = null
                                if (draft != null) {
                                    media.stopVoice()
                                    playing = null
                                }
                                scope.launch {
                                    try {
                                        if (send(text, draft, composer.requestId)) {
                                            composer.updateText("")
                                            composer.attach(null)
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        error = failure.chatDescription("не удалось отправить сообщение")
                                    } finally {
                                        operation = null
                                    }
                                }
                            },
                        ) { ChatIcon(ChatGlyph.Send, "отправить") }
                    }
                }
            }
        }
    }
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
) {
    val colors = MaterialTheme.colorScheme
    val ownReaction = message.reactions.firstOrNull { it.mine }?.emoji
    Box(Modifier.fillMaxWidth()) {
        Column(Modifier.align(if (message.mine) Alignment.CenterEnd else Alignment.CenterStart).widthIn(max = 295.dp)) {
            Surface(shape = ControlShape, color = if (message.mine) colors.secondaryContainer else colors.surface) {
                Column(Modifier.combinedClickable(
                    onClickLabel = if (message.attachment == null) "выбрать реакцию" else "открыть вложение",
                    onLongClickLabel = "выбрать реакцию",
                    onClick = if (message.attachment == null) onSelect else onOpen,
                    onLongClick = onSelect,
                )) {
                    message.attachment?.let { AttachmentLabel(it, playing, loading) }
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

private enum class ChatGlyph { Plus, Close, Mic, Send, Play, Stop, File }

@Composable
private fun ChatIcon(glyph: ChatGlyph, description: String?) {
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
