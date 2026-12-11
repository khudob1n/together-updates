package together.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap

internal const val ChatFileLimit = 20 * 1024 * 1024
internal const val ChatDraftBytesLimit = 60 * 1024 * 1024
internal const val ChatAlbumPhotoLimit = 32
internal const val VoiceSecondsLimit = 120
internal const val VideoNoteSecondsLimit = 60
internal const val VoiceWaveformBars = 40
internal const val NotePositionIntervalMillis = 150L
private const val VideoNoteName = "видеокружок.mp4"
internal const val LegacyDualVideoNoteName = "видеокружок-две-камеры.mp4"
internal const val DualVideoNoteName = "видеокружок-две-камеры-сквиркл.mp4"

internal enum class ChatMediaKind(val label: String) {
    Photo("фото"), Video("видео"), Document("документ"), Voice("голосовое сообщение");
}

internal enum class ChatMediaSource { Library, Documents }

internal data class ChatGalleryItem(val id: String, val video: Boolean)

internal interface ChatAttachmentCamera {
    @Composable fun Preview(modifier: Modifier)
    suspend fun open(video: Boolean, front: Boolean)
    suspend fun takePhoto(): ChatDraft
    suspend fun recordVideo(started: () -> Unit): ChatDraft
    fun stopVideo()
    fun close()
}

internal data class ChatAttachment(val kind: ChatMediaKind, val name: String, val mime: String, val size: Int) {
    val isVideoNote get() = kind == ChatMediaKind.Video && mime == "video/mp4" &&
        (name == VideoNoteName || name == DualVideoNoteName || name == LegacyDualVideoNoteName)
    val isDualVideoNote get() = isVideoNote && name != VideoNoteName
    val isLegacyDualVideoNote get() = isDualVideoNote && name == LegacyDualVideoNoteName
    val isVisualMedia get() = kind == ChatMediaKind.Photo || (kind == ChatMediaKind.Video && !isVideoNote)
    val hasPreview get() = kind != ChatMediaKind.Document
}
internal data class ChatDraft(val attachment: ChatAttachment, val bytes: ByteArray)
internal data class ChatAttachmentPreview(
    val durationMillis: Long,
    val waveform: List<Float> = emptyList(),
    val frame: ImageBitmap? = null,
)
internal data class ChatReaction(val emoji: String, val count: Int, val mine: Boolean)
internal data class ChatMessage(
    val id: Long,
    val mine: Boolean,
    val text: String,
    val attachment: ChatAttachment? = null,
    val reactions: List<ChatReaction> = emptyList(),
    val sentAtMillis: Long? = null,
    val receivedAtMillis: Long? = null,
    val photos: List<ChatAttachment> = emptyList(),
    val replyTo: Long? = null,
    val edited: Boolean = false,
    val request: ChatRequest? = null,
)
internal data class ChatSendResult(val accepted: Boolean, val messageId: Long? = null)
internal class NoteSeekRequest(val positionMillis: Long)
internal data class VideoNoteCameras(
    val canSwitch: Boolean,
    val canRecordBoth: Boolean,
    val hasTorch: Boolean,
    val hasFront: Boolean,
)

internal enum class NotePlaybackRate(val multiplier: Float, val label: String) {
    Normal(1f, "1×"),
    OneQuarter(1.25f, "1,25×"),
    OneHalf(1.5f, "1,5×"),
    Double(2f, "2×"),
}

internal val chatReactions = linkedMapOf(
    "❤️" to "сердце", "👍" to "нравится", "😂" to "смех",
    "😮" to "удивление", "😢" to "грусть", "🔥" to "огонь",
)

internal class ChatMediaFailure(message: String) : Exception(message)

