package org.isoron.uhabits.core.sync

import org.isoron.platform.io.Database
import org.isoron.platform.io.begin
import org.isoron.platform.io.commit
import org.isoron.platform.io.query
import org.isoron.platform.io.run
import org.isoron.uhabits.core.DATABASE_VERSION
import org.isoron.uhabits.core.database.ChainRepository
import org.isoron.uhabits.core.database.EntryData
import org.isoron.uhabits.core.database.EntryRepository
import org.isoron.uhabits.core.database.HabitRepository
import org.isoron.uhabits.core.models.Entry

/** [applied] counts records taken from the file; [changes] are the ones that look different here. */
data class MergeResult(val applied: Int, val ignored: Int, val changes: List<SyncChange> = emptyList()) {
    val changed: Boolean get() = applied > 0
}

/**
 * Applies another device's snapshot to this database. For each key the record with the highest
 * stamp wins, so merging is idempotent and order-independent. Changes are written without being
 * stamped as local edits; the remote stamp is stored instead.
 *
 * The caller must reload any cached habit list and recompute scores when [MergeResult.changed].
 */
class SyncMerger(private val db: Database, private val sync: SyncRepository) {
    private val chains = ChainRepository(db, sync)
    private val habits = HabitRepository(db, sync)
    private val entries = EntryRepository(db, sync)

    fun merge(snapshot: SyncSnapshot): MergeResult {
        val header = snapshot.header
        if (header.app != SyncFile.APP_ID) {
            throw UnsupportedSyncFileException("sync file belongs to another app: ${header.app}")
        }
        if (header.schema > DATABASE_VERSION) {
            throw UnsupportedSyncFileException(
                "sync file is from a newer version (${header.schema} > $DATABASE_VERSION), update this app first"
            )
        }
        if (header.deviceId == sync.deviceId) return MergeResult(0, 0)

        var applied = 0
        var ignored = 0
        var habitsChanged = false
        val changes = mutableListOf<SyncChange>()
        val habitsBefore = habits.findAll().associateBy { it.uuid }
        val chainsBefore = chains.findAll().associateBy { it.uuid }
        val habitsNow by lazy { habits.findAll().associateBy { it.uuid } }
        // An older app does not know about chains, so its habits must not take one out of its chain.
        val records = if (header.schema >= CHAIN_SCHEMA) {
            snapshot.records
        } else {
            snapshot.records.map { r ->
                val local = (r as? HabitRecord)?.let { habitsBefore[it.data.uuid] }
                if (r is HabitRecord && local != null) {
                    r.copy(data = r.data.copy(chain = local.chain, chainPosition = local.chainPosition, chainWait = local.chainWait))
                } else {
                    r
                }
            }
        }
        // Days of a habit that arrives or goes as a whole are not listed one by one.
        val whole = records.mapNotNull {
            when {
                it is HabitRecord && it.data.uuid !in habitsBefore -> it.data.uuid
                it is TombstoneRecord && it.key.startsWith("h:") -> it.key.removePrefix("h:")
                else -> null
            }
        }.toSet()

        fun noteDay(uuid: String, timestamp: Long, value: Int, notes: String) {
            if (uuid in whole) return
            val habit = habitsNow[uuid] ?: return
            val old = day(habit.id!!, timestamp / SyncRepository.MILLIS_PER_DAY)
            SyncDiff.entry(habit, timestamp, old.first, old.second, value, notes)?.let { changes.add(it) }
        }

        db.begin()
        try {
            sync.suppressed {
                // Habits first so entries can find their habit, tombstones last so they win ties.
                val ordered = records.sortedBy {
                    when (it) {
                        is ChainRecord -> 0
                        is HabitRecord -> 1
                        is EntryRecord -> 2
                        is TombstoneRecord -> 3
                    }
                }
                for (r in ordered) {
                    val local = sync.get(r.key)
                    if (local != null && r.hlc <= local.hlc) {
                        ignored++
                        continue
                    }
                    // Looked at before applying, while the old values are still there.
                    when (r) {
                        is ChainRecord, is HabitRecord -> {}
                        is EntryRecord -> noteDay(r.habitUuid, r.timestamp, r.value, r.notes)
                        is TombstoneRecord -> {
                            val parts = r.key.split(":")
                            when (parts[0]) {
                                "e" -> noteDay(parts[1], parts[2].toLong() * SyncRepository.MILLIS_PER_DAY, Entry.UNKNOWN, "")
                                "c" -> chainsBefore[parts[1]]?.let { changes.add(SyncDiff.deletedChain(it)) }
                                else -> habitsBefore[parts[1]]?.let { changes.add(SyncDiff.deleted(it)) }
                            }
                        }
                    }
                    val done = when (r) {
                        is ChainRecord -> applyChain(r)
                        is HabitRecord -> applyHabit(r).also { habitsChanged = habitsChanged || it }
                        is EntryRecord -> applyEntry(r)
                        is TombstoneRecord -> applyTombstone(r).also { habitsChanged = habitsChanged || r.key.startsWith("h:") }
                    }
                    if (done) applied++ else ignored++
                    if (done && r is HabitRecord) changes.addAll(SyncDiff.habit(habitsBefore[r.data.uuid], r.data))
                    if (done && r is ChainRecord) changes.addAll(SyncDiff.chain(chainsBefore[r.data.uuid], r.data))
                }
                if (habitsChanged) normalizePositions()
            }
            db.commit()
        } catch (e: Throwable) {
            db.run("ROLLBACK")
            throw e
        }
        return MergeResult(applied, ignored, changes.distinctBy { it.key })
    }

