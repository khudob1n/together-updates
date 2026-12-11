package together.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

internal const val ChatFileLimit = 20 * 1024 * 1024
internal const val VoiceSecondsLimit = 120
internal const val VideoNoteSecondsLimit = 60
private const val VideoNoteName = "видеокружок.mp4"

internal enum class ChatMediaKind(val label: String) {
    Photo("фото"), Video("видео"), Document("документ"), Voice("голосовое сообщение");
}

internal enum class ChatMediaSource { Library, Documents }

internal data class ChatAttachment(val kind: ChatMediaKind, val name: String, val mime: String, val size: Int) {
    val isVideoNote get() = kind == ChatMediaKind.Video && mime == "video/mp4" && name == VideoNoteName
}
internal data class ChatDraft(val attachment: ChatAttachment, val bytes: ByteArray)
internal data class ChatReaction(val emoji: String, val count: Int, val mine: Boolean)
internal data class ChatMessage(
    val id: Long,
    val mine: Boolean,
    val text: String,
    val attachment: ChatAttachment? = null,
    val reactions: List<ChatReaction> = emptyList(),
)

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
    val displayName = if (kind == ChatMediaKind.Video && safeName == VideoNoteName) "видео.mp4"
    else if (safeName.length <= 160) safeName else if (extension.length in 1..16) {
        safeName.take(159 - extension.length) + "." + extension
    } else safeName.take(160)
    return ChatDraft(ChatAttachment(kind, displayName, safeMime, bytes.size), bytes)
}

internal fun voiceDraft(bytes: ByteArray): ChatDraft {
    if (bytes.isEmpty()) throw ChatMediaFailure("не удалось сохранить запись")
    return ChatDraft(ChatAttachment(ChatMediaKind.Voice, "голосовое сообщение.m4a", "audio/mp4", bytes.size), bytes)
}

internal fun videoNoteDraft(bytes: ByteArray): ChatDraft {
    if (bytes.isEmpty()) throw ChatMediaFailure("не удалось сохранить запись")
    if (bytes.size > ChatFileLimit) throw ChatMediaFailure("максимальный размер файла — 20 МБ")
    return ChatDraft(ChatAttachment(ChatMediaKind.Video, VideoNoteName, "video/mp4", bytes.size), bytes)
}

internal interface ChatMedia {
    suspend fun pick(source: ChatMediaSource): ChatDraft?
    suspend fun startVoice()
    suspend fun finishVoice(): ChatDraft
    fun cancelVoice()
    suspend fun startVideoNote()
    suspend fun finishVideoNote(): ChatDraft
    fun cancelVideoNote()
    @Composable fun VideoNoteCamera(modifier: Modifier)
    @Composable fun VideoNotePlayer(draft: ChatDraft, modifier: Modifier, finished: (Boolean) -> Unit)
    suspend fun playVoice(draft: ChatDraft, finished: () -> Unit)
    fun stopVoice()
    suspend fun preview(draft: ChatDraft)
}
