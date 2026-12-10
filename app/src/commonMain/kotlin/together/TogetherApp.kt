package together

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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
import together.ui.accentIconTint
import together.ui.togetherTypography

private val Paper = Color(0xFFF6F4ED)
private val Ink = Color(0xFF202C25)
private val Green = Color(0xFF235943)
private val Mint = Color(0xFFDCEAC7)
private val Muted = Color(0xFF52645A)
private val InactiveTabIconTint = accentIconTint(Color(0xFF707070))
private val CheckboxShape = SquircleShape(6.dp)
private val MapMarkerShape = SquircleShape(14.dp)
private val ControlShape = SquircleShape(18.dp)
private val CardShape = SquircleShape(24.dp)
private val MapFrameShape = SquircleShape(28.dp)
private val TabMotion = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMedium,
    visibilityThreshold = .005f,
)

private enum class Tab(val title: String, val icon: DrawableResource) {
    Chat("Чат", Res.drawable.tab_chat),
    Tasks("Задачи", Res.drawable.tab_tasks),
    Map("Карта", Res.drawable.tab_map),
    Ideas("Идеи", Res.drawable.tab_ideas),
    Profile("Профиль", Res.drawable.tab_profile)
}

private data class Place(val name: String, val details: String, val x: Float, val y: Float)
private val places = listOf(
    Place("Сад у реки", "Место встречи · 12:00", .26f, .29f),
    Place("Мастерская", "Подготовка материалов · 14:30", .68f, .46f),
    Place("Городской парк", "Прогулка команды · 16:00", .46f, .74f)
)

@Composable
fun TogetherApp(accent: Color = Green, overlay: @Composable () -> Unit = {}) {
    var tab by remember { mutableStateOf(Tab.Map) }
    var selectedPlace by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("Анна") }
    val messages = remember { mutableStateListOf("Маша" to "Встречаемся в саду у реки в 12:00?") }
    val tasks = remember {
        mutableStateListOf("Подтвердить место встречи" to true, "Взять материалы" to false, "Написать команде" to false)
    }

    MaterialTheme(
        colorScheme = lightColorScheme(primary = accent, onSurface = Ink, surface = Paper, secondaryContainer = Mint),
        typography = togetherTypography(),
    ) {
        Column(Modifier.fillMaxSize().background(Paper).safeDrawingPadding()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp)) {
                Text("together.", color = Green, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Text(
                    tab.title,
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp)) {
                when (tab) {
                    Tab.Map -> PlacesMap(selectedPlace) { selectedPlace = it }
                    Tab.Chat -> Chat(messages) { messages.add(name to it) }
                    Tab.Tasks -> Tasks(tasks) { index ->
                        val (title, checked) = tasks[index]
                        tasks[index] = title to !checked
                    }
                    Tab.Ideas -> Text("Пока нет идей", color = Muted)
                    Tab.Profile -> Profile(name) { name = it }
                }
            }
            TogetherTabBar(tab) { tab = it }
        }
        overlay()
    }
}

