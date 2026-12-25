package org.isoron.uhabits.mcp

import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.isoron.platform.time.LocalDate
import org.isoron.uhabits.core.commands.ArchiveHabitsCommand
import org.isoron.uhabits.core.commands.CreateHabitCommand
import org.isoron.uhabits.core.commands.CreateRepetitionCommand
import org.isoron.uhabits.core.commands.EditHabitCommand
import org.isoron.uhabits.core.commands.UnarchiveHabitsCommand
import org.isoron.uhabits.core.models.Entry
import org.isoron.uhabits.core.models.Frequency
import org.isoron.uhabits.core.models.Habit
import org.isoron.uhabits.core.models.HabitPin
import org.isoron.uhabits.core.models.HabitType
import org.isoron.uhabits.core.models.NumericalHabitType
import org.isoron.uhabits.core.models.PaletteColor
import org.isoron.uhabits.core.models.Reminder
import org.isoron.uhabits.core.models.TimeOfDay
import org.isoron.uhabits.core.models.WeekdayList
import kotlin.math.roundToInt

/** What can be set when creating or editing a habit. A null field is left as it is. */
data class HabitFields(
    val name: String? = null,
    val question: String? = null,
    val description: String? = null,
    val category: String? = null,
    val color: Int? = null,
    val times: Int? = null,
    val days: Int? = null,
    val unit: String? = null,
    val targetNumber: Double? = null,
    /** "HH:MM", or "none" to remove the target of a time-of-day habit. */
    val targetTime: String? = null,
    val targetType: String? = null,
    val pin: String? = null,
    /** "HH:MM", or "off". */
    val reminderTime: String? = null,
    val reminderDays: List<String>? = null
)

/** What Claude can ask about and change. Nothing here deletes anything. */
class HabitTools(private val store: HabitStore) {
    fun overview(includeArchived: Boolean): JsonObject = store.read { s ->
        buildJsonObject {
            put("today", format(s.today))
            putWarnings(s)
            putJsonArray("habits") {
                for (habit in s.habits) {
                    if (habit.isArchived && !includeArchived) continue
                    habit.recompute()
                    addJsonObject {
                        putSummary(habit)
                        putJsonObject("today") { putEntry(habit, s.today) }
                        put("score_percent", percent(habit.scores[s.today].value))
                    }
                }
            }
        }
    }

    fun habit(id: String, days: Int): JsonObject = store.read { s ->
        if (days !in 1..MAX_DAYS) throw ToolException("days must be between 1 and $MAX_DAYS")
        val habit = find(s, id)
        habit.recompute()
        val from = s.today.minus(days - 1)
        val streaks = habit.streaks.getBest(Int.MAX_VALUE)
        // Today may still be open, so a streak that ended yesterday is still running.
        val current = streaks.firstOrNull { it.end == s.today || it.end == s.today.minus(1) }
        buildJsonObject {
            put("today", format(s.today))
            putWarnings(s)
            putSummary(habit)
            put("description", habit.description)
            put("color", habit.color.paletteIndex)
            habit.reminder?.let { r ->
                putJsonObject("reminder") {
                    put("time", formatTime(r.hour * 60 + r.minute))
                    val on = r.days.toArray()
                    putJsonArray("days") { WEEKDAYS.indices.filter { on[it] }.forEach { add(WEEKDAYS[it]) } }
                }
            }
            put("score_percent", percent(habit.scores[s.today].value))
            put("score_percent_30_days_ago", percent(habit.scores[s.today.minus(30)].value))
            put("current_streak_days", current?.length ?: 0)
            putJsonArray("best_streaks") {
                streaks.sortedByDescending { it.length }.take(5).forEach {
                    addJsonObject {
                        put("from", format(it.start))
                        put("to", format(it.end))
                        put("days", it.length)
                    }
                }
            }
            putJsonArray("entries") { putEntries(habit, from, s.today) }
        }
    }

