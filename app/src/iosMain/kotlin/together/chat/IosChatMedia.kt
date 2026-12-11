package together.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.jetbrains.compose.resources.decodeToImageBitmap
import platform.Foundation.*
import platform.UIKit.UIView
import platform.posix.memcpy
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.io.encoding.Base64

class ChatPickedFile(val path: String, val name: String, val mime: String)

@OptIn(ExperimentalForeignApi::class)
interface AttachmentCameraIos {
    fun open(video: Boolean, front: Boolean, result: (String?) -> Unit)
    fun makePreview(): UIView
    fun takePhoto(limit: Int, result: (ChatPickedFile?, String?) -> Unit)
    fun recordVideo(limit: Int, started: () -> Unit, result: (ChatPickedFile?, String?) -> Unit)
    fun stopVideo()
    fun close()
}

@OptIn(ExperimentalForeignApi::class)
interface ChatMediaIos {
    fun pick(source: String, limit: Int, result: (ChatPickedFile?, String?) -> Unit)
    fun requestGalleryAccess(result: (String?) -> Unit)
    fun galleryPage(offset: Int, limit: Int): String
    fun requestGalleryThumbnail(id: String, result: (String?) -> Unit)
    fun pickGalleryItem(id: String, limit: Int, result: (ChatPickedFile?, String?) -> Unit)
    fun makeAttachmentCamera(): AttachmentCameraIos
    fun startVoice(limitSeconds: Int, result: (String?) -> Unit)
    fun voiceRecordingLevel(): Float
    fun finishVoice(): ChatPickedFile?
    fun cancelVoice()
    fun supportsVideoNoteCameraSwitch(): Boolean
    fun supportsFrontVideoNoteCamera(): Boolean
    fun supportsDualVideoNote(): Boolean
    fun supportsVideoNoteTorch(): Boolean
    fun startVideoNote(limitSeconds: Int, limitBytes: Int, back: Boolean, dual: Boolean, result: (String?) -> Unit)
    fun switchVideoNoteCamera(result: (String?) -> Unit)
    fun setVideoNoteDual(enabled: Boolean, result: (String?) -> Unit)
    fun setVideoNoteTorch(enabled: Boolean, result: (String?) -> Unit)
    fun setVideoNoteZoom(ratio: Float)
    fun finishVideoNote(result: (ChatPickedFile?, String?) -> Unit)
    fun cancelVideoNote()
    fun videoNotePreviewReady(): Boolean
    fun videoNoteRecordingLevel(): Float
    fun videoNotePreviewFrame(): NSData?
    fun makeVideoNoteCamera(): UIView
    fun makeVideoNotePlayer(path: String, circle: Boolean, fill: Boolean, legacyDual: Boolean, finished: (String?) -> Unit): UIView
    fun updateVideoNotePlayer(view: UIView, paused: Boolean, speed: Float)
    fun videoNotePosition(view: UIView): Long
    fun seekVideoNote(view: UIView, positionMillis: Long)
    fun stopVideoNotePlayer(view: UIView)
    fun playVoice(path: String, speed: Float, startAtMillis: Long, finished: () -> Unit): Boolean
    fun setVoiceSpeed(speed: Float)
    fun pauseVoice(paused: Boolean)
    fun voicePosition(): Long
    fun seekVoice(positionMillis: Long)
    fun stopVoice()
    fun inspectNote(path: String, video: Boolean, waveformBars: Int, result: (String?) -> Unit)
    fun inspectPhoto(path: String, maxDimension: Int, result: (String?) -> Unit)
    fun preview(path: String, finished: (String?) -> Unit)
}

@OptIn(ExperimentalForeignApi::class)
internal class IosChatMedia(private val native: ChatMediaIos) : ChatMedia {
    private var playingFolder: String? = null

    override suspend fun pick(source: ChatMediaSource): ChatDraft? {
        val file = suspendCancellableCoroutine<ChatPickedFile?> { continuation ->
            native.pick(source.name, ChatFileLimit) { picked, error ->
                if (!continuation.isActive) picked?.let { remove(it.path) }
                else if (error == null) continuation.resume(picked)
                else continuation.resumeWithException(ChatMediaFailure(error))
            }
        } ?: return null
        return readPicked(file, source)
    }

    override suspend fun openGallery(): Boolean = suspendCancellableCoroutine { continuation ->
        native.requestGalleryAccess { error ->
            if (continuation.isActive) continuation.resume(error == null)
        }
    }

