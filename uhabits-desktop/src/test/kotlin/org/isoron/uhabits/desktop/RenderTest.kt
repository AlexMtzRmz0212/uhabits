package org.isoron.uhabits.desktop

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import org.isoron.platform.time.resetToday
import org.isoron.uhabits.core.database.EntryData
import org.isoron.uhabits.core.database.EntryRepository
import org.isoron.uhabits.core.database.HabitData
import org.isoron.uhabits.core.database.HabitRepository
import org.isoron.uhabits.core.models.HabitList
import org.isoron.uhabits.core.models.TimeOfDay
import org.jetbrains.skia.EncodedImageFormat
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Draws the window off-screen, so the layout can be checked without opening a real window. */
@OptIn(ExperimentalComposeUiApi::class)
class RenderTest {
    private val tmp: Path = Files.createTempDirectory("myhabits-render")
    private var model: AppModel? = null

    @AfterTest
    fun cleanUp() {
        model?.close()
        resetToday()
        tmp.toFile().deleteRecursively()
    }

    private fun seed(dbPath: Path) {
        val db = DesktopDatabase.open(dbPath)
        val habits = HabitRepository(db)
        val entries = EntryRepository(db)
        fun habit(uuid: String, name: String, pos: Int, type: Int = 0, color: Int = 8, category: String = "", unit: String = "", target: Double = 0.0) =
            habits.insert(
                HabitData(
                    name = name, uuid = uuid, position = pos, type = type, color = color,
                    category = category, unit = unit, targetValue = target, freqNum = 1, freqDen = 1
                )
            )
        val read = habit("r", "Read 20 minutes", 0, color = 11, category = "Mind")
        val water = habit("g", "Water", 1, type = 1, color = 10, category = "Health", unit = "glasses", target = 8.0)
        val wake = habit("w", "Wake up", 2, type = 11, color = 2)
        val today = org.isoron.platform.time.computeToday(AppModel.MIDNIGHT_DELAY_HOURS, 0)
        for (i in 0 until 7) {
            val ts = today.minus(i).unixTime
            if (i % 3 != 1) entries.insert(EntryData(habitId = read, timestamp = ts, value = 2))
            if (i > 0) entries.insert(EntryData(habitId = water, timestamp = ts, value = (4 + i) * 1000))
            if (i > 0) entries.insert(EntryData(habitId = wake, timestamp = ts, value = TimeOfDay.encode(6 * 60 + 20 + i * 4)))
        }
        db.close()
    }

    private fun render(model: AppModel, name: String, height: Int = 460): ByteArray {
        val scene = ImageComposeScene(width = 1000, height = height, density = Density(1f)) { App(model) }
        // The list is loaded off the UI thread, so draw a few frames before taking the picture.
        var image = scene.render()
        repeat(10) {
            Thread.sleep(50)
            image = scene.render((it + 1) * 50_000_000L)
        }
        scene.close()
        val bytes = image.encodeToData(EncodedImageFormat.PNG)!!.bytes
        val out = Path.of("build", "screenshots").also { Files.createDirectories(it) }
        Files.write(out.resolve("$name.png"), bytes)
        return bytes
    }

