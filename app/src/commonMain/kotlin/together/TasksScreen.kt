@file:OptIn(kotlin.time.ExperimentalTime::class, kotlin.uuid.ExperimentalUuidApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class)

package together

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid
import together.account.SharedTask
import together.account.TaskAssignee
import together.account.TaskDraft
import together.account.TaskChecklistItem
import together.account.TaskChecklistLimit
import together.account.TaskChecklistTextLimit
import together.account.TaskPlanning
import together.account.TaskReminderRule
import together.account.TaskRepeat
import together.ui.SquircleShape

private val months = listOf("янв.", "фев.", "мар.", "апр.", "мая", "июня", "июля", "авг.", "сент.", "окт.", "нояб.", "дек.")

private fun LocalDate.label() = "${day} ${months[month.ordinal]} ${year}"

private fun LocalTime.label() = "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"

private fun Long.localDateTime(zone: TimeZone) = Instant.fromEpochMilliseconds(this).toLocalDateTime(zone)

private fun LocalDate.relativeLabel(today: LocalDate): String = when {
    this == today -> "сегодня"
    this == today.plus(1, DateTimeUnit.DAY) -> "завтра"
    year == today.year -> "$day ${months[month.ordinal]}"
    else -> label()
}

private fun Long.timestampLabel(zone: TimeZone, today: LocalDate): String {
    val local = localDateTime(zone)
    return "${local.date.relativeLabel(today)}, ${local.time.label()}"
}

private fun TaskAssignee.label(partner: String) = when (this) {
    TaskAssignee.Anyone -> "любой из нас"
    TaskAssignee.Me -> "я"
    TaskAssignee.Partner -> partner
}

internal class TaskEditorState(val original: SharedTask?) {
    val zone = original?.draft?.planning?.zone?.let { runCatching { TimeZone.of(it) }.getOrNull() }
        ?: TimeZone.currentSystemDefault()
    private val originalDateTime = original?.draft?.dueAt?.localDateTime(zone)
    var title by mutableStateOf(original?.draft?.title.orEmpty())
    var note by mutableStateOf(original?.draft?.note.orEmpty())
    var assignee by mutableStateOf(original?.draft?.assignee ?: TaskAssignee.Anyone)
    var day by mutableStateOf(original?.draft?.dueDay ?: originalDateTime?.date)
    var time by mutableStateOf(originalDateTime?.time)
    var repeat by mutableStateOf(original?.draft?.planning?.repeat ?: TaskRepeat.None)
    var reminder by mutableStateOf(original?.draft?.planning?.reminder ?: TaskReminderRule.None)
    var checklist by mutableStateOf(original?.draft?.checklist.orEmpty())

    val activeReminder: TaskReminderRule
        get() = reminder.takeIf { day != null && (it.timed == null || it.timed == (time != null)) } ?: TaskReminderRule.None

    private fun deadline(): Instant? {
        val date = day ?: return null
        val clock = time ?: return null
        return original?.draft?.dueAt?.takeIf { date == originalDateTime?.date && clock == originalDateTime?.time }
            ?.let(Instant::fromEpochMilliseconds)
            ?: LocalDateTime(date, clock).toInstant(zone)
    }

    val invalidTime: Boolean
        get() {
            val date = day ?: return false
            val clock = time ?: return false
            val local = deadline()?.toLocalDateTime(zone)
            return local?.date != date || local?.time != clock
        }

    val canSave: Boolean get() = title.isNotBlank() && !invalidTime

    fun draft() = TaskDraft(
        title = title.trim(),
        note = note.trim(),
        dueDay = day.takeIf { time == null },
        dueAt = deadline()?.toEpochMilliseconds(),
        assignee = assignee,
        planning = TaskPlanning(repeat.takeIf { day != null } ?: TaskRepeat.None, activeReminder, zone.id,
            original?.draft?.planning?.demoAnchorDay?.takeIf { day == (original.draft.dueDay ?: originalDateTime?.date) }),
        checklist = checklist.mapNotNull { item -> item.text.trim().takeIf(String::isNotEmpty)?.let { item.copy(text = it) } },
    )
}

private enum class TaskSection(val title: String) {
    Overdue("просрочено"), Today("сегодня"), Upcoming("предстоящие"), NoDeadline("без срока"), Done("выполнено"),
}

