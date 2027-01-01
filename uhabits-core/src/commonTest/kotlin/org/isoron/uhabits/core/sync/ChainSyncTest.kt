package org.isoron.uhabits.core.sync

import kotlinx.coroutines.test.runTest
import org.isoron.platform.io.Database
import org.isoron.platform.io.TestDatabaseHelper
import org.isoron.uhabits.core.database.ChainRepository
import org.isoron.uhabits.core.database.EntryData
import org.isoron.uhabits.core.database.EntryRepository
import org.isoron.uhabits.core.database.HabitData
import org.isoron.uhabits.core.database.HabitRepository
import org.isoron.uhabits.core.models.Chain
import kotlin.test.Test
import kotlin.test.assertEquals

class ChainSyncTest {
    private class Device(val db: Database, folder: SyncFolder) {
        var now = 1_000_000L
        val sync = SyncRepository(db) { now++ }
        val chains = ChainRepository(db, sync)
        val habits = HabitRepository(db, sync)
        val entries = EntryRepository(db, sync)
        val engine = SyncEngine(db, sync, folder)

        fun habit(uuid: String) = habits.findAll().first { it.uuid == uuid }
    }

    private val morning = Chain(uuid = "c1", name = "Morning routine")

    private fun twoDevices(block: (Device, Device) -> Unit) = runTest {
        val folder = InMemoryFolder()
        val a = Device(TestDatabaseHelper.createEmptyDatabase(), folder)
        val b = Device(TestDatabaseHelper.createEmptyDatabase(), folder)
        block(a, b)
        a.db.close()
        b.db.close()
    }

    private fun settle(a: Device, b: Device) {
        a.engine.syncOnce()
        b.engine.syncOnce()
        a.engine.syncOnce()
        b.engine.syncOnce()
    }

    private fun Device.addMorningRoutine() {
        chains.save(morning)
        habits.insert(HabitData(name = "Meal", uuid = "u1", chain = "c1", chainPosition = 0))
        habits.insert(HabitData(name = "Toothbrush", uuid = "u2", position = 1, chain = "c1", chainPosition = 1))
    }

    @Test
    fun testChainAndItsStepsReachTheOtherDevice() = twoDevices { a, b ->
        a.addMorningRoutine()
        settle(a, b)

        assertEquals(listOf(morning), b.chains.findAll())
        assertEquals("c1", b.habit("u2").chain)
        assertEquals(1, b.habit("u2").chainPosition)
        assertEquals("New chain: Morning routine", b.engine.takeChanges().received.first().text)
    }

    @Test
    fun testDisplayModeAndStepOrderChangesSync() = twoDevices { a, b ->
        a.addMorningRoutine()
        settle(a, b)

        b.chains.save(morning.copy(oneStepAtATime = true))
        b.habits.update(b.habit("u1").copy(chainPosition = 1))
        b.habits.update(b.habit("u2").copy(chainPosition = 0))
        settle(b, a)

        assertEquals(true, a.chains.find("c1")?.oneStepAtATime)
        assertEquals(1, a.habit("u1").chainPosition)
        assertEquals(0, a.habit("u2").chainPosition)
    }

    @Test
    fun testDeletedChainGoesButItsHabitsStay() = twoDevices { a, b ->
        a.addMorningRoutine()
        settle(a, b)

        a.chains.delete("c1")
        settle(a, b)

        assertEquals(emptyList(), b.chains.findAll())
        assertEquals(2, b.habits.findAll().size)
    }

    @Test
    fun testFileFromOlderAppDoesNotTakeHabitsOutOfTheirChain() = twoDevices { a, _ ->
        a.addMorningRoutine()
        val old = HabitData(name = "Breakfast", uuid = "u2", position = 1)
        val snapshot = SyncSnapshot(
            SyncHeader(27, SyncFile.APP_ID, "older"),
            listOf(HabitRecord("h:u2", "9999999999999-00000-older", old))
        )

        SyncMerger(a.db, a.sync).merge(snapshot)

        assertEquals("Breakfast", a.habit("u2").name)
        assertEquals("c1", a.habit("u2").chain)
        assertEquals(1, a.habit("u2").chainPosition)
    }

    @Test
    fun testWaitsAndDoneTimesSync() = twoDevices { a, b ->
        a.addMorningRoutine()
        a.habits.update(a.habit("u2").copy(chainWait = 240))
        val id = a.habit("u1").id!!
        a.entries.insert(EntryData(habitId = id, timestamp = 86_400_000L, value = 2, doneAt = 540))
        settle(a, b)

        assertEquals(240, b.habit("u2").chainWait)
        assertEquals(540, b.entries.findAllByHabitId(b.habit("u1").id!!).single().doneAt)
    }

    @Test
    fun testFileRoundTripKeepsChains() {
        val snapshot = SyncSnapshot(
            SyncHeader(28, SyncFile.APP_ID, "dev"),
            listOf(ChainRecord("c:c1", "0000000000001-00000-dev", morning.copy(oneStepAtATime = true)))
        )
        assertEquals(snapshot.records, SyncFile.decode(SyncFile.encode(snapshot)).records)
    }
}
