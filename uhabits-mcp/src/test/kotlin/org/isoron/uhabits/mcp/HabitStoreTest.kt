package org.isoron.uhabits.mcp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.isoron.platform.io.Database
import org.isoron.platform.io.JavaDatabaseOpener
import org.isoron.platform.io.migrateTo
import org.isoron.platform.io.query
import org.isoron.platform.io.setVersion
import org.isoron.platform.time.LocalDate
import org.isoron.uhabits.core.DATABASE_VERSION
import org.isoron.uhabits.core.database.EntryData
import org.isoron.uhabits.core.database.EntryRepository
import org.isoron.uhabits.core.database.HabitData
import org.isoron.uhabits.core.database.HabitRepository
import org.isoron.uhabits.core.sync.FileSyncFolder
import org.isoron.uhabits.core.sync.SyncEngine
import org.isoron.uhabits.core.sync.SyncRepository
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

private const val SERVER = "server000001"

class HabitStoreTest {
    private val tmp: Path = Files.createTempDirectory("myhabits-mcp-test")
    private val shared = FileSyncFolder(tmp.resolve("shared"))
    private val opened = mutableListOf<Database>()
    private val today: LocalDate = HabitTools.parseDate("2026-12-20")

    @AfterTest
    fun cleanUp() {
        opened.forEach { runCatching { it.close() } }
        tmp.toFile().deleteRecursively()
    }

    /** Another device: its own database, synced through [shared]. */
    private inner class Device {
        val db = JavaDatabaseOpener().open(":memory:").also { opened.add(it) }

        init {
            db.setVersion(8)
            runBlocking { db.migrateTo(DATABASE_VERSION) { migration(it) } }
        }

        val sync = SyncRepository(db)
        private val engine = SyncEngine(db, sync, shared)

        fun sync() = engine.syncOnce()

        fun rows(sql: String): List<List<String?>> {
            val rows = mutableListOf<List<String?>>()
            val columns = sql.substringAfter("select ").substringBefore(" from").split(",").size
            db.query(sql) { stmt -> rows.add((0 until columns).map { stmt.getTextOrNull(it) }) }
            return rows
        }
    }

    private fun migration(version: Int): String =
        javaClass.getResourceAsStream("/migrations/%02d.sql".format(version))!!.bufferedReader().readText()

    private fun tools() = HabitTools(HabitStore(shared, SERVER, { today }))

    /** A phone with one yes/no habit, checked yesterday, already in the folder. */
    private fun phone(): Device {
        val phone = Device()
        val id = HabitRepository(phone.db, phone.sync)
            .insert(HabitData(name = "Read", uuid = "u1", freqNum = 1, freqDen = 1))
        EntryRepository(phone.db, phone.sync).insert(
            EntryData(habitId = id, timestamp = today.minus(1).unixTime, value = 2, notes = "chapter 3")
        )
        phone.sync()
        return phone
    }

    private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.content

    @Test
    fun testPeerDataIsRead() {
        phone()
        val habit = tools().habit("u1", 7)
        assertEquals("Read", habit.text("name"))
        val entry = habit["entries"]!!.jsonArray.single().jsonObject
        assertEquals("2026-12-19", entry.text("date"))
        assertEquals("yes", entry.text("status"))
        assertEquals("chapter 3", entry.text("note"))
    }

    @Test
    fun testLoggedEntryReachesTheOtherDevice() {
        val phone = phone()
        tools().logEntry("u1", null, "yes", null, null, "from Claude")
        phone.sync()
        assertEquals(
            listOf(listOf("2", "chapter 3"), listOf("2", "from Claude")),
            phone.rows("select value, notes from Repetitions order by timestamp")
        )
    }

    @Test
    fun testChangingTheValueKeepsTheNote() {
        val phone = phone()
        tools().logEntry("u1", "2026-12-19", "skip", null, null, null)
        phone.sync()
        assertEquals(listOf(listOf("3", "chapter 3")), phone.rows("select value, notes from Repetitions"))
    }

    @Test
    fun testServerKeepsItsOwnChangesAfterRestarting() {
        phone()
        tools().logEntry("u1", null, "yes", null, null, "one")
        // The phone has not merged this, so it is only in the server's file.
        val restarted = tools()
        restarted.logEntry("u1", "2026-12-18", "no", null, null, null)
        assertEquals(3, tools().habit("u1", 7)["entries"]!!.jsonArray.size)
    }

    @Test
    fun testLaterChangeOnAPeerIsSeenWithoutRestarting() {
        val phone = phone()
        val tools = tools()
        assertEquals("unknown", todayStatus(tools))

        Thread.sleep(20) // the newer clock and file time must differ
        EntryRepository(phone.db, phone.sync).insert(
            EntryData(habitId = 1, timestamp = today.unixTime, value = 2)
        )
        phone.sync()
        assertEquals("yes", todayStatus(tools))
    }

    private fun todayStatus(tools: HabitTools) = tools.overview(false)["habits"]!!.jsonArray.single()
        .jsonObject["today"]!!.jsonObject.text("status")

    @Test
    fun testHabitsCanBeCreatedEditedAndArchived() {
        val phone = phone()
        val tools = tools()
        val created = tools.createHabit(
            "measurable",
            HabitFields(name = "Run", unit = "km", targetNumber = 5.0, reminderTime = "07:30")
        )
        val id = created.text("id")!!
        tools.logEntry(id, null, null, 2.5, null, null)
        tools.updateHabit(id, HabitFields(category = "Sport", times = 3, days = 7))
        tools.setArchived("u1", true)

        phone.sync()
        assertEquals(
            listOf(listOf("Run", "Sport", "3", "7", "7", "30", "127", "5.0")),
            phone.rows(
                "select name, category, freq_num, freq_den, reminder_hour, reminder_min, reminder_days, " +
                    "target_value from Habits where archived = 0"
            )
        )
        assertEquals(listOf(listOf("2500")), phone.rows("select value from Repetitions where value > 100"))
    }

    @Test
    fun testTimeOfDayHabit() {
        phone()
        val tools = tools()
        val id = tools.createHabit("wake_up", HabitFields(targetTime = "07:00", targetType = "at_most"))
            .text("id")!!
        val logged = tools.logEntry(id, null, null, null, "06:45", null)["entry"]!!.jsonObject
        assertEquals("06:45", logged.text("time"))
        assertEquals("true", logged.text("meets_target"))
        assertFailsWith<ToolException> { tools.createHabit("wake_up", HabitFields()) }
    }

    @Test
    fun testBadRequestsAreRefusedAndWriteNothing() {
        phone()
        val tools = tools()
        assertFailsWith<ToolException> { tools.logEntry("u1", "2026-12-21", "yes", null, null, null) }
        assertFailsWith<ToolException> { tools.logEntry("u1", null, null, 3.0, null, null) }
        assertFailsWith<ToolException> { tools.logEntry("nothing", null, "yes", null, null, null) }
        assertFailsWith<ToolException> { tools.createHabit("yes_no", HabitFields()) }
        assertEquals(false, shared.listFiles().contains(SERVER + SyncEngine.FILE_SUFFIX))
    }

    @Test
    fun testNothingIsWrittenWhileTheOwnFileIsUnreadable() {
        phone()
        val own = shared.dir.resolve(SERVER + SyncEngine.FILE_SUFFIX)
        Files.write(own, byteArrayOf(1, 2, 3))
        assertFailsWith<ToolException> { tools().logEntry("u1", null, "yes", null, null, null) }
        assertNull(shared.read(SERVER + SyncEngine.FILE_SUFFIX))
    }
}