    fun logEntry(
        id: String,
        date: String?,
        status: String?,
        number: Double?,
        time: String?,
        note: String?
    ): JsonObject = store.write { s ->
        val habit = find(s, id)
        val day = if (date == null) s.today else parseDate(date)
        if (day.daysSince2000 > s.today.daysSince2000) {
            throw ToolException("$date is after today (${format(s.today)})")
        }
        if (listOfNotNull(status, number, time).size > 1) {
            throw ToolException("Give only one of status, number or time")
        }
        val current = habit.originalEntries.get(day)
        val value = when {
            status != null -> statusValue(habit, status)
            number != null -> numberValue(habit, number)
            time != null -> {
                if (!habit.isTimeOfDay) throw ToolException("'${habit.name}' is not a time-of-day habit")
                TimeOfDay.encode(parseTime(time))
            }
            note != null -> current.value
            else -> throw ToolException("Give a status, number, time or note")
        }
        CreateRepetitionCommand(s.habits, habit, day, value, note?.trim() ?: current.notes).run()
        buildJsonObject {
            put("habit", habit.name)
            put("date", format(day))
            putWarnings(s)
            putJsonObject("entry") { putEntry(habit, day) }
        }
    }

    fun createHabit(type: String, fields: HabitFields): JsonObject = store.write { s ->
        val habitType = TYPES[type] ?: throw ToolException("type must be one of ${TYPES.keys.joinToString()}")
        val once = habitType == HabitType.WAKE_UP || habitType == HabitType.BEDTIME
        if (once && s.habits.any { it.type == habitType }) {
            throw ToolException("There is already a $type habit")
        }
        val habit = s.factory.buildHabit()
        habit.type = habitType
        habit.name = when (habitType) {
            HabitType.WAKE_UP -> "Wake up"
            HabitType.BEDTIME -> "Bedtime"
            else -> ""
        }
        apply(habit, fields)
        CreateHabitCommand(s.factory, s.habits, habit).run()
        saved(s, habit.uuid!!)
    }

    fun updateHabit(id: String, fields: HabitFields): JsonObject = store.write { s ->
        val existing = find(s, id)
        val changed = s.factory.buildHabit()
        changed.copyFrom(existing)
        apply(changed, fields)
        EditHabitCommand(s.habits, existing.id!!, changed).run()
        saved(s, id)
    }

    fun setArchived(id: String, archived: Boolean): JsonObject = store.write { s ->
        val habit = find(s, id)
        if (archived) {
            ArchiveHabitsCommand(s.habits, listOf(habit)).run()
        } else {
            UnarchiveHabitsCommand(s.habits, listOf(habit)).run()
        }
        saved(s, id)
    }

    private fun find(s: HabitStore.Session, id: String): Habit =
        s.habits.getByUUID(id) ?: throw ToolException("No habit with id $id; get_overview lists them")

    private fun saved(s: HabitStore.Session, id: String): JsonObject {
        val habit = find(s, id)
        return buildJsonObject {
            putWarnings(s)
            putSummary(habit)
        }
    }

