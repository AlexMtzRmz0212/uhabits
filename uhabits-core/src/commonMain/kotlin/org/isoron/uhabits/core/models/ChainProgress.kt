package org.isoron.uhabits.core.models

import org.isoron.platform.time.LocalDate

/** How one step of a chain stands on a day. */
enum class StepState {
    DONE,
    SKIPPED,

    /** The frequency of the habit does not ask for it that day. */
    NOT_DUE,

    /** A time was logged, but it misses the target. */
    MISSED,
    PENDING;

    /** Whether the routine can move on to the next step. */
    val isPassed: Boolean get() = this != PENDING
}

/** [done] of the [total] steps that counted on a day. A total of zero means none were asked for. */
data class ChainDay(val done: Int, val total: Int)

fun Habit.stepState(date: LocalDate): StepState {
    val original = originalEntries.get(date).value
    val computed = computedEntries.get(date)
    if (original == Entry.SKIP) return StepState.SKIPPED
    if (isTimeOfDay) {
        val minutes = TimeOfDay.minutesOrNull(original)
        return when {
            minutes != null -> if (meetsTimeTarget(minutes)) StepState.DONE else StepState.MISSED
            computed.value == Entry.YES_AUTO -> StepState.NOT_DUE
            else -> StepState.PENDING
        }
    }
    // The values of measurable habits are amounts, which can collide with the yes/no constants.
    if (!isNumerical && computed.value == Entry.YES_AUTO) return StepState.NOT_DUE
    return if (computed.value != Entry.UNKNOWN && computed.completed) StepState.DONE else StepState.PENDING
}

/** The habits that are steps of this chain, in order. Archived habits are not steps. */
fun Chain.steps(habits: Iterable<Habit>): List<Habit> =
    habits.filter { it.chain == uuid && !it.isArchived }
        .sortedWith(compareBy<Habit> { it.chainPosition }.thenBy { it.position })

/** The hour a day starts at when ordering times: 00:30 is the end of the day, not its start. */
private const val DAY_START_MINUTES = 3 * 60

/** Minutes since midnight, with the small hours counted after the rest of the day. */
fun dayMinutes(minutes: Int): Int = if (minutes < DAY_START_MINUTES) minutes + 24 * 60 else minutes

/** When the habit was done on [date], in minutes since midnight, or null if not known. */
fun Habit.doneTime(date: LocalDate): Int? {
    val entry = originalEntries.get(date)
    return if (isTimeOfDay) TimeOfDay.minutesOrNull(entry.value) else entry.doneAt
}

/**
 * The earliest time for the step at [index] on [date], in [dayMinutes], or null if there is nothing
 * to wait for: the step has no wait, or it is not known when the step before it was done.
 */
fun readyAt(steps: List<Habit>, index: Int, date: LocalDate): Int? {
    val wait = steps[index].chainWait
    if (index == 0 || wait <= 0) return null
    val previous = steps[index - 1]
    val state = previous.stepState(date)
    if (state != StepState.DONE && state != StepState.MISSED) return null
    return previous.doneTime(date)?.let { dayMinutes(it) + wait }
}

/**
 * The progress of a chain on [date]. A past day only counts the steps that already had entries by
 * then, so that adding a step does not change how earlier days look. Null if there were none.
 */
fun chainDay(steps: List<Habit>, date: LocalDate, today: LocalDate): ChainDay? {
    val states = steps.filter { habit ->
        if (!date.isOlderThan(today)) return@filter true
        val first = habit.originalEntries.getKnown().lastOrNull()?.date
        first != null && !first.isNewerThan(date)
    }.map { it.stepState(date) }
    if (states.isEmpty()) return null
    return ChainDay(
        done = states.count { it == StepState.DONE },
        total = states.count { it != StepState.SKIPPED && it != StepState.NOT_DUE }
    )
}

/** Where a chain stands, for drawing its rows. Lists by day start with today. */
data class ChainStatus(
    /** The index of the step whose turn it is today, or null when all have been passed. */
    val current: Int?,
    /** For each step still waiting today, the time its wait ends, in [dayMinutes]. */
    val waiting: List<Int?>,
    /** For each step and day, whether it is not yet its turn. */
    val locked: List<List<Boolean>>,
    val days: List<ChainDay?>
)

/** [now] is in minutes since midnight. */
fun chainStatus(steps: List<Habit>, today: LocalDate, now: Int, days: Int): ChainStatus {
    val pending = steps.map { it.stepState(today) == StepState.PENDING }
    val waiting = steps.indices.map { i ->
        readyAt(steps, i, today)?.takeIf { it > dayMinutes(now) && pending[i] }
    }
    return ChainStatus(
        current = pending.indexOf(true).takeIf { it >= 0 },
        waiting = waiting,
        locked = steps.indices.map { i ->
            (0 until days).map {
                i > 0 && steps[i - 1].stepState(today.minus(it)) == StepState.PENDING || it == 0 && waiting[i] != null
            }
        },
        days = (0 until days).map { chainDay(steps, today.minus(it), today) }
    )
}
