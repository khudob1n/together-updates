package together.chat

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.Foundation.*
import platform.posix.memcpy
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ChatPickedFile(val path: String, val name: String, val mime: String)

interface ChatMediaIos {
    fun pick(source: String, limit: Int, result: (ChatPickedFile?, String?) -> Unit)
    fun startVoice(limitSeconds: Int, result: (String?) -> Unit)
    fun finishVoice(): ChatPickedFile?
    fun cancelVoice()
    fun playVoice(path: String, finished: () -> Unit): Boolean
    fun stopVoice()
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
        return try {
            withContext(Dispatchers.Default) { chatDraft(source, file.name, file.mime, file.readBytes()) }
        } finally {
            remove(file.path)
        }
    }

    override suspend fun startVoice(): Unit = suspendCancellableCoroutine { continuation ->
        native.startVoice(VoiceSecondsLimit) { error ->
            if (!continuation.isActive && error == null) native.cancelVoice()
            else if (error == null) continuation.resume(Unit)
            else continuation.resumeWithException(ChatMediaFailure(error))
        }
    }

    override suspend fun finishVoice(): ChatDraft {
        val file = native.finishVoice() ?: throw ChatMediaFailure("не удалось сохранить запись")
        return try {
            withContext(Dispatchers.Default) { voiceDraft(file.readBytes()) }
        } finally {
            remove(file.path)
        }
    }

    override fun cancelVoice() = native.cancelVoice()

    override suspend fun playVoice(draft: ChatDraft, finished: () -> Unit) {
        val folder = newFolder()
        playingFolder = folder
        try {
            val path = writeFile(draft, folder)
            if (playingFolder != folder) return
            if (!native.playVoice(path) {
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
        return ByteArray(data.length.toInt()).also { bytes ->
            if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        }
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
