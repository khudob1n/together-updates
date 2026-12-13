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
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import kotlin.uuid.Uuid
import kotlin.uuid.ExperimentalUuidApi
import together.IdeaFolder
import together.chat.ChatAttachment
import together.chat.ChatCacheScope
import together.chat.ChatDiskCache
import together.chat.ChatDraft
import together.chat.ChatFileLimit
import together.chat.ChatMediaFailure
import together.chat.ChatMediaKind
import together.chat.ChatMessage
import together.chat.ChatReaction
import together.chat.ChatRequest
import together.chat.ChatSendResult
import together.chat.ChatTimeline
import together.chat.ChatTimelineStorage
import together.chat.PickupTrip
import together.chat.chatNowMillis
import together.chat.rememberChatTimelineStorage
import together.chat.toChatRequest
import together.chat.toJson

internal enum class TaskAssignee(val key: String) {
    Anyone("any"), Me("me"), Partner("partner"),
}

internal data class TaskDraft(
    val title: String,
    val note: String = "",
    val dueDay: LocalDate? = null,
    val dueAt: Long? = null,
    val assignee: TaskAssignee = TaskAssignee.Anyone,
    val planning: TaskPlanning = TaskPlanning(),
    val checklist: List<TaskChecklistItem> = emptyList(),
)

internal data class SharedTask(
    val id: Long,
    val draft: TaskDraft,
    val author: String,
    val createdAt: Long?,
    val done: Boolean = false,
    val completedBy: String? = null,
    val completedAt: Long? = null,
    val revision: Int = 0,
    val remindAt: Long? = null,
)
internal data class PairContent(
    val pairId: String?,
    val tasks: List<SharedTask>,
    val folders: List<IdeaFolder>,
    val taskQuickActions: Boolean,
    val taskPlanning: Boolean,
)

internal data class PairChat(
    val pairId: String,
    val messages: List<ChatMessage>,
    val messageActions: Boolean,
    val chatRequests: Boolean,
    val readThrough: Long?,
    val partnerReadThrough: Long?,
    val pickupTrips: Map<Long, PickupTrip>,
)

private fun JsonObject.content(): PairContent {
    fun items(key: String) = getValue(key).jsonArray.map { it.jsonObject }
    return PairContent(text("pair_id"),
        items("tasks").map { task ->
            val planning = task["planning"] as? JsonObject
            SharedTask(
                id = task.getValue("id").jsonPrimitive.long,
                draft = TaskDraft(
                    title = task.getValue("text").jsonPrimitive.content,
                    note = task.text("note").orEmpty(),
                    dueDay = LocalDate.Formats.ISO.parseOrNull(task.text("due_day").orEmpty()),
                    dueAt = (task["due_at_ms"] as? JsonPrimitive)?.longOrNull,
                    assignee = TaskAssignee.entries.firstOrNull { it.key == task.text("assignee") } ?: TaskAssignee.Anyone,
                    planning = TaskPlanning(
                        repeat = TaskRepeat.entries.firstOrNull { it.key == planning?.text("repeat") } ?: TaskRepeat.None,
                        reminder = TaskReminderRule.entries.firstOrNull { it.key == planning?.text("reminder") } ?: TaskReminderRule.None,
                        zone = planning?.text("time_zone"),
                    ),
                    checklist = (task["checklist"] as? JsonArray).orEmpty().mapNotNull { item ->
                        val row = item as? JsonObject ?: return@mapNotNull null
                        TaskChecklistItem(
                            row.text("id") ?: return@mapNotNull null,
                            row.text("text").orEmpty(),
                            (row["done"] as? JsonPrimitive)?.booleanOrNull == true,
                        )
                    },
                ),
                author = task.text("author").orEmpty(),
                createdAt = (task["created_at_ms"] as? JsonPrimitive)?.longOrNull,
                done = task.getValue("done").jsonPrimitive.boolean,
                completedBy = task.text("completed_by"),
                completedAt = (task["completed_at_ms"] as? JsonPrimitive)?.longOrNull,
                revision = (task["revision"] as? JsonPrimitive)?.intOrNull ?: 0,
                remindAt = (task["remind_at_ms"] as? JsonPrimitive)?.longOrNull,
            )
        },
        items("folders").map {
            // Local folder IDs are positive. Keep both lists addressable without copying private ideas into the pair.
            IdeaFolder(-it.getValue("id").jsonPrimitive.long, it.getValue("name").jsonPrimitive.content,
                it.getValue("ideas").jsonArray.map { idea -> idea.jsonPrimitive.content })
        },
        taskQuickActions = (get("task_quick_actions") as? JsonPrimitive)?.booleanOrNull == true,
        taskPlanning = (get("task_planning") as? JsonPrimitive)?.booleanOrNull == true,
    )
}