    private fun applyChain(r: ChainRecord): Boolean {
        chains.save(r.data)
        sync.applyRemote(r.key, r.hlc, deleted = false)
        return true
    }

    private fun applyHabit(r: HabitRecord): Boolean {
        val uuid = r.data.uuid ?: return false
        val existing = sync.habitId(uuid)
        if (existing == null) {
            habits.insert(r.data.copy(id = null))
        } else {
            habits.update(r.data.copy(id = existing))
        }
        sync.applyRemote(r.key, r.hlc, deleted = false)
        return true
    }

    private fun applyEntry(r: EntryRecord): Boolean {
        // The habit is missing here if it was deleted after this entry was written elsewhere.
        val habitId = sync.habitId(r.habitUuid) ?: return false
        deleteDay(habitId, r.timestamp / SyncRepository.MILLIS_PER_DAY)
        entries.insert(EntryData(habitId = habitId, timestamp = r.timestamp, value = r.value, notes = r.notes, doneAt = r.doneAt))
        sync.applyRemote(r.key, r.hlc, deleted = false)
        return true
    }

    private fun applyTombstone(r: TombstoneRecord): Boolean {
        val parts = r.key.split(":")
        when (parts[0]) {
            "c" -> chains.delete(parts[1])
            "h" -> {
                val habitId = sync.habitId(parts[1])
                if (habitId != null) {
                    entries.deleteByHabitId(habitId)
                    habits.delete(habitId)
                }
            }
            "e" -> {
                val habitId = sync.habitId(parts[1])
                if (habitId != null) deleteDay(habitId, parts[2].toLong())
            }
            else -> return false
        }
        sync.applyRemote(r.key, r.hlc, deleted = true)
        return true
    }

    /** The value and note stored for a day, or UNKNOWN and no note. */
    private fun day(habitId: Long, epochDay: Long): Pair<Int, String> {
        val from = epochDay * SyncRepository.MILLIS_PER_DAY
        val to = from + SyncRepository.MILLIS_PER_DAY
        var found = Pair(Entry.UNKNOWN, "")
        db.query("select value, notes from Repetitions where habit = $habitId and timestamp >= $from and timestamp < $to") {
            found = Pair(it.getInt(0), it.getTextOrNull(1) ?: "")
        }
        return found
    }

    private fun deleteDay(habitId: Long, epochDay: Long) {
        val from = epochDay * SyncRepository.MILLIS_PER_DAY
        val to = from + SyncRepository.MILLIS_PER_DAY
        db.run("delete from Repetitions where habit = $habitId and timestamp >= $from and timestamp < $to")
    }

    /**
     * Habits from different devices can share a position. Renumber them 0..n-1, ordering ties by
     * uuid so every device reaches the same order from the same data.
     */
    private fun normalizePositions() {
        val rows = mutableListOf<Triple<Long, Int, String>>()
        db.query("select id, position, coalesce(uuid, '') from Habits") { stmt ->
            rows.add(Triple(stmt.getLong(0), stmt.getInt(1), stmt.getText(2)))
        }
        rows.sortWith(compareBy({ it.second }, { it.third }))
        for ((index, row) in rows.withIndex()) {
            if (row.second != index) db.run("update Habits set position = $index where id = ${row.first}")
        }
    }

    private companion object {
        /** The first database version with chains. */
        const val CHAIN_SCHEMA = 28
    }
}
