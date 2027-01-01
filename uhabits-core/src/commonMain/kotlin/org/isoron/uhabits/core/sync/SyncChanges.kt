package org.isoron.uhabits.core.sync

import org.isoron.platform.time.LocalDate
import org.isoron.uhabits.core.database.HabitData
import org.isoron.uhabits.core.models.Chain
import org.isoron.uhabits.core.models.Entry
import org.isoron.uhabits.core.models.HabitType
import org.isoron.uhabits.core.models.TimeOfDay

/**
 * One thing a sync moved, such as label "Run · 8 Jan" from "—" to "✓". [key] names what changed, so
 * that two changes to the same thing can be shown as one.
 */
data class SyncChange(val key: String, val label: String, val before: String = "", val after: String = "") {
    val text: String get() = if (before.isEmpty()) label else "$label: $before → $after"
}

/** What came from other devices, and what this device sent, since the user last looked. */
data class SyncChanges(val received: List<SyncChange> = emptyList(), val sent: List<SyncChange> = emptyList()) {
    /** The two lists under their headings, or an empty string. Long lists are cut at [limit] lines. */
    fun describe(limit: Int = 50): String =
        listOf("Received" to received, "Sent" to sent)
            .filter { it.second.isNotEmpty() }
            .joinToString("\n\n") { (title, changes) ->
                val lines = changes.take(limit).map { "• ${it.text}" }
                val more = if (changes.size > limit) listOf("and ${changes.size - limit} more") else emptyList()
                (listOf("$title:") + lines + more).joinToString("\n")
            }
}

/** Puts the difference between two versions of a habit or a day into words. */
internal object SyncDiff {
    private const val MILLIS_PER_DAY = SyncRepository.MILLIS_PER_DAY
    private const val EPOCH_DAY_2000 = 10957
    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** [old] is null for a chain that was not there before. */
    fun chain(old: Chain?, new: Chain): List<SyncChange> = when (old) {
        null -> listOf(SyncChange("new:${new.uuid}", "New chain: ${new.name}"))
        new -> emptyList()
        else -> listOf(SyncChange("edit:${new.uuid}", "${new.name}: chain edited"))
    }

    fun deletedChain(chain: Chain) = SyncChange("gone:${chain.uuid}", "Deleted chain: ${chain.name}")

    /** [old] is null for a habit that was not there before. */
    fun habit(old: HabitData?, new: HabitData): List<SyncChange> {
        val uuid = new.uuid
        if (old == null) return listOf(SyncChange("new:$uuid", "New habit: ${new.name}"))
        val changes = mutableListOf<SyncChange>()
        if (old.archived != new.archived) {
            val names = listOf("active", "archived")
            val before = if (old.archived == 0) 0 else 1
            changes.add(SyncChange("archived:$uuid", new.name, names[before], names[1 - before]))
        }
        if (old.copy(id = null, position = 0, archived = 0) != new.copy(id = null, position = 0, archived = 0)) {
            changes.add(SyncChange("edit:$uuid", "${new.name}: edited"))
        }
        if (old.position != new.position) changes.add(SyncChange("order", "Habit order changed"))
        return changes
    }

    fun deleted(habit: HabitData) = SyncChange("gone:${habit.uuid}", "Deleted habit: ${habit.name}")

    /** The change to one day of [habit], or null if value and note are the same. */
    fun entry(habit: HabitData, timestamp: Long, oldValue: Int, oldNotes: String, newValue: Int, newNotes: String): SyncChange? {
        val day = timestamp / MILLIS_PER_DAY
        val date = LocalDate(day.toInt() - EPOCH_DAY_2000)
        val label = "${habit.name} · ${date.day} ${MONTHS[date.month - 1]}"
        return when {
            oldValue != newValue ->
                SyncChange("e:${habit.uuid}:$day", label, value(habit, oldValue), value(habit, newValue))
            oldNotes != newNotes -> SyncChange("n:${habit.uuid}:$day", "$label: note changed")
            else -> null
        }
    }