    /** Checks and sets [fields] on [habit]. Follows the rules of the apps' edit forms. */
    private fun apply(habit: Habit, fields: HabitFields) {
        fields.name?.let { habit.name = it.trim() }
        if (habit.name.isEmpty()) throw ToolException("Give the habit a name")
        fields.question?.let { habit.question = it.trim() }
        fields.description?.let { habit.description = it.trim() }
        fields.category?.let { habit.category = it.trim() }
        fields.color?.let {
            if (it !in 0..19) throw ToolException("color must be between 0 and 19")
            habit.color = PaletteColor(it)
        }
        if (fields.times != null || fields.days != null) {
            val times = fields.times ?: habit.frequency.numerator
            val days = fields.days ?: habit.frequency.denominator
            if (times < 1 || days < 1 || times > days) {
                throw ToolException("The frequency must be at least once, and no more than once per day")
            }
            habit.frequency = Frequency(times, days)
        }
        fields.unit?.let {
            if (!habit.isNumerical) throw ToolException("Only a measurable habit has a unit")
            habit.unit = it.trim()
        }
        fields.targetNumber?.let {
            if (!habit.isNumerical) throw ToolException("Only a measurable habit has a number as target")
            if (!it.isFinite() || it < 0) throw ToolException("The target cannot be negative")
            habit.targetValue = it
        }
        fields.targetTime?.let {
            if (!habit.isTimeOfDay) throw ToolException("Only a time-of-day habit has a time as target")
            habit.targetValue = if (it == "none") 0.0 else parseTime(it).toDouble()
        }
        fields.targetType?.let {
            if (habit.type == HabitType.YES_NO) throw ToolException("A yes/no habit has no target")
            habit.targetType = when (it) {
                "at_least" -> NumericalHabitType.AT_LEAST
                "at_most" -> NumericalHabitType.AT_MOST
                else -> throw ToolException("target_type must be at_least or at_most")
            }
        }
        fields.pin?.let {
            if (habit.type != HabitType.WAKE_UP && habit.type != HabitType.BEDTIME) {
                throw ToolException("Only wake-up and bedtime habits can be pinned")
            }
            habit.pin = HabitPin.entries.firstOrNull { p -> p.name.equals(it, ignoreCase = true) }
                ?: throw ToolException("pin must be none, top or bottom")
        }
        applyReminder(habit, fields)
    }

    private fun applyReminder(habit: Habit, fields: HabitFields) {
        if (fields.reminderTime == null && fields.reminderDays == null) return
        if (fields.reminderTime == "off") {
            habit.reminder = null
            return
        }
        val old = habit.reminder
        val minutes = fields.reminderTime?.let { parseTime(it) }
            ?: old?.let { it.hour * 60 + it.minute }
            ?: throw ToolException("Give reminder_time to add a reminder")
        val days = fields.reminderDays?.let { names ->
            val wanted = names.map { it.trim().lowercase().take(3) }
            if (wanted.isEmpty() || !WEEKDAYS.containsAll(wanted)) {
                throw ToolException("reminder_days must be days such as mon, tue")
            }
            WeekdayList(BooleanArray(7) { WEEKDAYS[it] in wanted })
        } ?: old?.days ?: WeekdayList.EVERY_DAY
        habit.reminder = Reminder(minutes / 60, minutes % 60, days)
    }

    private fun statusValue(habit: Habit, status: String): Int {
        val yesNo = habit.type == HabitType.YES_NO
        return when (status) {
            "yes" -> if (yesNo) Entry.YES_MANUAL else null
            "no" -> if (yesNo) Entry.NO else null
            "skip" -> Entry.SKIP
            "unknown" -> Entry.UNKNOWN
            else -> throw ToolException("status must be yes, no, skip or unknown")
        } ?: throw ToolException("'${habit.name}' is not a yes/no habit; give a number or time")
    }

    private fun numberValue(habit: Habit, number: Double): Int {
        if (!habit.isNumerical) throw ToolException("'${habit.name}' is not a measurable habit")
        if (!number.isFinite() || number < 0 || number > MAX_NUMBER) {
            throw ToolException("number must be between 0 and $MAX_NUMBER")
        }
        return (number * 1000).roundToInt()
    }

    private fun JsonObjectBuilder.putWarnings(s: HabitStore.Session) {
        if (s.warnings.isNotEmpty()) putJsonArray("warnings") { s.warnings.forEach { add(it) } }
    }

    private fun JsonObjectBuilder.putSummary(habit: Habit) {
        put("id", habit.uuid)
        put("name", habit.name)
        put("type", TYPES.entries.first { it.value == habit.type }.key)
        if (habit.category.isNotEmpty()) put("category", habit.category)
        if (habit.question.isNotEmpty()) put("question", habit.question)
        put("frequency", "${habit.frequency.numerator} per ${habit.frequency.denominator} day(s)")
        if (habit.isNumerical) {
            put("unit", habit.unit)
            put("target_type", habit.targetType.name.lowercase())
            put("target_number", habit.targetValue)
        }
        if (habit.isTimeOfDay && habit.targetValue > 0) {
            put("target_type", habit.targetType.name.lowercase())
            put("target_time", formatTime(habit.targetValue.toInt()))
        }
        if (habit.effectivePin != HabitPin.NONE) put("pin", habit.effectivePin.name.lowercase())
        if (habit.isArchived) put("archived", true)
    }