    @Test
    fun testSetupScreenAndMainScreenRender() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath)
        val m = AppModel(dbPath).also { model = it }

        assertTrue(render(m, "setup").size > 1000)

        m.skipSync()
        assertTrue(render(m, "main").size > 1000)

        val rows = m.rows(7)
        // Like the phone, habits without a category come first, then the categories in order.
        assertEquals(listOf("Wake up", "Water", "Read 20 minutes"), rows.map { it.name })
        assertEquals(7, rows[0].cells.size)
        assertEquals(CellKind.UNKNOWN, rows[1].cells[0].kind)
        assertEquals("9", rows[1].cells[5].text)
    }

    @Test
    fun testSearchFiltersLikeThePhone() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath)
        val m = AppModel(dbPath).also { model = it }
        assertEquals(listOf("Water"), m.rows(7, "wat").map { it.name })
        assertEquals(listOf("Read 20 minutes"), m.rows(7, "  READ ").map { it.name })
        // The category is searched too, as on the phone.
        assertEquals(listOf("Water"), m.rows(7, "Health").map { it.name })
        assertEquals(3, m.rows(7, "").size)

        m.skipSync()
        m.searchQuery = "zzz"
        assertTrue(render(m, "main-no-match").size > 1000)
        m.searchQuery = "wat"
        assertTrue(render(m, "main-search").size > 1000)
    }

    @Test
    fun testCategoryHeadersGroupTheList() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath)
        val m = AppModel(dbPath).also { model = it }
        val items = buildListItems(m.rows(7))
        // Uncategorized habit first with no header, then one header per category.
        assertEquals(
            listOf("habit:Wake up", "header:Health", "habit:Water", "header:Mind", "habit:Read 20 minutes"),
            items.map {
                when (it) {
                    is ListItem.Header -> "header:${it.title}"
                    is ListItem.Habit -> "habit:${it.row.name}"
                    is ListItem.Chain -> "chain:${it.chain.name}"
                    is ListItem.Step -> "step:${it.index}"
                }
            }
        )
        assertEquals(items.size, items.map { it.key }.distinct().size)
        assertTrue(m.rows(7).none { it.category.isEmpty() && it.name != "Wake up" })
    }

    @Test
    fun testTogglingADayChangesTheCell() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath)
        val m = AppModel(dbPath).also { model = it }
        val row = m.rows(7).first { it.name == "Read 20 minutes" }
        val cell = row.cells[0]
        val before = cell.kind
        m.toggle(row.id, cell.date)
        val after = m.rows(7).first { it.id == row.id }.cells[0].kind
        assertTrue(before != after)
    }

    @Test
    fun testSettingANumberAndATime() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath)
        val m = AppModel(dbPath).also { model = it }
        val water = m.rows(7).first { it.name == "Water" }
        val wake = m.rows(7).first { it.name == "Wake up" }
        m.setNumber(water.id, water.cells[0].date, 7.5)
        m.setTime(wake.id, wake.cells[0].date, 7 * 60 + 5)
        val rows = m.rows(7)
        assertEquals("7.5", rows.first { it.name == "Water" }.cells[0].text)
        assertEquals("07:05", rows.first { it.name == "Wake up" }.cells[0].text)
        m.setNumber(water.id, water.cells[0].date, null)
        assertEquals(CellKind.UNKNOWN, m.rows(7).first { it.name == "Water" }.cells[0].kind)
    }

    @Test
    fun testNotesAreSavedAndKeptAcrossValueChanges() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath)
        val m = AppModel(dbPath).also { model = it }
        m.skipSync()
        val read = m.rows(7).first { it.name == "Read 20 minutes" }
        val day = read.cells[1].date // no entry that day
        m.setNote(read.id, day, "  busy day  ")
        var cell = m.rows(7).first { it.id == read.id }.cells[1]
        assertEquals("busy day", cell.notes)
        assertEquals(read.cells[1].kind, cell.kind)

        m.toggle(read.id, day)
        cell = m.rows(7).first { it.id == read.id }.cells[1]
        assertEquals("busy day", cell.notes)
        assertTrue(day.daysSince2000 in m.detail(read.id, 1)!!.noteDays)

        val water = m.rows(7).first { it.name == "Water" }
        m.setNumber(water.id, day, 3.0, "tea instead")
        m.setNumber(water.id, day, 4.0)
        m.rows(7) // waits for the edits
        assertEquals("tea instead", m.currentNote(water.id, day))
        assertTrue(render(m, "main-note").size > 1000)
        m.setNote(water.id, day, "")
        val after = m.rows(7).first { it.id == water.id }.cells[1]
        assertEquals("", after.notes)
        assertEquals("4", after.text)
    }

    @Test
    fun testEnteredHabitsAreHiddenByDefaultAndSortIsRemembered() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath)
        var m = AppModel(dbPath).also { model = it }
        assertEquals(false, m.showArchived)
        assertEquals(false, m.showEntered)

        m.sortBy(HabitList.Order.BY_NAME_ASC, HabitList.Order.BY_NAME_DESC)
        m.sortBy(HabitList.Order.BY_NAME_ASC, HabitList.Order.BY_NAME_DESC)
        assertEquals(HabitList.Order.BY_NAME_DESC, m.primaryOrder)
        m.close()
        m = AppModel(dbPath).also { model = it }
        assertEquals(HabitList.Order.BY_NAME_DESC, m.primaryOrder)
    }

    @Test
    fun testOnlyOneInstance() {
        val first = SingleInstance.acquire(tmp)!!
        assertEquals(false, first.takeShowRequest())
        assertEquals(null, SingleInstance.acquire(tmp))
        assertTrue(first.takeShowRequest())
        assertEquals(false, first.takeShowRequest())
        first.close()
        SingleInstance.acquire(tmp)!!.close()
    }

    @Test
    fun testParsingTimes() {
        assertEquals(450, AppModel.parseTime("7:30"))
        assertEquals(450, AppModel.parseTime("07:30"))
        assertEquals(450, AppModel.parseTime("0730"))
        assertEquals(null, AppModel.parseTime("25:00"))
        assertEquals(null, AppModel.parseTime("abc"))
    }

    @Test
    fun testDetailDataAndScreen() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath)
        val m = AppModel(dbPath).also { model = it }
        m.skipSync()
        val read = m.rows(7).first { it.name == "Read 20 minutes" }

        val d = m.detail(read.id, 1)!!
        assertEquals("Read 20 minutes", d.name)
        assertTrue(d.scores.isNotEmpty())
        assertTrue(d.history.size >= 7)
        assertEquals(5L, d.totalCount)
        assertTrue(d.streaks.isNotEmpty())

        m.openHabitId = read.id
        assertTrue(render(m, "detail", height = 900).size > 1000)
        m.openHabitId = null
    }

    @Test
    fun testCreateEditArchiveAndDeleteAHabit() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath)
        val m = AppModel(dbPath).also { model = it }

        assertEquals("Give the habit a name.", m.saveHabit(null, EditorData()))
        assertEquals(null, m.saveHabit(null, EditorData(name = "Stretch", category = "Health", colorIndex = 3)))
        var row = m.rows(7).first { it.name == "Stretch" }
        assertEquals("Health", row.category)

        assertEquals(null, m.saveHabit(row.id, m.editorFor(row.id)!!.copy(name = "Stretch more", freqNum = 3, freqDen = 7)))
        row = m.rows(7).first { it.id == row.id }
        assertEquals("Stretch more", row.name)
        assertEquals(3, m.editorFor(row.id)!!.freqNum)

        m.archive(row.id)
        assertTrue(m.rows(7).none { it.id == row.id })

        val other = m.rows(7).first { it.name == "Water" }
        m.delete(other.id)
        assertTrue(m.rows(7).none { it.id == other.id })
    }

    @Test
    fun testWakeUpAndBedtimeCanOnlyBeCreatedOnce() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath) // already has a wake up habit
        val m = AppModel(dbPath).also { model = it }
        assertTrue(org.isoron.uhabits.core.models.HabitType.WAKE_UP in m.existingTypes())
        val error = m.saveHabit(null, EditorData(type = org.isoron.uhabits.core.models.HabitType.WAKE_UP))
        assertTrue(error!!.contains("already have"))
        assertEquals(
            null,
            m.saveHabit(null, EditorData(type = org.isoron.uhabits.core.models.HabitType.BEDTIME, pin = org.isoron.uhabits.core.models.HabitPin.BOTTOM))
        )
        assertEquals("Bedtime", m.rows(7).last().name)
    }

    @Test
    fun testMeasurableHabitCanBecomeTimeOfDay() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath)
        val m = AppModel(dbPath).also { model = it }
        val water = m.rows(7).first { it.name == "Water" }
        val today = m.today()

        // Water has entries 5..10 (x1000) for the past days: 5.00 .. 10.00 are valid H.MM times.
        // A value such as 0.5 is not a time, so the change is refused and nothing is touched.
        m.setNumber(water.id, today, 0.5)
        val data = m.editorFor(water.id)!!.copy(type = org.isoron.uhabits.core.models.HabitType.TIME_OF_DAY)
        assertTrue(m.saveHabit(water.id, data)!!.contains("not valid times"))
        assertEquals(org.isoron.uhabits.core.models.HabitType.NUMERICAL, m.editorFor(water.id)!!.type)

        m.setNumber(water.id, today, 6.4)
        m.setNumber(water.id, today.minus(1), 22.15)
        assertEquals(null, m.saveHabit(water.id, data))
        val row = m.rows(7).first { it.id == water.id }
        assertEquals(org.isoron.uhabits.core.models.HabitType.TIME_OF_DAY, row.type)
        assertEquals("06:40", row.cells[0].text)
        assertEquals("22:15", row.cells[1].text)
        assertEquals("06:00", row.cells[2].text) // 6.0 hours
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test
    fun testDescriptionAndGoingBack() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath)
        val m = AppModel(dbPath).also { model = it }
        m.skipSync()
        val id = m.rows(7).first { it.name == "Water" }.id
        val description = "Keep a bottle on the desk and refill it after lunch."
        assertEquals(null, m.saveHabit(id, m.editorFor(id)!!.copy(description = description)))
        assertEquals(description, m.detail(id, 1)!!.description)

        m.openSearch()
        m.openHabitId = id
        assertTrue(render(m, "detail-description", height = 500).size > 1000)

        val scene = ImageComposeScene(width = 1000, height = 500, density = Density(1f)) { App(m) }
        fun pressBack() {
            scene.render()
            scene.sendPointerEvent(
                androidx.compose.ui.input.pointer.PointerEventType.Press,
                androidx.compose.ui.geometry.Offset(400f, 300f),
                button = androidx.compose.ui.input.pointer.PointerButton.Back
            )
        }
        pressBack()
        assertEquals(null, m.openHabitId)
        assertTrue(m.searching)
        pressBack()
        assertTrue(!m.searching)
        scene.close()

        // Ctrl+F from a habit's screen goes back to the list with the search open.
        m.openHabitId = id
        m.openSearch()
        assertEquals(null, m.openHabitId)
        assertTrue(m.searching)
    }

    @Test
    fun testTimeDialogRendersAsClock() {
        val scene = ImageComposeScene(width = 700, height = 700, density = Density(1f)) {
            androidx.compose.material3.MaterialTheme {
                ValueDialog("Wake up", org.isoron.platform.time.LocalDate(2026, 11, 7), true, "", 400.0, "Slept late", {}, {}, {}, { _, _ -> })
            }
        }
        val bytes = scene.render().encodeToData(EncodedImageFormat.PNG)!!.bytes
        scene.close()
        Files.write(Path.of("build", "screenshots").also { Files.createDirectories(it) }.resolve("time-dialog.png"), bytes)
        assertTrue(bytes.size > 1000)
    }

    @Test
    fun testChainsGroupTheirStepsAndRender() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath)
        val m = AppModel(dbPath).also { model = it }
        m.skipSync()
        assertEquals(null, m.saveHabit(null, EditorData(name = "Toothbrush", colorIndex = 5)))
        assertEquals(null, m.saveHabit(null, EditorData(name = "Vitamin", colorIndex = 5)))
        fun id(name: String) = m.rows(7).first { it.name == name }.id
        val teeth = id("Toothbrush")
        val vitamin = id("Vitamin")

        assertEquals("Give the chain a name.", m.saveChain(null, ChainData(stepIds = listOf(teeth))))
        assertEquals(null, m.saveChain(null, ChainData("Morning routine", oneStep = true, stepIds = listOf(teeth, vitamin))))
        fun chain() = m.mainRows(7).filterIsInstance<ChainRow>().single()
        fun listed() = buildListItems(m.mainRows(7), m.openChains).map {
            when (it) {
                is ListItem.Header -> "header"
                is ListItem.Habit -> it.row.name
                is ListItem.Chain -> it.chain.name
                is ListItem.Step -> "- " + it.chain.steps[it.index].row.name
            }
        }

        // Closed, a one-step chain is a single line standing for its first step.
        assertEquals(0, chain().current)
        assertTrue("Morning routine" in listed() && "- Toothbrush" !in listed() && "Toothbrush" !in listed())
        assertTrue(render(m, "chain-one-step", height = 520).size > 1000)

        m.setState(teeth, m.today(), org.isoron.uhabits.core.models.Entry.YES_MANUAL)
        assertEquals(1, chain().current)
        m.skipDay(vitamin, m.today())
        assertEquals(null, chain().current)
        assertEquals(1, chain().days[0]!!.done)
        assertEquals(1, chain().days[0]!!.total)
        m.setState(teeth, m.today(), org.isoron.uhabits.core.models.Entry.UNKNOWN)
        m.setState(vitamin, m.today(), org.isoron.uhabits.core.models.Entry.UNKNOWN)
        assertTrue(chain().steps[1].locked[0])

        m.toggleChain(chain().uuid)
        assertEquals(listOf("Morning routine", "- Toothbrush", "- Vitamin"), listed().dropWhile { it != "Morning routine" }.take(3))
        assertTrue(render(m, "chain-open", height = 520).size > 1000)

        // Reorder and switch the mode.
        val uuid = chain().uuid
        assertEquals(null, m.saveChain(uuid, m.chainFor(uuid)!!.copy(oneStep = false, stepIds = listOf(vitamin, teeth))))
        assertEquals(listOf("Vitamin", "Toothbrush"), chain().steps.map { it.row.name })

        val scene = ImageComposeScene(width = 1000, height = 700, density = Density(1f)) {
            androidx.compose.material3.MaterialTheme { ChainDialog(m, uuid, onClose = {}) }
        }
        val bytes = scene.render().encodeToData(EncodedImageFormat.PNG)!!.bytes
        scene.close()
        Files.write(Path.of("build", "screenshots").resolve("chain-editor.png"), bytes)

        // A wait holds back the next step until its time.
        assertEquals(null, m.saveChain(uuid, m.chainFor(uuid)!!.copy(waits = mapOf(teeth to 240))))
        assertEquals(240, m.chainFor(uuid)!!.waits[teeth])
        m.setState(vitamin, m.today(), org.isoron.uhabits.core.models.Entry.YES_MANUAL)
        m.mainRows(7) // waits for the edit
        val done = org.isoron.platform.time.getCurrentMinutesOfDay()
        m.setDoneTime(vitamin, m.today(), done)
        assertEquals(done, chain().steps[0].doneAt)
        assertEquals(org.isoron.uhabits.core.models.dayMinutes(done) + 240, chain().steps[1].readyAt)
        assertTrue(chain().steps[1].locked[0])
        assertTrue(render(m, "chain-wait", height = 520).size > 1000)

        val editor = ImageComposeScene(width = 1000, height = 700, density = Density(1f)) {
            androidx.compose.material3.MaterialTheme { ChainDialog(m, uuid, onClose = {}) }
        }
        val picture = editor.render().encodeToData(EncodedImageFormat.PNG)!!.bytes
        editor.close()
        Files.write(Path.of("build", "screenshots").resolve("chain-editor-wait.png"), picture)

        // Removing a step, then the chain, leaves the habits in the list.
        assertEquals(null, m.saveChain(uuid, m.chainFor(uuid)!!.copy(stepIds = listOf(teeth))))
        assertTrue("Vitamin" in listed())
        m.deleteChain(uuid)
        assertTrue(m.mainRows(7).none { it is ChainRow })
        assertTrue("Toothbrush" in listed() && "Vitamin" in listed())
    }

    @Test
    fun testEditorDialogRenders() {
        val dbPath = tmp.resolve("uhabits.db")
        seed(dbPath)
        val m = AppModel(dbPath).also { model = it }
        m.skipSync()
        val scene = ImageComposeScene(width = 1000, height = 900, density = Density(1f)) {
            androidx.compose.material3.MaterialTheme { EditorDialog(m, null, onClose = {}) }
        }
        val bytes = scene.render().encodeToData(EncodedImageFormat.PNG)!!.bytes
        scene.close()
        Files.write(Path.of("build", "screenshots").also { Files.createDirectories(it) }.resolve("editor.png"), bytes)
        assertTrue(bytes.size > 1000)
    }
}
