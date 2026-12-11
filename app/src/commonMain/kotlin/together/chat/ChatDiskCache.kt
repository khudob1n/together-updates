package together.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal const val AvatarByteLimit = 1024 * 1024

internal data class ChatCacheFile(val name: String, val size: Long, val modifiedAt: Long)

internal interface ChatCacheFiles {
    fun read(name: String, maxBytes: Int): ByteArray?
    fun write(name: String, data: ByteArray)
    fun remove(name: String)
    fun list(): List<ChatCacheFile>
}

@Composable
internal expect fun rememberChatCacheFiles(): ChatCacheFiles

@Composable
internal fun rememberChatDiskCache(): ChatDiskCache {
    val files = rememberChatCacheFiles()
    return remember(files) { ChatDiskCache(files) }
}

internal class ChatCacheScope private constructor(private val prefix: String) {
    val snapshot get() = "${prefix}history.json"
    val avatar get() = "${prefix}avatar.cache"
    fun attachment(id: Long, position: Int) = "${prefix}$id.$position.bin"

    companion object {
        private val validId = Regex("[a-zA-Z0-9_-]{1,100}")
        fun create(account: String?, pair: String?): ChatCacheScope? {
            if (account == null || !validId.matches(account) || pair == null || !validId.matches(pair)) return null
            return ChatCacheScope("$account.$pair.")
        }
    }
}

internal class ChatDiskCache(private val files: ChatCacheFiles) {
    private val lock = Mutex()
    private var retainedFiles: Set<String> = emptySet()

    suspend fun read(scope: ChatCacheScope): JsonObject? =
        access { files.read(scope.snapshot, MaxHistoryBytes)?.decodeToString()?.let { Json.parseToJsonElement(it).jsonObject } }

    suspend fun save(scope: ChatCacheScope, snapshot: JsonObject, messages: List<ChatMessage>): Boolean =
        access {
            retainedFiles = buildSet {
                add(scope.snapshot)
                add(scope.avatar)
                for (message in messages) {
                    if (message.photos.isNotEmpty()) {
                        message.photos.indices.forEach { add(scope.attachment(message.id, it)) }
                    } else if (message.attachment != null) {
                        add(scope.attachment(message.id, 0))
                    }
                }
            }
            for (file in files.list()) if (file.name !in retainedFiles) files.remove(file.name)
            files.write(scope.snapshot, boundedHistory(snapshot))
            true
        } == true

    suspend fun avatar(scope: ChatCacheScope, url: String): ByteArray? {
        val key = avatarKey(url) ?: return null
        return access {
            val entry = files.read(scope.avatar, key.size + AvatarByteLimit) ?: return@access null
            entry.takeIf { it.size > key.size && key.indices.all { index -> it[index] == key[index] } }
                ?.copyOfRange(key.size, entry.size)
        }
    }

    suspend fun saveAvatar(scope: ChatCacheScope, url: String, bytes: ByteArray) {
        val key = avatarKey(url) ?: return
        if (bytes.size in 1..AvatarByteLimit) access { files.write(scope.avatar, key + bytes) }
    }

    private fun avatarKey(url: String): ByteArray? =
        url.takeIf { it.length in 1..2048 && '\u0000' !in it }?.encodeToByteArray()?.plus(0.toByte())

    suspend fun attachment(scope: ChatCacheScope, id: Long, position: Int, expectedBytes: Int): ByteArray? =
        access { files.read(scope.attachment(id, position), expectedBytes)?.takeIf { it.size == expectedBytes } }

    suspend fun saveAttachment(scope: ChatCacheScope, id: Long, position: Int, bytes: ByteArray) {
        access {
            val name = scope.attachment(id, position)
            if (name !in retainedFiles) return@access
            files.write(name, bytes)
            val media = files.list().filter { it.name.endsWith(".bin") }
            var total = media.sumOf(ChatCacheFile::size)
            for (file in media.sortedBy(ChatCacheFile::modifiedAt)) {
                if (total <= MaxMediaBytes) break
                files.remove(file.name)
                total -= file.size
            }
        }
    }

    suspend fun clear() {
        access {
            retainedFiles = emptySet()
            files.list().forEach { files.remove(it.name) }
        }
    }

    private fun boundedHistory(snapshot: JsonObject): ByteArray {
        val full = snapshot.toString().encodeToByteArray()
        if (full.size <= MaxHistoryBytes) return full
        val messages = snapshot.getValue("messages").jsonArray
        var count = messages.size / 2
        while (true) {
            val abridged = buildJsonObject {
                snapshot.forEach { (key, value) -> if (key != "messages" && key != "chat_version") put(key, value) }
                put("messages", JsonArray(messages.takeLast(count)))
            }.toString().encodeToByteArray()
            if (abridged.size <= MaxHistoryBytes || count == 0) return abridged
            count /= 2
        }
    }

    private suspend fun <T> access(operation: () -> T): T? = lock.withLock {
        withContext(Dispatchers.IO) {
            try { operation() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        }
    }

    private companion object {
        const val MaxHistoryBytes = 8 * 1024 * 1024
        const val MaxMediaBytes = 96L * 1024 * 1024
    }
}
