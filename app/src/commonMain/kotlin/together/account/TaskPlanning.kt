@file:OptIn(kotlin.time.ExperimentalTime::class)

package together.account

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

internal enum class TaskRepeat(val key: String, val label: String) {
    None("none", "Без повтора"),
    Daily("daily", "Каждый день"),
    Weekly("weekly", "Каждую неделю"),
    Monthly("monthly", "Каждый месяц"),
}

internal enum class TaskReminderRule(val key: String, val label: String, val timed: Boolean? = null) {
    None("none", "Без напоминания"),
    QuarterHour("quarter_hour", "За 15 минут", true),
    Hour("hour", "За час", true),
    Day("day", "За день", true),
    Morning("morning", "В день срока в 09:00", false),
    PreviousEvening("previous_evening", "Накануне в 19:00", false),
}

internal data class TaskPlanning(
    val repeat: TaskRepeat = TaskRepeat.None,
    val reminder: TaskReminderRule = TaskReminderRule.None,
    val zone: String? = null,
    val demoAnchorDay: Int? = null,
)

internal data class TaskChecklistItem(val id: String, val text: String = "", val done: Boolean = false)

internal const val TaskChecklistLimit = 24
internal const val TaskChecklistTextLimit = 120

internal fun TaskDraft.nextDemoOccurrence(nowMillis: Long): TaskDraft? {
    if (planning.repeat == TaskRepeat.None) return null
    val zone = planning.zone?.let { TimeZone.of(it) } ?: TimeZone.currentSystemDefault()
    val clock = dueAt?.let { Instant.fromEpochMilliseconds(it).toLocalDateTime(zone) }
    val first = dueDay ?: clock?.date ?: return null
    val today = Instant.fromEpochMilliseconds(nowMillis).toLocalDateTime(zone).date
    val monthly = planning.repeat == TaskRepeat.Monthly
    val anchor = planning.demoAnchorDay ?: first.day
    val step = if (planning.repeat == TaskRepeat.Weekly) 7 else 1
    val distance = if (monthly) (today.year - first.year) * 12 + today.month.ordinal - first.month.ordinal
        else ((today.toEpochDays() - first.toEpochDays()) / step).toInt()
    val index = maxOf(1, distance)
    // Move from the original anchor each time, including after a short month.
    fun occurrence(offset: Int) = if (monthly) {
        val month = first.plus(1 - first.day, DateTimeUnit.DAY).plus(offset, DateTimeUnit.MONTH)
        val candidate = month.plus(anchor - 1, DateTimeUnit.DAY)
        if (candidate.month == month.month) candidate else month.plus(1, DateTimeUnit.MONTH).plus(-1, DateTimeUnit.DAY)
    } else first.plus(offset * step, DateTimeUnit.DAY)
    var next = occurrence(index)
    fun timed(date: LocalDate) = clock?.time?.let { LocalDateTime(date, it).toInstant(zone).toEpochMilliseconds() }
    if (timed(next)?.let { it <= nowMillis } ?: (next <= today)) next = occurrence(index + 1)
    if (next.year > 2200) return null
    return copy(
        dueDay = next.takeIf { dueDay != null },
        dueAt = timed(next),
        planning = planning.copy(demoAnchorDay = anchor.takeIf { monthly }),
        checklist = checklist.map { it.copy(done = false) },
    )
}