    private fun value(habit: HabitData, value: Int): String {
        val type = HabitType.fromInt(habit.type)
        val minutes = TimeOfDay.minutesOrNull(value)
        return when {
            value == Entry.UNKNOWN -> "—"
            type.isTimeOfDay && minutes != null ->
                "${(minutes / 60).toString().padStart(2, '0')}:${(minutes % 60).toString().padStart(2, '0')}"
            value == Entry.SKIP -> "skip"
            type == HabitType.NUMERICAL -> (value / 1000.0).toString().removeSuffix(".0")
            value == Entry.NO -> "✗"
            else -> "✓"
        }
    }

    /**
     * What [now] says that [before] (the file sent last time) did not, counting only changes made on
     * [deviceId]: the rest of the file is what other devices sent here.
     */
    fun between(before: SyncSnapshot, now: SyncSnapshot, deviceId: String): List<SyncChange> {
        val old = before.records.associateBy { it.key }
        val habits = now.records.filterIsInstance<HabitRecord>().associateBy { it.data.uuid }
        val changes = mutableListOf<SyncChange>()
        for (record in now.records) {
            val previous = old[record.key]
            if (!record.hlc.endsWith("-$deviceId") || previous?.hlc == record.hlc) continue
            when (record) {
                is ChainRecord -> changes.addAll(chain((previous as? ChainRecord)?.data, record.data))
                is HabitRecord -> changes.addAll(habit((previous as? HabitRecord)?.data, record.data))
                is EntryRecord -> {
                    // The days of a habit that is new altogether are not listed one by one.
                    if ("h:${record.habitUuid}" !in old) continue
                    val owner = habits[record.habitUuid]?.data ?: continue
                    val last = previous as? EntryRecord
                    entry(owner, record.timestamp, last?.value ?: Entry.UNKNOWN, last?.notes ?: "", record.value, record.notes)
                        ?.let { changes.add(it) }
                }
                is TombstoneRecord -> {
                    if (previous is ChainRecord) changes.add(deletedChain(previous.data))
                    if (previous is HabitRecord) changes.add(deleted(previous.data))
                    if (previous is EntryRecord) {
                        // Days removed along with their habit are covered by the habit's line.
                        val owner = habits[previous.habitUuid]?.data ?: continue
                        entry(owner, previous.timestamp, previous.value, previous.notes, Entry.UNKNOWN, "")
                            ?.let { changes.add(it) }
                    }
                }
            }
        }
        return changes
    }
}

/** Keeps the changes of automatic syncs until the user asks to see them. */
internal class SyncChangeLog(private val sync: SyncRepository) {
    fun add(name: String, changes: List<SyncChange>) {
        if (changes.isEmpty()) return
        val combined = LinkedHashMap<String, SyncChange>()
        for (change in read(name) + changes) {
            val earlier = combined.remove(change.key)
            val whole = if (earlier != null && change.before.isNotEmpty()) change.copy(before = earlier.before) else change
            // Changed and then changed back: nothing to tell.
            if (whole.before.isEmpty() || whole.before != whole.after) combined[whole.key] = whole
        }
        write(name, combined.values.toList().takeLast(MAX))
    }

    fun take(name: String): List<SyncChange> = read(name).also { if (it.isNotEmpty()) write(name, emptyList()) }

    private fun read(name: String): List<SyncChange> =
        sync.getState(PREFIX + name).orEmpty().lines().filter { it.isNotBlank() }.map {
            val map = MiniJson.decode(it)
            SyncChange(map["k"] as String, map["l"] as String, map["b"] as String, map["a"] as String)
        }

    private fun write(name: String, changes: List<SyncChange>) {
        val text = changes.joinToString("\n") {
            MiniJson.encode(mapOf("k" to it.key, "l" to it.label, "b" to it.before, "a" to it.after))
        }
        sync.setState(PREFIX + name, text)
    }

    companion object {
        const val RECEIVED = "received"
        const val SENT = "sent"
        private const val PREFIX = "changes_"
        private const val MAX = 500
    }
}