private fun SharedTask.section(now: Instant, today: LocalDate, zone: TimeZone): TaskSection {
    if (done) return TaskSection.Done
    val due = draft.dueAt
    val date = draft.dueDay ?: due?.localDateTime(zone)?.date ?: return TaskSection.NoDeadline
    return when {
        date < today || (due != null && due <= now.toEpochMilliseconds()) -> TaskSection.Overdue
        date == today -> TaskSection.Today
        else -> TaskSection.Upcoming
    }
}

@Composable
internal fun TasksScreen(
    tasks: List<SharedTask>,
    partner: String,
    topSpace: Dp,
    bottomSpace: Dp,
    saving: Boolean,
    onOpen: (SharedTask) -> Unit,
    onToggle: suspend (SharedTask) -> Unit,
    onClaim: (suspend (SharedTask) -> Unit)?,
    requestNotifications: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable { mutableStateOf<TaskAssignee?>(null) }
    var completedExpanded by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val now by produceState(Clock.System.now()) {
        while (true) {
            value = Clock.System.now()
            delay(10_000)
        }
    }
    val zone = TimeZone.currentSystemDefault()
    val today = now.toLocalDateTime(zone).date
    val sections = remember(tasks, filter, now, zone) {
        tasks.asSequence()
            .filter { filter == null || it.draft.assignee == filter }
            .groupBy { it.section(now, today, zone) }
            .mapValues { (section, entries) ->
                when (section) {
                    TaskSection.Done -> entries.sortedByDescending { it.completedAt ?: it.id }
                    TaskSection.NoDeadline -> entries.asReversed()
                    else -> entries.sortedBy {
                        it.draft.dueAt ?: it.draft.dueDay?.atStartOfDayIn(zone)?.toEpochMilliseconds() ?: Long.MAX_VALUE
                    }
                }
            }
    }
    val showCompleted = completedExpanded ?: (sections.keys == setOf(TaskSection.Done))
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = topSpace, bottom = bottomSpace + 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (tasks.isNotEmpty()) item {
            TaskSegments(
                options = listOf(null to "все", TaskAssignee.Me to "мои", TaskAssignee.Partner to "партнёра"),
                selected = filter,
                onSelect = { filter = it },
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
        if (requestNotifications != null && tasks.any { !it.done && (it.remindAt ?: 0L) > now.toEpochMilliseconds() }) {
            item(key = "task-notifications") { TaskNotificationButton(requestNotifications) }
        }
        if (sections.isEmpty()) item {
            Column(
                Modifier.fillMaxWidth().padding(top = 42.dp, start = 16.dp, end = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier.size(52.dp).background(colors.secondaryContainer, ControlShape),
                    contentAlignment = Alignment.Center,
                ) { TaskIcon(TaskGlyph.Check, inactiveTabIconColor(), Modifier.size(25.dp)) }
                Text(if (tasks.isEmpty()) "пока нет задач" else "нет задач по этому фильтру",
                    Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                if (tasks.isEmpty()) {
                    Text("нажми +, чтобы добавить первую", style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            }
        }
        for (section in TaskSection.entries) {
            val entries = sections[section] ?: continue
            item(key = section.name) {
                if (section == TaskSection.Done) {
                    CompletedHeading(entries.size, showCompleted) { completedExpanded = !showCompleted }
                } else {
                    TaskSectionTitle(
                        section, entries.size,
                        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 14.dp, bottom = 2.dp),
                    )
                }
            }
            if (section == TaskSection.Done && !showCompleted) continue
            items(entries, key = { it.id }) { task ->
                TaskCard(
                    task, partner, section == TaskSection.Overdue, zone, today, saving,
                    modifier = Modifier.animateItem(),
                    actions = TaskCardActions(
                        open = { onOpen(task) },
                        toggle = { scope.launch { onToggle(task) } },
                        claim = if (onClaim != null && !task.done && task.draft.assignee == TaskAssignee.Anyone) {
                            { scope.launch { onClaim(task) } }
                        } else null,
                    ),
                )
            }
        }
    }
}

@Composable
private fun CompletedHeading(count: Int, expanded: Boolean, onToggle: () -> Unit) {
    val rotation by animateFloatAsState(if (expanded) -90f else 90f, tween(180), label = "Completed tasks")
    val nextAction = if (expanded) "свернуть выполненные задачи" else "показать выполненные задачи"
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp).clip(ControlShape)
            .clickable(role = Role.Button, onClickLabel = nextAction, onClick = onToggle)
            .semantics { stateDescription = if (expanded) "развёрнуто" else "свёрнуто" }
            .heightIn(min = 44.dp).padding(start = 4.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TaskSectionTitle(TaskSection.Done, count, Modifier.weight(1f))
        TaskIcon(TaskGlyph.Chevron, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(18.dp).rotate(rotation))
    }
}

@Composable
private fun TaskSectionTitle(section: TaskSection, count: Int, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(section.title, Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.ExtraBold,
            color = if (section == TaskSection.Overdue) colors.error else colors.onBackground)
        Text(count.toString(), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
    }
}

private data class TaskCardActions(val open: () -> Unit, val toggle: () -> Unit, val claim: (() -> Unit)?)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskCard(
    task: SharedTask,
    partner: String,
    overdue: Boolean,
    zone: TimeZone,
    today: LocalDate,
    saving: Boolean,
    modifier: Modifier,
    actions: TaskCardActions,
) {
    val colors = MaterialTheme.colorScheme
    val due = task.draft.dueDay?.relativeLabel(today) ?: task.draft.dueAt?.timestampLabel(zone, today)
    val panel = if (task.done) lerp(colors.background, colors.surface, .64f) else colors.surface
    Surface(shape = CardShape, color = panel, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(start = 5.dp)) {
            TaskCheck(task.done, enabled = !saving, onToggle = actions.toggle, modifier = Modifier.padding(top = 5.dp))
            Column(Modifier.weight(1f)) {
                Column(
                    Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "открыть задачу", onClick = actions.open)
                        .padding(start = 3.dp, end = 15.dp, top = 16.dp, bottom = if (actions.claim == null) 13.dp else 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        task.draft.title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (task.done) colors.onSurfaceVariant else colors.onSurface,
                        textDecoration = if (task.done) TextDecoration.LineThrough else null,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (task.draft.note.isNotBlank()) {
                        Text(task.draft.note, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (due != null || task.draft.assignee != TaskAssignee.Anyone ||
                        task.draft.planning.repeat != TaskRepeat.None || task.draft.checklist.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            if (due != null) TaskBadge(TaskGlyph.Clock, due, overdue = overdue, subdued = task.done)
                            if (task.draft.assignee != TaskAssignee.Anyone) {
                                TaskBadge(TaskGlyph.Person, task.draft.assignee.label(partner), subdued = true)
                            }
                            if (task.draft.planning.repeat != TaskRepeat.None) {
                                TaskBadge(TaskGlyph.Repeat, task.draft.planning.repeat.label, subdued = true)
                            }
                            if (task.draft.checklist.isNotEmpty()) {
                                val checked = task.draft.checklist.count { it.done }
                                TaskBadge(TaskGlyph.Checklist, "$checked/${task.draft.checklist.size}", subdued = true)
                            }
                        }
                    }
                    if (task.author.isNotBlank() || (task.done && task.completedBy != null)) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (task.author.isNotBlank()) {
                                TaskMetadata("автор", task.author, task.createdAt?.timestampLabel(zone, today))
                            }
                            if (task.done && task.completedBy != null) {
                                TaskMetadata("готово", task.completedBy, task.completedAt?.timestampLabel(zone, today))
                            }
                        }
                    }
                }
                if (actions.claim != null) {
                    FilledTonalButton(
                        onClick = actions.claim,
                        enabled = !saving,
                        shape = SquircleShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.padding(start = 3.dp, end = 15.dp, bottom = 8.dp),
                    ) {
                        Text("беру на себя", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskMetadata(label: String, name: String, timestamp: String?) {
    Text(listOfNotNull(label, name, timestamp).joinToString(" · "),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun <T> TaskSegments(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    BoxWithConstraints(
        modifier.fillMaxWidth().background(lerp(colors.surface, colors.secondaryContainer, .35f), ControlShape)
            .padding(4.dp).height(44.dp).selectableGroup(),
    ) {
        val width = maxWidth / options.size
        val offset by animateDpAsState(width * selectedIndex, animationSpec = tween(220), label = "Task selection")
        Box(
            Modifier.offset(x = offset).width(width).fillMaxHeight()
                .background(colors.secondaryContainer, SquircleShape(14.dp)),
        )
        Row(Modifier.fillMaxSize()) {
            for ((option, label) in options) {
                val active = option == selected
                Box(
                    Modifier.weight(1f).fillMaxHeight()
                        .selectable(active, onClick = { onSelect(option) }, enabled = enabled, role = Role.Tab)
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label, style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun TaskCheck(done: Boolean, enabled: Boolean, onToggle: () -> Unit, modifier: Modifier, itemLabel: String? = null) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.size(44.dp)
            .toggleable(done, enabled = enabled, role = Role.Checkbox, onValueChange = { onToggle() })
            .semantics {
                contentDescription = when {
                    itemLabel != null -> if (done) "снять отметку с пункта $itemLabel" else "отметить пункт $itemLabel"
                    done -> "вернуть в работу"
                    else -> "отметить выполненной"
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(24.dp).background(
                if (done) colors.primary else colors.secondaryContainer,
                SquircleShape(8.dp),
            ),
            contentAlignment = Alignment.Center,
        ) {
            if (done) TaskIcon(TaskGlyph.Check, colors.onPrimary, Modifier.size(17.dp))
        }
    }
}

@Composable
private fun TaskBadge(glyph: TaskGlyph, value: String, overdue: Boolean = false, subdued: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val color = when {
        overdue -> colors.onErrorContainer
        subdued -> colors.onSurfaceVariant
        else -> colors.onSecondaryContainer
    }
    val fill = when {
        overdue -> colors.errorContainer
        subdued -> lerp(colors.background, colors.secondaryContainer, .42f)
        else -> colors.secondaryContainer
    }
    val label = when (glyph) {
        TaskGlyph.Clock -> "срок"
        TaskGlyph.Repeat -> "повтор"
        TaskGlyph.Checklist -> "пункты"
        else -> "исполнитель"
    }
    Row(
        Modifier.background(fill, SquircleShape(9.dp)).clearAndSetSemantics { text = AnnotatedString("$label $value") }
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TaskIcon(glyph, color, Modifier.size(14.dp))
        Text(value, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private enum class TaskGlyph { Check, Clock, Calendar, Person, Chevron, Close, Trash, Repeat, Bell, Checklist }

@Composable
private fun TaskIcon(glyph: TaskGlyph, ink: Color, modifier: Modifier) {
    Canvas(modifier) {
        val stroke = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
            val path = Path()
            when (glyph) {
                TaskGlyph.Check -> {
                    path.moveTo(5.5f, 12f)
                    path.lineTo(10f, 16.5f)
                    path.lineTo(18.5f, 8f)
                }
                TaskGlyph.Clock -> {
                    drawCircle(ink, 8.5f, Offset(12f, 12f), style = stroke)
                    path.moveTo(12f, 7.5f)
                    path.lineTo(12f, 12f)
                    path.lineTo(15f, 14f)
                }
                TaskGlyph.Calendar -> {
                    drawRoundRect(ink, topLeft = Offset(3.5f, 5f), size = Size(17f, 15.5f),
                        cornerRadius = CornerRadius(3f), style = stroke)
                    path.moveTo(8f, 3f)
                    path.lineTo(8f, 7f)
                    path.moveTo(16f, 3f)
                    path.lineTo(16f, 7f)
                    path.moveTo(4f, 10f)
                    path.lineTo(20f, 10f)
                }
                TaskGlyph.Person -> {
                    drawCircle(ink, 3.4f, Offset(12f, 7.5f), style = stroke)
                    path.moveTo(5f, 20f)
                    path.cubicTo(5f, 12f, 19f, 12f, 19f, 20f)
                }
                TaskGlyph.Chevron -> {
                    path.moveTo(9f, 6f)
                    path.lineTo(15f, 12f)
                    path.lineTo(9f, 18f)
                }
                TaskGlyph.Close -> {
                    path.moveTo(6f, 6f)
                    path.lineTo(18f, 18f)
                    path.moveTo(18f, 6f)
                    path.lineTo(6f, 18f)
                }
                TaskGlyph.Trash -> {
                    path.moveTo(4f, 6.5f)
                    path.lineTo(20f, 6.5f)
                    path.moveTo(9f, 6.5f)
                    path.lineTo(9f, 4f)
                    path.lineTo(15f, 4f)
                    path.lineTo(15f, 6.5f)
                    path.moveTo(6.5f, 6.5f)
                    path.lineTo(7.5f, 20f)
                    path.lineTo(16.5f, 20f)
                    path.lineTo(17.5f, 6.5f)
                }
                TaskGlyph.Repeat -> {
                    path.moveTo(5f, 9f)
                    path.lineTo(5f, 7f)
                    path.quadraticTo(5f, 5f, 8f, 5f)
                    path.lineTo(19f, 5f)
                    path.moveTo(16f, 2f)
                    path.lineTo(19f, 5f)
                    path.lineTo(16f, 8f)
                    path.moveTo(19f, 15f)
                    path.lineTo(19f, 17f)
                    path.quadraticTo(19f, 19f, 16f, 19f)
                    path.lineTo(5f, 19f)
                    path.moveTo(8f, 16f)
                    path.lineTo(5f, 19f)
                    path.lineTo(8f, 22f)
                }
                TaskGlyph.Bell -> {
                    path.moveTo(4f, 17f)
                    path.quadraticTo(7f, 15f, 7f, 9f)
                    path.cubicTo(7f, 2f, 17f, 2f, 17f, 9f)
                    path.quadraticTo(17f, 15f, 20f, 17f)
                    path.close()
                    path.moveTo(10f, 20f)
                    path.quadraticTo(12f, 22f, 14f, 20f)
                }
                TaskGlyph.Checklist -> {
                    path.moveTo(3f, 7f)
                    path.lineTo(5f, 9f)
                    path.lineTo(8f, 5f)
                    path.moveTo(11f, 7f)
                    path.lineTo(21f, 7f)
                    path.moveTo(3f, 15f)
                    path.lineTo(5f, 17f)
                    path.lineTo(8f, 13f)
                    path.moveTo(11f, 15f)
                    path.lineTo(21f, 15f)
                }
            }
            drawPath(path, ink, style = stroke)
        }
    }
}

@Composable
private fun TaskSetting(
    glyph: TaskGlyph,
    title: String,
    value: String,
    enabled: Boolean,
    onClear: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 60.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(start = 13.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(34.dp).background(colors.secondaryContainer, SquircleShape(11.dp)), contentAlignment = Alignment.Center) {
                TaskIcon(glyph, inactiveTabIconColor(), Modifier.size(19.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            }
            if (enabled && onClear == null) {
                TaskIcon(TaskGlyph.Chevron, colors.onSurfaceVariant, Modifier.size(15.dp))
            }
        }
        if (onClear != null) {
            IconButton(onClick = onClear, enabled = enabled, modifier = Modifier.semantics {
                contentDescription = if (glyph == TaskGlyph.Calendar) "убрать дату" else "убрать время"
            }) {
                TaskIcon(TaskGlyph.Close, colors.onSurfaceVariant, Modifier.size(16.dp))
            }
        }
    }
}

@Composable
internal fun TaskEditor(
    editor: TaskEditorState,
    partner: String,
    topSpace: Dp,
    saving: Boolean,
    planning: Boolean,
    liveTask: SharedTask?,
    requestNotifications: (() -> Unit)?,
    onCheck: suspend (String, Boolean) -> Unit,
    onDelete: suspend () -> Boolean,
) {
    var pickingDay by remember { mutableStateOf(false) }
    var pickingTime by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val fieldColors = TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent,
    )
    val divider = lerp(colors.background, colors.onSurface, .11f)
    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = topSpace, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Surface(shape = CardShape, color = colors.surface) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 4.dp)) {
                TextField(
                    editor.title, { editor.title = it.take(500) },
                    Modifier.fillMaxWidth().semantics { contentDescription = editor.title.fieldLabel("название задачи") },
                    enabled = !saving, label = { Text("что нужно сделать") }, maxLines = 3,
                    textStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    colors = fieldColors,
                )
                HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = divider)
                TextField(
                    editor.note, { editor.note = it.take(1000) },
                    Modifier.fillMaxWidth().semantics { contentDescription = editor.note.fieldLabel("заметка") },
                    enabled = !saving, label = { Text("заметка") }, maxLines = 6,
                    textStyle = MaterialTheme.typography.bodyMedium, colors = fieldColors,
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TaskSettingsHeading("срок")
            Surface(shape = CardShape, color = colors.surface) {
                Column(Modifier.fillMaxWidth()) {
                    val today = Clock.System.now().toLocalDateTime(editor.zone).date
                    val shortcutColors = FilterChipDefaults.filterChipColors(
                        containerColor = lerp(colors.background, colors.secondaryContainer, .45f),
                        labelColor = colors.onSurfaceVariant,
                        selectedContainerColor = colors.secondaryContainer,
                        selectedLabelColor = colors.onSecondaryContainer,
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(start = 13.dp, end = 13.dp, top = 4.dp).selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for ((days, label) in listOf(0 to "сегодня", 1 to "завтра")) {
                            FilterChip(
                                selected = editor.day == today.plus(days, DateTimeUnit.DAY),
                                onClick = {
                                    editor.day = Clock.System.now().toLocalDateTime(editor.zone).date
                                        .plus(days, DateTimeUnit.DAY)
                                },
                                label = { Text(label) },
                                enabled = !saving,
                                shape = SquircleShape(11.dp),
                                border = null,
                                colors = shortcutColors,
                            )
                        }
                    }
                    TaskSetting(
                        TaskGlyph.Calendar, "дата", editor.day?.label() ?: "без срока", !saving,
                        onClear = if (editor.day == null) null else ({
                            editor.time = null
                            editor.day = null
                            editor.repeat = TaskRepeat.None
                            editor.reminder = TaskReminderRule.None
                        }),
                        onClick = { pickingDay = true },
                    )
                    if (editor.day != null) {
                        HorizontalDivider(Modifier.padding(start = 58.dp, end = 14.dp), color = divider)
                        TaskSetting(
                            TaskGlyph.Clock, "время", editor.time?.label() ?: "весь день", !saving,
                            onClear = if (editor.time == null) null else ({
                                editor.time = null
                                editor.reminder = editor.activeReminder
                            }),
                            onClick = { pickingTime = true },
                        )
                    }
                }
            }
            if (editor.invalidTime) Text(
                "в это время часы переводятся. выбери другое время",
                Modifier.padding(horizontal = 4.dp), color = colors.error, style = MaterialTheme.typography.bodySmall,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TaskSettingsHeading("исполнитель")
            TaskSegments(
                options = TaskAssignee.entries.map { it to it.label(partner) },
                selected = editor.assignee,
                onSelect = { editor.assignee = it },
                enabled = !saving,
            )
        }
        if (planning) {
            if (editor.day != null) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TaskSettingsHeading("планирование")
                    Surface(shape = CardShape, color = colors.surface) {
                        Column(Modifier.fillMaxWidth()) {
                            TaskSettingMenu(
                                TaskGlyph.Repeat, "повтор", editor.repeat.label, !saving,
                                TaskRepeat.entries.map { it to it.label },
                            ) { editor.repeat = it }
                            HorizontalDivider(Modifier.padding(start = 58.dp, end = 14.dp), color = divider)
                            TaskSettingMenu(
                                TaskGlyph.Bell, "напоминание", editor.activeReminder.label, !saving,
                                TaskReminderRule.entries.filter { it.timed == null || it.timed == (editor.time != null) }
                                    .map { it to it.label },
                            ) { editor.reminder = it }
                        }
                    }
                    if (editor.activeReminder != TaskReminderRule.None) {
                        if (editor.assignee == TaskAssignee.Anyone) Text(
                            "напоминание получит исполнитель задачи",
                            Modifier.padding(horizontal = 4.dp), color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (editor.assignee == TaskAssignee.Me && requestNotifications != null) {
                            TaskNotificationButton(requestNotifications)
                        }
                    }
                }
            }
            TaskChecklistEditor(editor, liveTask, saving, fieldColors, divider) { itemId, done ->
                scope.launch { onCheck(itemId, done) }
            }
        }
        if (editor.original != null) {
            TextButton(onClick = { confirmingDelete = true }, enabled = !saving) {
                TaskIcon(TaskGlyph.Trash, colors.error, Modifier.size(18.dp))
                Text("удалить задачу", Modifier.padding(start = 7.dp), color = colors.error)
            }
        }
    }
    if (pickingDay) {
        val selected = editor.day ?: Clock.System.now().toLocalDateTime(editor.zone).date
        val state = rememberDatePickerState(initialSelectedDateMillis = selected.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds(),
            yearRange = 1900..2200)
        DatePickerDialog(
            onDismissRequest = { pickingDay = false },
            shape = CardShape,
            confirmButton = {
                TextButton(enabled = state.selectedDateMillis != null, onClick = {
                    editor.day = state.selectedDateMillis?.localDateTime(TimeZone.UTC)?.date
                    pickingDay = false
                }) { Text("выбрать") }
            },
            dismissButton = { TextButton(onClick = { pickingDay = false }) { Text("отмена") } },
        ) { DatePicker(state = state) }
    }
    if (pickingTime) {
        val state = rememberTimePickerState(initialHour = editor.time?.hour ?: 18, initialMinute = editor.time?.minute ?: 0,
            is24Hour = true)
        Dialog(onDismissRequest = { pickingTime = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.padding(12.dp).widthIn(max = 360.dp).fillMaxWidth(), shape = CardShape) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("время", Modifier.align(Alignment.Start).padding(bottom = 16.dp), style = MaterialTheme.typography.titleLarge)
                    TimePicker(state = state, layoutType = TimePickerLayoutType.Vertical)
                    Row(Modifier.align(Alignment.End)) {
                        TextButton(onClick = { pickingTime = false }) { Text("отмена") }
                        TextButton(onClick = {
                            editor.time = LocalTime(state.hour, state.minute)
                            editor.reminder = editor.activeReminder
                            pickingTime = false
                        }) { Text("выбрать") }
                    }
                }
            }
        }
    }
    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { if (!saving) confirmingDelete = false },
            shape = CardShape,
            title = { Text("удалить задачу?") },
            text = { Text("она исчезнет из списка у обоих") },
            confirmButton = {
                TextButton(enabled = !saving, onClick = { scope.launch { if (onDelete()) confirmingDelete = false } }) {
                    Text("удалить", color = colors.error)
                }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { confirmingDelete = false }) { Text("отмена") } },
        )
    }
}

private fun String.fieldLabel(label: String) = if (isBlank()) label else "$label, $this"

@Composable
private fun <T> TaskSettingMenu(
    glyph: TaskGlyph,
    title: String,
    value: String,
    enabled: Boolean,
    options: List<Pair<T, String>>,
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        TaskSetting(glyph, title, value, enabled, onClick = { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((option, label) in options) DropdownMenuItem(
                text = { Text(label) },
                onClick = {
                    open = false
                    onSelect(option)
                },
            )
        }
    }
}

@Composable
private fun TaskNotificationButton(request: () -> Unit) {
    FilledTonalButton(onClick = request, shape = ControlShape, modifier = Modifier.fillMaxWidth()) {
        TaskIcon(TaskGlyph.Bell, inactiveTabIconColor(), Modifier.size(19.dp))
        Text("разрешить уведомления о задачах", Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun TaskChecklistEditor(
    editor: TaskEditorState,
    liveTask: SharedTask?,
    saving: Boolean,
    colors: TextFieldColors,
    divider: Color,
    toggle: (String, Boolean) -> Unit,
) {
    val liveItems = remember(liveTask?.draft?.checklist) { liveTask?.draft?.checklist.orEmpty().associateBy { it.id } }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TaskSettingsHeading("чек-лист")
        Surface(shape = CardShape, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth()) {
                editor.checklist.forEachIndexed { index, item ->
                    key(item.id) {
                        if (index > 0) HorizontalDivider(Modifier.padding(start = 48.dp, end = 14.dp), color = divider)
                        val live = liveItems[item.id]
                        val label = item.text.ifBlank { "пункт ${index + 1}" }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            TaskCheck(live?.done == true, enabled = !saving && live != null && liveTask?.done == false,
                                onToggle = { if (live != null) toggle(item.id, !live.done) }, modifier = Modifier, itemLabel = label)
                            TextField(
                                item.text,
                                { text ->
                                    editor.checklist = editor.checklist.map {
                                        if (it.id == item.id) it.copy(text = text.take(TaskChecklistTextLimit)) else it
                                    }
                                },
                                Modifier.weight(1f).semantics { contentDescription = label },
                                enabled = !saving, placeholder = { Text("пункт ${index + 1}") },
                                singleLine = true, textStyle = MaterialTheme.typography.bodyMedium, colors = colors,
                            )
                            IconButton(enabled = !saving, onClick = { editor.checklist = editor.checklist.filterNot { it.id == item.id } },
                                modifier = Modifier.semantics { contentDescription = "удалить пункт $label" }) {
                                TaskIcon(TaskGlyph.Close, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(15.dp))
                            }
                        }
                    }
                }
                TextButton(
                    onClick = { editor.checklist = editor.checklist + TaskChecklistItem(Uuid.random().toString()) },
                    enabled = !saving && editor.checklist.size < TaskChecklistLimit,
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) { Text("добавить пункт") }
            }
        }
    }
}

@Composable
private fun TaskSettingsHeading(title: String) {
    Text(title, Modifier.padding(start = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.ExtraBold)
}
