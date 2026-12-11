package together.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.*

internal interface ChatTimelineStorage {
    fun read(pairId: String): String?
    fun write(pairId: String, data: String)
}

@Composable
internal expect fun rememberChatTimelineStorage(): ChatTimelineStorage
internal expect fun chatNowMillis(): Long
internal expect fun formatChatTime(epochMillis: Long): String

internal class ChatTimeline(val pairId: String, private val storage: ChatTimelineStorage) {
    private data class LocalTime(val epochMillis: Long, val received: Boolean)

    private val saved = runCatching { storage.read(pairId)?.let { Json.parseToJsonElement(it).jsonObject } }.getOrNull()
    private var observedThrough = (saved?.get("observed_through") as? JsonPrimitive)?.longOrNull
    var readThrough by mutableLongStateOf((saved?.get("read_through") as? JsonPrimitive)?.longOrNull ?: 0L)
        private set
    private val times = linkedMapOf<Long, LocalTime>()

    init {
        (saved?.get("times") as? JsonObject).orEmpty().forEach { (key, value) ->
            val id = key.toLongOrNull() ?: return@forEach
            val record = value as? JsonObject ?: return@forEach
            val time = (record["time"] as? JsonPrimitive)?.longOrNull ?: return@forEach
            val received = (record["received"] as? JsonPrimitive)?.booleanOrNull ?: return@forEach
            times[id] = LocalTime(time, received)
        }
    }

    fun observe(messages: List<ChatMessage>, sentId: Long? = null, sentAt: Long? = null): List<ChatMessage> {
        val latest = messages.lastOrNull()?.id ?: 0L
        val previous = observedThrough
        var changed = false
        if (previous == null) {
            observedThrough = latest
            readThrough = messages.lastOrNull { !it.mine }?.id ?: 0L
            changed = true
        } else if (latest > previous) {
            val receivedAt = chatNowMillis()
            messages.asReversed().takeWhile { it.id > previous }.asReversed().forEach {
                if (!it.mine && it.sentAtMillis == null) times[it.id] = LocalTime(receivedAt, received = true)
            }
            observedThrough = latest
            changed = true
        }
        if (sentId != null && sentAt != null && messages.any { it.id == sentId && it.sentAtMillis == null }) {
            times[sentId] = LocalTime(sentAt, received = false)
            changed = true
        }
        if (changed) {
            while (times.size > 256) times.remove(times.keys.first())
            persist()
        }
        return messages.map { message ->
            val time = times[message.id]
            when {
                message.sentAtMillis != null || time == null -> message
                time.received -> message.copy(receivedAtMillis = time.epochMillis)
                else -> message.copy(sentAtMillis = time.epochMillis)
            }
        }
    }

    fun markRead(messages: List<ChatMessage>, throughId: Long) {
        val latest = messages.lastOrNull { !it.mine && it.id <= throughId }?.id ?: return
        if (latest > readThrough) {
            readThrough = latest
            persist()
        }
    }

    private fun persist() {
        storage.write(pairId, buildJsonObject {
            put("observed_through", observedThrough)
            put("read_through", readThrough)
            putJsonObject("times") {
                times.forEach { (id, value) ->
                    putJsonObject(id.toString()) {
                        put("time", value.epochMillis)
                        put("received", value.received)
                    }
                }
            }
        }.toString())
    }
}