private fun JsonObject.chatAttachment(): ChatAttachment? =
    ChatMediaKind.entries.firstOrNull { it.name.equals(text("kind"), ignoreCase = true) }?.let { kind ->
        ChatAttachment(kind, getValue("name").jsonPrimitive.content, getValue("mime").jsonPrimitive.content,
            getValue("size").jsonPrimitive.int)
    }

private fun JsonObject.chatMessage(): ChatMessage {
    val attachment = (get("attachment") as? JsonObject)?.chatAttachment()
    val photos = (get("photos") as? JsonArray).orEmpty().map { it.jsonObject.chatAttachment() }
        .takeIf { it.size >= 2 && it.all { photo -> photo?.kind == ChatMediaKind.Photo } }.orEmpty().filterNotNull()
    return ChatMessage(
        getValue("id").jsonPrimitive.long,
        getValue("mine").jsonPrimitive.boolean,
        (if (attachment == null) text("text") else text("caption")).orEmpty(),
        attachment.takeIf { photos.isEmpty() },
        (get("reactions") as? JsonArray).orEmpty().map {
            val reaction = it.jsonObject
            ChatReaction(reaction.getValue("emoji").jsonPrimitive.content, reaction.getValue("count").jsonPrimitive.int,
                reaction.getValue("mine").jsonPrimitive.boolean)
        },
        sentAtMillis = (get("sent_at_ms") as? JsonPrimitive)?.longOrNull,
        photos = photos,
        replyTo = (get("reply_to") as? JsonPrimitive)?.longOrNull,
        edited = (get("edited_at_ms") as? JsonPrimitive)?.longOrNull != null,
        request = (get("request") as? JsonObject)?.toChatRequest(),
    )
}