    override suspend fun galleryPage(offset: Int, limit: Int): List<ChatGalleryItem> = withContext(Dispatchers.Default) {
        Json.parseToJsonElement(native.galleryPage(offset, limit)).jsonArray.mapNotNull { item ->
            val row = item.jsonObject
            val id = row["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            ChatGalleryItem(id, row.getValue("video").jsonPrimitive.boolean)
        }
    }

    override suspend fun galleryThumbnail(item: ChatGalleryItem): ImageBitmap? {
        val data = suspendCancellableCoroutine<String?> { continuation ->
            native.requestGalleryThumbnail(item.id) { encoded ->
                if (continuation.isActive) continuation.resume(encoded)
            }
        } ?: return null
        return withContext(Dispatchers.Default) { Base64.decode(data).decodeToImageBitmap() }
    }

    override suspend fun pickGalleryItem(item: ChatGalleryItem): ChatDraft {
        val file = suspendCancellableCoroutine<ChatPickedFile> { continuation ->
            native.pickGalleryItem(item.id, ChatFileLimit) { picked, error ->
                if (!continuation.isActive) picked?.let { remove(it.path) }
                else if (picked == null) continuation.resumeWithException(ChatMediaFailure(error ?: "файл недоступен"))
                else continuation.resume(picked) { _, undelivered, _ -> remove(undelivered.path) }
            }
        }
        return readPicked(file, ChatMediaSource.Library)
    }

    override fun attachmentCamera(): ChatAttachmentCamera {
        val camera = native.makeAttachmentCamera()
        return object : ChatAttachmentCamera {
            @Composable
            override fun Preview(modifier: Modifier) {
                UIKitView(factory = camera::makePreview, modifier = modifier,
                    properties = UIKitInteropProperties(interactionMode = null))
            }

            override suspend fun open(video: Boolean, front: Boolean): Unit = suspendCancellableCoroutine { continuation ->
                camera.open(video, front) { error ->
                    if (continuation.isActive) {
                        if (error == null) continuation.resume(Unit)
                        else continuation.resumeWithException(ChatMediaFailure(error))
                    }
                }
            }

            override suspend fun takePhoto(): ChatDraft = capture(camera::takePhoto)

            override suspend fun recordVideo(started: () -> Unit): ChatDraft =
                capture { limit, result -> camera.recordVideo(limit, started, result) }

            override fun stopVideo() = camera.stopVideo()

            override fun close() = camera.close()

            private suspend fun capture(load: (Int, (ChatPickedFile?, String?) -> Unit) -> Unit): ChatDraft {
                val file = suspendCancellableCoroutine<ChatPickedFile> { continuation ->
                    load(ChatFileLimit) { picked, error ->
                        if (!continuation.isActive) picked?.let { remove(it.path) }
                        else if (picked == null) continuation.resumeWithException(ChatMediaFailure(error ?: "файл недоступен"))
                        else continuation.resume(picked) { _, undelivered, _ -> remove(undelivered.path) }
                    }
                }
                return readPicked(file, ChatMediaSource.Library)
            }
        }
    }

    private suspend fun readPicked(file: ChatPickedFile, source: ChatMediaSource): ChatDraft = try {
        withContext(Dispatchers.Default) { chatDraft(source, file.name, file.mime, file.readBytes()) }
    } finally {
        remove(file.path)
    }

    override suspend fun startVoice(): Unit = suspendCancellableCoroutine { continuation ->
        native.startVoice(VoiceSecondsLimit) { error ->
            if (!continuation.isActive) return@startVoice
            if (error == null) continuation.resume(Unit)
            else continuation.resumeWithException(ChatMediaFailure(error))
        }
    }

    override fun voiceRecordingLevel(): Float = native.voiceRecordingLevel()

    override suspend fun finishVoice(): ChatDraft {
        val file = native.finishVoice() ?: throw ChatMediaFailure("не удалось сохранить запись")
        return try {
            withContext(Dispatchers.Default) { voiceDraft(file.readBytes()) }
        } finally {
            remove(file.path)
        }
    }

    override fun cancelVoice() = native.cancelVoice()

    override val videoNoteCameras by lazy {
        VideoNoteCameras(native.supportsVideoNoteCameraSwitch(), native.supportsDualVideoNote(),
            native.supportsVideoNoteTorch(), native.supportsFrontVideoNoteCamera())
    }

    override suspend fun startVideoNote(back: Boolean, dual: Boolean): Unit = suspendCancellableCoroutine { continuation ->
        native.startVideoNote(VideoNoteSecondsLimit, ChatFileLimit, back, dual) { error ->
            if (!continuation.isActive) return@startVideoNote
            if (error == null) continuation.resume(Unit)
            else continuation.resumeWithException(ChatMediaFailure(error))
        }
    }

    override suspend fun switchVideoNoteCamera(): Unit = suspendCancellableCoroutine { continuation ->
        native.switchVideoNoteCamera { error ->
            if (continuation.isActive) {
                if (error == null) continuation.resume(Unit)
                else continuation.resumeWithException(ChatMediaFailure(error))
            }
        }
    }

    override suspend fun setVideoNoteDual(enabled: Boolean): Unit = suspendCancellableCoroutine { continuation ->
        native.setVideoNoteDual(enabled) { error ->
            if (continuation.isActive) {
                if (error == null) continuation.resume(Unit)
                else continuation.resumeWithException(ChatMediaFailure(error))
            }
        }
    }

    override suspend fun setVideoNoteTorch(enabled: Boolean): Unit = suspendCancellableCoroutine { continuation ->
        native.setVideoNoteTorch(enabled) { error ->
            if (continuation.isActive) {
                if (error == null) continuation.resume(Unit)
                else continuation.resumeWithException(ChatMediaFailure(error))
            }
        }
    }

    override suspend fun finishVideoNote(): ChatDraft {
        val file = suspendCancellableCoroutine<ChatPickedFile> { continuation ->
            native.finishVideoNote { picked, error ->
                if (!continuation.isActive) picked?.let { remove(it.path) }
                else if (picked != null) {
                    continuation.resume(picked) { _, undelivered, _ -> remove(undelivered.path) }
                } else continuation.resumeWithException(ChatMediaFailure(error ?: "не удалось сохранить видео"))
            }
        }
        return try {
            withContext(Dispatchers.Default) { videoNoteDraft(file.readBytes(), dual = file.name == DualVideoNoteName) }
        } finally {
            remove(file.path)
        }
    }

    override fun cancelVideoNote() = native.cancelVideoNote()
    override fun setVideoNoteZoom(ratio: Float) = native.setVideoNoteZoom(ratio)

    override fun videoNotePreviewReady(): Boolean = native.videoNotePreviewReady()
    override fun videoNoteRecordingLevel(): Float = native.videoNoteRecordingLevel()

    override fun videoNotePreviewFrame(): ImageBitmap? = runCatching {
        native.videoNotePreviewFrame()?.copyBytes()?.takeIf { it.isNotEmpty() }?.decodeToImageBitmap()
    }.getOrNull()

    @Composable
    override fun VideoNoteCamera(modifier: Modifier) {
        UIKitView(
            factory = native::makeVideoNoteCamera,
            modifier = modifier,
            properties = UIKitInteropProperties(interactionMode = null),
        )
    }

    override suspend fun inspectAttachment(draft: ChatDraft, photoMaxDimension: Int): ChatAttachmentPreview {
        val folder = newFolder()
        return try {
            val path = writeFile(draft, folder)
            val video = draft.attachment.kind == ChatMediaKind.Video
            val cover = "$folder/note-cover.jpg"
            if (draft.attachment.kind == ChatMediaKind.Photo) {
                val ready = suspendCancellableCoroutine { continuation ->
                    native.inspectPhoto(path, photoMaxDimension) {
                        if (continuation.isActive) continuation.resume(it == null)
                    }
                }
                return withContext(Dispatchers.Default) {
                    ChatAttachmentPreview(0, frame = if (ready) {
                        ChatPickedFile(cover, "note-cover.jpg", "image/jpeg").readBytes().decodeToImageBitmap()
                    } else null)
                }
            }
            val result = suspendCancellableCoroutine<String?> { continuation ->
                native.inspectNote(path, video, VoiceWaveformBars) {
                    if (continuation.isActive) continuation.resume(it)
                }
            } ?: return ChatAttachmentPreview(0)
            withContext(Dispatchers.Default) {
                val data = Json.parseToJsonElement(result).jsonObject
                val duration = data["duration_ms"]?.jsonPrimitive?.longOrNull ?: 0L
                val waveform = data["peaks"]?.jsonArray?.map { (it.jsonPrimitive.floatOrNull ?: 0f) / 255f }.orEmpty()
                val frame = if (video && NSFileManager.defaultManager.fileExistsAtPath(cover)) {
                    ChatPickedFile(cover, "note-cover.jpg", "image/jpeg").readBytes().decodeToImageBitmap()
                } else null
                ChatAttachmentPreview(duration, waveform, frame)
            }
        } finally {
            remove(folder)
        }
    }

    @Composable
    override fun VideoNotePlayer(
        draft: ChatDraft,
        modifier: Modifier,
        paused: Boolean,
        speed: Float,
        position: (Long) -> Unit,
        finished: (Boolean) -> Unit,
        circle: Boolean,
        fill: Boolean,
        seek: NoteSeekRequest?,
    ) {
        val callback by rememberUpdatedState(finished)
        val reportPosition by rememberUpdatedState(position)
        var path by remember(draft) { mutableStateOf<String?>(null) }
        var playerView by remember(draft) { mutableStateOf<UIView?>(null) }
        LaunchedEffect(draft) {
            var folder: String? = null
            try {
                folder = newFolder()
                path = writeFile(draft, folder)
                awaitCancellation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                callback(false)
            } finally {
                folder?.let(::remove)
            }
        }
        path?.let { videoPath ->
            UIKitView(
                factory = {
                    native.makeVideoNotePlayer(videoPath, circle, fill, draft.attachment.isLegacyDualVideoNote) {
                        callback(it == null)
                    }.also { playerView = it }
                },
                modifier = modifier,
                update = { native.updateVideoNotePlayer(it, paused, speed) },
                onRelease = {
                    native.stopVideoNotePlayer(it)
                    playerView = null
                },
                properties = UIKitInteropProperties(interactionMode = null),
            )
        }
        LaunchedEffect(playerView, seek) {
            val view = playerView ?: return@LaunchedEffect
            seek?.let { native.seekVideoNote(view, it.positionMillis) }
        }
        LaunchedEffect(playerView, paused) {
            val view = playerView ?: return@LaunchedEffect
            reportPosition(native.videoNotePosition(view))
            while (!paused && isActive) {
                delay(NotePositionIntervalMillis)
                reportPosition(native.videoNotePosition(view))
            }
        }
    }

    override suspend fun playVoice(draft: ChatDraft, speed: Float, startAtMillis: Long, finished: () -> Unit) {
        val folder = newFolder()
        playingFolder = folder
        try {
            val path = writeFile(draft, folder)
            if (playingFolder != folder) return
            if (!native.playVoice(path, speed, startAtMillis) {
                stopVoice()
                finished()
            }) {
                throw ChatMediaFailure("не удалось воспроизвести запись")
            }
        } catch (failure: Exception) {
            stopVoice()
            throw failure
        }
    }

    override fun stopVoice() {
        native.stopVoice()
        playingFolder?.let(::remove)
        playingFolder = null
    }

    override fun pauseVoice(paused: Boolean) = native.pauseVoice(paused)
    override fun setVoiceSpeed(speed: Float) = native.setVoiceSpeed(speed)
    override fun voicePosition(): Long = native.voicePosition()
    override fun seekVoice(positionMillis: Long) = native.seekVoice(positionMillis)

    override suspend fun preview(draft: ChatDraft) {
        val folder = newFolder()
        try {
            val path = writeFile(draft, folder)
            suspendCancellableCoroutine<Unit> { continuation ->
                native.preview(path) { error ->
                    if (error == null) continuation.resume(Unit)
                    else continuation.resumeWithException(ChatMediaFailure(error))
                }
            }
        } finally {
            remove(folder)
        }
    }

    private fun ChatPickedFile.readBytes(): ByteArray {
        val data = NSData.dataWithContentsOfFile(path) ?: throw ChatMediaFailure("файл недоступен")
        if (data.length > ChatFileLimit.toULong()) throw ChatMediaFailure("максимальный размер файла — 20 МБ")
        return data.copyBytes()
    }

    private fun NSData.copyBytes(): ByteArray = ByteArray(length.toInt()).also { result ->
        if (result.isNotEmpty()) result.usePinned { memcpy(it.addressOf(0), bytes, length) }
    }

    private fun newFolder(): String {
        val folder = NSTemporaryDirectory() + "together-chat-" + NSUUID().UUIDString
        if (!NSFileManager.defaultManager.createDirectoryAtPath(folder, false, null, null)) {
            throw ChatMediaFailure("не удалось подготовить файл")
        }
        return folder
    }

    private suspend fun writeFile(draft: ChatDraft, folder: String): String = withContext(Dispatchers.Default) {
        val path = folder + "/" + draft.attachment.name
        val written = draft.bytes.usePinned {
            NSData.create(bytes = it.addressOf(0), length = draft.bytes.size.convert()).writeToFile(path, atomically = true)
        }
        if (!written) throw ChatMediaFailure("не удалось подготовить файл")
        path
    }

    private fun remove(path: String) {
        NSFileManager.defaultManager.removeItemAtPath(path, null)
    }
}