    /** The entry of one day. [habit] must be recomputed. */
    private fun JsonObjectBuilder.putEntry(habit: Habit, date: LocalDate) {
        val original = habit.originalEntries.get(date)
        // A yes/no day can count as done without a check, because of the frequency.
        val value = if (habit.type == HabitType.YES_NO) habit.computedEntries.get(date).value else original.value
        val minutes = if (habit.isTimeOfDay) TimeOfDay.minutesOrNull(value) else null
        when {
            value == Entry.UNKNOWN -> put("status", "unknown")
            value == Entry.SKIP -> put("status", "skip")
            minutes != null -> {
                put("time", formatTime(minutes))
                put("meets_target", habit.meetsTimeTarget(minutes))
            }
            habit.isNumerical -> put("number", value / 1000.0)
            value == Entry.YES_MANUAL -> put("status", "yes")
            value == Entry.YES_AUTO -> put("status", "yes_from_frequency")
            value == Entry.NO -> put("status", "no")
            else -> put("status", "unknown")
        }
        if (original.notes.isNotEmpty()) put("note", original.notes)
    }

    /** Days in the range that have something written down, newest first. */
    private fun JsonArrayBuilder.putEntries(habit: Habit, from: LocalDate, to: LocalDate) {
        habit.originalEntries.getByInterval(from, to)
            .filter { it.value != Entry.UNKNOWN || it.notes.isNotEmpty() }
            .forEach {
                addJsonObject {
                    put("date", format(it.date))
                    putEntry(habit, it.date)
                }
            }
    }

    companion object {
        const val MAX_DAYS = 3660
        const val MAX_NUMBER = 2_000_000.0

        val TYPES = linkedMapOf(
            "yes_no" to HabitType.YES_NO,
            "measurable" to HabitType.NUMERICAL,
            "time_of_day" to HabitType.TIME_OF_DAY,
            "wake_up" to HabitType.WAKE_UP,
            "bedtime" to HabitType.BEDTIME
        )

        /** In the order of [WeekdayList], which starts on Saturday. */
        val WEEKDAYS = listOf("sat", "sun", "mon", "tue", "wed", "thu", "fri")

        /** Days from 1970-01-01 to 2000-01-01, where [LocalDate] starts counting. */
        private const val EPOCH_2000 = 10957L

        /** A score from 0 to 1 as a percentage with one decimal. */
        private fun percent(score: Double): Double = (score * 1000).roundToInt() / 10.0

        fun format(date: LocalDate): String =
            java.time.LocalDate.ofEpochDay(date.daysSince2000 + EPOCH_2000).toString()

        fun parseDate(text: String): LocalDate = try {
            LocalDate((java.time.LocalDate.parse(text).toEpochDay() - EPOCH_2000).toInt())
        } catch (e: java.time.format.DateTimeParseException) {
            throw ToolException("Dates are written YYYY-MM-DD, not '$text'")
        }

        fun formatTime(minutes: Int): String = "%02d:%02d".format(minutes / 60, minutes % 60)

        fun parseTime(text: String): Int {
            val match = Regex("""(\d{1,2}):(\d{2})""").matchEntire(text.trim())
            val hour = match?.groupValues?.get(1)?.toInt()
            val minute = match?.groupValues?.get(2)?.toInt()
            if (hour == null || minute == null || hour > 23 || minute > 59) {
                throw ToolException("Times are written HH:MM on a 24 hour clock, not '$text'")
            }
            return hour * 60 + minute
        }
    }
}
