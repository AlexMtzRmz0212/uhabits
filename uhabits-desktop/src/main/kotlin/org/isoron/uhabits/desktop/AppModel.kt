package org.isoron.uhabits.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.isoron.platform.time.LocalDate
import org.isoron.platform.time.computeToday
import org.isoron.platform.time.getCurrentMinutesOfDay
import org.isoron.platform.time.getToday
import org.isoron.platform.time.setToday
import org.isoron.platform.time.DayOfWeek
import org.isoron.platform.time.getFirstWeekday
import org.isoron.platform.time.getFirstWeekdayNumberAccordingToLocale
import org.isoron.uhabits.core.commands.ArchiveHabitsCommand
import org.isoron.uhabits.core.commands.CreateHabitCommand
import org.isoron.uhabits.core.commands.CreateRepetitionCommand
import org.isoron.uhabits.core.commands.DeleteChainCommand
import org.isoron.uhabits.core.commands.DeleteHabitsCommand
import org.isoron.uhabits.core.commands.EditHabitCommand
import org.isoron.uhabits.core.commands.SaveChainCommand
import org.isoron.uhabits.core.models.Chain
import org.isoron.uhabits.core.models.ChainDay
import org.isoron.uhabits.core.models.Entry
import org.isoron.uhabits.core.models.Frequency
import org.isoron.uhabits.core.models.Habit
import org.isoron.uhabits.core.models.HabitList
import org.isoron.uhabits.core.models.HabitMatcher
import org.isoron.uhabits.core.models.HabitPin
import org.isoron.uhabits.core.models.HabitType
import org.isoron.uhabits.core.models.NumericalHabitType
import org.isoron.uhabits.core.models.PaletteColor
import org.isoron.uhabits.core.models.StepState
import org.isoron.uhabits.core.models.chainStatus
import org.isoron.uhabits.core.models.doneTime
import org.isoron.uhabits.core.models.stepState
import org.isoron.uhabits.core.models.steps
import org.isoron.uhabits.core.sync.FileSyncFolder
import org.isoron.uhabits.core.sync.HttpSyncFolder
import org.isoron.uhabits.core.ui.screens.habits.show.views.HistoryCardPresenter
import org.isoron.uhabits.core.ui.screens.habits.show.views.OverviewCardPresenter
import org.isoron.uhabits.core.ui.screens.habits.show.views.ScoreCardPresenter
import org.isoron.uhabits.core.ui.screens.habits.show.views.StreakCartPresenter
import org.isoron.uhabits.core.ui.views.HistoryChart
import org.isoron.uhabits.core.models.TimeOfDay
import org.isoron.uhabits.core.models.sqlite.SQLModelFactory
import org.isoron.uhabits.core.models.sqlite.SQLiteHabitList
import org.isoron.uhabits.core.sync.SyncFolder
import org.isoron.uhabits.core.sync.SyncReport
import org.isoron.uhabits.core.sync.SyncSummary
import org.isoron.uhabits.core.ui.views.LightTheme
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

enum class CellKind { YES, YES_AUTO, NO, SKIP, UNKNOWN, VALUE }

data class Cell(val date: LocalDate, val kind: CellKind, val text: String, val notes: String = "")

/** What a sync started from the menu did, shown in a dialog. */
data class SyncResult(val title: String, val text: String)

/** One habit or one chain of the main list. */
sealed interface MainRow {
    val category: String
}

data class HabitRow(
    val id: Long,
    val name: String,
    override val category: String,
    val type: HabitType,
    val color: Int,
    val score: Double,
    val unit: String,
    val cells: List<Cell>,
    val archived: Boolean = false,
    val inChain: Boolean = false
) : MainRow

/**
 * A step of a chain. [locked] marks, per day, whether it is not yet this step's turn: the step
 * before it has not been passed, or the wait after it is not over. [readyAt] is when today's wait
 * ends, while it lasts, and [doneAt] when the step was done today; both in minutes since midnight.
 */
data class StepRow(val row: HabitRow, val locked: List<Boolean>, val readyAt: Int? = null, val doneAt: Int? = null)

data class ChainRow(
    val uuid: String,
    val name: String,
    override val category: String,
    val color: Int,
    val oneStep: Boolean,
    val steps: List<StepRow>,
    /** The whole chain on each day, newest first. Null where no step had history yet. */
    val days: List<ChainDay?>,
    /** The first step still to do today, or null when there is none. */
    val current: Int?
) : MainRow

/** The fields of the chain editor. */
data class ChainData(
    val name: String = "",
    val oneStep: Boolean = true,
    val stepIds: List<Long> = emptyList(),
    /** Minutes to wait before a step, by habit id. */
    val waits: Map<Long, Int> = emptyMap()
)

/** A habit as listed in the chain editor. */
data class ChainCandidate(val id: Long, val name: String)

data class StreakInfo(val start: LocalDate, val end: LocalDate, val length: Int)

data class ScoreBar(val date: LocalDate, val value: Double)

enum class DayKind { ON, OFF, DIMMED, GREY, HATCHED }

