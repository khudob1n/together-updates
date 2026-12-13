package together

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.roundToInt
import together.account.Account
import together.account.AccountSettings
import together.account.AccountSignIn
import together.account.PairSettings
import together.account.pendingInvitation

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import kotlin.math.abs
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import together.resources.Res
import together.resources.tab_chat
import together.resources.tab_ideas
import together.resources.tab_map
import together.resources.tab_profile
import together.resources.tab_tasks
import together.ui.SquircleShape
import together.ui.Avatar
import together.ui.rememberAvatar
import together.ui.accentIconTint
import together.ui.togetherTypography
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import together.account.rememberPairContent
import together.account.rememberPairPresence
import together.account.statusLabel
import together.account.text
import together.account.MapTracking
import together.account.SharedTask
import together.account.TaskAssignee
import together.account.TaskChecklistItem
import together.account.TaskDraft
import together.account.TaskNotification
import together.account.TaskPlanning
import together.account.TaskReminderRule
import together.account.TaskRepeat
import together.account.nextDemoOccurrence
import together.account.openTasksFromNotification
import together.account.rememberTaskNotifications
import together.account.rememberMapPartner
import together.chat.ChatComposer
import together.chat.ChatCacheScope
import together.chat.ChatSendResult
import together.chat.ChatDraft
import together.chat.ChatDraftBytesLimit
import together.chat.ChatMedia
import together.chat.ChatMediaFailure
import together.chat.ChatMessage
import together.chat.ChatMessageAction
import together.chat.ChatReaction
import together.chat.ChatRequest
import together.chat.ChatScreen
import together.chat.PickupNavigation
import together.chat.PickupRouteScreen
import together.chat.PickupTripReporter
import together.chat.PickupPointPicker
import together.chat.PickupPointPickerScreen
import together.chat.chatNowMillis
import together.chat.rememberChatDiskCache

private enum class Appearance(val key: String, val accent: Color, val dark: Boolean) {
    BlueLight("blue-light", Color(0xFF2352E5), false),
    BlueDark("blue-dark", Color(0xFF2352E5), true),
    PinkLight("pink-light", Color(0xFFE52352), false),
    PinkDark("pink-dark", Color(0xFFE52352), true),
}

private data class Palette(val appearance: Appearance) {
    val background = if (appearance.dark) Color(0xFF111219) else Color(0xFFF6F4ED)
    val panel = if (appearance.dark) Color(0xFF1E212B) else Color(0xFFFFFEF9)
    val border = if (appearance.dark) Color(0xFF363946) else Color(0xFFE5E3D8)
    val ink = if (appearance.dark) Color.White else Color(0xFF20232D)
    val muted = if (appearance.dark) Color(0xFFAEB4C6) else Color(0xFF596071)
    val label = if (appearance.dark) Color.White else muted
    val accentSurface = lerp(panel, appearance.accent, if (appearance.dark) .25f else .10f)

    fun colors() = if (appearance.dark) {
        darkColorScheme(primary = appearance.accent, onPrimary = Color.White, background = background,
            onBackground = ink, surface = panel, onSurface = ink, onSurfaceVariant = label, outline = muted,
            secondaryContainer = accentSurface, onSecondaryContainer = ink)
    } else {
        lightColorScheme(primary = appearance.accent, onPrimary = Color.White, background = background,
            onBackground = ink, surface = panel, onSurface = ink, onSurfaceVariant = label, outline = muted,
            secondaryContainer = accentSurface, onSecondaryContainer = ink)
    }
}

private val LocalPalette = staticCompositionLocalOf { Palette(Appearance.BlueLight) }
internal val ControlShape = SquircleShape(18.dp)
internal val CardShape = SquircleShape(24.dp)
private data class TaskCompletion(val id: Long, val revision: Int)
private data class DemoTaskRepeat(val id: Long, val completionRevision: Int)

@Composable
internal fun filledInputColors(): TextFieldColors {
    val colors = MaterialTheme.colorScheme
    return TextFieldDefaults.colors(
        focusedContainerColor = lerp(colors.secondaryContainer, colors.primary, .12f),
        unfocusedContainerColor = colors.secondaryContainer,
        disabledContainerColor = colors.surface,
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent,
        errorIndicatorColor = Color.Transparent,
    )
}

internal fun screenEdgeFade(background: Color, fromBottom: Boolean = false, horizontal: Boolean = false): Brush {
    val edge = background.copy(alpha = .94f)
    val middle = background.copy(alpha = .80f)
    val clear = background.copy(alpha = 0f)
    val stops = if (fromBottom) arrayOf(0f to clear, .38f to middle, 1f to edge)
    else arrayOf(0f to edge, .62f to middle, 1f to clear)
    return if (horizontal) Brush.horizontalGradient(*stops) else Brush.verticalGradient(*stops)
}

private val TabMotion = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMedium,
    visibilityThreshold = .005f,
)

// Regions follow the features of the original shaded bitmaps in a 144-unit viewport.
private class IconPart(color: Color, outline: Path.() -> Unit) {
    val tint = accentIconTint(color, vivid = true)
    val path = Path().apply(outline)
}

private enum class Tab(val title: String, val icon: DrawableResource, color: Color, vararg val parts: IconPart) {
    Profile("Профиль", Res.drawable.tab_profile, Color(0xFFC08AFF), IconPart(Color(0xFFFFB179)) {
        addOval(Rect(38.3f, 16f, 101.5f, 81f))
    }),
    Ideas("Идеи", Res.drawable.tab_ideas, Color(0xFFFFD323), IconPart(Color(0xFF7FC7F2)) {
        addRect(Rect(0f, 102f, 144f, 144f))
    }),
    Map("Карта", Res.drawable.tab_map, Color(0xFFFFD34E),
        IconPart(Color(0xFF50EE83)) { addRect(Rect(0f, 0f, 43f, 144f)) },
        IconPart(Color(0xFF45DCFF)) { addRect(Rect(100f, 0f, 144f, 144f)) }),
    Tasks("Задачи", Res.drawable.tab_tasks, Color(0xFF66F446)),
    Chat("Чат", Res.drawable.tab_chat, Color.White, IconPart(Color(0xFF2352E5)) {
        for (x in listOf(46.5f, 72f, 96.5f)) addOval(Rect(x - 7.7f, 59.7f, x + 7.7f, 75.8f))
    });