internal class PairContentStore(
    private val account: Account,
    private val timelineStorage: ChatTimelineStorage,
    private val disk: ChatDiskCache,
) {
    var data by mutableStateOf<PairContent?>(null)
        private set
    var chat by mutableStateOf<PairChat?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    private val lock = Mutex()
    private var pendingCommand: JsonObject? = null
    private var requestId = ""
    private var timeline by mutableStateOf<ChatTimeline?>(null)
    private var pendingRead: Pair<String, Long>? = null
    private var messageRecords: JsonArray? = null
    private var chatVersion: String? = null
    private var savedChat: JsonObject? = null
    private var restored = false
    private var cleared = false

    private fun cacheScope(pairId: String?) = ChatCacheScope.create(account.cacheIdentity, pairId)
    private fun chatCursor(): String? = chatVersion?.let { "${chat?.messages?.lastOrNull()?.id ?: 0L}:$it" }

    val hasUnreadMessages: Boolean
        get() {
            val read = timeline?.readThrough ?: return false
            return chat?.messages?.any { !it.mine && it.id > read } == true
        }

    fun markChatRead(pairId: String, throughId: Long) {
        val snapshot = chat?.takeIf { it.pairId == pairId } ?: return
        val incoming = snapshot.messages.lastOrNull { !it.mine && it.id <= throughId }?.id ?: return
        timeline?.takeIf { it.pairId == pairId }?.markRead(incoming)
        val confirmed = snapshot.readThrough ?: return
        val queued = pendingRead?.takeIf { it.first == pairId }?.second ?: 0L
        if (incoming > maxOf(confirmed, queued)) pendingRead = pairId to incoming
    }

    suspend fun restoreChat(pairId: String?) = lock.withLock {
        if (restored || chat != null || data != null) return@withLock
        val scope = cacheScope(pairId)
        val record = scope?.let { disk.read(it) }
        restored = true
        if (record == null || record.text("pair_id") != pairId ||
            cacheScope(pairId)?.snapshot != scope?.snapshot) return@withLock
        try {
            applyChat(requireNotNull(pairId), record)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            // A corrupted cache falls back to the full server snapshot.
        }
    }

    private suspend fun applySnapshot(
        response: JsonObject,
        sentAt: Long? = null,
        matchesSent: (ChatMessage) -> Boolean = { false },
    ): Long? {
        val snapshot = response.content()
        val pairId = snapshot.pairId
        if (pairId == null) {
            timeline = null
            chat = null
            messageRecords = null
            chatVersion = null
            pendingRead = null
            data = snapshot
            if (!cleared) {
                disk.clear()
                cleared = true
                savedChat = null
            }
            return null
        }
        val sent = applyChat(pairId, response, sentAt, matchesSent)
        data = snapshot
        cleared = false
        val scope = cacheScope(pairId)
        if (scope != null) {
            val record = buildJsonObject {
                put("pair_id", pairId)
                put("messages", requireNotNull(messageRecords))
                put("chat_version", chatVersion)
                put("message_actions", chat?.messageActions ?: false)
                put("chat_requests", chat?.chatRequests ?: false)
                response["pickup_trips"]?.let { put("pickup_trips", it) }
                put("read_through", chat?.readThrough)
                put("partner_read_through", chat?.partnerReadThrough)
            }
            if (savedChat != record) {
                if (disk.save(scope, record, chat?.messages.orEmpty())) savedChat = record
            }
        }
        return sent
    }

    private fun applyChat(
        pairId: String,
        response: JsonObject,
        sentAt: Long? = null,
        matchesSent: (ChatMessage) -> Boolean = { false },
    ): Long? {
        val previous = chat?.takeIf { it.pairId == pairId }
        val version = response.text("chat_version")
        val full = response["messages"] as? JsonArray
        val append = (response["messages_append"] as? JsonArray)?.takeIf {
            full == null && previous != null && version != null && chatVersion != null &&
                response.text("chat_base_version") == chatVersion
        }
        val records = when {
            full != null -> full
            append != null -> JsonArray(requireNotNull(messageRecords) + append)
            previous != null && version != null && version == chatVersion -> requireNotNull(messageRecords)
            else -> throw IllegalStateException("chat history missing")
        }
        val unchanged = previous != null && records == messageRecords
        val messages = when {
            unchanged -> requireNotNull(previous).messages
            append != null -> requireNotNull(previous).messages + append.map { it.jsonObject.chatMessage() }
            else -> records.map { it.jsonObject.chatMessage() }
        }
        val readThrough = (response["read_through"] as? JsonPrimitive)?.longOrNull
        pendingRead?.let { (queuedPair, id) ->
            if (queuedPair != pairId || id <= (readThrough ?: 0L)) pendingRead = null
        }
        val tracker = timeline?.takeIf { it.pairId == pairId } ?: ChatTimeline(pairId, timelineStorage)
        val previousId = previous?.messages?.lastOrNull()?.id ?: 0L
        val sent = if (sentAt == null) null else messages.singleOrNull {
            it.id > previousId && it.mine && matchesSent(it)
        }
        chat = PairChat(
            pairId, if (unchanged) messages else tracker.observe(messages, sent?.id, sentAt),
            (response["message_actions"] as? JsonPrimitive)?.booleanOrNull == true,
            (response["chat_requests"] as? JsonPrimitive)?.booleanOrNull == true,
            readThrough, (response["partner_read_through"] as? JsonPrimitive)?.longOrNull,
            (response["pickup_trips"] as? JsonObject).orEmpty().mapNotNull { (key, value) ->
                val id = key.toLongOrNull() ?: return@mapNotNull null
                val trip = (value as? JsonObject)?.let(PickupTrip::parse) ?: return@mapNotNull null
                id to trip
            }.toMap(),
        )
        readThrough?.let(tracker::markRead)
        timeline = tracker
        messageRecords = records
        chatVersion = version
        return sent?.id
    }

    suspend fun refresh(reportError: Boolean): Unit = lock.withLock {
        try {
            val receipt = pendingRead
            val response = if (receipt == null) account.requestContent(chatVersion = chatCursor())
            else try {
                account.requestContent(buildJsonObject {
                    put("pair_id", receipt.first)
                    put("action", "message.read")
                    put("id", receipt.second)
                })
            } catch (failure: ApiFailure) {
                if (failure.code !in listOf("entry_missing", "pair_changed", "no_active_pair", "invalid_action")) throw failure
                if (pendingRead == receipt) pendingRead = null
                account.requestContent(chatVersion = chatCursor())
            }
            applySnapshot(response)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (reportError && data == null && chat == null) error = "Не удалось загрузить данные пары. Повторяем подключение."
        }
    }

    suspend fun edit(
        pairId: String, action: String, text: String? = null, id: Long? = null, emoji: String? = null,
        replyTo: Long? = null, task: TaskDraft? = null, revision: Int? = null,
    ): Boolean = mutateContent(pairId, buildJsonObject {
        put("pair_id", pairId); put("action", action)
        text?.let { put("text", it) }
        id?.let { put("id", it) }
        if (action == "message.react") put("emoji", emoji)
        replyTo?.let { put("reply_to", it) }
        task?.let {
            put("text", it.title)
            put("note", it.note)
            put("due_day", it.dueDay?.toString())
            put("due_at_ms", it.dueAt)
            put("assignee", it.assignee.key)
            if (data?.taskPlanning == true) {
                put("planning", buildJsonObject {
                    put("repeat", it.planning.repeat.key)
                    put("reminder", it.planning.reminder.key)
                    put("time_zone", it.planning.zone)
                })
                put("checklist", buildJsonArray {
                    it.checklist.forEach { item ->
                        add(buildJsonObject { put("id", item.id); put("text", item.text) })
                    }
                })
            }
        }
        revision?.let { put("revision", it) }
    }) != null

    suspend fun toggleTask(pairId: String, task: SharedTask): Int? {
        val response = mutateContent(pairId, buildJsonObject {
            put("pair_id", pairId)
            put("action", "task.set")
            put("id", task.id)
            put("done", !task.done)
            put("revision", task.revision)
        })
        return (response?.get("undo_task_revision") as? JsonPrimitive)?.intOrNull
    }

    suspend fun publishPickup(update: JsonObject) {
        val pairId = update.text("pair_id") ?: return
        if (chat?.pairId != pairId) return
        val id = update.getValue("id").jsonPrimitive.long
        val trip = PickupTrip.parse(account.publishPickup(update)) ?: return
        lock.withLock {
            val current = chat?.takeIf { it.pairId == pairId } ?: return@withLock
            if ((current.pickupTrips[id]?.updatedAt ?: 0L) <= trip.updatedAt) {
                chat = current.copy(pickupTrips = current.pickupTrips + (id to trip))
            }
        }
    }

    suspend fun sendRequest(pairId: String, request: ChatRequest): Boolean = mutateContent(pairId, buildJsonObject {
        put("pair_id", pairId)
        put("action", "message.request.add")
        put("request", request.toJson())
    }) != null

    suspend fun checkTaskItem(pairId: String, taskId: Long, itemId: String, done: Boolean): Boolean =
        mutateContent(pairId, buildJsonObject {
            put("pair_id", pairId); put("action", "task.check"); put("id", taskId)
            put("item_id", itemId); put("done", done)
        }) != null

    @OptIn(ExperimentalUuidApi::class)
    private suspend fun mutateContent(pairId: String, command: JsonObject): JsonObject? =
        lock.withLock {
            val isChat = command.text("action")?.startsWith("message.") == true
            if ((if (isChat) chat?.pairId else data?.pairId) != pairId) return@withLock null
            if (pendingCommand != command) {
                pendingCommand = command
                requestId = Uuid.random().toString()
            }
            saving = true
            try {
                val sentAt = if (command.text("action") == "message.add") chatNowMillis() else null
                val response = account.requestContent(buildJsonObject {
                    command.forEach { (key, value) -> put(key, value) }
                    put("request_id", requestId)
                })
                val expectedText = command.text("text")?.trim()
                val expectedReply = (command["reply_to"] as? JsonPrimitive)?.longOrNull
                applySnapshot(response, sentAt) { it.attachment == null && it.text == expectedText && it.replyTo == expectedReply }
                pendingCommand = null
                error = null
                response
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = when ((failure as? ApiFailure)?.code) {
                    "entry_missing" -> "Этот элемент уже удалён."
                    "not_message_author" -> "Это сообщение может изменить только его автор."
                    "not_text_message" -> "Редактировать можно только текстовые сообщения."
                    "task_changed" -> "Задача уже изменилась. Откройте её заново."
                    "task_already_done" -> "Эта задача уже выполнена."
                    "task_already_assigned" -> "У этой задачи уже есть исполнитель."
                    "task_undo_expired" -> "Задача уже изменилась. Галочку можно снять в списке."
                    "next_task_changed" -> "Следующая задача уже изменилась."
                    "checklist_item_missing" -> "Этот пункт уже удалён."
                    "invalid_task_planning" -> "Проверьте срок и напоминание."
                    "pair_changed", "no_active_pair" -> "Пара изменилась. Обновляем данные."
                    else -> "Не удалось сохранить. Попробуйте ещё раз."
                }
                null
            } finally { saving = false }
        }

    suspend fun sendAttachments(pairId: String, requestId: String, caption: String, drafts: List<ChatDraft>, replyTo: Long?): ChatSendResult =
        lock.withLock {
            if (chat?.pairId != pairId) return@withLock ChatSendResult(false)
            try {
                val sentAt = chatNowMillis()
                val response = account.uploadAttachments(pairId, requestId, caption, drafts, replyTo)
                val uploadedId = (response["uploaded_message_id"] as? JsonPrimitive)?.longOrNull
                val messageId = applySnapshot(response, sentAt) {
                    if (uploadedId != null) it.id == uploadedId
                    else it.attachment == drafts.singleOrNull()?.attachment && it.text == caption.trim()
                }
                error = null
                ChatSendResult(true, uploadedId ?: messageId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = when ((failure as? ApiFailure)?.code) {
                    "file_too_large" -> "Максимальный размер файла — 20 МБ."
                    "album_too_large" -> "Максимальный размер альбома — 60 МБ."
                    "invalid_text" -> if (drafts.size > 1) "Для отправки альбомов нужен обновлённый сервер."
                        else "Не удалось отправить вложение. Попробуйте ещё раз."
                    "attachment_storage_full" -> "Хранилище вложений пары заполнено."
                    "pair_changed", "no_active_pair" -> "Пара изменилась. Обновляем данные."
                    else -> "Не удалось отправить вложение. Попробуйте ещё раз."
                }
                ChatSendResult(false)
            }
        }

    suspend fun loadAttachment(pairId: String, message: ChatMessage, position: Int): ChatDraft {
        val attachment = if (message.photos.isEmpty()) message.attachment.takeIf { position == 0 } else message.photos.getOrNull(position)
        val owner = account.cacheIdentity
        if (chat?.pairId != pairId || attachment == null || attachment.size !in 1..ChatFileLimit) {
            throw ChatMediaFailure("Вложение недоступно")
        }
        val scope = ChatCacheScope.create(owner, pairId)
        val cached = scope?.let { disk.attachment(it, message.id, position, attachment.size) }
        val bytes = cached ?: account.downloadAttachment(pairId, message.id, position)
        if (chat?.pairId != pairId || owner != account.cacheIdentity || bytes.size != attachment.size) {
            throw ChatMediaFailure("Не удалось загрузить вложение целиком")
        }
        if (scope != null && cached == null) disk.saveAttachment(scope, message.id, position, bytes)
        return ChatDraft(attachment, bytes)
    }

    fun dismissError() { error = null }
}

@Composable
internal fun rememberPairContent(account: Account, disk: ChatDiskCache, active: Boolean, contentVisible: Boolean): PairContentStore {
    val storage = rememberChatTimelineStorage()
    val pairHint = account.pair?.text("id")
    val store = remember(account, account.signedInEmail, account.cacheIdentity, pairHint, storage, disk) {
        PairContentStore(account, storage, disk)
    }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(store, owner, active, contentVisible) {
        if (active) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            store.restoreChat(pairHint)
            while (isActive) {
                store.refresh(reportError = contentVisible)
                delay(if (contentVisible) 3_000 else if (store.data?.pairId == null) 15_000 else 7_000)
            }
        }
    }
    return store
}