data class DetailData(
    val id: Long,
    val name: String,
    val category: String,
    val question: String,
    val description: String,
    val type: HabitType,
    val color: Int,
    val targetText: String?,
    val scoreToday: Double,
    val monthDiff: Double,
    val yearDiff: Double,
    val totalCount: Long,
    /** Oldest first. */
    val scores: List<ScoreBar>,
    /** Newest first: index 0 is today. */
    val history: List<DayKind>,
    val today: LocalDate,
    val firstWeekday: DayOfWeek,
    val streaks: List<StreakInfo>,
    /** Days (since 2000) whose entry has a note. */
    val noteDays: Set<Int> = emptySet()
)

/** The fields of the create and edit dialog. */
data class EditorData(
    val name: String = "",
    val question: String = "",
    val description: String = "",
    val category: String = "",
    val colorIndex: Int = 8,
    val type: HabitType = HabitType.YES_NO,
    val freqNum: Int = 1,
    val freqDen: Int = 1,
    val unit: String = "",
    val targetType: NumericalHabitType = NumericalHabitType.AT_LEAST,
    val targetValue: Double = 0.0,
    val pin: HabitPin = HabitPin.NONE
)

/**
 * Everything the window needs: the database, the habit list and the sync. All reads and writes of
 * the habit models, and every sync round, take [lock], because the database connection and the
 * cached models are not safe to use from two threads at once. The window only ever sees the
 * immutable [HabitRow] snapshots from [rows].
 */
