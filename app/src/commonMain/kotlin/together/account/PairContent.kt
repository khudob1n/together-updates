package together.account

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import kotlin.uuid.Uuid
import kotlin.uuid.ExperimentalUuidApi
import together.IdeaFolder
import together.chat.ChatAttachment
import together.chat.ChatDraft
import together.chat.ChatFileLimit
import together.chat.ChatMediaFailure
import together.chat.ChatMediaKind
import together.chat.ChatMessage
import together.chat.ChatReaction

internal data class SharedTask(val id: Long, val text: String, val done: Boolean)
internal data class PairContent(
    val pairId: String?,
    val messages: List<ChatMessage>,
    val tasks: List<SharedTask>,
    val folders: List<IdeaFolder>,
)

private fun JsonObject.content(): PairContent {
    fun items(key: String) = getValue(key).jsonArray.map { it.jsonObject }
    return PairContent(text("pair_id"),
        items("messages").map { it.chatMessage() },
        items("tasks").map { SharedTask(it.getValue("id").jsonPrimitive.long,
            it.getValue("text").jsonPrimitive.content, it.getValue("done").jsonPrimitive.boolean) },
        items("folders").map {
            // Local folder IDs are positive. Keep both lists addressable without copying private ideas into the pair.
            IdeaFolder(-it.getValue("id").jsonPrimitive.long, it.getValue("name").jsonPrimitive.content,
                it.getValue("ideas").jsonArray.map { idea -> idea.jsonPrimitive.content })
        })
}

private fun JsonObject.chatMessage(): ChatMessage {
    val attachment = (get("attachment") as? JsonObject)?.let { file ->
        ChatMediaKind.entries.firstOrNull { it.name.equals(file.text("kind"), ignoreCase = true) }?.let { kind ->
            ChatAttachment(kind, file.getValue("name").jsonPrimitive.content, file.getValue("mime").jsonPrimitive.content,
                file.getValue("size").jsonPrimitive.int)
        }
    }
    return ChatMessage(
        getValue("id").jsonPrimitive.long,
        getValue("mine").jsonPrimitive.boolean,
        (if (attachment == null) text("text") else text("caption")).orEmpty(),
        attachment,
        (get("reactions") as? JsonArray).orEmpty().map {
            val reaction = it.jsonObject
            ChatReaction(reaction.getValue("emoji").jsonPrimitive.content, reaction.getValue("count").jsonPrimitive.int,
                reaction.getValue("mine").jsonPrimitive.boolean)
        },
    )
}

internal class PairContentStore(private val account: Account) {
    var data by mutableStateOf<PairContent?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    private val lock = Mutex()
    private var pendingCommand: JsonObject? = null
    private var requestId = ""

    suspend fun refresh() = lock.withLock {
        try {
            data = account.requestContent().content()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (data == null) error = "Не удалось загрузить данные пары. Повторяем подключение."
        }
    }

    @OptIn(ExperimentalUuidApi::class)
    suspend fun edit(
        pairId: String, action: String, text: String? = null, id: Long? = null, done: Boolean? = null, emoji: String? = null,
    ): Boolean =
        lock.withLock {
            if (data?.pairId != pairId) return@withLock false
            val command = buildJsonObject {
                put("pair_id", pairId); put("action", action)
                text?.let { put("text", it) }
                id?.let { put("id", it) }
                done?.let { put("done", it) }
                if (action == "message.react") put("emoji", emoji)
            }
            if (pendingCommand != command) {
                pendingCommand = command
                requestId = Uuid.random().toString()
            }
            saving = true
            try {
                data = account.requestContent(buildJsonObject {
                    command.forEach { (key, value) -> put(key, value) }
                    put("request_id", requestId)
                }).content()
                pendingCommand = null
                error = null
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = when ((failure as? ApiFailure)?.code) {
                    "entry_missing" -> "Этот элемент уже удалён."
                    "pair_changed", "no_active_pair" -> "Пара изменилась. Обновляем данные."
                    else -> "Не удалось сохранить. Попробуйте ещё раз."
                }
                false
            } finally { saving = false }
        }

    suspend fun sendAttachment(pairId: String, requestId: String, caption: String, draft: ChatDraft): Boolean =
        lock.withLock {
            if (data?.pairId != pairId) return@withLock false
            try {
                data = account.uploadAttachment(pairId, requestId, caption, draft).content()
                error = null
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = when ((failure as? ApiFailure)?.code) {
                    "file_too_large" -> "Максимальный размер файла — 20 МБ."
                    "attachment_storage_full" -> "Хранилище вложений пары заполнено."
                    "pair_changed", "no_active_pair" -> "Пара изменилась. Обновляем данные."
                    else -> "Не удалось отправить вложение. Попробуйте ещё раз."
                }
                false
            }
        }

    suspend fun loadAttachment(pairId: String, message: ChatMessage): ChatDraft {
        val attachment = requireNotNull(message.attachment)
        if (data?.pairId != pairId || attachment.size !in 1..ChatFileLimit) {
            throw ChatMediaFailure("вложение недоступно")
        }
        val bytes = account.downloadAttachment(pairId, message.id)
        if (data?.pairId != pairId || bytes.size != attachment.size) {
            throw ChatMediaFailure("не удалось загрузить вложение целиком")
        }
        return ChatDraft(attachment, bytes)
    }

    fun dismissError() { error = null }
}

@Composable
internal fun rememberPairContent(account: Account, active: Boolean): PairContentStore {
    val store = remember(account, account.signedInEmail) { PairContentStore(account) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(store, owner, active, account.pair?.text("id")) {
        if (active) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                store.refresh()
                delay(3_000)
            }
        }
    }
    return store
}
