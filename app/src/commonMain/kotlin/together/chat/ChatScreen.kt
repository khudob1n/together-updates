package together.chat

import together.ui.TogetherSymbol
import together.ui.EmptyState
import together.ui.ModalButton
import together.ui.TogetherModal
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import together.ControlShape
import together.screenEdgeFade
import together.ui.SquircleShape

@OptIn(ExperimentalUuidApi::class)
internal class ChatComposer {
    val input = TextFieldState()
    val editInput = TextFieldState()
    var replyTo by mutableStateOf<ChatMessage?>(null)
    var editing by mutableStateOf<ChatMessage?>(null)
    var attachments by mutableStateOf(emptyList<ChatDraft>())
        private set
    val attachment get() = attachments.singleOrNull()
    var videoMode by mutableStateOf(false)
    var backCamera by mutableStateOf(false)
    var dualVideo by mutableStateOf(false)
    var videoTorch by mutableStateOf(false)
    var playbackRate by mutableStateOf(NotePlaybackRate.Normal)
    var videoPreviewCover: ImageBitmap? = null
    private data class PendingRequest(val caption: String, val drafts: List<ChatDraft>, val replyTo: Long?, val id: String)
    private var pendingRequest: PendingRequest? = null

    fun requestId(caption: String, drafts: List<ChatDraft>, replyTo: Long?): String =
        pendingRequest?.takeIf { it.caption == caption && it.drafts == drafts && it.replyTo == replyTo }?.id
            ?: Uuid.random().toString().also { pendingRequest = PendingRequest(caption, drafts, replyTo, it) }

    fun attach(value: ChatDraft?) {
        attachments = listOfNotNull(value)
        pendingRequest = null
    }

    fun addAttachments(drafts: List<ChatDraft>, caption: String) {
        attachments = attachments + drafts
        if (input.text.toString() != caption) input.edit { replace(0, length, caption) }
    }

    fun removeAttachment(draft: ChatDraft) {
        if (pendingRequest?.drafts?.any { it === draft } == true) pendingRequest = null
        attachments = attachments.filterNot { it === draft }
    }

    fun clearSentText(text: String) {
        if (input.text.toString() == text) input.edit { replace(0, length, "") }
        pendingRequest = null
    }
}

internal enum class ChatMessageAction(val apiAction: String) {
    Edit("message.edit"), Hide("message.hide"), Delete("message.delete")
}

