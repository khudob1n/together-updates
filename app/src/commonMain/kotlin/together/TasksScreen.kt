@file:OptIn(kotlin.time.ExperimentalTime::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package together

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant
import together.account.SharedTask
import together.account.TaskAssignee
import together.account.TaskDraft

private val months = listOf("янв.", "фев.", "мар.", "апр.", "мая", "июня", "июля", "авг.", "сент.", "окт.", "нояб.", "дек.")

private fun LocalDate.label() = "${day} ${months[month.ordinal]} ${year}"

private fun LocalTime.label() = "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"

private fun Long.localDateTime(zone: TimeZone) = Instant.fromEpochMilliseconds(this).toLocalDateTime(zone)

private fun Long.timestampLabel(zone: TimeZone): String {
    val local = localDateTime(zone)
    return "${local.date.label()} · ${local.time.label()}"
}

private fun TaskAssignee.label(partner: String) = when (this) {
    TaskAssignee.Anyone -> "любой из нас"
    TaskAssignee.Me -> "я"
    TaskAssignee.Partner -> partner
}

internal class TaskEditorState(val original: SharedTask?, val zone: TimeZone = TimeZone.currentSystemDefault()) {
    private val originalDateTime = original?.draft?.dueAt?.localDateTime(zone)
    var title by mutableStateOf(original?.draft?.title.orEmpty())
    var note by mutableStateOf(original?.draft?.note.orEmpty())
    var assignee by mutableStateOf(original?.draft?.assignee ?: TaskAssignee.Anyone)
    var day by mutableStateOf(original?.draft?.dueDay ?: originalDateTime?.date)
    var time by mutableStateOf(originalDateTime?.time)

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
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable { mutableStateOf<TaskAssignee?>(null) }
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
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = topSpace, bottom = bottomSpace + 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (tasks.isNotEmpty()) item {
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((value, label) in listOf(null to "все", TaskAssignee.Me to "мои", TaskAssignee.Partner to "партнёра")) {
                    FilterChip(
                        selected = filter == value,
                        onClick = { filter = value },
                        label = { Text(label) },
                        shape = ControlShape,
                        border = null,
                    )
                }
            }
        }
        if (sections.isEmpty()) item {
            val heading = if (tasks.isEmpty()) "пока нет задач" else "здесь пока пусто"
            ProfileSection(heading) {
                Text(if (tasks.isEmpty()) "нажми плюс, чтобы добавить первую" else "выбери «все», чтобы увидеть общий список",
                    color = colors.onSurfaceVariant)
            }
        }
        for (section in TaskSection.entries) {
            val entries = sections[section] ?: continue
            item(key = section.name) {
                Text(
                    section.title,
                    Modifier.padding(top = 8.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (section == TaskSection.Overdue) colors.error else colors.onBackground,
                )
            }
            items(entries, key = { it.id }) { task ->
                TaskCard(task, partner, section == TaskSection.Overdue, zone, saving,
                    onOpen = { onOpen(task) },
                    onToggle = { scope.launch { onToggle(task) } },
                )
            }
        }
    }
}

@Composable
private fun TaskCard(
    task: SharedTask,
    partner: String,
    overdue: Boolean,
    zone: TimeZone,
    saving: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val due = task.draft.dueDay?.label() ?: task.draft.dueAt?.timestampLabel(zone)
    Surface(shape = CardShape, color = colors.surface, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Checkbox(
                checked = task.done,
                onCheckedChange = { onToggle() },
                enabled = !saving,
                modifier = Modifier.padding(top = 7.dp).semantics {
                    contentDescription = if (task.done) "вернуть в работу" else "отметить выполненной"
                },
            )
            Column(
                Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "открыть задачу", onClick = onOpen)
                    .padding(end = 16.dp, top = 19.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    task.draft.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (task.done) colors.onSurfaceVariant else colors.onSurface,
                    textDecoration = if (task.done) TextDecoration.LineThrough else null,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (task.draft.note.isNotBlank()) {
                    Text(task.draft.note, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (due != null) {
                    Text("до $due", color = if (overdue) colors.error else colors.onSurface,
                        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                }
                if (task.draft.assignee != TaskAssignee.Anyone) {
                    TaskMetadata("исполнитель · ${task.draft.assignee.label(partner)}")
                }
                val created = task.createdAt?.timestampLabel(zone)
                if (task.author.isNotBlank()) {
                    TaskMetadata(listOfNotNull("автор", task.author, created).joinToString(" · "))
                }
                if (task.done && task.completedBy != null) {
                    TaskMetadata(listOfNotNull("готово", task.completedBy, task.completedAt?.timestampLabel(zone)).joinToString(" · "))
                }
            }
        }
    }
}

@Composable
private fun TaskMetadata(value: String) {
    Text(value, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskEditor(
    editor: TaskEditorState,
    partner: String,
    topSpace: Dp,
    saving: Boolean,
    onDelete: suspend () -> Boolean,
) {
    var pickingDay by remember { mutableStateOf(false) }
    var pickingTime by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = topSpace, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TextField(editor.title, { editor.title = it.take(500) }, Modifier.fillMaxWidth(), enabled = !saving,
            label = { Text("что нужно сделать") }, maxLines = 3, shape = ControlShape, colors = filledInputColors())
        TextField(editor.note, { editor.note = it.take(1000) }, Modifier.fillMaxWidth(), enabled = !saving,
            label = { Text("заметка") }, minLines = 2, maxLines = 6, shape = ControlShape, colors = filledInputColors())
        ProfileSection("срок") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { pickingDay = true }, enabled = !saving, shape = ControlShape) {
                    Text(editor.day?.label() ?: "выбрать дату")
                }
                if (editor.day != null) {
                    FilledTonalButton(onClick = { pickingTime = true }, enabled = !saving, shape = ControlShape) {
                        Text(editor.time?.label() ?: "выбрать время")
                    }
                }
            }
            if (editor.day != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (editor.time != null) TextButton(onClick = { editor.time = null }, enabled = !saving) { Text("убрать время") }
                    TextButton(onClick = { editor.time = null; editor.day = null }, enabled = !saving) { Text("без срока") }
                }
            }
            if (editor.invalidTime) Text("в это время часы переводятся. выбери другое время", color = colors.error)
        }
        ProfileSection("исполнитель") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
                for (choice in TaskAssignee.entries) {
                    FilterChip(editor.assignee == choice, { editor.assignee = choice }, enabled = !saving,
                        label = { Text(choice.label(partner), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        shape = ControlShape, border = null)
                }
            }
        }
        if (editor.original != null) {
            TextButton(onClick = { confirmingDelete = true }, enabled = !saving, modifier = Modifier.align(Alignment.End)) {
                Text("удалить задачу", color = colors.error)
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
