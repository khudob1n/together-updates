package together

import androidx.compose.animation.AnimatedContent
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
import together.account.AccountSignIn
import together.account.pendingInvitation

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
import kotlinx.serialization.json.JsonObject
import together.account.rememberPairContent
import together.account.rememberPairPresence
import together.account.statusLabel
import together.account.text
import together.account.MapPartner
import together.account.PartnerMapPoint
import together.account.rememberMapPartner
import together.chat.ChatComposer
import together.chat.ChatDraft
import together.chat.ChatMedia
import together.chat.ChatMediaFailure
import together.chat.ChatMessage
import together.chat.ChatReaction
import together.chat.ChatScreen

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
    Chat("чат", Res.drawable.tab_chat, Color.White, IconPart(Color(0xFF2352E5)) {
        for (x in listOf(46.5f, 72f, 96.5f)) addOval(Rect(x - 7.7f, 59.7f, x + 7.7f, 75.8f))
    }),
    Tasks("задачи", Res.drawable.tab_tasks, Color(0xFF66F446)),
    Map("карта", Res.drawable.tab_map, Color(0xFFFFD34E),
        IconPart(Color(0xFF50EE83)) { addRect(Rect(0f, 0f, 43f, 144f)) },
        IconPart(Color(0xFF45DCFF)) { addRect(Rect(100f, 0f, 144f, 144f)) }),
    Ideas("идеи", Res.drawable.tab_ideas, Color(0xFFFFD323), IconPart(Color(0xFF7FC7F2)) {
        addRect(Rect(0f, 102f, 144f, 144f))
    }),
    Profile("профиль", Res.drawable.tab_profile, Color(0xFFC08AFF), IconPart(Color(0xFFFFB179)) {
        addOval(Rect(38.3f, 16f, 101.5f, 81f))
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
    mapContent: @Composable (Modifier, Boolean, Boolean, String, Boolean, String, ImageBitmap?, PartnerMapPoint?, Int) -> Unit,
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
    var savedAppearance by remember { mutableStateOf(Appearance.entries.find { it.key == initialAppearance } ?: Appearance.BlueLight) }
    var demoAppearance by remember(demoMode) { mutableStateOf(savedAppearance) }
    val appearance = if (demoMode) demoAppearance else savedAppearance
    val palette = remember(appearance) { Palette(appearance) }
    var name by remember(demoMode) { mutableStateOf(if (demoMode) "демо" else "анна") }
    val displayName = if (demoMode) name else profileName ?: name
    val avatar = rememberAvatar(account.avatarUrl.takeUnless { demoMode })
    val messages = remember(demoMode, account.signedInEmail) {
        mutableStateListOf<ChatMessage>().apply {
            if (demoMode) add(ChatMessage(1, false, "встречаемся в саду у реки в 12:00?"))
        }
    }
    val localAttachments = remember(demoMode, account.signedInEmail) { mutableMapOf<Long, ChatDraft>() }
    val tasks = remember(demoMode, account.signedInEmail) {
        mutableStateListOf<Pair<String, Boolean>>().apply {
            if (demoMode) addAll(listOf("подтвердить место встречи" to true, "собрать корзину для пикника" to false))
        }
    }

    val layoutDirection = LocalLayoutDirection.current
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colorScheme = palette.colors(), typography = togetherTypography()) {
            Surface(color = palette.background, contentColor = palette.ink) {
                if (account.signedInEmail == null && !demoMode) {
                    AccountSignIn(account, openTelegram) { demoMode = true }
                    return@Surface
                }
                val ideasAccountKey = account.signedInEmail.takeUnless { demoMode } ?: "demo"
                var openIdeaFolder by rememberSaveable(ideasAccountKey) { mutableStateOf<Long?>(null) }
                var creatingIdeaFolder by rememberSaveable(ideasAccountKey) { mutableStateOf(false) }
                val content = rememberPairContent(account, !demoMode && tab in listOf(Tab.Chat, Tab.Tasks, Tab.Ideas))
                val presence = rememberPairPresence(account, !demoMode, tab == Tab.Chat)
                val snapshot = content.data.takeUnless { demoMode }
                val sharedPair = snapshot?.pairId
                val chatComposer = remember(ideasAccountKey, sharedPair) { ChatComposer() }
                val scope = rememberCoroutineScope()
                val snackbar = remember { SnackbarHostState() }
                LaunchedEffect(content.error) {
                    content.error?.let { snackbar.showSnackbar(it); content.dismissError() }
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
                    val partner = if (tab == Tab.Map && !demoMode) rememberMapPartner(account) else MapPartner()
                    var focusRequest by remember { mutableIntStateOf(0) }
                    mapContent(Modifier.matchParentSize(), appearance.dark, mapActive, accentHex, demoMode,
                        displayName, avatar, partner.point, focusRequest)
                    Box(Modifier.matchParentSize().drawBehind {
                        drawRect(palette.background, alpha = mapCover)
                    })
                    var headerHeight by remember { mutableIntStateOf(0) }
                    val density = LocalDensity.current
                    val topSpace = if (headerHeight == 0) 96.dp else with(density) { headerHeight.toDp() }
                    Column(
                        Modifier.fillMaxSize().windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                        ),
                    ) {
                        tabTransition.AnimatedContent(
                            modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                            transitionSpec = {
                                val forward = targetState.ordinal > initialState.ordinal
                                val leftToRight = layoutDirection == LayoutDirection.Ltr
                                val direction = if (forward == leftToRight) 1 else -1
                                val enter = fadeIn(tween(180)) +
                                    slideInHorizontally(tween(180)) { width -> direction * width / 16 }
                                val exit = fadeOut(tween(120)) +
                                    slideOutHorizontally(tween(120)) { width -> -direction * width / 16 }
                                enter togetherWith exit
                            },
                        ) { screen ->
                            Box(Modifier.fillMaxSize()) {
                                val loading = !demoMode && snapshot == null && screen in listOf(Tab.Chat, Tab.Tasks, Tab.Ideas)
                                if (loading) {
                                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                                } else when (screen) {
                                    Tab.Chat -> key(chatComposer) {
                                        ChatScreen(
                                            messages = if (sharedPair != null) snapshot.messages else messages,
                                            topSpace = topSpace,
                                            composer = chatComposer,
                                            media = chatMedia,
                                            shared = sharedPair != null || demoMode,
                                            send = { text, draft, requestId ->
                                                if (sharedPair != null) {
                                                    if (draft == null) content.edit(sharedPair, "message.add", text)
                                                    else content.sendAttachment(sharedPair, requestId, text, draft)
                                                } else {
                                                    if (draft != null && localAttachments.values.sumOf { it.attachment.size } +
                                                        draft.attachment.size > 60 * 1024 * 1024
                                                    ) throw ChatMediaFailure("хранилище вложений этого чата заполнено")
                                                    val id = (messages.lastOrNull()?.id ?: 0L) + 1
                                                    if (draft != null) localAttachments[id] = draft
                                                    messages.add(ChatMessage(id, true, text, draft?.attachment))
                                                }
                                            },
                                            load = { message ->
                                                if (sharedPair != null) content.loadAttachment(sharedPair, message)
                                                else localAttachments[message.id] ?: throw ChatMediaFailure("вложение недоступно")
                                            },
                                            react = { id, emoji ->
                                                if (sharedPair != null) content.edit(sharedPair, "message.react", id = id, emoji = emoji)
                                                else {
                                                    val index = messages.indexOfFirst { it.id == id }
                                                    if (index >= 0) messages[index] = messages[index].copy(
                                                        reactions = listOfNotNull(emoji?.let { ChatReaction(it, 1, true) }),
                                                    )
                                                    index >= 0
                                                }
                                            },
                                        )
                                    }
                                    Tab.Tasks -> Tasks(if (sharedPair != null) snapshot.tasks.map { it.text to it.done } else tasks,
                                        topSpace, add = { text ->
                                            if (sharedPair != null) content.edit(sharedPair, "task.add", text)
                                            else tasks.add(text to false)
                                        }) { index ->
                                        if (sharedPair != null) {
                                            val item = snapshot.tasks[index]
                                            scope.launch { content.edit(sharedPair, "task.set", id = item.id, done = !item.done) }
                                        } else {
                                            val (title, checked) = tasks[index]
                                            tasks[index] = title to !checked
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
                                        border = BorderStroke(1.dp, palette.border),
                                    )
                                    Tab.Profile -> Profile(displayName, avatar, topSpace, save = {
                                        if (!demoMode && onProfileNameChanged != null) onProfileNameChanged(it) else name = it
                                    }, extras = {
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
                                            ProfileSection("демо-режим") {
                                                TextButton(onClick = { demoMode = false }) {
                                                    Text("выйти из демо")
                                                }
                                            }
                                        } else {
                                            profileExtras()
                                        }
                                    })
                                    Tab.Map -> Unit
                                }
                            }
                        }
                        TogetherTabBar(tab) { tab = it }
                    }
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(bottom = 94.dp))
                    if (tab == Tab.Map && (partner.point != null || partner.status != null)) {
                        Box(Modifier.align(Alignment.BottomStart).windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(start = 16.dp, end = 80.dp, bottom = 132.dp)) {
                            if (partner.point != null) {
                                FilledTonalButton(onClick = { focusRequest++ }, shape = SquircleShape(16.dp)) {
                                    Text("к партнёру")
                                }
                            } else {
                                Surface(shape = SquircleShape(12.dp)) {
                                    Text(partner.status.orEmpty(), Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                        style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                    Box(
                        Modifier.fillMaxWidth()
                            .onSizeChanged { headerHeight = it.height }
                            .background(
                                Brush.verticalGradient(
                                    0f to palette.background.copy(alpha = .94f),
                                    .62f to palette.background.copy(alpha = .80f),
                                    1f to palette.background.copy(alpha = 0f),
                                ),
                            )
                            .statusBarsPadding(),
                    ) {
                        tabTransition.AnimatedContent(
                            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                        ) { screen ->
                            Box(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 22.dp)) {
                                val chatPartner = presence?.partner
                                val chatName = when {
                                    demoMode -> "Саша"
                                    presence != null -> chatPartner?.name
                                    else -> (account.pair?.get("partner") as? JsonObject)?.let {
                                        it.text("name")?.takeIf(String::isNotBlank) ?: "партнёр"
                                    }
                                }
                                if (screen == Tab.Chat && chatName != null) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth()
                                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                            .padding(horizontal = 24.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(chatName, Modifier.semantics { heading() }, color = palette.ink,
                                            style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                                        val status = if (demoMode) "демо-партнёр" else chatPartner?.statusLabel()
                                        status?.let {
                                            Text(it, color = palette.muted, style = MaterialTheme.typography.labelMedium,
                                                textAlign = TextAlign.Center)
                                        }
                                    }
                                } else {
                                    Text(
                                        screen.title,
                                        modifier = Modifier.fillMaxWidth()
                                            .padding(horizontal = if (screen == Tab.Ideas || screen == Tab.Profile) 76.dp else 0.dp),
                                        color = palette.ink,
                                        style = MaterialTheme.typography.displaySmall,
                                        fontWeight = FontWeight.ExtraBold,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                                if (screen == Tab.Profile && tab == Tab.Profile && !demoMode && account.pair == null) {
                                    FilledTonalIconButton(
                                        onClick = { scope.launch { account.invite() } },
                                        enabled = !account.busy,
                                        modifier = Modifier.align(Alignment.CenterEnd)
                                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                            .padding(horizontal = 24.dp)
                                            .size(48.dp)
                                            .semantics { contentDescription = "создать код пары" },
                                        shape = SquircleShape(16.dp),
                                    ) {
                                        val tint = LocalContentColor.current
                                        Canvas(Modifier.size(24.dp)) {
                                            val half = size.width / 2
                                            val margin = 4.dp.toPx()
                                            val end = size.width - margin
                                            val stroke = 2.dp.toPx()
                                            drawLine(tint, Offset(margin, half), Offset(end, half), stroke, StrokeCap.Round)
                                            drawLine(tint, Offset(half, margin), Offset(half, end), stroke, StrokeCap.Round)
                                        }
                                    }
                                }
                                if (screen == Tab.Ideas && tab == Tab.Ideas) {
                                    val back = openIdeaFolder != null
                                    IdeaHeaderButton(
                                        modifier = Modifier
                                            .align(if (back) Alignment.CenterStart else Alignment.CenterEnd)
                                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                            .padding(horizontal = 24.dp),
                                        back = back,
                                        dark = appearance.dark,
                                        onClick = {
                                            if (back) openIdeaFolder = null else creatingIdeaFolder = true
                                        },
                                    )
                                }
                            }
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
    fun select(dark: Boolean, pink: Boolean) = onSelect(
        when {
            pink && dark -> Appearance.PinkDark
            pink -> Appearance.PinkLight
            dark -> Appearance.BlueDark
            else -> Appearance.BlueLight
        }
    )
    ProfileSection("оформление") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(false to "синий", true to "розовый").forEach { (pink, label) ->
                val selected = current.key.startsWith(if (pink) "pink" else "blue")
                FilterChip(selected = selected, onClick = { select(current.dark, pink) }, label = { Text(label) },
                    leadingIcon = {
                        Box(Modifier.size(12.dp).background(
                            if (pink) Appearance.PinkLight.accent else Appearance.BlueLight.accent,
                            SquircleShape(5.dp)
                        ))
                    },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = palette.accentSurface, selectedLabelColor = palette.ink))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(false to "светлая", true to "тёмная").forEach { (dark, label) ->
                FilterChip(selected = current.dark == dark,
                    onClick = { select(dark, current.key.startsWith("pink")) }, label = { Text(label) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = palette.accentSurface, selectedLabelColor = palette.ink))
            }
        }
    }
}

@Composable
private fun TogetherTabBar(selectedTab: Tab, onSelect: (Tab) -> Unit) {
    val tabs = Tab.entries
    val tabShape = SquircleShape(20.dp)
    val tabSpacing = 4.dp
    val tabHeight = 52.dp
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val palette = LocalPalette.current
    val inactiveIconColor = if (palette.appearance.dark) Color(0xFFA8A8A8) else Color(0xFF707070)
    val inactiveIconTint = remember(inactiveIconColor) { accentIconTint(inactiveIconColor) }
    var draggedIndex by remember { mutableStateOf<Float?>(null) }
    val selectTab by rememberUpdatedState(onSelect)
    val animatedIndex by animateFloatAsState(
        targetValue = draggedIndex ?: selectedTab.ordinal.toFloat(),
        animationSpec = if (draggedIndex == null) TabMotion else snap(),
        label = "Active tab indicator",
    )
    val indicatorIndex = draggedIndex ?: animatedIndex
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        shape = SquircleShape(32.dp),
        color = palette.panel,
        border = BorderStroke(1.dp, palette.border),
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
                        val distance = abs(indicatorIndex - (draggedIndex ?: selectedTab.ordinal.toFloat()))
                        val arrival = (1f - distance / .25f).coerceIn(0f, 1f)
                        val pulse = 4f * arrival * (1f - arrival)
                        scaleY = 1f + .022f * pulse * pulse
                    }
                    .background(palette.appearance.accent, tabShape),
            )
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup()
                    .pointerInput(tabWidth, stride, isRtl) {
                        fun dragTo(x: Float) {
                            val distanceFromStart = if (isRtl) size.width - x else x
                            val index = ((distanceFromStart - tabWidth.toPx() / 2f) / stride.toPx())
                                .coerceIn(0f, tabs.lastIndex.toFloat())
                            val nearest = index.roundToInt()
                            if (draggedIndex?.roundToInt() != nearest) selectTab(tabs[nearest])
                            draggedIndex = index
                        }
                        detectDragGestures(
                            orientationLock = Orientation.Horizontal,
                            onDrag = { change, _ -> dragTo(change.position.x) },
                            onDragEnd = { up ->
                                dragTo(up.position.x)
                                draggedIndex = null
                            },
                            onDragCancel = { draggedIndex = null },
                        )
                    },
                horizontalArrangement = Arrangement.spacedBy(tabSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEach { item ->
                    val selected = item == selectedTab
                    val emphasis = if (selected) {
                        (1f - abs(indicatorIndex - item.ordinal)).coerceIn(0f, 1f)
                    } else 0f
                    val iconSelection by animateFloatAsState(
                        targetValue = if (selected) 1f else 0f,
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
                                interactionSource = null,
                                indication = null,
                                role = Role.Tab,
                                onClick = { onSelect(item) },
                            )
                            .semantics { contentDescription = item.title },
                    ) {
                        val icon = painterResource(item.icon)
                        Image(
                            painter = if (selected) remember(icon, item) { SelectedTabPainter(item, icon) } else icon,
                            contentDescription = null,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(26.dp)
                                .graphicsLayer {
                                    val progress = iconSelection.coerceIn(0f, 1f)
                                    val scale = 1f + .18f * (1f - progress)
                                    scaleX = scale
                                    scaleY = scale
                                    translationY = -6.dp.toPx() * progress
                                },
                            colorFilter = if (selected) null else inactiveIconTint,
                        )
                        Text(
                            item.title,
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
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it.take(500) },
            enabled = !sending,
            modifier = Modifier.weight(1f),
            label = { Text(label) },
            singleLine = true,
            shape = ControlShape,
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
private fun Tasks(tasks: List<Pair<String, Boolean>>, topSpace: Dp, add: suspend (String) -> Boolean, toggle: (Int) -> Unit) {
    val palette = LocalPalette.current
    Column(Modifier.fillMaxSize().imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = topSpace, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                val status = if (tasks.isEmpty()) "пока нет задач"
                else "выполнено ${tasks.count { it.second }} из ${tasks.size}"
                Text(status, Modifier.padding(bottom = 4.dp), color = palette.label)
            }
            items(tasks.withIndex().sortedBy { it.value.second }) { (index, task) ->
                val (title, checked) = task
                Surface(color = palette.panel, shape = ControlShape, border = BorderStroke(1.dp, palette.border)) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { toggle(index) })
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Checkbox(checked, onCheckedChange = null)
                        Text(title, color = if (checked) palette.muted else palette.ink)
                    }
                }
            }
        }
        EntryField("новая задача", "добавить", Modifier.padding(horizontal = 24.dp), add)
    }
}

@Composable
internal fun ProfileSection(title: String?, content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalPalette.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        color = palette.panel,
        border = BorderStroke(1.dp, palette.border),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            title?.let { Text(it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
            content()
        }
    }
}

@Composable
private fun Profile(name: String, avatar: ImageBitmap?, topSpace: Dp, save: (String) -> Unit, extras: @Composable () -> Unit) {
    var editing by remember(name) { mutableStateOf(false) }
    var draft by remember(name) { mutableStateOf(name) }
    Column(
        modifier = Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = topSpace, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ProfileSection(title = null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Avatar(name, avatar, Modifier.size(56.dp))
                Text(
                    name, Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                )
                if (!editing) {
                    TextButton(onClick = {
                        draft = name
                        editing = true
                    }) { Text("изменить") }
                }
            }
            if (editing) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("имя") },
                    singleLine = true,
                    shape = ControlShape,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = draft.isNotBlank() && draft.trim() != name,
                        shape = ControlShape,
                        onClick = { save(draft.trim()) },
                    ) { Text("сохранить") }
                    TextButton(onClick = { editing = false }) { Text("отмена") }
                }
            }
        }
        extras()
        Spacer(Modifier.height(8.dp))
    }
}
