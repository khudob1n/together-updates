import { Temporal } from '@js-temporal/polyfill'

const repeatRules = new Set(['none', 'daily', 'weekly', 'monthly'])
const timedReminders = { quarter_hour: 15, hour: 60, day: 1440 }
const dateReminders = new Set(['morning', 'previous_evening'])

function dateTime(epoch, zone) {
  return Temporal.Instant.fromEpochMilliseconds(epoch).toZonedDateTimeISO(zone)
}

function reminderAt(rule, dueDay, dueAt, zone) {
  if (rule === 'none') return null
  if (dueAt != null) return dueAt - timedReminders[rule] * 60_000
  const date = Temporal.PlainDate.from(dueDay)
  const before = rule === 'previous_evening'
  return (before ? date.subtract({ days: 1 }) : date).toZonedDateTime({
    timeZone: zone, plainTime: before ? '19:00' : '09:00'
  }).epochMilliseconds
}

export function taskPlan(input, dueDay, dueAt, previous) {
  if (input !== undefined && (!input || typeof input !== 'object' || Array.isArray(input))) {
    throw new RangeError('planning')
  }
  const explicitlySet = input !== undefined
  let repeat = explicitlySet ? input.repeat ?? 'none' : previous?.repeat_rule ?? 'none'
  let reminder = explicitlySet ? input.reminder ?? 'none' : previous?.remind_rule ?? 'none'
  const hasDeadline = dueDay != null || dueAt != null
  if (!explicitlySet && !hasDeadline) repeat = 'none'
  const validReminder = reminder === 'none' || (hasDeadline &&
    (dueDay != null ? dateReminders.has(reminder) : Object.hasOwn(timedReminders, reminder)))
  if (!explicitlySet && !validReminder) reminder = 'none'
  if (!repeatRules.has(repeat) || (repeat !== 'none' && !hasDeadline) || (explicitlySet && !validReminder)) {
    throw new RangeError('planning')
  }
  if (repeat === 'none' && reminder === 'none') return null
  const zone = input?.time_zone ?? previous?.time_zone
  if (typeof zone !== 'string' || zone.length > 100) throw new RangeError('time_zone')
  // Resolve the zone once, including for date-only tasks and during validation.
  const normalizedZone = new Intl.DateTimeFormat('en', { timeZone: zone }).resolvedOptions().timeZone
  const unchanged = previous?.time_zone === normalizedZone && previous?.due_day === dueDay && previous?.due_at_ms === dueAt
  const zoned = dueAt == null ? null : dateTime(dueAt, normalizedZone)
  const date = dueDay == null ? zoned.toPlainDate() : Temporal.PlainDate.from(dueDay)
  return {
    repeat_rule: repeat, remind_rule: reminder, time_zone: normalizedZone,
    anchor_day: repeat === 'monthly' ? (unchanged && previous.anchor_day != null ? previous.anchor_day : date.day) : null,
    local_time: repeat !== 'none' && zoned != null
      ? (unchanged && previous.local_time != null ? previous.local_time : zoned.toPlainTime().toString())
      : null,
    remind_at_ms: reminderAt(reminder, dueDay, dueAt, normalizedZone)
  }
}

export function nextTaskDeadline(task, now) {
  const { repeat_rule: rule, time_zone: zone, due_day: dueDay, due_at_ms: dueAt } = task
  const today = dateTime(now, zone).toPlainDate()
  const first = dueDay != null ? Temporal.PlainDate.from(dueDay) : dateTime(dueAt, zone).toPlainDate()
  const monthly = rule === 'monthly'
  const step = rule === 'weekly' ? 7 : 1
  const distance = monthly
    ? (today.year - first.year) * 12 + today.month - first.month
    : Math.floor(first.until(today, { largestUnit: 'day' }).days / step)
  function occurrence(index) {
    if (!monthly) return first.add({ days: index * step })
    const month = first.with({ day: 1 }).add({ months: index })
    return month.with({ day: Math.min(task.anchor_day, month.daysInMonth) })
  }
  const timed = day => day.toZonedDateTime({ timeZone: zone, plainTime: task.local_time }).epochMilliseconds
  const index = Math.max(1, distance)
  let next = occurrence(index)
  if (dueDay != null ? Temporal.PlainDate.compare(next, today) <= 0 : timed(next) <= now) next = occurrence(index + 1)
  if (next.year > 2200) return null
  const nextDay = dueDay != null ? next.toString() : null
  const nextAt = dueDay == null ? timed(next) : null
  return { dueDay: nextDay, dueAt: nextAt, remindAt: reminderAt(task.remind_rule, nextDay, nextAt, zone) }
}