    val tint = accentIconTint(color, vivid = true)
}

private class SelectedTabPainter(val tab: Tab, val original: Painter) : Painter() {
    override val intrinsicSize get() = original.intrinsicSize

    override fun DrawScope.onDraw() {
        val viewport = Size(144f, 144f)
        scale(size.width / viewport.width, size.height / viewport.height, Offset.Zero) {
            with(original) { draw(viewport, colorFilter = tab.tint) }
            for (part in tab.parts) clipPath(part.path) {
                with(original) { draw(viewport, colorFilter = part.tint) }
            }
        }
    }
}

@Composable
internal fun TogetherApp(
    account: Account,
    chatMedia: ChatMedia,
    mapContent: @Composable (Modifier, Boolean, Boolean, String, Boolean, String, ImageBitmap?, MapTracking) -> Unit,
    createPickupNavigation: () -> PickupNavigation,
    initialAppearance: String = "blue-light",
    onAppearanceChanged: (String) -> Unit = {},
    profileName: String? = null,
    onProfileNameChanged: ((String) -> Unit)? = null,
    profileExtras: @Composable () -> Unit = {},
    openTelegram: (suspend (String) -> String?)? = null,
    overlay: @Composable () -> Unit = {},
) {
    var demoMode by remember { mutableStateOf(false) }
    var tab by remember(demoMode) { mutableStateOf(Tab.Map) }
    val invite by pendingInvitation.collectAsState()
    LaunchedEffect(invite, account.signedInEmail) {
        if (account.signedInEmail == null) tab = Tab.Map
        else if (invite != null) tab = Tab.Profile
    }
    LaunchedEffect(account.signedInEmail) {
        if (account.signedInEmail != null) openTasksFromNotification.collect { requested ->
            if (requested) {
                tab = Tab.Tasks
                openTasksFromNotification.value = false
            }
        }
    }
    var savedAppearance by remember { mutableStateOf(Appearance.entries.find { it.key == initialAppearance } ?: Appearance.BlueLight) }
    var demoAppearance by remember(demoMode) { mutableStateOf(savedAppearance) }
    val appearance = if (demoMode) demoAppearance else savedAppearance
    val palette = remember(appearance) { Palette(appearance) }
    var name by remember(demoMode) { mutableStateOf(if (demoMode) "Демо" else "Анна") }
    val displayName = if (demoMode) name else profileName ?: name
    val avatar = rememberAvatar(account.avatarUrl.takeUnless { demoMode })
    val messages = remember(demoMode, account.signedInEmail) {
        mutableStateListOf<ChatMessage>().apply {
            if (demoMode) add(ChatMessage(1, false, "Встречаемся в саду у реки в 12:00?"))
        }
    }
    var lastLocalMessageId by remember(messages) { mutableLongStateOf(messages.lastOrNull()?.id ?: 0L) }
    val localAttachments = remember(demoMode, account.signedInEmail) { mutableMapOf<Long, List<ChatDraft>>() }
    val demoTasks = remember(demoMode) {
        mutableStateListOf<SharedTask>().apply {
            if (demoMode) {
                val now = chatNowMillis()
                add(SharedTask(1, TaskDraft("Подтвердить место встречи"), "Саша", now,
                    done = true, completedBy = name, completedAt = now))
                add(SharedTask(2, TaskDraft("Собрать корзину для пикника", dueAt = now + 3_600_000,
                    assignee = TaskAssignee.Me), "Саша", now))
                add(SharedTask(3, TaskDraft("Купить фрукты", dueAt = now + 86_400_000,
                    planning = TaskPlanning(TaskRepeat.Weekly, TaskReminderRule.Hour),
                    checklist = listOf(
                        TaskChecklistItem("demo-check-apples", "Яблоки"),
                        TaskChecklistItem("demo-check-pears", "Груши"),
                    )), "Саша", now))
            }
        }
    }
    var nextDemoTaskId by remember(demoMode) { mutableLongStateOf(4) }
    val demoTaskRepeats = remember(demoMode) { mutableMapOf<Long, DemoTaskRepeat>() }
    val taskNotifications = rememberTaskNotifications()
    val chatDiskCache = rememberChatDiskCache()
    LaunchedEffect(account.hasStoredSession, chatDiskCache) {
        if (!account.hasStoredSession) chatDiskCache.clear()
    }
    LaunchedEffect(account.hasStoredSession, taskNotifications) {
        if (!account.hasStoredSession) taskNotifications.synchronize(emptyList())
    }

    val layoutDirection = LocalLayoutDirection.current
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colorScheme = palette.colors(), typography = togetherTypography()) {
            Surface(color = palette.background, contentColor = palette.ink) {
                if (account.signedInEmail == null && !demoMode) {
                    AccountSignIn(account, openTelegram, appearance.dark) { demoMode = true }
                    return@Surface
                }
                val ideasAccountKey = account.signedInEmail.takeUnless { demoMode } ?: "demo"
                var openIdeaFolder by rememberSaveable(ideasAccountKey) { mutableStateOf<Long?>(null) }
                var creatingIdeaFolder by rememberSaveable(ideasAccountKey) { mutableStateOf(false) }
                val content = rememberPairContent(
                    account,
                    chatDiskCache,
                    active = !demoMode,
                    contentVisible = tab == Tab.Chat || tab == Tab.Tasks || tab == Tab.Ideas,
                )
                val presence = rememberPairPresence(account, !demoMode, tab == Tab.Chat)
                val snapshot = content.data.takeUnless { demoMode }
                val sharedPair = snapshot?.pairId
                val sharedChat = content.chat.takeUnless { demoMode }
                val chatPair = sharedChat?.pairId
                val chatPartner = presence?.partner
                val savedPartner = account.pair?.get("partner") as? JsonObject
                val partnerPairId = account.pair?.text("id") ?: chatPair
                val avatarOwner = account.cacheIdentity
                val avatarScope = remember(avatarOwner, partnerPairId) {
                    ChatCacheScope.create(avatarOwner, partnerPairId)
                }
                val partnerPhotoUrl = when {
                    demoMode -> null
                    presence != null -> chatPartner?.avatarUrl
                    else -> savedPartner?.text("avatar_url")
                }
                val partnerPhoto = rememberAvatar(partnerPhotoUrl, chatDiskCache, avatarScope)
                val canUseTasks = demoMode || sharedPair != null
                val taskPlanning = demoMode || snapshot?.taskPlanning == true
                val enableTaskNotifications = if (!demoMode && !taskNotifications.allowed) taskNotifications::requestPermission else null
                val upcomingTaskNotifications = remember(snapshot?.tasks) {
                    snapshot?.tasks?.mapNotNull { task ->
                        task.remindAt?.let { TaskNotification(task.id, it, task.draft.title) }
                    }
                }
                LaunchedEffect(upcomingTaskNotifications, taskNotifications.allowed) {
                    if (upcomingTaskNotifications != null) taskNotifications.synchronize(upcomingTaskNotifications)
                }
                var taskEditor by remember(ideasAccountKey, sharedPair) { mutableStateOf<TaskEditorState?>(null) }
                var taskCompletion by remember(ideasAccountKey, sharedPair) { mutableStateOf<TaskCompletion?>(null) }
                val taskListState = rememberSaveableStateHolder()
                val editingTask = tab == Tab.Tasks && taskEditor != null
                val taskSaving = content.saving && !demoMode
                val taskPartner = if (demoMode) "Саша" else
                    (account.pair?.get("partner") as? JsonObject)?.text("name")?.takeIf(String::isNotBlank) ?: "Партнёр"
                ScreenBackHandler(enabled = editingTask && !taskSaving) { taskEditor = null }
                val chatComposer = remember(ideasAccountKey, chatPair) { ChatComposer() }
                var pickupRoute by remember(chatComposer) { mutableStateOf<ChatMessage?>(null) }
                var pickupPointPicker by remember(chatComposer) { mutableStateOf<PickupPointPicker?>(null) }
                val scope = rememberCoroutineScope()
                val snackbar = remember { SnackbarHostState() }
                LaunchedEffect(content.error) {
                    content.error?.let {
                        taskCompletion = null
                        snackbar.showSnackbar(it)
                        content.dismissError()
                    }
                }
                LaunchedEffect(taskCompletion, tab, editingTask) {
                    val completion = taskCompletion ?: return@LaunchedEffect
                    if (tab == Tab.Tasks && !editingTask) {
                        val result = snackbar.showSnackbar("Задача выполнена", actionLabel = "Отменить",
                            duration = SnackbarDuration.Long)
                        if (result == SnackbarResult.ActionPerformed) scope.launch {
                            if (sharedPair != null) {
                                content.edit(sharedPair, "task.undo", id = completion.id, revision = completion.revision)
                            } else {
                                val index = demoTasks.indexOfFirst { it.id == completion.id && it.done && it.revision == completion.revision }
                                if (index >= 0) {
                                    val generated = demoTaskRepeats[completion.id]?.takeIf { it.completionRevision == completion.revision }
                                    val next = generated?.let { repeat -> demoTasks.firstOrNull { it.id == repeat.id } }
                                    if (next != null && (next.revision > 0 || next.draft.checklist.any { it.done })) {
                                        snackbar.showSnackbar("Следующая задача уже изменилась.")
                                    } else {
                                        demoTasks[index] = demoTasks[index].copy(
                                            done = false, completedBy = null, completedAt = null, revision = completion.revision + 1,
                                        )
                                        if (next != null) {
                                            demoTasks.remove(next)
                                            demoTaskRepeats.remove(completion.id)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    taskCompletion = null
                }
                val tabTransition = updateTransition(tab, label = "Tab change")
                val mapCover by tabTransition.animateFloat(
                    transitionSpec = { tween(180) },
                    label = "Map background",
                ) { if (it == Tab.Map) 0f else 1f }
                val mapActive by remember(tabTransition) {
                    derivedStateOf { tabTransition.targetState == Tab.Map || mapCover < 1f }
                }
                Box(Modifier.fillMaxSize()) {
                    // Keep the native map mounted so its camera and loaded tiles survive tab changes.
                    val accentHex = if (appearance.key.startsWith("pink")) "E52352" else "2352E5"
                    val mapOverlay = pickupRoute != null || pickupPointPicker != null
                    val mapVisible = tab == Tab.Map && !demoMode && !mapOverlay
                    val mapStore = rememberMapPartner(account, active = mapVisible)
                    val partner = mapStore.data
                    var focusRequest by remember { mutableIntStateOf(0) }
                    val tracking = MapTracking(
                        partner.point, partner.ownDetails,
                        sharing = mapVisible && partner.sharing && !mapStore.changingSharing,
                        permissionRequest = mapStore.permissionRequest,
                        focusRequest = focusRequest,
                        onLocation = mapStore::offer,
                    )
                    mapContent(Modifier.matchParentSize(), appearance.dark, mapActive && !mapOverlay, accentHex, demoMode,
                        displayName, avatar, tracking)
                    Box(Modifier.matchParentSize().drawBehind {
                        drawRect(palette.background, alpha = mapCover)
                    })
                    var headerHeight by remember { mutableIntStateOf(0) }
                    var tabBarHeight by remember { mutableIntStateOf(0) }
                    val density = LocalDensity.current
                    val topSpace = if (headerHeight == 0) 96.dp else with(density) { headerHeight.toDp() }
                    val keyboard = WindowInsets.ime.getBottom(density) > 0
                    val tabBarSpace = if (tabBarHeight == 0) 82.dp else with(density) { tabBarHeight.toDp() }
                    val bottomSpace = if (keyboard || editingTask) 0.dp else tabBarSpace
                    val chatVisible = tab == Tab.Chat && pickupRoute == null
                    val placeChat = chatVisible && pickupPointPicker == null
                    val safeEdges = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
                    Box(
                        Modifier.fillMaxSize().windowInsetsPadding(safeEdges),
                    ) {
                        tabTransition.AnimatedContent(
                            modifier = Modifier.fillMaxSize().clipToBounds(),
                            transitionSpec = {
                                if (initialState == Tab.Chat || targetState == Tab.Chat) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else {
                                    val forward = targetState.ordinal > initialState.ordinal
                                    val leftToRight = layoutDirection == LayoutDirection.Ltr
                                    val direction = if (forward == leftToRight) 1 else -1
                                    val enter = fadeIn(tween(180)) +
                                        slideInHorizontally(tween(180)) { width -> direction * width / 16 }
                                    val exit = fadeOut(tween(120)) +
                                        slideOutHorizontally(tween(120)) { width -> -direction * width / 16 }
                                    enter togetherWith exit
                                }
                            },
                        ) { screen ->
                            Box(Modifier.fillMaxSize()) {
                                val loading = !demoMode && snapshot == null && when (screen) {
                                    Tab.Tasks, Tab.Ideas -> true
                                    else -> false
                                }
                                if (loading) {
                                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                                } else when (screen) {
                                    Tab.Chat -> Unit
                                    Tab.Tasks -> {
                                        val editor = taskEditor
                                        if (!canUseTasks) {
                                            Column(Modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, top = topSpace)) {
                                                ProfileSection("Общие задачи") {
                                                    Text("Создай пару, чтобы ставить задачи друг другу")
                                                    FilledTonalButton(onClick = { tab = Tab.Profile }, shape = ControlShape) {
                                                        Text("Перейти в профиль")
                                                    }
                                                }
                                            }
                                        } else if (editor != null) {
                                            key(editor) {
                                                val id = editor.original?.id
                                                val liveTask = if (demoMode) demoTasks.firstOrNull { it.id == id }
                                                else snapshot?.tasks?.firstOrNull { it.id == id }
                                                TaskEditor(
                                                    editor, taskPartner, topSpace, taskSaving, taskPlanning,
                                                    liveTask, enableTaskNotifications,
                                                    onCheck = { itemId, done ->
                                                        if (id != null && sharedPair != null) content.checkTaskItem(sharedPair, id, itemId, done)
                                                        else {
                                                            val index = demoTasks.indexOfFirst { it.id == id && !it.done }
                                                            if (index >= 0) {
                                                                val task = demoTasks[index]
                                                                demoTasks[index] = task.copy(draft = task.draft.copy(
                                                                    checklist = task.draft.checklist.map { item ->
                                                                        if (item.id == itemId) item.copy(done = done) else item
                                                                    },
                                                                ))
                                                            }
                                                        }
                                                    },
                                                ) {
                                                    if (id == null) return@TaskEditor false
                                                    val removed = if (sharedPair != null) content.edit(sharedPair, "task.delete", id = id)
                                                    else demoTasks.removeAll { it.id == id }
                                                    if (removed) taskEditor = null
                                                    removed
                                                }
                                            }
                                        } else {
                                            taskListState.SaveableStateProvider(sharedPair ?: "demo") {
                                                TasksScreen(
                                                    snapshot?.tasks ?: demoTasks.toList(), taskPartner, topSpace, bottomSpace,
                                                    taskSaving,
                                                    onOpen = { taskEditor = TaskEditorState(it) },
                                                    onToggle = { item ->
                                                        val undoRevision = if (sharedPair != null) {
                                                            content.toggleTask(sharedPair, item)
                                                        } else {
                                                            val index = demoTasks.indexOfFirst { it.id == item.id && it.revision == item.revision }
                                                            if (index < 0) return@TasksScreen
                                                            val revision = item.revision + 1
                                                            demoTasks[index] = item.copy(done = !item.done,
                                                                completedBy = displayName.takeUnless { item.done },
                                                                completedAt = if (item.done) null else chatNowMillis(),
                                                                revision = revision)
                                                            if (!item.done && item.id !in demoTaskRepeats) {
                                                                val completedAt = chatNowMillis()
                                                                item.draft.nextDemoOccurrence(completedAt)?.let { next ->
                                                                    val nextId = nextDemoTaskId++
                                                                    demoTasks.add(SharedTask(nextId, next, item.author, completedAt))
                                                                    demoTaskRepeats[item.id] = DemoTaskRepeat(nextId, revision)
                                                                }
                                                            }
                                                            revision.takeUnless { item.done }
                                                        }
                                                        if (undoRevision != null) taskCompletion = TaskCompletion(item.id, undoRevision)
                                                    },
                                                    onClaim = if (demoMode || snapshot?.taskQuickActions == true) {
                                                        { item ->
                                                            if (sharedPair != null) {
                                                                content.edit(sharedPair, "task.claim", id = item.id)
                                                            } else {
                                                                val index = demoTasks.indexOfFirst {
                                                                    it.id == item.id && !it.done && it.draft.assignee == TaskAssignee.Anyone
                                                                }
                                                                if (index >= 0) {
                                                                    val current = demoTasks[index]
                                                                    demoTasks[index] = current.copy(
                                                                        draft = current.draft.copy(assignee = TaskAssignee.Me),
                                                                        revision = current.revision + 1,
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    } else null,
                                                    requestNotifications = enableTaskNotifications,
                                                )
                                            }
                                        }
                                    }
                                    Tab.Ideas -> Ideas(
                                        shared = content.takeIf { sharedPair != null },
                                        accountKey = ideasAccountKey,
                                        openFolderId = openIdeaFolder,
                                        onFolderChange = { openIdeaFolder = it },
                                        creating = creatingIdeaFolder,
                                        onCreateDismiss = { creatingIdeaFolder = false },
                                        topSpace = topSpace,
                                        bottomSpace = bottomSpace,
                                        border = BorderStroke(1.dp, palette.border),
                                    )
                                    Tab.Profile -> Profile(displayName, avatar, topSpace, bottomSpace, save = {
                                        if (!demoMode && onProfileNameChanged != null) onProfileNameChanged(it) else name = it
                                    }, extras = {
                                        if (!demoMode) PairSettings(account)
                                        AppearanceMenu(appearance) { chosen ->
                                            if (chosen != appearance) {
                                                if (demoMode) {
                                                    demoAppearance = chosen
                                                } else {
                                                    savedAppearance = chosen
                                                    onAppearanceChanged(chosen.key)
                                                }
                                            }
                                        }
                                        if (demoMode) {
                                            ProfileSection("Демо-режим") {
                                                FilledTonalButton(onClick = { demoMode = false }, shape = ControlShape) {
                                                    Text("Выйти из демо")
                                                }
                                            }
                                        } else {
                                            AccountSettings(account)
                                            profileExtras()
                                        }
                                    })
                                    Tab.Map -> Unit
                                }
                            }
                        }
                        // Keep the laid-out list and decoded thumbnails ready between tab switches.
                        Box(
                            Modifier.matchParentSize().layout { measurable, constraints ->
                                val chat = measurable.measure(constraints)
                                layout(chat.width, chat.height) {
                                    if (placeChat) chat.placeRelative(0, 0)
                                }
                            }.background(palette.background)
                                .then(if (placeChat) Modifier.imePadding() else Modifier),
                        ) {
                            if (!demoMode && snapshot == null && sharedChat == null) {
                                CircularProgressIndicator(Modifier.align(Alignment.Center))
                            } else key(chatComposer) {
                                ChatScreen(
                                    messages = sharedChat?.messages ?: messages,
                                    pickupTrips = sharedChat?.pickupTrips.orEmpty(),
                                    openPickupRoute = { pickupRoute = it },
                                    pickPickupPoint = { initial, complete ->
                                        pickupPointPicker = PickupPointPicker(initial) { selection ->
                                            pickupPointPicker = null
                                            complete(selection)
                                        }
                                    },
                                    topSpace = topSpace,
                                    bottomSpace = if (chatVisible && keyboard) 0.dp else tabBarSpace,
                                    composer = chatComposer,
                                    media = chatMedia,
                                    shared = chatPair != null || demoMode,
                                    chatVisible = chatVisible,
                                    hasUnreadMessages = chatPair != null && content.hasUnreadMessages,
                                    partnerReadThrough = sharedChat?.partnerReadThrough,
                                    onViewLatest = { id ->
                                        if (chatPair != null) content.markChatRead(chatPair, id)
                                    },
                                    send = { text, drafts, requestId, replyTo ->
                                        if (chatPair != null) {
                                            if (replyTo != null && !sharedChat.messageActions) {
                                                throw ChatMediaFailure("Для ответов нужно обновить сервер")
                                            }
                                            if (drafts.isEmpty()) ChatSendResult(content.edit(chatPair, "message.add", text, replyTo = replyTo))
                                            else content.sendAttachments(chatPair, requestId, text, drafts, replyTo)
                                        } else {
                                            if (drafts.isNotEmpty() && localAttachments.values.sumOf { files ->
                                                    files.sumOf { it.attachment.size }
                                                } + drafts.sumOf { it.attachment.size } > ChatDraftBytesLimit
                                            ) throw ChatMediaFailure("Хранилище вложений этого чата заполнено")
                                            val id = ++lastLocalMessageId
                                            if (drafts.isNotEmpty()) localAttachments[id] = drafts
                                            messages.add(ChatMessage(id, true, text, drafts.singleOrNull()?.attachment,
                                                sentAtMillis = chatNowMillis(),
                                                photos = if (drafts.size > 1) drafts.map { it.attachment } else emptyList(),
                                                replyTo = replyTo))
                                            ChatSendResult(true, id)
                                        }
                                    },
                                    sendRequest = when {
                                        chatPair != null && sharedChat.chatRequests -> { request -> content.sendRequest(chatPair, request) }
                                        demoMode -> { request ->
                                            messages.add(ChatMessage(++lastLocalMessageId, true, request.summary(),
                                                sentAtMillis = chatNowMillis(), request = request))
                                            true
                                        }
                                        else -> null
                                    },
                                    load = { message, position ->
                                        if (chatPair != null) content.loadAttachment(chatPair, message, position)
                                        else localAttachments[message.id]?.getOrNull(position)
                                            ?: throw ChatMediaFailure("Вложение недоступно")
                                    },
                                    react = { id, emoji ->
                                        if (chatPair != null) content.edit(chatPair, "message.react", id = id, emoji = emoji)
                                        else {
                                            val index = messages.indexOfFirst { it.id == id }
                                            if (index >= 0) messages[index] = messages[index].copy(
                                                reactions = listOfNotNull(emoji?.let { ChatReaction(it, 1, true) }),
                                            )
                                            index >= 0
                                        }
                                    },
                                    changeMessage = { action, id, text ->
                                        if (chatPair != null) {
                                            if (!sharedChat.messageActions) throw ChatMediaFailure("Для действий с сообщениями нужно обновить сервер")
                                            content.edit(chatPair, action.apiAction, text = text, id = id)
                                        } else {
                                            val index = messages.indexOfFirst { it.id == id }
                                            if (index >= 0) {
                                                if (action == ChatMessageAction.Edit) {
                                                    messages[index] = messages[index].copy(text = requireNotNull(text), edited = true)
                                                } else {
                                                    messages.removeAt(index)
                                                    localAttachments.remove(id)
                                                }
                                            }
                                            index >= 0
                                        }
                                    },
                                )
                            }
                        }
                    }
                    if (!keyboard && !editingTask && !mapOverlay) {
                        Box(
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                .background(screenEdgeFade(palette.background, fromBottom = true))
                                .windowInsetsPadding(safeEdges),
                        ) {
                            TogetherTabBar(
                                tab,
                                !demoMode && content.hasUnreadMessages,
                                Modifier.onSizeChanged { tabBarHeight = it.height },
                            ) { tab = it }
                        }
                    }
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(bottom = 94.dp))
                    if (mapVisible && (partner.pairId != null || partner.status != null)) {
                        Column(
                            Modifier.align(Alignment.BottomStart).windowInsetsPadding(WindowInsets.safeDrawing)
                                .padding(start = 16.dp, end = 80.dp, bottom = 132.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (partner.point != null) {
                                FilledTonalButton(onClick = { focusRequest++ }, shape = SquircleShape(16.dp)) {
                                    Text("К партнёру")
                                }
                            } else if (partner.status != null) {
                                Surface(shape = SquircleShape(12.dp)) {
                                    Text(partner.status.orEmpty(), Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                        style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            partner.pairId?.let { pairId ->
                                FilledTonalButton(
                                    onClick = {
                                        scope.launch {
                                            if (!mapStore.changeSharing(pairId, !partner.sharing)) {
                                                snackbar.showSnackbar("Не удалось изменить доступ к геопозиции")
                                            }
                                        }
                                    },
                                    enabled = !mapStore.changingSharing,
                                    shape = SquircleShape(16.dp),
                                ) {
                                    Text(if (partner.sharing) "Скрыть геопозицию" else "Делиться геопозицией")
                                }
                            }
                        }
                    }
                    if (!mapOverlay) Box(
                        Modifier.fillMaxWidth()
                            .onSizeChanged { headerHeight = it.height }
                            .background(screenEdgeFade(palette.background))
                            .statusBarsPadding(),
                    ) {
                        tabTransition.AnimatedContent(
                            transitionSpec = {
                                if (initialState == Tab.Chat || targetState == Tab.Chat) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                            },
                        ) { screen ->
                            Box(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 22.dp)) {
                                val chatName = when {
                                    demoMode -> "Саша"
                                    presence != null -> chatPartner?.name
                                    else -> savedPartner?.let {
                                        it.text("name")?.takeIf(String::isNotBlank) ?: "Партнёр"
                                    }
                                }
                                if (screen == Tab.Chat && chatName != null) {
                                    Row(
                                        modifier = Modifier.align(Alignment.Center)
                                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                            .padding(horizontal = 24.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Avatar(chatName, partnerPhoto, Modifier.size(48.dp))
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            Text(chatName, Modifier.semantics { heading() }, color = palette.ink,
                                                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                                            val status = if (demoMode) "Демо-партнёр" else chatPartner?.statusLabel()
                                            status?.let {
                                                Text(it, color = palette.muted, style = MaterialTheme.typography.labelMedium,
                                                    textAlign = TextAlign.Center)
                                            }
                                        }
                                    }
                                } else {
                                    Text(
                                        if (screen == Tab.Tasks && editingTask) {
                                            if (taskEditor?.original == null) "Новая задача" else "Задача"
                                        } else screen.title,
                                        modifier = Modifier.fillMaxWidth()
                                            .padding(horizontal = if (screen in listOf(Tab.Ideas, Tab.Tasks)) 76.dp else 0.dp)
                                            .semantics { heading() },
                                        color = palette.ink,
                                        style = if (screen == Tab.Tasks && editingTask) MaterialTheme.typography.headlineSmall
                                            else MaterialTheme.typography.displaySmall,
                                        fontWeight = FontWeight.ExtraBold,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                                if (screen == Tab.Ideas && tab == Tab.Ideas) {
                                    val back = openIdeaFolder != null
                                    HeaderActionButton(
                                        modifier = Modifier
                                            .align(if (back) Alignment.CenterStart else Alignment.CenterEnd)
                                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                            .padding(horizontal = 24.dp),
                                        glyph = if (back) HeaderGlyph.Back else HeaderGlyph.AddFolder,
                                        label = if (back) "Назад к папкам" else "Новая папка",
                                        dark = appearance.dark,
                                        onClick = {
                                            if (back) openIdeaFolder = null else creatingIdeaFolder = true
                                        },
                                    )
                                }
                                if (screen == Tab.Tasks && tab == Tab.Tasks && canUseTasks) {
                                    val editor = taskEditor
                                    val insets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
                                    if (editor != null) {
                                        HeaderActionButton(
                                            Modifier.align(Alignment.CenterStart).windowInsetsPadding(insets).padding(start = 20.dp),
                                            HeaderGlyph.Back, "Назад к задачам", appearance.dark, enabled = !taskSaving,
                                        ) { taskEditor = null }
                                    }
                                    HeaderActionButton(
                                        Modifier.align(Alignment.CenterEnd).windowInsetsPadding(insets).padding(end = 20.dp),
                                        if (editor == null) HeaderGlyph.Add else HeaderGlyph.Confirm,
                                        if (editor == null) "Новая задача" else "Сохранить задачу",
                                        appearance.dark,
                                        enabled = !taskSaving && (editor == null || editor.canSave),
                                        prominent = true,
                                    ) {
                                        if (editor == null) {
                                            taskEditor = TaskEditorState(null)
                                        } else scope.launch {
                                            val original = editor.original
                                            val draft = editor.draft()
                                            val saved = if (sharedPair != null) {
                                                content.edit(sharedPair, if (original == null) "task.add" else "task.edit",
                                                    id = original?.id, task = draft, revision = original?.revision)
                                            } else if (original == null) {
                                                val id = nextDemoTaskId++
                                                demoTasks.add(SharedTask(id, draft, displayName, chatNowMillis()))
                                            } else {
                                                val index = demoTasks.indexOfFirst { it.id == original.id }
                                                if (index >= 0) {
                                                    val current = demoTasks[index]
                                                    val liveChecks = current.draft.checklist.associate { it.id to it.done }
                                                    demoTasks[index] = current.copy(draft = draft.copy(
                                                        checklist = draft.checklist.map { it.copy(done = liveChecks[it.id] ?: false) },
                                                    ), revision = current.revision + 1)
                                                }
                                                index >= 0
                                            }
                                            if (saved && taskEditor === editor) taskEditor = null
                                        }
                                    }
                                }
                            }
                        }
                    }
                    pickupRoute?.let { message ->
                        val pickup = message.request as ChatRequest.Pickup
                        val navigation = remember(message.id) { createPickupNavigation() }
                        val shareTrip: (() -> PickupTripReporter)? = if (message.mine || chatPair == null) null else ({
                            PickupTripReporter(
                                scope, chatPair, message.id, content.chat?.pickupTrips?.get(message.id)?.id, content::publishPickup,
                            )
                        })
                        PickupRouteScreen(pickup, navigation, shareTrip, appearance.dark, close = { pickupRoute = null }) { modifier, route ->
                            mapContent(
                                modifier, appearance.dark, true, accentHex, false, displayName, avatar,
                                MapTracking(null, null, false, 0, 0, {}, routePreview = true, route = route),
                            )
                        }
                    }
                    pickupPointPicker?.let { picker ->
                        PickupPointPickerScreen(picker, appearance.dark) { modifier, selection ->
                            mapContent(
                                modifier, appearance.dark, true, accentHex, false, displayName, avatar,
                                MapTracking(null, null, false, 0, 0, {}, routePreview = true, pointSelection = selection),
                            )
                        }
                    }
                }
            }
            if (account.signedInEmail != null) overlay()
        }
    }
}

@Composable
private fun AppearanceMenu(current: Appearance, onSelect: (Appearance) -> Unit) {
    val palette = LocalPalette.current
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = palette.background,
        labelColor = palette.muted,
        selectedContainerColor = palette.accentSurface,
        selectedLabelColor = palette.ink,
    )
    fun select(dark: Boolean, pink: Boolean) = onSelect(
        when {
            pink && dark -> Appearance.PinkDark
            pink -> Appearance.PinkLight
            dark -> Appearance.BlueDark
            else -> Appearance.BlueLight
        }
    )
    ProfileSection("Оформление") {
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(false to "Синий", true to "Розовый").forEach { (pink, label) ->
                val selected = current.key.startsWith(if (pink) "pink" else "blue")
                FilterChip(
                    modifier = Modifier.weight(1f),
                    selected = selected,
                    onClick = { select(current.dark, pink) },
                    label = {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(12.dp).background(
                                if (pink) Appearance.PinkLight.accent else Appearance.BlueLight.accent,
                                SquircleShape(5.dp),
                            ))
                            Text(label)
                        }
                    },
                    shape = ControlShape,
                    border = null,
                    colors = chipColors,
                )
            }
        }
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(false to "Светлая", true to "Тёмная").forEach { (dark, label) ->
                FilterChip(
                    modifier = Modifier.weight(1f),
                    selected = current.dark == dark,
                    onClick = { select(dark, current.key.startsWith("pink")) },
                    label = { Text(label, Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                    shape = ControlShape,
                    border = null,
                    colors = chipColors,
                )
            }
        }
    }
}

@Composable
private fun TogetherTabBar(selectedTab: Tab, chatUnread: Boolean, modifier: Modifier, onSelect: (Tab) -> Unit) {
    val inactiveColor = inactiveTabIconColor()
    val inactiveTint = remember(inactiveColor) { accentIconTint(inactiveColor) }
    TogetherTabs(Tab.entries, selectedTab, Tab::title, onSelect, modifier, hasBadge = { it == Tab.Chat && chatUnread }) { tab, selected, iconModifier ->
        val icon = painterResource(tab.icon)
        Image(
            painter = if (selected) remember(icon, tab) { SelectedTabPainter(tab, icon) } else icon,
            contentDescription = null,
            modifier = iconModifier,
            colorFilter = if (selected) null else inactiveTint,
        )
    }
}

@Composable
internal fun inactiveTabIconColor(): Color =
    if (LocalPalette.current.appearance.dark) Color(0xFFA8A8A8) else Color(0xFF707070)

@Composable
internal fun <T> TogetherTabs(
    tabs: List<T>,
    selectedTab: T,
    title: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selectDuringDrag: Boolean = true,
    onSelectionSettled: ((T) -> Unit)? = null,
    hasBadge: (T) -> Boolean = { false },
    icon: @Composable (T, Boolean, Modifier) -> Unit,
) {
    val tabShape = SquircleShape(20.dp)
    val tabSpacing = 4.dp
    val tabHeight = 52.dp
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val palette = LocalPalette.current
    val selectedIndex = tabs.indexOf(selectedTab).coerceAtLeast(0)
    var draggedIndex by remember { mutableStateOf<Float?>(null) }
    val selectTab by rememberUpdatedState(onSelect)
    val animatedIndex by animateFloatAsState(
        targetValue = draggedIndex ?: selectedIndex.toFloat(),
        animationSpec = if (draggedIndex == null) TabMotion else snap(),
        label = "Active tab indicator",
    )
    val indicatorIndex = draggedIndex ?: animatedIndex
    val highlightedIndex = draggedIndex?.roundToInt() ?: selectedIndex
    if (onSelectionSettled != null) {
        val settled by rememberUpdatedState(onSelectionSettled)
        LaunchedEffect(selectedTab) {
            snapshotFlow { draggedIndex == null && abs(animatedIndex - selectedIndex) < .005f }.first { it }
            settled(selectedTab)
        }
    }
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        shape = SquircleShape(32.dp),
        color = palette.panel,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 5.dp)) {
            val tabWidth = ((maxWidth - tabSpacing * (tabs.size - 1)) / tabs.size)
                .coerceAtLeast(0.dp)
            val stride = tabWidth + tabSpacing
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .size(tabWidth, tabHeight)
                    .graphicsLayer {
                        val index = indicatorIndex.coerceIn(0f, tabs.lastIndex.toFloat())
                        translationX = stride.toPx() * if (isRtl) -index else index
                        val distance = abs(indicatorIndex - (draggedIndex ?: selectedIndex.toFloat()))
                        val arrival = (1f - distance / .25f).coerceIn(0f, 1f)
                        val pulse = 4f * arrival * (1f - arrival)
                        scaleY = 1f + .022f * pulse * pulse
                    }
                    .background(palette.appearance.accent, tabShape),
            )
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup()
                    .pointerInput(tabs, tabWidth, stride, isRtl, enabled, selectDuringDrag) {
                        if (!enabled) return@pointerInput
                        fun dragTo(x: Float): Int {
                            val distanceFromStart = if (isRtl) size.width - x else x
                            val index = ((distanceFromStart - tabWidth.toPx() / 2f) / stride.toPx())
                                .coerceIn(0f, tabs.lastIndex.toFloat())
                            val nearest = index.roundToInt()
                            if (selectDuringDrag && draggedIndex?.roundToInt() != nearest) selectTab(tabs[nearest])
                            draggedIndex = index
                            return nearest
                        }
                        detectDragGestures(
                            orientationLock = Orientation.Horizontal,
                            onDrag = { change, _ -> dragTo(change.position.x) },
                            onDragEnd = { up ->
                                val nearest = dragTo(up.position.x)
                                if (!selectDuringDrag) selectTab(tabs[nearest])
                                draggedIndex = null
                            },
                            onDragCancel = { draggedIndex = null },
                        )
                    },
                horizontalArrangement = Arrangement.spacedBy(tabSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEachIndexed { index, item ->
                    val selected = item == selectedTab
                    val highlighted = index == highlightedIndex
                    val unread = hasBadge(item) && !selected
                    val emphasis = if (highlighted) {
                        (1f - abs(indicatorIndex - index)).coerceIn(0f, 1f)
                    } else 0f
                    val iconSelection by animateFloatAsState(
                        targetValue = if (highlighted) 1f else 0f,
                        animationSpec = TabMotion,
                        label = "Tab icon emphasis",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = tabHeight)
                            .clip(tabShape)
                            .selectable(
                                selected = selected,
                                enabled = enabled,
                                interactionSource = null,
                                indication = null,
                                role = Role.Tab,
                                onClick = { onSelect(item) },
                            )
                            .semantics {
                                contentDescription = title(item)
                                if (unread) stateDescription = "Есть непрочитанные сообщения"
                            },
                    ) {
                        icon(
                            item, highlighted, Modifier
                                .align(Alignment.Center)
                                .size(26.dp)
                                .graphicsLayer {
                                    val progress = iconSelection.coerceIn(0f, 1f)
                                    val scale = 1f + .18f * (1f - progress)
                                    scaleX = scale
                                    scaleY = scale
                                    translationY = -6.dp.toPx() * progress
                                },
                        )
                        if (unread) {
                            Box(
                                Modifier.align(Alignment.Center)
                                    .offset(x = 13.dp, y = (-12).dp)
                                    .size(10.dp)
                                    .background(palette.appearance.accent, CircleShape),
                            )
                        }
                        Text(
                            title(item),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 5.dp)
                                .graphicsLayer {
                                    alpha = emphasis
                                }
                                .clearAndSetSemantics {},
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun EntryField(label: String, action: String, modifier: Modifier, submit: suspend (String) -> Boolean) {
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextField(
            value = draft,
            onValueChange = { draft = it.take(500) },
            enabled = !sending,
            modifier = Modifier.weight(1f),
            label = { Text(label) },
            singleLine = true,
            shape = ControlShape,
            colors = filledInputColors(),
        )
        Button(
            enabled = !sending && draft.isNotBlank(),
            shape = ControlShape,
            onClick = {
                sending = true
                scope.launch {
                    try {
                        if (submit(draft.trim())) draft = ""
                    } finally { sending = false }
                }
            },
        ) { Text(action) }
    }
}

@Composable
internal fun ListWithEntry(
    topSpace: Dp,
    bottomSpace: Dp,
    label: String,
    add: suspend (String) -> Boolean,
    rows: LazyListScope.() -> Unit,
) {
    var entryHeight by remember { mutableIntStateOf(0) }
    val entrySpace = if (entryHeight == 0) 56.dp else with(LocalDensity.current) { entryHeight.toDp() }
    Box(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = topSpace,
                bottom = bottomSpace + entrySpace + 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = rows,
        )
        EntryField(
            label, "Добавить",
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = bottomSpace)
                .onSizeChanged { entryHeight = it.height }.padding(horizontal = 24.dp),
            add,
        )
    }
}

@Composable
internal fun ProfileSection(
    title: String?,
    outlined: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalPalette.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        color = palette.panel,
        border = if (outlined) BorderStroke(1.dp, palette.border) else null,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            title?.let {
                Text(it, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold)
            }
            content()
        }
    }
}

@Composable
private fun Profile(
    name: String,
    avatar: ImageBitmap?,
    topSpace: Dp,
    bottomSpace: Dp,
    save: (String) -> Unit,
    extras: @Composable () -> Unit,
) {
    var editing by remember(name) { mutableStateOf(false) }
    var draft by remember(name) { mutableStateOf(name) }
    Column(
        modifier = Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = topSpace, bottom = bottomSpace + 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ProfileSection(title = null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ProvideTextStyle(MaterialTheme.typography.headlineSmall) {
                    Avatar(name, avatar, Modifier.size(68.dp).clearAndSetSemantics {})
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        name, Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    if (!editing) {
                        FilledTonalButton(
                            shape = ControlShape,
                            onClick = {
                                draft = name
                                editing = true
                            },
                        ) { Text("Изменить имя") }
                    }
                }
            }
            if (editing) {
                TextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Имя") },
                    singleLine = true,
                    shape = ControlShape,
                    colors = filledInputColors(),
                )
                Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { editing = false }) { Text("Отмена") }
                    Button(
                        enabled = draft.isNotBlank() && draft.trim() != name,
                        shape = ControlShape,
                        onClick = { save(draft.trim()) },
                    ) { Text("Сохранить") }
                }
            }
        }
        extras()
    }
}