@Composable
internal fun ChatScreen(
    messages: List<ChatMessage>,
    topSpace: Dp,
    bottomSpace: Dp,
    composer: ChatComposer,
    media: ChatMedia,
    shared: Boolean,
    chatVisible: Boolean,
    hasUnreadMessages: Boolean,
    partnerReadThrough: Long?,
    onViewLatest: (Long) -> Unit,
    send: suspend (String, List<ChatDraft>, String, Long?) -> ChatSendResult,
    sendRequest: (suspend (ChatRequest) -> Boolean)?,
    pickupTrips: Map<Long, PickupTrip>,
    openPickupRoute: (ChatMessage) -> Unit,
    showPartner: () -> Unit,
    pickPickupPoint: (PickupPoint?, (PickupPoint?) -> Unit) -> Unit,
    load: suspend (ChatMessage, Int) -> ChatDraft,
    react: suspend (Long, String?) -> Boolean,
    changeMessage: suspend (ChatMessageAction, Long, String?) -> Boolean,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val scroll = rememberLazyListState()
    val mediaStore = remember(media) { ChatMediaStore(media) }
    var sources by remember { mutableStateOf(false) }
    var creatingRequest by remember { mutableStateOf<ChatRequestKind?>(null) }
    var selected by remember { mutableStateOf<Long?>(null) }
    var deleting by remember { mutableStateOf<ChatMessage?>(null) }
    var playing by remember { mutableStateOf<Long?>(null) }
    var opening by remember { mutableStateOf<Long?>(null) }
    var openingJob by remember { mutableStateOf<Job?>(null) }
    var operation by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var capture by remember { mutableStateOf<ChatCapture?>(null) }
    var captureJob by remember { mutableStateOf<Job?>(null) }
    val recordingButton = remember { mutableStateOf<LayoutCoordinates?>(null) }
    val composerFocus = remember { FocusRequester() }
    var replyFocusRequest by remember { mutableIntStateOf(0) }
    var sendingNote by remember { mutableStateOf<NoteSendTransition?>(null) }
    var recordedSeconds by remember { mutableIntStateOf(0) }
    var videoPlayback by remember { mutableStateOf<Pair<Long, ChatDraft>?>(null) }
    var videoSeek by remember { mutableStateOf<NoteSeekRequest?>(null) }
    var paused by remember { mutableStateOf(false) }
    var positionMillis by remember { mutableLongStateOf(0) }
    var visualViewer by remember { mutableStateOf<VisualViewerItem?>(null) }
    val frontCameraSelected = !composer.backCamera && media.videoNoteCameras.hasFront

    LaunchedEffect(replyFocusRequest) {
        if (replyFocusRequest > 0) {
            withFrameNanos { }
            composerFocus.requestFocus()
        }
    }

    fun stopPlayback() {
        media.stopVoice()
        playing = null
        videoPlayback = null
        videoSeek = null
        paused = false
        positionMillis = 0
    }

    fun seekVoice(position: Long) {
        media.seekVoice(position)
        positionMillis = position
    }

    fun seekVideo(position: Long) {
        positionMillis = position
        videoSeek = NoteSeekRequest(position)
    }

    fun changeRate(rate: NotePlaybackRate) {
        composer.playbackRate = rate
        if (playing != null) media.setVoiceSpeed(rate.multiplier)
    }

    LaunchedEffect(playing, paused, opening) {
        if (playing != null && playing != opening) {
            positionMillis = media.voicePosition()
            while (!paused && isActive) {
                delay(NotePositionIntervalMillis)
                positionMillis = media.voicePosition()
            }
        }
    }

    LaunchedEffect(videoPlayback?.first) {
        val id = videoPlayback?.first ?: return@LaunchedEffect
        if (id == DraftNoteId) return@LaunchedEffect
        snapshotFlow { scroll.layoutInfo.visibleItemsInfo.any { it.key == id } }.first { !it }
        if (videoPlayback?.first == id) stopPlayback()
    }

    val previewDraft = composer.attachment?.takeIf { it.attachment.hasPreview }
    LaunchedEffect(previewDraft) {
        mediaStore.discardPreview(DraftNoteId)
        if (previewDraft != null) {
            mediaStore.prepare(DraftNoteId) { previewDraft }
            sendingNote?.takeIf { it.draft === previewDraft && it.preview?.frame == null }?.preview =
                mediaStore.preview(DraftNoteId)
        }
    }
    LaunchedEffect(sendingNote) {
        val note = sendingNote ?: return@LaunchedEffect
        scroll.requestScrollToItem(0)
        note.animate()
    }

    fun cancelRecording() {
        val active = capture ?: return
        active.lastVideoPreview?.let {
            active.previewFrame = it.image
            composer.videoPreviewCover = it.cover
        }
        capture = null
        captureJob?.cancel()
        if (active.video) media.cancelVideoNote() else media.cancelVoice()
    }

    suspend fun sendDraft(note: NoteSendTransition? = null) {
        val input = composer.input.text.toString()
        val text = input.trim()
        val replyId = composer.replyTo?.id
        val saved = composer.attachments
        if (saved.isNotEmpty()) stopPlayback()
        val photos = saved.filter { it.attachment.kind == ChatMediaKind.Photo }
        val batches = if (photos.size < 2) {
            saved.map { listOf(it) }
        } else {
            if (photos.size > ChatAlbumPhotoLimit) throw ChatMediaFailure("В альбоме может быть до $ChatAlbumPhotoLimit фото")
            val firstPhoto = saved.indexOfFirst { it.attachment.kind == ChatMediaKind.Photo }
            saved.mapIndexedNotNull { index, draft ->
                when {
                    index == firstPhoto -> photos
                    draft.attachment.kind != ChatMediaKind.Photo -> listOf(draft)
                    else -> null
                }
            }
        }
        val captionIndex = batches.indexOfFirst { it.size > 1 }.coerceAtLeast(0)
        for ((index, drafts) in batches.ifEmpty { listOf(emptyList()) }.withIndex()) {
            val caption = if (index == captionIndex) text else ""
            val reply = replyId.takeIf { index == captionIndex }
            val result = send(caption, drafts, composer.requestId(caption, drafts, reply), reply)
            if (!result.accepted) return
            note?.confirmedId = result.messageId
            if (index == captionIndex) {
                composer.clearSentText(input)
                if (composer.replyTo?.id == replyId) composer.replyTo = null
            }
            drafts.forEach(composer::removeAttachment)
        }
        if (note?.confirmedId != null) {
            snapshotFlow { note.progress.value }.first { it == 1f }
        }
    }

    fun saveMessage() {
        if (operation != null || (composer.input.text.isBlank() && composer.attachments.isEmpty())) return
        operation = "Отправляем…"
        error = null
        scope.launch {
            try {
                sendDraft()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.chatDescription("Не удалось отправить сообщение")
            } finally {
                operation = null
            }
        }
    }

    fun updateMessage(action: ChatMessageAction, id: Long, text: String? = null) {
        if (operation != null || capture != null) return
        operation = if (action == ChatMessageAction.Edit) "Сохраняем изменения…" else "Удаляем сообщение…"
        error = null
        scope.launch {
            try {
                if (changeMessage(action, id, text)) {
                    if (composer.editing?.id == id) composer.editing = null
                    if (action != ChatMessageAction.Edit && composer.replyTo?.id == id) composer.replyTo = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.chatDescription("Не удалось изменить сообщение")
            } finally {
                operation = null
            }
        }
    }

    fun beginEdit(message: ChatMessage) {
        selected = null
        composer.editInput.edit { replace(0, length, message.text) }
        composer.editing = message
    }

    suspend fun setRecordingTorch(active: ChatCapture, enabled: Boolean) {
        if (capture !== active) return
        if (frontCameraSelected) {
            composer.videoTorch = enabled
            return
        }
        active.changingCamera = true
        try {
            media.setVideoNoteTorch(enabled)
            if (capture === active) composer.videoTorch = enabled
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (capture === active) {
                if (enabled) composer.videoTorch = false
                error = failure.chatDescription("Не удалось включить вспышку")
            }
        } finally {
            active.changingCamera = false
        }
    }

    fun startRecording(video: Boolean, locked: Boolean) {
        if (capture != null || operation != null || opening != null) return
        val active = ChatCapture(video, locked, video && composer.dualVideo && media.videoNoteCameras.canRecordBoth,
            startupCover = composer.videoPreviewCover.takeIf { video })
        error = null
        focus.clearFocus()
        stopPlayback()
        recordedSeconds = 0
        capture = active
        captureJob = scope.launch {
            try {
                if (active.video) media.startVideoNote(composer.backCamera, active.dual) else media.startVoice()
                active.started = TimeSource.Monotonic.markNow()
                if (active.video && composer.videoTorch) setRecordingTorch(active, true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                cancelRecording()
                error = failure.chatDescription("Не удалось начать запись")
            }
        }
    }

    fun toggleVideoTorch() {
        val active = capture ?: return
        if (active.started != null && !active.changingCamera) {
            val enabled = !composer.videoTorch
            scope.launch { setRecordingTorch(active, enabled) }
        }
    }

    fun switchVideoCamera() {
        val active = capture ?: return
        if (active.started != null && !active.changingCamera) {
            active.changingCamera = true
            active.previewFrame = active.lastVideoPreview?.image
            active.switchingPreview = true
            scope.launch {
                try {
                    media.switchVideoNoteCamera()
                    composer.backCamera = !composer.backCamera
                    composer.videoTorch = false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (capture === active) error = failure.chatDescription("Не удалось переключить камеру")
                } finally {
                    active.switchingPreview = false
                    active.changingCamera = false
                }
            }
        }
    }

    fun toggleDualVideo() {
        val active = capture ?: return
        if (active.started == null || active.changingCamera) return
        val enabled = !active.dual
        active.changingCamera = true
        active.previewFrame = active.lastVideoPreview?.image
        active.switchingPreview = true
        scope.launch {
            try {
                media.setVideoNoteDual(enabled)
                if (capture === active) {
                    active.dual = enabled
                    if (enabled) active.recordedDual = true
                    composer.dualVideo = enabled
                    if (composer.videoTorch) setRecordingTorch(active, true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (capture === active) error = failure.chatDescription("Не удалось изменить режим камер")
            } finally {
                active.switchingPreview = false
                active.changingCamera = false
            }
        }
    }

    fun stopRecording() {
        val active = capture ?: return
        val started = active.started
        val duration = started?.elapsedNow()?.inWholeMilliseconds ?: 0L
        if (duration < 450) {
            cancelRecording()
            if (started != null) error = "Запиши хотя бы полсекунды"
            return
        }
        val source = if (active.video) active.origin else recordingButton.value
        val origin = source?.takeIf { it.isAttached }?.boundsInRoot()?.takeUnless { it.isEmpty }
        val lastFrame = active.lastVideoPreview
        active.previewFrame = lastFrame?.image
        if (lastFrame != null) composer.videoPreviewCover = lastFrame.cover
        val note = NoteSendTransition(
            ChatMessage(SendingNoteId, true, composer.input.text.toString().trim(),
                recordedNoteAttachment(active.video, size = 0, dual = active.recordedDual), replyTo = composer.replyTo?.id),
            origin,
        )
        note.preview = ChatAttachmentPreview(duration, frame = lastFrame?.takeIf { it.dual == active.recordedDual }?.image)
        sendingNote = note
        capture = null
        operation = "Сохраняем запись…"
        scope.launch {
            try {
                val draft = if (active.video) media.finishVideoNote() else media.finishVoice()
                note.draft = draft
                composer.attach(draft)
                operation = "Отправляем…"
                sendDraft(note)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.chatDescription("Не удалось сохранить запись")
            } finally {
                sendingNote = null
                operation = null
            }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        cancelRecording()
        stopPlayback()
    }
    DisposableEffect(chatVisible) {
        onDispose {
            if (chatVisible) {
                focus.clearFocus()
                sources = false
                creatingRequest = null
                selected = null
                deleting = null
                visualViewer = null
                openingJob?.cancel()
                cancelRecording()
                stopPlayback()
            }
        }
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
            stopRecording()
        }
    }
    val latest = messages.lastOrNull()
    val atLatest by remember(scroll) { derivedStateOf { !scroll.canScrollBackward } }
    val followLatest = remember(latest?.id) { atLatest }
    val incomingIds by rememberUpdatedState(remember(messages) {
        messages.filterNot { it.mine }.mapTo(mutableSetOf()) { it.id }
    })
    val onRead by rememberUpdatedState(onViewLatest)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val visibleReceiptHeight = with(LocalDensity.current) { 24.dp.roundToPx() }
    LaunchedEffect(latest?.id) {
        if (latest != null && (followLatest || latest.mine)) scroll.scrollToItem(0)
    }
    LaunchedEffect(lifecycle, scroll, chatVisible, visibleReceiptHeight) {
        if (chatVisible) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow {
                if (sources || creatingRequest != null || visualViewer != null) return@snapshotFlow null
                val info = scroll.layoutInfo
                val start = info.viewportStartOffset + info.beforeContentPadding
                val end = info.viewportEndOffset - info.afterContentPadding
                info.visibleItemsInfo.mapNotNull { item ->
                    val id = item.key as? Long ?: return@mapNotNull null
                    val visible = minOf(end, item.offset + item.size) - maxOf(start, item.offset)
                    id.takeIf { it in incomingIds && visible >= minOf(item.size, visibleReceiptHeight) }
                }
                    .maxOrNull()
            }.filterNotNull().collect { onRead(it) }
        }
    }

    fun open(
        draftId: Long, asFile: Boolean = false, position: Int = 0, startAt: Long = 0,
        getDraft: suspend () -> ChatDraft,
    ) {
        if (opening != null || capture != null || operation != null) return
        if (playing == draftId || videoPlayback?.first == draftId) {
            paused = !paused
            if (playing == draftId) media.pauseVoice(paused)
            return
        }
        stopPlayback()
        error = null
        opening = draftId
        openingJob = scope.launch {
            try {
                val draft = getDraft()
                if (draft.attachment.isVideoNote) {
                    videoPlayback = draftId to draft
                } else if (draft.attachment.kind == ChatMediaKind.Voice) {
                    positionMillis = startAt
                    playing = draftId
                    media.playVoice(draft, composer.playbackRate.multiplier, startAt) { if (playing == draftId) stopPlayback() }
                } else if (draft.attachment.isVisualMedia && !asFile) {
                    visualViewer = VisualViewerItem(draftId, draft, mediaStore.preview(draftId, position))
                } else media.preview(draft)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                stopPlayback()
                error = failure.chatDescription("Не удалось открыть вложение")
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
        stopPlayback()
        if (!success) error = "Не удалось воспроизвести видео"
    }

    val disabled = operation != null || capture != null
    val colors = MaterialTheme.colorScheme
    val transition = sendingNote
    val pendingNote = transition?.takeIf { it.confirmedId == null }
    val displayedMessages = if (pendingNote == null) messages else messages + pendingNote.message
    val messagesById by remember(messages) { derivedStateOf { messages.associateBy(ChatMessage::id) } }
    var composerHeight by remember { mutableIntStateOf(0) }
    val composerSpace = if (composerHeight == 0) 62.dp else with(LocalDensity.current) { composerHeight.toDp() }
    val controlsSpace = composerSpace + bottomSpace
    val composerFadeUp = remember(colors.background) { screenEdgeFade(colors.background, fromBottom = true) }
    val composerFadeDown = remember(colors.background) { screenEdgeFade(colors.background) }
    val composerBottomPadding = 6.dp
    val fadeBelowComposer = minOf(bottomSpace, 28.dp)
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            if (displayedMessages.isEmpty()) {
                EmptyState(
                    TogetherSymbol.Chat,
                    if (shared) "Начните разговор" else "Чат для двоих",
                    if (shared) null else "Подключите партнёра в профиле",
                    Modifier.align(Alignment.Center).padding(top = topSpace, bottom = controlsSpace),
                )
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(), state = scroll, reverseLayout = true,
                    contentPadding = PaddingValues(
                        top = topSpace, bottom = controlsSpace + 4.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
                ) {
                    items(displayedMessages.asReversed(), key = {
                        if (it.id == transition?.confirmedId) SendingNoteId else it.id
                    }) { message ->
                        val pending = message.id == SendingNoteId
                        val movingNote = transition?.takeIf { pending || it.confirmedId == message.id }
                        val hasPreview = message.attachment?.hasPreview == true
                        LaunchedEffect(message.id, hasPreview, pending) {
                            if (hasPreview && !pending) try {
                                mediaStore.prepare(message.id) { movingNote?.draft ?: load(message, 0) }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // Opening the message explicitly still retries the download.
                            }
                        }
                        val video = videoPlayback?.takeIf { it.first == message.id }?.second
                        val voiceActive = playing == message.id
                        val seekVoiceMessage: ((Long) -> Unit)? = if (pending || message.attachment?.kind != ChatMediaKind.Voice) null
                        else { position ->
                            if (voiceActive) seekVoice(position)
                            else open(message.id, startAt = position) { mediaStore.file(message.id) { load(message, 0) } }
                        }
                        val preview = movingNote?.preview ?: mediaStore.preview(message.id)
                        ChatBubble(
                            message = message,
                            pickupTrip = pickupTrips[message.id],
                            openPickupRoute = openPickupRoute,
                            showPartner = showPartner,
                            reply = message.replyTo?.let(messagesById::get),
                            onReplyJump = { replyId ->
                                val index = displayedMessages.asReversed().indexOfFirst { it.id == replyId }
                                if (index >= 0) scope.launch { scroll.animateScrollToItem(index) }
                            },
                            selected = selected == message.id,
                            playingVoice = voiceActive && !paused,
                            videoActive = video != null,
                            paused = paused,
                            loading = opening == message.id || (pending && preview?.frame == null),
                            preview = preview,
                            positionMillis = if (voiceActive || video != null) positionMillis else 0,
                            onSeekVoice = seekVoiceMessage,
                            onSeekVideo = if (video != null) ::seekVideo else null,
                            readByPartner = partnerReadThrough?.takeIf { message.mine && !pending }?.let { message.id <= it },
                            rate = composer.playbackRate,
                            onRateChange = if (voiceActive || video != null) ::changeRate else null,
                            onOpen = {
                                open(message.id) {
                                    if (hasPreview || message.photos.isNotEmpty()) {
                                        mediaStore.file(message.id) { load(message, 0) }
                                    } else load(message, 0)
                                }
                            },
                            album = {
                                ChatPhotoAlbum(
                                    message.photos,
                                    preview = { position -> mediaStore.preview(message.id, position) },
                                    prepare = { position ->
                                        mediaStore.prepare(message.id, position) { load(message, position) }
                                    },
                                    open = { position ->
                                        open(message.id, position = position) {
                                            mediaStore.file(message.id, position) { load(message, position) }
                                        }
                                    },
                                    react = { selected = message.id },
                                )
                            },
                            onSelect = { selected = message.id },
                            onDismiss = { selected = null },
                            react = { setReaction(message, it) },
                            onReply = {
                                if (capture == null && operation == null) {
                                    selected = null
                                    composer.editing = null
                                    composer.replyTo = message
                                    replyFocusRequest += 1
                                }
                            },
                            replyEnabled = capture == null && operation == null,
                            onEdit = { beginEdit(message) },
                            onDelete = {
                                selected = null
                                deleting = message
                            },
                            pending = pending,
                            modifier = movingNote?.motion(Modifier) ?: Modifier,
                            video = {
                                if (video != null) {
                                    media.VideoNotePlayer(video, Modifier.matchParentSize(), paused, composer.playbackRate.multiplier,
                                        position = { if (videoPlayback?.first == message.id) positionMillis = it },
                                        finished = { videoFinished(message.id, it) },
                                        circle = !video.attachment.isDualVideoNote, fill = true,
                                        seek = videoSeek,
                                    )
                                }
                            },
                        )
                    }
                }
            }
            JumpToNewMessages(
                visible = hasUnreadMessages && !atLatest && capture == null && transition == null,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = controlsSpace + 10.dp),
            ) {
                scope.launch { scroll.animateScrollToItem(0) }
            }
            val activeVideo = capture?.takeIf { it.video }
            if (activeVideo?.started != null && frontCameraSelected && composer.videoTorch) {
                Box(Modifier.matchParentSize().background(FrontCameraFlash))
            }
            AnimatedVisibility(
                visible = activeVideo != null,
                modifier = Modifier.align(Alignment.Center).padding(top = topSpace, bottom = bottomSpace + 112.dp),
                enter = fadeIn(tween(240)) + scaleIn(tween(325, easing = FastOutSlowInEasing), initialScale = .86f),
                exit = if (transition?.preview?.frame != null) fadeOut(tween(145))
                else fadeOut(tween(205)) + scaleOut(tween(225, easing = FastOutSlowInEasing), targetScale = .94f),
            ) {
                var previous by remember { mutableStateOf<ChatCapture?>(null) }
                SideEffect { if (activeVideo != null) previous = activeVideo }
                (activeVideo ?: previous)?.let {
                    RecordingPreview(it, closing = activeVideo == null, media = media)
                }
            }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .padding(bottom = bottomSpace - fadeBelowComposer)
                .drawBehind {
                    val fadeHeight = minOf((fadeBelowComposer + composerBottomPadding).toPx(), size.height)
                    inset(left = 0f, top = 0f, right = 0f, bottom = fadeHeight) { drawRect(composerFadeUp) }
                    inset(left = 0f, top = size.height - fadeHeight, right = 0f, bottom = 0f) {
                        drawRect(composerFadeDown)
                    }
                }
                .padding(bottom = fadeBelowComposer)
                .onSizeChanged { composerHeight = it.height }
                .padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = composerBottomPadding),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val active = capture
            val editing = composer.editing
            val status = when {
                transition != null -> null
                operation != null -> operation
                error != null -> error
                active == null && !shared && messages.isNotEmpty() -> "Сообщения в этом чате видны только тебе"
                else -> null
            }
            status?.let {
                Text(it, Modifier.padding(horizontal = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (error == null) colors.onSurfaceVariant else colors.error,
                    style = MaterialTheme.typography.labelMedium)
            }
            if (active == null) {
                val target = editing ?: composer.replyTo
                if (target != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        ReplyQuote(target, Modifier.weight(1f), title = if (editing != null) "Редактирование" else "Ответ")
                        ComposerButton(ChatGlyph.Close, if (editing != null) "Отменить правку" else "Отменить ответ", !disabled) {
                            if (editing != null) composer.editing = null else composer.replyTo = null
                        }
                    }
                }
            }
            if (editing == null && composer.attachments.size > 1) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    composer.attachments.forEach { draft ->
                        key(draft) {
                            Column(Modifier.width(108.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                DraftAttachmentThumbnail(media, draft, Modifier.fillMaxWidth().height(64.dp), !disabled) {
                                    open(DraftNoteId) { draft }
                                }
                                TextButton(enabled = !disabled, onClick = {
                                    stopPlayback()
                                    composer.removeAttachment(draft)
                                }) { Text("Убрать") }
                            }
                        }
                    }
                }
            }
            composer.attachment?.takeIf { transition == null && editing == null }?.let { draft ->
                val voiceActive = playing == DraftNoteId
                val videoActive = videoPlayback?.first == DraftNoteId
                val preview = mediaStore.preview(DraftNoteId)
                val position = if (voiceActive || videoActive) positionMillis else 0
                val openDraft: () -> Unit = { open(DraftNoteId) { draft } }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (draft.attachment.isVideoNote) {
                        VideoNoteWidget(
                            preview, videoActive, paused, opening == DraftNoteId, position, openDraft,
                            rate = composer.playbackRate, onRateChange = if (videoActive) ::changeRate else null,
                            onSeek = if (videoActive) ::seekVideo else null,
                            dual = draft.attachment.isDualVideoNote,
                            legacyDual = draft.attachment.isLegacyDualVideoNote,
                        ) {
                            if (videoActive) {
                                media.VideoNotePlayer(draft, Modifier.matchParentSize(), paused, composer.playbackRate.multiplier,
                                    position = { if (videoPlayback?.first == DraftNoteId) positionMillis = it },
                                    finished = { videoFinished(DraftNoteId, it) },
                                    circle = !draft.attachment.isDualVideoNote, fill = true,
                                    seek = videoSeek,
                                )
                            }
                        }
                    } else {
                        Surface(
                            onClick = openDraft, enabled = !disabled, modifier = Modifier.weight(1f),
                            shape = ControlShape, color = colors.secondaryContainer,
                        ) {
                            if (draft.attachment.kind == ChatMediaKind.Voice) {
                                VoiceNoteWidget(preview, voiceActive && !paused, opening == DraftNoteId, position,
                                    { point ->
                                        if (voiceActive) seekVoice(point)
                                        else open(DraftNoteId, startAt = point) { draft }
                                    }, composer.playbackRate,
                                    if (voiceActive) ::changeRate else null)
                            } else if (draft.attachment.isVisualMedia) {
                                ChatVisualCard(draft.attachment, preview, opening == DraftNoteId)
                            } else AttachmentLabel(draft.attachment, opening == DraftNoteId)
                        }
                    }
                    ComposerButton(ChatGlyph.Close, "Убрать вложение", !disabled) {
                        if (voiceActive || videoActive) stopPlayback()
                        composer.attach(null)
                    }
                }
            }
            if (active?.video == true && active.started != null) {
                val cameras = media.videoNoteCameras
                val dual = active.dual
                val canUseCamera = !active.changingCamera
                Row(
                    Modifier.align(Alignment.Start),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (cameras.canSwitch) {
                        VideoCameraButton(
                            VideoCameraGlyph.Switch,
                            if (composer.backCamera) "Переключить на переднюю камеру" else "Переключить на заднюю камеру",
                            enabled = canUseCamera,
                            onClick = ::switchVideoCamera,
                        )
                    }
                    if (frontCameraSelected || cameras.hasTorch) {
                        VideoCameraButton(
                            VideoCameraGlyph.Torch,
                            if (frontCameraSelected) "Подсветка экрана" else "Вспышка",
                            enabled = canUseCamera,
                            checked = composer.videoTorch,
                            onClick = ::toggleVideoTorch,
                        )
                    }
                    if (cameras.canRecordBoth) {
                        VideoCameraButton(VideoCameraGlyph.Dual, "Две камеры", enabled = canUseCamera, checked = dual,
                            onClick = ::toggleDualVideo)
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (active != null) {
                    ComposerButton(ChatGlyph.Close, "Отменить запись", enabled = true, onClick = ::cancelRecording)
                    RecordingWave(media, active.video, active.started != null, recordedSeconds, Modifier.weight(1f))
                } else if (editing != null) {
                    ComposerInput(composer.editInput, "Сообщение", Modifier.weight(1f), enabled = !disabled)
                } else {
                    ComposerButton(ChatGlyph.Attach, "Добавить вложение", !disabled) {
                        focus.clearFocus()
                        sources = true
                    }
                    ComposerInput(
                        composer.input,
                        if (composer.attachments.isEmpty()) "Сообщение" else "Подпись",
                        Modifier.weight(1f).focusRequester(composerFocus),
                    )
                }
                if (editing != null) {
                    val text = composer.editInput.text.toString().trim()
                    ComposerButton(ChatGlyph.Send, "Сохранить сообщение",
                        !disabled && text.isNotEmpty() && text != editing.text, primary = true) {
                        updateMessage(ChatMessageAction.Edit, editing.id, text)
                    }
                } else if (active != null || (composer.input.text.isBlank() && composer.attachments.isEmpty())) {
                    val video = active?.video ?: composer.videoMode
                    RecordingControl(
                        video = video,
                        active = active != null,
                        locked = active?.locked == true,
                        enabled = operation == null && opening == null && (active == null ||
                            (active.locked && active.started != null)),
                        onSwitch = { composer.videoMode = !video },
                        onStart = { locked -> startRecording(video, locked) },
                        onLock = { capture?.locked = true },
                        onCancel = { if (capture?.locked != true) cancelRecording() },
                        onRelease = { if (capture?.locked != true) stopRecording() },
                        onSend = ::stopRecording,
                        modifier = Modifier.onGloballyPositioned { recordingButton.value = it },
                    )
                } else {
                    ComposerButton(ChatGlyph.Send, "Отправить сообщение", !disabled, primary = true, onClick = ::saveMessage)
                }
            }
        }
    }
    visualViewer?.takeIf { chatVisible }?.let { item ->
        ChatVisualViewer(item.draft, item.preview, media, close = { visualViewer = null }, openFile = {
            visualViewer = null
            open(item.id, asFile = true) { item.draft }
        })
    }
    if (chatVisible && sources) ChatAttachmentSheet(
        media = media,
        initialCaption = composer.input.text.toString(),
        existingBytes = composer.attachments.sumOf { it.attachment.size },
        close = { sources = false },
        sendAttachments = { drafts, caption ->
            composer.addAttachments(drafts, caption)
            sources = false
            saveMessage()
        },
        openRequest = if (sendRequest == null) null else { kind ->
            sources = false
            creatingRequest = kind
        },
    )
    if (chatVisible && sendRequest != null) creatingRequest?.let { kind ->
        ChatRequestDialog(kind, close = { creatingRequest = null }, send = sendRequest, pickPoint = pickPickupPoint)
    }
    deleting?.takeIf { chatVisible }?.let { message ->
        val dismiss = { deleting = null }
        TogetherModal(
            "Удалить сообщение?", TogetherSymbol.Chat, dismiss, destructive = true,
            actions = { ModalButton("Отмена", dismiss, Modifier.fillMaxWidth(), secondary = true) },
        ) {
            ModalButton("Только у меня", {
                dismiss()
                updateMessage(ChatMessageAction.Hide, message.id)
            }, Modifier.fillMaxWidth(), secondary = true)
            if (message.mine) {
                ModalButton("У всех", {
                    dismiss()
                    updateMessage(ChatMessageAction.Delete, message.id)
                }, Modifier.fillMaxWidth(), destructive = true)
            }
        }
    }
}

@Composable
private fun JumpToNewMessages(visible: Boolean, modifier: Modifier, jump: () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn() + scaleIn(initialScale = .9f),
        exit = fadeOut() + scaleOut(targetScale = .9f),
    ) {
        ComposerButton(ChatGlyph.Down, "К новым сообщениям", enabled = true, primary = true, onClick = jump)
    }
}