class AppModel(val dbPath: Path) {
    val lock = Any()
    private val db = DesktopDatabase.open(dbPath)
    private val factory = SQLModelFactory(db)
    private val habitList = factory.buildHabitList() as SQLiteHabitList
    private val settings = Settings(dbPath)
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "sync-scheduler").apply { isDaemon = true } }
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "edits").apply { isDaemon = true } }
    private var desktop: DesktopSync? = null
    private var watcher: FolderWatcher? = null
    private var pendingSync: ScheduledFuture<*>? = null

    /** Changes whenever the habit data may have changed, so the window knows to redraw. */
    var revision by mutableStateOf(0)
        private set

    /** The one-step chains that are opened to show every step. Not saved. */
    var openChains by mutableStateOf(emptySet<String>())
        private set

    fun toggleChain(uuid: String) {
        openChains = if (uuid in openChains) openChains - uuid else openChains + uuid
    }

    /** Text typed in the search box of the main list. */
    var searchQuery by mutableStateOf("")

    /** Interface zoom, 1.0 = normal. Saved so it survives restarts. */
    var zoom by mutableStateOf(settings.zoom)
        private set

    fun zoomBy(delta: Float) = applyZoom(zoom + delta)

    fun resetZoom() = applyZoom(1f)

    private fun applyZoom(value: Float) {
        val next = (Math.round(value.coerceIn(0.6f, 2.5f) * 20) / 20f)
        if (next == zoom) return
        zoom = next
        try {
            settings.zoom = next
        } catch (_: Exception) {
        }
    }

    /** List filters, like the phone's "Show archived" and "Show completed" menu items. */
    var showArchived by mutableStateOf(false)
    var showEntered by mutableStateOf(false)

    var primaryOrder by mutableStateOf(settings.primaryOrder)
        private set
    private var secondaryOrder = settings.secondaryOrder

    fun sortManually() = applyOrder(HabitList.Order.BY_POSITION)

    /** Picking the current order again reverses it, as on the phone. */
    fun sortBy(first: HabitList.Order, reversed: HabitList.Order) {
        if (primaryOrder != first) {
            if (primaryOrder != reversed) secondaryOrder = primaryOrder
            applyOrder(first)
        } else {
            applyOrder(reversed)
        }
    }

    private fun applyOrder(order: HabitList.Order) {
        synchronized(lock) {
            habitList.secondaryOrder = secondaryOrder
            habitList.primaryOrder = order
        }
        primaryOrder = order
        try {
            settings.primaryOrder = order
            settings.secondaryOrder = secondaryOrder
        } catch (_: Exception) {
        }
        revision++
    }

    var folder by mutableStateOf(settings.savedFolder())
        private set

    /** Address of the server synced through, or null when a folder or nothing is used. */
    var server by mutableStateOf(settings.savedServer()?.first)
        private set

    val syncConfigured: Boolean get() = folder != null || server != null

    var skippedSync by mutableStateOf(settings.skippedSync)
        private set

    var syncing by mutableStateOf(false)
        private set

    var syncStatus by mutableStateOf("Not syncing")

    /** What the last upload did: whether this device's file was sent and where it sits in the folder. */
    var uploadStatus by mutableStateOf("")

    /** What the last download found: how fresh the other device's file is and what it changed here. */
    var downloadStatus by mutableStateOf("")
        private set

    var error by mutableStateOf<String?>(null)

    val syncFailed: Boolean get() = syncStatus.startsWith("Sync failed")

    /** Result of the last sync started from the menu, until its dialog is closed. */
    var syncResult by mutableStateOf<SyncResult?>(null)

    /** A newer installer found on GitHub, or null. Never set when running from source. */
    var update by mutableStateOf<UpdateInfo?>(null)
        private set

    /** What the update banner says while downloading, or after a failure; null for the default text. */
    var updateStatus by mutableStateOf<String?>(null)
        private set

    var updateBusy by mutableStateOf(false)
        private set

    var updateDismissed by mutableStateOf(false)

    /** Set when the installer has been started: the window must close so it can replace the app. */
    var exitRequested by mutableStateOf(false)
        private set

    private val updates = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "updater").apply { isDaemon = true } }

    /** The habit whose detail screen is open, or null for the list. */
    var openHabitId by mutableStateOf<Long?>(null)

    /** Whether the search box is showing in place of the title. */
    var searching by mutableStateOf(false)
        private set

    /** Counts Ctrl+F presses, so the box takes the cursor again even when already open. */
    var searchFocusRequests by mutableStateOf(0)
        private set

    fun openSearch() {
        openHabitId = null
        searching = true
        searchFocusRequests++
    }

    fun closeSearch() {
        searchQuery = ""
        searching = false
    }

    /** The mouse's Back button: leaves the habit screen, or else closes the search. */
    fun goBack() {
        if (openHabitId != null) openHabitId = null else if (searching) closeSearch()
    }

    init {
        synchronized(lock) {
            setToday(computeToday(MIDNIGHT_DELAY_HOURS, 0))
            habitList.reloadAndRecompute()
            habitList.secondaryOrder = secondaryOrder
            habitList.primaryOrder = primaryOrder
        }
        scheduler.scheduleAtFixedRate({ refreshToday() }, 1, 1, TimeUnit.MINUTES)
        folder?.let { startFolderSync(it) }
        settings.savedServer()?.let { (address, password) -> startServerSync(address, password) }
        if (Updater.currentBuild() != null) {
            updates.schedule({ checkForUpdate() }, 10, TimeUnit.SECONDS)
        }
    }

    /** Looks for a newer installer. Being offline or rate-limited is not an error: it tries again later. */
    private fun checkForUpdate(manual: Boolean = false) {
        val current = Updater.currentBuild() ?: return
        try {
            val found = Updater.findUpdate(Updater.fetchReleases(), current)
            if (found != null && (found != update || manual)) {
                update = found
                updateDismissed = false
            }
            if (manual) showUpdateNote(if (found == null) "You have the latest build ($current)." else null)
        } catch (e: Exception) {
            if (manual) showUpdateNote("Couldn't check for updates: ${e.message ?: e.javaClass.simpleName}")
            // Otherwise it tries again at the next check.
        }
    }

    /** The result of the last manual "Updates" click, shown in the top bar for a few seconds. */
    var updateNote by mutableStateOf<String?>(null)
        private set

    /** Checks now instead of waiting for the next scheduled check, and says what it found. */
    fun checkForUpdateNow() {
        if (Updater.currentBuild() == null) {
            showUpdateNote("Running from source (DESKTOP.bat): updates only apply to the installed app.")
            return
        }
        updateNote = "Checking for updates…"
        updates.execute { checkForUpdate(manual = true) }
    }

    private fun showUpdateNote(text: String?) {
        updateNote = text
        if (text != null) updates.schedule({ if (updateNote == text) updateNote = null }, 6, TimeUnit.SECONDS)
    }

    /** Downloads the update, starts its installer, and asks the window to close. */
    fun installUpdate() {
        val info = update ?: return
        if (updateBusy) return
        updateBusy = true
        updateStatus = "Downloading build ${info.build}…"
        updates.execute {
            try {
                val msi = Updater.download(info)
                updateStatus = "Installing… the app will reopen by itself."
                Updater.installAfterExit(msi)
                exitRequested = true
            } catch (e: Exception) {
                updateStatus = "Update failed: ${e.message ?: e.javaClass.simpleName}"
                updateBusy = false
            }
        }
    }

    /** The day changes at 03:00, like the phone's default "midnight delay", not at midnight. */
    private fun refreshToday() {
        val now = computeToday(MIDNIGHT_DELAY_HOURS, 0)
        synchronized(lock) {
            if (now != getToday()) {
                setToday(now)
                habitList.reloadAndRecompute()
            } else if (habitList.none { it.chain.isNotEmpty() && it.chainWait > 0 }) {
                return
            }
            // A wait may have ended since the list was drawn.
        }
        revision++
    }

    fun today(): LocalDate = getToday()

    /**
     * Same matching rule as the phone: name, question, description or category contains the query,
     * and a search also finds hidden habits. Otherwise archived habits are hidden unless [showArchived]; habits that already have an entry today
     * (a check, a number or a skip) are hidden when [showEntered] is false.
     */
    fun rows(days: Int, query: String = "", showArchived: Boolean = false, showEntered: Boolean = true): List<HabitRow> {
        awaitEdits() // an edit made just before is always visible in the result
        return rowsNow(days, query, showArchived, showEntered)
    }

    /** Waits for edits queued on the background thread. Never call while holding [lock]. */
    private fun awaitEdits() {
        try {
            worker.submit {}.get(5, TimeUnit.SECONDS)
        } catch (_: Exception) {
        }
    }

    private fun rowsNow(days: Int, query: String, showArchived: Boolean, showEntered: Boolean): List<HabitRow> = synchronized(lock) {
        val today = getToday()
        val theme = LightTheme()
        val matcher = HabitMatcher(isArchivedAllowed = showArchived, isEnteredAllowed = showEntered, searchQuery = query)
        // Score and status change with every entry, so a sorted list has to be sorted again.
        if (habitList.primaryOrder != HabitList.Order.BY_POSITION) habitList.resort()
        habitList.filter { matcher.matches(it) }.map { habitRow(it, theme, today, days) }
    }

    private fun habitRow(habit: Habit, theme: LightTheme, today: LocalDate, days: Int): HabitRow {
        val c = theme.color(habit.color)
        return HabitRow(
            id = habit.id!!,
            name = habit.name,
            category = habit.effectiveCategory,
            type = habit.type,
            color = rgb(c.red, c.green, c.blue),
            score = habit.scores[today].value,
            unit = habit.unit,
            cells = (0 until days).map { cellFor(habit, today.minus(it)) },
            archived = habit.isArchived,
            inChain = habit.chain.isNotEmpty()
        )
    }

    /**
     * Like [rows], with the steps of each chain gathered under it. A chain takes the place of the
     * first of its habits in the list; chains without steps come last.
     */
    fun mainRows(days: Int, query: String = "", showArchived: Boolean = false, showEntered: Boolean = true): List<MainRow> {
        awaitEdits()
        synchronized(lock) {
            val singles = rowsNow(days, query, showArchived, showEntered).associateBy { it.id }
            val today = getToday()
            val theme = LightTheme()
            val chains = factory.chainRepository.findAll().associateBy { it.uuid }
            val text = query.trim()
            val matcher = HabitMatcher(searchQuery = query)

            fun chainRow(chain: Chain, category: String): ChainRow? {
                val steps = chain.steps(habitList)
                val status = chainStatus(steps, today, getCurrentMinutesOfDay(), days)
                val visible = when {
                    text.isNotEmpty() -> chain.name.contains(text, ignoreCase = true) || steps.any { matcher.matches(it) }
                    else -> showEntered || status.current != null || steps.isEmpty()
                }
                if (!visible) return null
                val rows = steps.map { habitRow(it, theme, today, days) }
                return ChainRow(
                    uuid = chain.uuid,
                    name = chain.name,
                    category = category,
                    color = rows.firstOrNull()?.color ?: 0x9E9E9E,
                    oneStep = chain.oneStepAtATime,
                    steps = rows.mapIndexed { i, row ->
                        StepRow(
                            row,
                            locked = status.locked[i],
                            readyAt = status.waiting[i],
                            doneAt = steps[i].doneTime(today)
                        )
                    },
                    days = status.days,
                    current = status.current
                )
            }

            val result = mutableListOf<MainRow>()
            val listed = mutableSetOf<String>()
            for (habit in habitList) {
                val chain = chains[habit.chain]?.takeIf { !habit.isArchived }
                if (chain == null) {
                    singles[habit.id]?.let { result.add(it) }
                } else if (listed.add(chain.uuid)) {
                    chainRow(chain, habit.effectiveCategory)?.let { result.add(it) }
                }
            }
            for (chain in chains.values) {
                if (chain.uuid !in listed) chainRow(chain, "")?.let { result.add(it) }
            }
            return result
        }
    }

    // --- chains -----------------------------------------------------------------------------------

    fun chainFor(uuid: String): ChainData? = synchronized(lock) {
        val chain = factory.chainRepository.find(uuid) ?: return null
        val steps = chain.steps(habitList)
        ChainData(chain.name, chain.oneStepAtATime, steps.map { it.id!! }, steps.associate { it.id!! to it.chainWait })
    }

    /** The habits that can be steps of the chain [uuid]: its own, and those in no chain. */
    fun chainCandidates(uuid: String?): List<ChainCandidate> = synchronized(lock) {
        val chains = factory.chainRepository.findAll().map { it.uuid }.toSet()
        habitList.filter { !it.isArchived && (it.chain == uuid || it.chain !in chains) }
            .map { ChainCandidate(it.id!!, it.name) }
    }

    /** Creates a chain (when [uuid] is null) or changes one. Returns an error message, or null. */
    fun saveChain(uuid: String?, d: ChainData): String? {
        val name = d.name.trim()
        if (name.isEmpty()) return "Give the chain a name."
        if (d.stepIds.isEmpty()) return "Add at least one habit."
        awaitEdits()
        try {
            synchronized(lock) {
                val base = if (uuid == null) Chain() else Chain(uuid = uuid)
                val chain = base.copy(name = name, oneStepAtATime = d.oneStep)
                val steps = d.stepIds.mapNotNull { habitList.getById(it) }
                val waits = steps.map { d.waits[it.id] ?: 0 }
                SaveChainCommand(factory.chainRepository, habitList, chain, steps, waits).run()
            }
        } catch (e: Exception) {
            return "Could not save: ${e.message}"
        }
        revision++
        syncSoon()
        return null
    }

    fun deleteChain(uuid: String) {
        try {
            synchronized(lock) { DeleteChainCommand(factory.chainRepository, habitList, uuid).run() }
            revision++
            syncSoon()
        } catch (e: Exception) {
            error = "Could not save: ${e.message}"
        }
    }

    /** False for a database with no habits at all, whatever the filters say. */
    fun hasHabits(): Boolean = synchronized(lock) { habitList.any() }

    private fun cellFor(habit: Habit, date: LocalDate): Cell =
        stateFor(habit, date).copy(notes = habit.originalEntries.get(date).notes)

    private fun stateFor(habit: Habit, date: LocalDate): Cell {
        val entry = habit.computedEntries.get(date)
        if (habit.isTimeOfDay) {
            val value = habit.originalEntries.get(date).value
            val minutes = TimeOfDay.minutesOrNull(value)
            return if (value == Entry.SKIP) {
                Cell(date, CellKind.SKIP, "–")
            } else if (minutes == null) {
                Cell(date, CellKind.UNKNOWN, "?")
            } else {
                Cell(date, CellKind.VALUE, formatTime(minutes))
            }
        }
        if (habit.type == HabitType.NUMERICAL) {
            return if (entry.value == Entry.SKIP) {
                Cell(date, CellKind.SKIP, "–")
            } else if (entry.value == Entry.UNKNOWN) {
                Cell(date, CellKind.UNKNOWN, "?")
            } else {
                Cell(date, CellKind.VALUE, formatNumber(entry.value / 1000.0))
            }
        }
        return when (entry.value) {
            Entry.YES_MANUAL -> Cell(date, CellKind.YES, "✓")
            Entry.YES_AUTO -> Cell(date, CellKind.YES_AUTO, "✓")
            Entry.SKIP -> Cell(date, CellKind.SKIP, "–")
            Entry.NO -> Cell(date, CellKind.NO, "✗")
            else -> Cell(date, CellKind.UNKNOWN, "?")
        }
    }

    /** The entry value shown in the number or time dialog, or null if nothing is entered. */
    fun currentValue(habitId: Long, date: LocalDate): Double? = synchronized(lock) {
        val habit = habitList.getById(habitId) ?: return null
        if (habit.isTimeOfDay) {
            TimeOfDay.minutesOrNull(habit.originalEntries.get(date).value)?.toDouble()
        } else {
            val v = habit.computedEntries.get(date).value
            if (v == Entry.UNKNOWN || v == Entry.SKIP) null else v / 1000.0
        }
    }

    fun currentNote(habitId: Long, date: LocalDate): String = synchronized(lock) {
        habitList.getById(habitId)?.originalEntries?.get(date)?.notes ?: ""
    }

    /** Changes only the note of a day; its value stays as it is. */
    fun setNote(habitId: Long, date: LocalDate, notes: String) = edit(habitId) { habit ->
        val current = habit.originalEntries.get(date)
        if (current.notes != notes.trim()) {
            CreateRepetitionCommand(habitList, habit, date, current.value, notes.trim()).run()
        }
    }

    /** Yes/no habits cycle through the states; the other types need [setNumber] or [setTime]. */
    fun toggle(habitId: Long, date: LocalDate) = edit(habitId) { habit ->
        val current = habit.computedEntries.get(date)
        val next = Entry.nextToggleValue(current.value, isSkipEnabled = true, areQuestionMarksEnabled = true)
        CreateRepetitionCommand(habitList, habit, date, next, habit.originalEntries.get(date).notes).run()
    }

    /** Sets a yes/no cell directly to one of the [Entry] states (YES_MANUAL, NO, SKIP, UNKNOWN). */
    fun setState(habitId: Long, date: LocalDate, state: Int) = edit(habitId) { habit ->
        CreateRepetitionCommand(habitList, habit, date, state, habit.originalEntries.get(date).notes).run()
    }

    /** A null [notes] keeps the note the day already has. */
    fun setNumber(habitId: Long, date: LocalDate, value: Double?, notes: String? = null) = edit(habitId) { habit ->
        val stored = if (value == null) Entry.UNKNOWN else (value * 1000).roundToInt()
        val note = notes?.trim() ?: habit.originalEntries.get(date).notes
        CreateRepetitionCommand(habitList, habit, date, stored, note).run()
    }

    fun setTime(habitId: Long, date: LocalDate, minutes: Int?, notes: String? = null) = edit(habitId) { habit ->
        val stored = if (minutes == null) Entry.UNKNOWN else TimeOfDay.encode(minutes)
        val note = notes?.trim() ?: habit.originalEntries.get(date).notes
        CreateRepetitionCommand(habitList, habit, date, stored, note).run()
    }

    /** When a chain step was done on a day, in minutes since midnight. */
    fun doneTime(habitId: Long, date: LocalDate): Int? = synchronized(lock) {
        habitList.getById(habitId)?.doneTime(date)
    }

    fun setDoneTime(habitId: Long, date: LocalDate, minutes: Int) = edit(habitId) { habit ->
        val current = habit.originalEntries.get(date)
        CreateRepetitionCommand(habitList, habit, date, current.value, current.notes, minutes).run()
    }

    /** Skips a day of a measurable or time-of-day habit, keeping its note unless a new one is given. */
    fun skipDay(habitId: Long, date: LocalDate, notes: String? = null) = edit(habitId) { habit ->
        val note = notes?.trim() ?: habit.originalEntries.get(date).notes
        CreateRepetitionCommand(habitList, habit, date, Entry.SKIP, note).run()
    }

    /**
     * Runs on a background thread, in order, so a click never freezes the window while a sync
     * round holds the lock or the habit's scores are recomputed.
     */
    private fun edit(habitId: Long, block: (Habit) -> Unit) {
        try {
            worker.execute {
                try {
                    synchronized(lock) {
                        val habit = habitList.getById(habitId) ?: return@execute
                        block(habit)
                    }
                    revision++
                    syncSoon()
                } catch (e: Exception) {
                    error = "Could not save: ${e.message}"
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // The window is closing.
        }
    }

    // --- detail ---------------------------------------------------------------------------------

    fun detail(habitId: Long, scoreBucket: Int): DetailData? = synchronized(lock) {
        val habit = habitList.getById(habitId) ?: return null
        val theme = LightTheme()
        val c = theme.color(habit.color)
        val overview = OverviewCardPresenter.buildState(habit, theme)
        val scoreState = ScoreCardPresenter.buildState(habit, getFirstWeekdayNumberAccordingToLocale(), scoreBucket, theme)
        val history = HistoryCardPresenter.buildState(habit, getFirstWeekday(), theme)
        val streaks = StreakCartPresenter.buildState(habit, theme)
        DetailData(
            id = habit.id!!,
            name = habit.name,
            category = habit.category,
            question = habit.question,
            description = habit.description,
            type = habit.type,
            color = rgb(c.red, c.green, c.blue),
            targetText = targetText(habit),
            scoreToday = overview.scoreToday.toDouble(),
            monthDiff = overview.scoreMonthDiff.toDouble(),
            yearDiff = overview.scoreYearDiff.toDouble(),
            totalCount = overview.totalCount,
            scores = scoreState.scores.take(60).reversed().map { ScoreBar(it.date, it.value) },
            history = history.series.map {
                when (it) {
                    HistoryChart.Square.ON -> DayKind.ON
                    HistoryChart.Square.DIMMED -> DayKind.DIMMED
                    HistoryChart.Square.GREY -> DayKind.GREY
                    HistoryChart.Square.HATCHED -> DayKind.HATCHED
                    else -> DayKind.OFF
                }
            },
            today = history.today,
            firstWeekday = history.firstWeekday,
            streaks = streaks.bestStreaks.map { StreakInfo(it.start, it.end, it.length) },
            noteDays = habit.originalEntries.getKnown().filter { it.notes.isNotBlank() }.map { it.date.daysSince2000 }.toSet()
        )
    }

    private fun rgb(r: Double, g: Double, b: Double) =
        ((r * 255).roundToInt() shl 16) or ((g * 255).roundToInt() shl 8) or (b * 255).roundToInt()

    private fun targetText(habit: Habit): String? = when {
        habit.isTimeOfDay && habit.targetValue > 0 ->
            (if (habit.targetType == NumericalHabitType.AT_MOST) "Before " else "After ") + formatTime(habit.targetValue.toInt())
        habit.type == HabitType.NUMERICAL && habit.targetValue > 0 ->
            (if (habit.targetType == NumericalHabitType.AT_MOST) "At most " else "At least ") +
                formatNumber(habit.targetValue) + (if (habit.unit.isNotEmpty()) " ${habit.unit}" else "") + " per day"
        else -> null
    }

    // --- create, edit, archive, delete ------------------------------------------------------------

    fun editorFor(habitId: Long): EditorData? = synchronized(lock) {
        val h = habitList.getById(habitId) ?: return null
        EditorData(
            name = h.name,
            question = h.question,
            description = h.description,
            category = h.category,
            colorIndex = h.color.paletteIndex,
            type = h.type,
            freqNum = h.frequency.numerator,
            freqDen = h.frequency.denominator,
            unit = h.unit,
            targetType = h.targetType,
            targetValue = h.targetValue,
            pin = h.pin
        )
    }

    /** Wake up and bedtime habits can exist only once, archived or not. */
    fun existingTypes(): Set<HabitType> = synchronized(lock) {
        habitList.map { it.type }.filter { it == HabitType.WAKE_UP || it == HabitType.BEDTIME }.toSet()
    }

    fun categories(): List<String> = synchronized(lock) {
        habitList.map { it.category }.filter { it.isNotEmpty() }.distinct().sorted()
    }

    /** Creates a habit (when [habitId] is null) or edits one. Returns an error message, or null. */
    fun saveHabit(habitId: Long?, d: EditorData): String? {
        val name = d.name.trim().ifEmpty {
            when (d.type) {
                HabitType.WAKE_UP -> "Wake up"
                HabitType.BEDTIME -> "Bedtime"
                else -> ""
            }
        }
        if (name.isEmpty()) return "Give the habit a name."
        awaitEdits() // entries typed a moment ago must be saved before they are converted
        if (d.freqNum < 1 || d.freqDen < 1 || d.freqNum > d.freqDen) {
            return "The frequency must be at least once, and no more than once per day."
        }
        try {
            synchronized(lock) {
                val target = factory.buildHabit()
                if (habitId != null) {
                    val existing = habitList.getById(habitId) ?: return "That habit no longer exists."
                    target.copyFrom(existing)
                } else if (d.type in existingTypes()) {
                    return "You already have a ${d.type.name.lowercase().replace('_', ' ')} habit."
                }
                target.name = name
                target.question = d.question.trim()
                target.description = d.description.trim()
                target.category = d.category.trim()
                target.color = PaletteColor(d.colorIndex)
                target.frequency = Frequency(d.freqNum, d.freqDen)
                var converted: List<Pair<LocalDate, Int>> = emptyList()
                if (habitId == null) {
                    target.type = d.type
                } else if (d.type != target.type) {
                    if (target.type != HabitType.NUMERICAL || d.type != HabitType.TIME_OF_DAY) {
                        return "Only a measurable habit can be changed to a time of day habit."
                    }
                    val plan = planTimeConversion(habitList.getById(habitId)!!.originalEntries.getKnown())
                    if (plan.rejected.isNotEmpty()) {
                        val shown = plan.rejected.take(3).joinToString { "${it.date.day}/${it.date.month}: ${formatNumber(it.value / 1000.0)}" }
                        return "Cannot change to time of day: ${plan.rejected.size} entries are not valid times " +
                            "(write 6.40 for 06:40). First ones: $shown."
                    }
                    converted = plan.changes
                    target.type = d.type
                    target.unit = ""
                }
                if (target.type == HabitType.NUMERICAL) target.unit = d.unit.trim()
                target.targetType = d.targetType
                target.targetValue = d.targetValue
                target.pin = if (target.type == HabitType.WAKE_UP || target.type == HabitType.BEDTIME) d.pin else HabitPin.NONE
                if (habitId == null) {
                    CreateHabitCommand(factory, habitList, target).run()
                } else {
                    EditHabitCommand(habitList, habitId, target).run()
                    val saved = habitList.getById(habitId)
                    if (saved != null) {
                        for ((date, value) in converted) {
                            CreateRepetitionCommand(habitList, saved, date, value, saved.originalEntries.get(date).notes).run()
                        }
                    }
                }
            }
        } catch (e: Exception) {
            return "Could not save: ${e.message}"
        }
        revision++
        syncSoon()
        return null
    }

    fun archive(habitId: Long) = changeList(habitId) { ArchiveHabitsCommand(habitList, listOf(it)).run() }

    fun delete(habitId: Long) = changeList(habitId) { DeleteHabitsCommand(habitList, listOf(it)).run() }

    private fun changeList(habitId: Long, block: (Habit) -> Unit) {
        try {
            synchronized(lock) {
                val habit = habitList.getById(habitId) ?: return
                block(habit)
            }
            if (openHabitId == habitId) openHabitId = null
            revision++
            syncSoon()
        } catch (e: Exception) {
            error = "Could not save: ${e.message}"
        }
    }

    // --- sync ---------------------------------------------------------------------------------

    fun chooseFolder(path: Path) {
        settings.saveFolder(path)
        folder = path
        server = null
        skippedSync = false
        settings.skippedSync = false
        stopSync()
        startFolderSync(path)
    }

    /** Switches to syncing through a server. Throws if the address is not acceptable. */
    fun chooseServer(address: String, password: String) {
        val checked = HttpSyncFolder.checkAddress(address)
        settings.saveServer(checked, password)
        server = checked
        folder = null
        skippedSync = false
        settings.skippedSync = false
        stopSync()
        startServerSync(checked, password)
    }

    fun skipSync() {
        settings.skippedSync = true
        skippedSync = true
    }

    private fun startFolderSync(path: Path) = startSync {
        val syncFolder = FileSyncFolder(path)
        syncFolder to syncFolder.dir
    }

    private fun startServerSync(address: String, password: String) = startSync {
        HttpSyncFolder(address, password, dbPath.resolveSibling("server-cache").toFile()) to null
    }

    /** [open] gives the sync files and, when they are on this computer, the directory to watch. */
    private fun startSync(open: () -> Pair<SyncFolder, Path?>) {
        try {
            val (syncFolder, directory) = open()
            val d = DesktopSync(db, syncFolder, lock)
            desktop = d
            syncing = true
            syncStatus = "Syncing…"
            watcher = FolderWatcher(
                d,
                directory,
                onReport = { handleReport(it) },
                onError = { handleError(it) }
            )
        } catch (e: Exception) {
            handleError(e)
        }
    }

    private fun stopSync() {
        pendingSync?.cancel(false)
        watcher?.close()
        watcher = null
        desktop = null
    }

    /** Shows what a round did. [up] and [down] say which half ran, so the other line keeps its last text. */
    private fun handleReport(report: SyncReport, up: Boolean = true, down: Boolean = true) {
        if (report.changed) {
            synchronized(lock) { habitList.reloadAndRecompute() }
            revision++
        }
        syncing = false
        syncStatus = ""
        val now = System.currentTimeMillis()
        val clock = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        val format = { t: Long -> java.time.Instant.ofEpochMilli(t).atZone(java.time.ZoneId.systemDefault()).format(clock) }
        val stamp = format(now)
        if (up) uploadStatus = "$stamp · " + SyncSummary.describeUpload(report, now, format)
        if (down) downloadStatus = "$stamp · " + SyncSummary.describeDownload(report, now, format)
    }

    private fun handleError(e: Exception) {
        syncing = false
        syncStatus = "Sync failed: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun runManual(title: String, label: String, up: Boolean, down: Boolean, round: (DesktopSync) -> SyncReport) {
        val d = desktop ?: return
        syncing = true
        syncStatus = label
        scheduler.execute {
            try {
                handleReport(round(d), up, down)
                val lines = listOfNotNull(
                    uploadStatus.takeIf { up }?.let { if (down) "Upload: $it" else it },
                    downloadStatus.takeIf { down }?.let { if (up) "Download: $it" else it }
                )
                val changes = d.takeChanges(received = down, sent = up).describe()
                syncResult = SyncResult(title, (lines + changes).filter { it.isNotEmpty() }.joinToString("\n\n"))
            } catch (e: Exception) {
                handleError(e)
                syncResult = SyncResult(title, syncStatus)
            }
        }
    }

    /** Sends this device's file now, even if nothing changed, and checks it is in the folder. */
    fun uploadNow() = runManual("Upload", "Uploading…", up = true, down = false) { it.uploadOnce(force = true) }

    /** Reads the other devices' files now, without sending anything. */
    fun downloadNow() = runManual("Download", "Downloading…", up = false, down = true) { it.downloadOnce() }

    fun syncBothNow() = runManual("Upload and download", "Syncing…", up = true, down = true) { it.syncOnce() }

    /** Shares a local edit soon, waiting a few seconds so a burst of edits is sent once. */
    private fun syncSoon() {
        val d = desktop ?: return
        pendingSync?.cancel(false)
        pendingSync = scheduler.schedule({
            try {
                handleReport(d.syncOnce())
            } catch (e: Exception) {
                handleError(e)
            }
        }, 3, TimeUnit.SECONDS)
    }

    /** Stops syncing (with a last round) and closes the database. */
    fun close() {
        worker.shutdown()
        worker.awaitTermination(3, TimeUnit.SECONDS)
        stopSync()
        scheduler.shutdown()
        updates.shutdown()
        synchronized(lock) { db.close() }
    }

    companion object {
        const val MIDNIGHT_DELAY_HOURS = 3
        fun formatTime(minutes: Int): String = "%02d:%02d".format(minutes / 60, minutes % 60)

        fun formatNumber(value: Double): String =
            if (value == value.toLong().toDouble()) value.toLong().toString() else "%.2f".format(value).trimEnd('0').trimEnd('.')

        class TimeConversion(val changes: List<Pair<LocalDate, Int>>, val rejected: List<Entry>)

        /**
         * How the entries of a measurable habit become time entries. A number is read as hours
         * and minutes, 6.40 meaning 06:40 (stored as 6400). The special values (no, skip, unknown,
         * under 4) stay as they are; anything else that is not a valid time is [TimeConversion.rejected].
         */
        fun planTimeConversion(entries: List<Entry>): TimeConversion {
            val changes = mutableListOf<Pair<LocalDate, Int>>()
            val rejected = mutableListOf<Entry>()
            for (e in entries) {
                val v = e.value
                if (v < 0 || v <= Entry.SKIP) continue
                val h = v / 1000
                val m = (v % 1000) / 10
                if (v < 1000 || v % 10 != 0 || h > 23 || m > 59) rejected.add(e) else changes.add(e.date to TimeOfDay.encode(h * 60 + m))
            }
            return TimeConversion(changes, rejected)
        }

        /** Reads "7:30", "07:30" or "0730"; returns minutes since midnight, or null if invalid. */
        fun parseTime(text: String): Int? {
            val t = text.trim()
            val parts = if (":" in t) t.split(":") else if (t.length in 3..4) listOf(t.dropLast(2), t.takeLast(2)) else return null
            if (parts.size != 2) return null
            val h = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            return if (h in 0..23 && m in 0..59) h * 60 + m else null
        }
    }
}