internal fun chatDraft(source: ChatMediaSource, name: String, mime: String, bytes: ByteArray): ChatDraft {
    if (bytes.isEmpty()) throw ChatMediaFailure("файл пуст")
    if (bytes.size > ChatFileLimit) throw ChatMediaFailure("максимальный размер файла — 20 МБ")
    val safeMime = mime.lowercase().takeIf {
        it.matches(Regex("[a-z0-9][a-z0-9.+-]{0,62}/[a-z0-9][a-z0-9.+_-]{0,126}"))
    } ?: "application/octet-stream"
    val kind = when {
        source == ChatMediaSource.Documents -> ChatMediaKind.Document
        safeMime.startsWith("image/") -> ChatMediaKind.Photo
        safeMime.startsWith("video/") -> ChatMediaKind.Video
        else -> throw ChatMediaFailure("не удалось распознать формат фото или видео")
    }
    val safeName = name.map { if (it in "/\\" || it.code < 32) '_' else it }.joinToString("").trim()
        .takeUnless { it.isEmpty() || it == "." || it == ".." } ?: kind.label
    val extension = safeName.substringAfterLast('.', "")
    val displayName = if (kind == ChatMediaKind.Video &&
        safeName in listOf(VideoNoteName, DualVideoNoteName, LegacyDualVideoNoteName)) "видео.mp4"
    else if (safeName.length <= 160) safeName else if (extension.length in 1..16) {
        safeName.take(159 - extension.length) + "." + extension
    } else safeName.take(160)
    return ChatDraft(ChatAttachment(kind, displayName, safeMime, bytes.size), bytes)
}

internal fun voiceDraft(bytes: ByteArray): ChatDraft {
    if (bytes.isEmpty()) throw ChatMediaFailure("не удалось сохранить запись")
    return ChatDraft(recordedNoteAttachment(video = false, size = bytes.size), bytes)
}

internal fun videoNoteDraft(bytes: ByteArray, dual: Boolean = false): ChatDraft {
    if (bytes.isEmpty()) throw ChatMediaFailure("не удалось сохранить запись")
    if (bytes.size > ChatFileLimit) throw ChatMediaFailure("максимальный размер файла — 20 МБ")
    return ChatDraft(recordedNoteAttachment(video = true, size = bytes.size, dual = dual), bytes)
}

internal fun recordedNoteAttachment(video: Boolean, size: Int, dual: Boolean = false): ChatAttachment =
    if (video) ChatAttachment(ChatMediaKind.Video, if (dual) DualVideoNoteName else VideoNoteName, "video/mp4", size)
    else ChatAttachment(ChatMediaKind.Voice, "голосовое сообщение.m4a", "audio/mp4", size)

internal interface ChatMedia {
    suspend fun pick(source: ChatMediaSource): ChatDraft?
    suspend fun openGallery(): Boolean
    suspend fun galleryPage(offset: Int, limit: Int): List<ChatGalleryItem>
    suspend fun galleryThumbnail(item: ChatGalleryItem): ImageBitmap?
    suspend fun pickGalleryItem(item: ChatGalleryItem): ChatDraft
    fun attachmentCamera(): ChatAttachmentCamera
    suspend fun startVoice()
    fun voiceRecordingLevel(): Float
    suspend fun finishVoice(): ChatDraft
    fun cancelVoice()
    val videoNoteCameras: VideoNoteCameras
    suspend fun startVideoNote(back: Boolean, dual: Boolean)
    suspend fun switchVideoNoteCamera()
    suspend fun setVideoNoteDual(enabled: Boolean)
    suspend fun setVideoNoteTorch(enabled: Boolean)
    fun setVideoNoteZoom(ratio: Float)
    suspend fun finishVideoNote(): ChatDraft
    fun cancelVideoNote()
    fun videoNotePreviewReady(): Boolean
    fun videoNoteRecordingLevel(): Float
    fun videoNotePreviewFrame(): ImageBitmap?
    @Composable fun VideoNoteCamera(modifier: Modifier)
    suspend fun inspectAttachment(draft: ChatDraft, photoMaxDimension: Int = 480): ChatAttachmentPreview
    @Composable fun VideoNotePlayer(
        draft: ChatDraft,
        modifier: Modifier,
        paused: Boolean,
        speed: Float,
        position: (Long) -> Unit,
        finished: (Boolean) -> Unit,
        circle: Boolean = true,
        fill: Boolean = circle,
        seek: NoteSeekRequest? = null,
    )
    suspend fun playVoice(draft: ChatDraft, speed: Float, startAtMillis: Long, finished: () -> Unit)
    fun setVoiceSpeed(speed: Float)
    fun pauseVoice(paused: Boolean)
    fun voicePosition(): Long
    fun seekVoice(positionMillis: Long)
    fun stopVoice()
    suspend fun preview(draft: ChatDraft)
}