private class ChatCapture(val video: Boolean, locked: Boolean, dual: Boolean, val startupCover: ImageBitmap?) {
    var locked by mutableStateOf(locked)
    var started by mutableStateOf<TimeMark?>(null)
    var changingCamera by mutableStateOf(false)
    var switchingPreview by mutableStateOf(false)
    var previewFrame by mutableStateOf<ImageBitmap?>(null)
    var lastVideoPreview: RecordedVideoPreview? = null
    var zoom = 1f
    var dual by mutableStateOf(dual)
    var recordedDual = dual
    var origin: LayoutCoordinates? = null
}

private data class RecordedVideoPreview(val image: ImageBitmap, val cover: ImageBitmap?, val dual: Boolean)

@Composable
private fun RecordingPreview(active: ChatCapture, closing: Boolean, media: ChatMedia) {
    val colors = MaterialTheme.colorScheme
    var entered by remember(active) { mutableStateOf(false) }
    LaunchedEffect(active) { entered = true }
    val dualProgress by animateFloatAsState(
        if (entered && active.dual) 1f else 0f,
        tween(285, easing = FastOutSlowInEasing),
        label = "Recording camera circles",
    )
    val shape = remember(dualProgress) { recordingVideoNoteShape(dualProgress) }
    val switching = active.switchingPreview
    var liveReady by remember(active) { mutableStateOf(false) }
    LaunchedEffect(active, closing, switching) {
        liveReady = false
        if (!closing && !switching) {
            while (!media.videoNotePreviewReady()) delay(24)
            liveReady = true
            delay(270)
            while (isActive) {
                media.videoNotePreviewFrame()?.let { frame ->
                    val dual = active.dual
                    active.lastVideoPreview = RecordedVideoPreview(frame,
                        runCatching { videoNoteStartupCover(frame, dual) }.getOrNull(), dual)
                }
                delay(500)
            }
        }
    }
    val showCover = closing || switching || !liveReady
    val coverAlpha by animateFloatAsState(
        if (showCover) 1f else 0f,
        if (showCover) snap() else tween(260, easing = FastOutSlowInEasing),
        label = "Recording camera crossfade",
    )
    val backdrop = remember(colors) {
        Brush.linearGradient(listOf(
            lerp(colors.secondaryContainer, colors.primary, .25f),
            colors.secondaryContainer,
            colors.surface,
        ))
    }
    Surface(
        Modifier.widthIn(max = 372.dp).fillMaxWidth(.96f).aspectRatio(1f)
            .pointerInput(active, media, closing) {
                if (!closing) detectTransformGestures { _, _, scale, _ ->
                    if (active.started != null && !active.changingCamera && scale != 1f) {
                        val zoom = (active.zoom * scale).coerceIn(1f, 4f)
                        if (zoom != active.zoom) {
                            active.zoom = zoom
                            media.setVideoNoteZoom(zoom)
                        }
                    }
                }
            },
        shape = shape,
        color = colors.secondaryContainer,
        shadowElevation = 4.dp,
    ) {
        Box(
            Modifier.fillMaxSize().onGloballyPositioned { if (!closing) active.origin = it },
            contentAlignment = Alignment.Center,
        ) {
            if (!closing) media.VideoNoteCamera(Modifier.matchParentSize())
            if (showCover || coverAlpha > 0f) {
                Box(Modifier.matchParentSize().graphicsLayer {
                    alpha = if (showCover) 1f else coverAlpha
                }.background(backdrop)) {
                    val heldFrame = active.previewFrame
                    if (heldFrame != null) {
                        Image(heldFrame, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                    } else {
                        active.startupCover?.let {
                            Image(it, null, Modifier.matchParentSize().blur(24.dp), contentScale = ContentScale.Crop)
                        }
                    }
                }
            }
            if (!closing && active.started == null) CircularProgressIndicator(Modifier.size(28.dp))
        }
    }
}

private const val DraftNoteId = Long.MIN_VALUE
private const val SendingNoteId = Long.MIN_VALUE + 1
private val FrontCameraFlash = Brush.verticalGradient(
    0f to Color(0xFFFFF8EE),
    .52f to Color.White,
    1f to Color(0xFFF3F8FF),
)

private data class VisualViewerItem(val id: Long, val draft: ChatDraft, val preview: ChatAttachmentPreview?)

private fun Exception.chatDescription(fallback: String) = (this as? ChatMediaFailure)?.message ?: fallback

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatBubble(
    message: ChatMessage,
    pickupTrip: PickupTrip?,
    openPickupRoute: (ChatMessage) -> Unit,
    showPartner: () -> Unit,
    reply: ChatMessage?,
    onReplyJump: (Long) -> Unit,
    selected: Boolean,
    playingVoice: Boolean,
    videoActive: Boolean,
    paused: Boolean,
    loading: Boolean,
    preview: ChatAttachmentPreview?,
    positionMillis: Long,
    onSeekVoice: ((Long) -> Unit)?,
    onSeekVideo: ((Long) -> Unit)?,
    readByPartner: Boolean?,
    rate: NotePlaybackRate,
    onRateChange: ((NotePlaybackRate) -> Unit)?,
    onOpen: () -> Unit,
    album: @Composable () -> Unit,
    onSelect: () -> Unit,
    onDismiss: () -> Unit,
    react: (String?) -> Unit,
    onReply: () -> Unit,
    replyEnabled: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    pending: Boolean,
    modifier: Modifier,
    video: @Composable BoxScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val touchConfig = LocalViewConfiguration.current
    val reactionTouchConfig = remember(touchConfig) {
        object : ViewConfiguration by touchConfig {
            override val longPressTimeoutMillis = minOf(touchConfig.longPressTimeoutMillis, 260L)
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides reactionTouchConfig) {
        Box(Modifier.fillMaxWidth()) {
            val attachment = message.attachment
            val videoNote = attachment?.isVideoNote == true
            val voice = attachment?.kind == ChatMediaKind.Voice
            val hasReactions = message.reactions.isNotEmpty()
            val inlineReactions = hasReactions && attachment == null && message.photos.isEmpty()
            val overlayReactions = hasReactions && !videoNote && !inlineReactions
            val rowActions = if (pending) Modifier else Modifier.combinedClickable(
                interactionSource = null,
                indication = null,
                onClickLabel = when {
                    voice -> if (playingVoice) "Приостановить голосовое" else "Воспроизвести голосовое"
                    videoNote -> if (videoActive && !paused) "Приостановить видеосообщение" else "Воспроизвести видеосообщение"
                    message.photos.isNotEmpty() -> "Открыть фотоальбом"
                    attachment == null -> "Действия с сообщением"
                    attachment.isVisualMedia -> "Открыть ${attachment.kind.label.replaceFirstChar(Char::lowercase)}"
                    else -> "Открыть вложение"
                },
                onLongClickLabel = "Действия с сообщением",
                onClick = if (attachment == null && message.photos.isEmpty()) onSelect else onOpen,
                onLongClick = onSelect,
            )
            SwipeToReply(
                enabled = replyEnabled && !pending && !selected,
                onReply = onReply,
                modifier = Modifier.fillMaxWidth().then(rowActions),
            ) {
                Column(Modifier.align(if (message.mine) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(horizontal = 16.dp).widthIn(max = if (videoNote) 328.dp else 295.dp)
                    .then(if (videoNote) Modifier else modifier)) {
                    if (videoNote) {
                        VideoNoteWidget(preview, videoActive, paused, loading, positionMillis,
                            open = null, rate = rate, onRateChange = onRateChange, onSeek = onSeekVideo,
                            dual = attachment?.isDualVideoNote == true,
                            legacyDual = attachment?.isLegacyDualVideoNote == true,
                            visualModifier = modifier, video = video)
                    }
                    if (!videoNote || message.text.isNotEmpty() || message.replyTo != null) Box {
                        Surface(
                            modifier = if (overlayReactions) Modifier.padding(bottom = 20.dp)
                                .widthIn(min = (message.reactions.size * 52 + 12).dp) else Modifier,
                            shape = ControlShape,
                            color = if (message.mine) colors.secondaryContainer else colors.surface,
                        ) {
                            Column(Modifier.padding(bottom = when {
                                overlayReactions -> 12.dp
                                videoNote && message.text.isEmpty() -> 6.dp
                                else -> 0.dp
                            })) {
                                message.replyTo?.let { replyId ->
                                    ReplyQuote(reply, Modifier.padding(start = 8.dp, end = 8.dp, top = 7.dp),
                                        onClick = if (reply == null) null else { { onReplyJump(replyId) } })
                                }
                                if (voice) VoiceNoteWidget(preview, playingVoice, loading, positionMillis, onSeekVoice, rate, onRateChange)
                                else if (message.photos.isNotEmpty()) album()
                                else if (attachment?.isVisualMedia == true) {
                                    val inset = if (attachment.kind == ChatMediaKind.Photo) {
                                        Modifier.padding(6.dp).clip(SquircleShape(12.dp))
                                    } else Modifier
                                    ChatVisualCard(attachment, preview, loading, inset)
                                }
                                else if (!videoNote && attachment != null) AttachmentLabel(attachment, loading)
                                val request = message.request
                                if (request != null) {
                                    ChatRequestWidget(request, message.mine, pickupTrip, showPartner) { openPickupRoute(message) }
                                } else if (message.text.isNotEmpty()) {
                                    val hasTime = message.sentAtMillis != null || message.receivedAtMillis != null || readByPartner != null
                                    val bottom = if (!videoNote && (hasTime || inlineReactions)) 3.dp else 10.dp
                                    Text(message.text, Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp,
                                        bottom = bottom))
                                }
                                if (inlineReactions) {
                                    Row(
                                        Modifier.align(Alignment.End).padding(start = 10.dp, end = 12.dp, bottom = 5.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        ChatReactionPills(message.reactions, Modifier, react, overlay = true, compact = true)
                                        MessageTime(message, pending, readByPartner, Modifier)
                                    }
                                } else if (!videoNote) {
                                    MessageTime(message, pending, readByPartner,
                                        Modifier.align(Alignment.End).padding(start = 12.dp, end = 12.dp, bottom = 6.dp))
                                }
                            }
                        }
                        if (overlayReactions) {
                            ChatReactionPills(message.reactions, Modifier.align(Alignment.BottomStart).padding(start = 6.dp),
                                react, overlay = true)
                        }
                    }
                    if (videoNote) {
                        if (hasReactions) {
                            ChatReactionPills(message.reactions, Modifier.align(if (message.mine) Alignment.End else Alignment.Start), react)
                        }
                        MessageTime(message, pending, readByPartner, Modifier.align(Alignment.End).padding(end = 4.dp, top = 1.dp))
                    }
                    if (!pending && selected) {
                        ChatReactionPicker(message.mine, message.reactions.firstOrNull { it.mine }?.emoji, onDismiss, react) {
                            ChatMessageMenuAction("Ответить", onReply)
                            if (message.mine && message.attachment == null && message.photos.isEmpty() && message.request == null) {
                                ChatMessageMenuAction("Редактировать", onEdit)
                            }
                            ChatMessageMenuAction("Удалить", onDelete, destructive = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplyQuote(message: ChatMessage?, modifier: Modifier, title: String = "Ответ на сообщение", onClick: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)),
        color = colors.primary.copy(alpha = .09f),
        shape = ControlShape,
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(title, color = composerAccent(), style = MaterialTheme.typography.labelSmall)
            val snippet = when {
                message == null -> "Сообщение недоступно"
                message.request != null -> message.request.summary()
                message.text.isNotBlank() -> message.text
                message.photos.isNotEmpty() -> "Фотоальбом"
                else -> message.attachment?.kind?.label ?: "Сообщение"
            }
            Text(snippet, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun MessageTime(message: ChatMessage, pending: Boolean, readByPartner: Boolean?, modifier: Modifier) {
    val time = message.sentAtMillis ?: message.receivedAtMillis
    val text = if (pending) "Отправляется…" else time?.let { millis ->
        val clock = remember(millis) { formatChatTime(millis) }
        if (message.sentAtMillis != null) clock else "Получено $clock"
    }
    if (text == null && readByPartner == null) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (text != null) Text(
            if (message.edited && !pending) "Изменено · $text" else text,
            modifier = if (pending) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
            color = MaterialTheme.colorScheme.outline,
            style = MaterialTheme.typography.labelSmall,
        )
        if (readByPartner != null) {
            val tint = if (readByPartner) composerAccent() else MaterialTheme.colorScheme.outline
            Canvas(Modifier.size(17.dp, 13.dp).semantics {
                val receipt = if (readByPartner) "Прочитано" else "Отправлено"
                if (message.request is ChatRequest.Pickup) stateDescription = receipt else contentDescription = receipt
            }) {
                val mark = Path().apply {
                    moveTo(size.width * .11f, size.height * .55f)
                    lineTo(size.width * .30f, size.height * .75f)
                    lineTo(size.width * .69f, size.height * .28f)
                    if (readByPartner) {
                        moveTo(size.width * .51f, size.height * .69f)
                        lineTo(size.width * .57f, size.height * .75f)
                        lineTo(size.width * .94f, size.height * .28f)
                    }
                }
                drawPath(mark, tint, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

@Composable
private fun AttachmentLabel(attachment: ChatAttachment, loading: Boolean) {
    Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            val glyph = when (attachment.kind) {
                ChatMediaKind.Voice, ChatMediaKind.Video -> ChatGlyph.Play
                ChatMediaKind.Photo -> ChatGlyph.Gallery
                ChatMediaKind.Document -> ChatGlyph.File
            }
            ChatIcon(glyph, null)
        }
        Column {
            Text(
                attachment.name,
                maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge,
            )
            val size = (attachment.size + 1023) / 1024
            Text("${attachment.kind.label} · $size КБ", color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall)
        }
    }
}