@Composable
private fun TogetherTabBar(selectedTab: Tab, onSelect: (Tab) -> Unit) {
    val tabs = Tab.entries
    val tabShape = SquircleShape(20.dp)
    val tabSpacing = 4.dp
    val tabHeight = 52.dp
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val accent = MaterialTheme.colorScheme.primary
    val activeIconTint = remember(accent) { accentIconTint(accent) }
    val indicatorColor = lerp(Paper, accent, .16f)
    val indicatorIndex by animateFloatAsState(
        targetValue = selectedTab.ordinal.toFloat(),
        animationSpec = TabMotion,
        label = "Active tab indicator",
    )
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        shape = SquircleShape(32.dp),
        color = Color(0xFFFFFEF9),
        border = BorderStroke(1.dp, Color(0xFFE5E3D8)),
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
                        val distance = abs(indicatorIndex - selectedTab.ordinal)
                        val arrival = (1f - distance / .25f).coerceIn(0f, 1f)
                        val pulse = 4f * arrival * (1f - arrival)
                        scaleY = 1f + .022f * pulse * pulse
                    }
                    .background(indicatorColor, tabShape),
            )
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(tabSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEach { item ->
                    val selected = item == selectedTab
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
                        Image(
                            painter = painterResource(item.icon),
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
                            colorFilter = if (selected) activeIconTint else InactiveTabIconTint,
                        )
                        Text(
                            item.title,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 5.dp)
                                .graphicsLayer {
                                    alpha = if (selected) {
                                        (1f - abs(indicatorIndex - item.ordinal)).coerceIn(0f, 1f)
                                    } else {
                                        0f
                                    }
                                }
                                .clearAndSetSemantics {},
                            color = accent,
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
private fun PlacesMap(selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val mapWidth = maxWidth
            val mapHeight = maxHeight
            Surface(Modifier.fillMaxSize(), shape = MapFrameShape, color = Color(0xFFE7E9D8)) {
                Canvas(Modifier.fillMaxSize()) {
                    val river = Path().apply {
                        moveTo(size.width * .74f, -20f)
                        cubicTo(size.width * .45f, size.height * .25f, size.width * 1.14f, size.height * .49f, size.width * .72f, size.height + 30f)
                    }
                    drawPath(river, Color(0xFFBDDAD4), style = Stroke(56.dp.toPx()))
                    for (index in 0..6) {
                        val y = size.height * (.07f + index * .15f)
                        drawLine(Paper, Offset(0f, y), Offset(size.width, y + size.height * .12f), 5.dp.toPx())
                    }
                    for (index in 0..4) {
                        val x = size.width * (.12f + index * .19f)
                        drawLine(Paper, Offset(x, 0f), Offset(x - size.width * .15f, size.height), 5.dp.toPx())
                    }
                }
            }
            places.forEachIndexed { index, place ->
                val active = index == selected
                FilledIconToggleButton(
                    checked = active,
                    onCheckedChange = { onSelect(index) },
                    modifier = Modifier
                        .offset(mapWidth * place.x - 24.dp, mapHeight * place.y - 24.dp)
                        .size(48.dp)
                        .semantics { contentDescription = place.name },
                    shape = MapMarkerShape,
                    colors = IconButtonDefaults.filledIconToggleButtonColors(
                        containerColor = Paper, contentColor = Green,
                        checkedContainerColor = Green, checkedContentColor = Color.White
                    )
                ) {
                    Text("${index + 1}", fontWeight = FontWeight.Bold)
                }
            }
        }
        val place = places[selected]
        Surface(color = Mint, shape = CardShape) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(place.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(place.details, color = Muted)
            }
        }
    }
}

@Composable
private fun Chat(messages: List<Pair<String, String>>, send: (String) -> Unit) {
    var draft by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(messages) { (author, message) ->
                Surface(color = Mint, shape = ControlShape) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(author, color = Green, fontWeight = FontWeight.Bold)
                        Text(message)
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f),
                label = { Text("Сообщение") },
                singleLine = true,
                shape = ControlShape,
            )
            Button(
                enabled = draft.isNotBlank(),
                shape = ControlShape,
                onClick = {
                    send(draft.trim())
                    draft = ""
                },
            ) { Text("Отправить") }
        }
    }
}

@Composable
private fun Tasks(tasks: List<Pair<String, Boolean>>, toggle: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Выполнено ${tasks.count { it.second }} из ${tasks.size}", color = Muted)
        tasks.forEachIndexed { index, (title, checked) ->
            Surface(color = Mint, shape = ControlShape) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = checked, role = Role.Checkbox, onValueChange = { toggle(index) })
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        Surface(
                            modifier = Modifier.size(20.dp),
                            shape = CheckboxShape,
                            color = if (checked) Green else Color.Transparent,
                            border = if (checked) null else BorderStroke(2.dp, Muted),
                        ) {
                            if (checked) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        "✓",
                                        modifier = Modifier.clearAndSetSemantics {},
                                        color = Color.White,
                                        fontFamily = FontFamily.Default,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(title)
                }
            }
        }
    }
}

@Composable
private fun Profile(name: String, save: (String) -> Unit) {
    var draft by remember { mutableStateOf(name) }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(
            Modifier.size(76.dp).background(Mint, CardShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(name.take(1).uppercase(), style = MaterialTheme.typography.headlineLarge, color = Green)
        }
        Text(name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Имя") },
            singleLine = true,
            shape = ControlShape,
        )
        Button(
            enabled = draft.isNotBlank() && draft.trim() != name,
            shape = ControlShape,
            onClick = { save(draft.trim()) },
        ) {
            Text("Сохранить")
        }
    }
}
