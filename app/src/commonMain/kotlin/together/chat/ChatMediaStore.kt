package together.chat

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

internal class ChatMediaStore(private val media: ChatMedia) {
    private data class Key(val id: Long, val position: Int)

    private val previews = mutableStateMapOf<Key, ChatAttachmentPreview>()
    private val files = linkedMapOf<Key, ChatDraft>()
    private val previewOrder = LinkedHashSet<Key>()
    private val access = Mutex()
    private val decode = Semaphore(1)

    fun preview(id: Long, position: Int = 0): ChatAttachmentPreview? = previews[Key(id, position)]

    suspend fun file(id: Long, position: Int = 0, fetch: suspend () -> ChatDraft): ChatDraft = access.withLock {
        val key = Key(id, position)
        val draft = files.remove(key) ?: fetch()
        files[key] = draft
        while (files.values.sumOf { it.bytes.size } > 24 * 1024 * 1024) {
            files.remove(files.keys.first())
        }
        draft
    }

    suspend fun prepare(id: Long, position: Int = 0, fetch: suspend () -> ChatDraft): ChatAttachmentPreview = decode.withPermit {
        val key = Key(id, position)
        previews[key]?.let { return@withPermit it }
        val draft = file(id, position, fetch)
        val preview = try {
            media.inspectAttachment(draft)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ChatAttachmentPreview(0)
        }
        previews[key] = preview
        previewOrder.add(key)
        if (previewOrder.size > 24) {
            val oldest = previewOrder.first()
            previewOrder.remove(oldest)
            previews.remove(oldest)
        }
        preview
    }

    fun discardPreview(id: Long) {
        val key = Key(id, 0)
        files.remove(key)
        previewOrder.remove(key)
        previews.remove(key)
    }
}
