package org.isoron.uhabits.desktop

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.isoron.platform.time.LocalDate
import org.isoron.uhabits.core.models.Entry
import org.isoron.uhabits.core.models.HabitType
import java.nio.file.Paths
import javax.swing.JFileChooser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Stands for a chain that is still to be created. */
private const val NEW_CHAIN = ""
private const val MIN_DAYS = 3
private const val MAX_DAYS = 14 // set both to 7 for the old fixed week
internal val DAY_WIDTH = 72.dp
private val NAME_COLUMN_MIN = 280.dp

private val appColors = lightColorScheme(
    primary = Color(0xFF00897B),
    onPrimary = Color.White,
    background = Color(0xFFEEEEEE),
    surface = Color.White
)

internal val CARD_BG = Color(0xFFFAFAFA)
internal val CONTRAST_60 = Color(0xFF9E9E9E)
private val CONTRAST_80 = Color(0xFF616161)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun App(model: AppModel) {
    MaterialTheme(colorScheme = appColors, typography = appTypography()) {
        Surface(
            modifier = Modifier.fillMaxSize().onPointerEvent(PointerEventType.Press) {
                if (it.button == PointerButton.Back) model.goBack()
            },
            color = MaterialTheme.colorScheme.background
        ) {
            val openId = model.openHabitId
            when {
                !model.syncConfigured && !model.skippedSync -> SetupScreen(model)
                openId != null -> DetailScreen(model, openId)
                else -> MainScreen(model)
            }
        }
    }
}

internal fun pickFolder(): String? {
    val chooser = JFileChooser().apply {
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        dialogTitle = "Choose the sync folder"
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile.absolutePath else null
}

@Composable
private fun SetupScreen(model: AppModel) {
    var path by remember { mutableStateOf("") }
    Column(
        modifier = Modifier.fillMaxSize().padding(48.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(modifier = Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("My Habits", fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text(
                "To see your habits here, choose the folder that your phone also syncs through, " +
                    "for example your Google Drive \"Habits\" folder as it appears in File Explorer. " +
                    "A \"LoopSync\" folder is created inside it."
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text("Sync folder") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { pickFolder()?.let { path = it } }) { Text("Browse…") }
            }
            model.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = path.isNotBlank(),
                    onClick = {
                        try {
                            model.chooseFolder(Paths.get(path.trim()))
                        } catch (e: Exception) {
                            model.error = "Cannot use that folder: ${e.message}"
                        }
                    }
                ) { Text("Start syncing") }
                TextButton(onClick = { model.skipSync() }) { Text("Use without syncing") }
            }
        }
    }
}

/** One line of the main list: a category header or a habit. */
internal sealed interface ListItem {
    val key: String

    data class Header(val title: String, val index: Int) : ListItem {
        override val key get() = "category:$index"
    }

    data class Habit(val row: HabitRow) : ListItem {
        override val key get() = "habit:${row.id}"
    }

    data class Chain(val chain: ChainRow) : ListItem {
        override val key get() = "chain:${chain.uuid}"
    }

    data class Step(val chain: ChainRow, val index: Int) : ListItem {
        override val key get() = "habit:${chain.steps[index].row.id}"
    }
}

/**
 * Same rule as the phone: a header is inserted whenever the category changes. Habits with no
 * category that follow a category (for example pinned to the bottom) get a blank header, so
 * they are not read as part of the group above. Leading uncategorized habits get no header.
 *
 * The steps of a chain follow it, except for a one-step chain that is not in [openChains].
 */
internal fun buildListItems(rows: List<MainRow>, openChains: Set<String> = emptySet()): List<ListItem> {
    val result = mutableListOf<ListItem>()
    var current = ""
    for (row in rows) {
        val category = row.category.trim()
        if (category != current) {
            result += ListItem.Header(category, result.size)
            current = category
        }
        when (row) {
            is HabitRow -> result += ListItem.Habit(row)
            is ChainRow -> {
                result += ListItem.Chain(row)
                if (!row.oneStep || row.uuid in openChains) {
                    row.steps.indices.forEach { result += ListItem.Step(row, it) }
                }
            }
        }
    }
    return result
}

@Composable
private fun CategoryHeader(title: String) {
    Box(
        modifier = Modifier.fillMaxWidth().height(48.dp).padding(start = 8.dp, end = 8.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(title, color = CONTRAST_80, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private sealed interface EditTarget {
    val row: HabitRow
    val date: LocalDate

    data class Number(override val row: HabitRow, override val date: LocalDate) : EditTarget
    data class Time(override val row: HabitRow, override val date: LocalDate) : EditTarget
    data class Note(override val row: HabitRow, override val date: LocalDate) : EditTarget
    data class DoneTime(override val row: HabitRow, override val date: LocalDate) : EditTarget
}

@Composable
private fun MainScreen(model: AppModel) {
    // The number of day columns follows the window width, like the phone does.
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val days = ((maxWidth - NAME_COLUMN_MIN) / DAY_WIDTH).toInt().coerceIn(MIN_DAYS, MAX_DAYS)
        MainScreenContent(model, days)
    }
}

@Composable
private fun MainScreenContent(model: AppModel, days: Int) {
    // Reading revision makes the list rebuild after every edit or sync that changed something.
    val revision = model.revision
    val query = model.searchQuery
    val showArchived = model.showArchived
    val showEntered = model.showEntered
    // Built off the UI thread; the previous list stays on screen until the new one is ready,
    // so typing in search, toggling a filter or resizing never freezes the window.
    var loaded by remember { mutableStateOf<List<MainRow>?>(null) }
    var hasHabits by remember { mutableStateOf(false) }
    LaunchedEffect(revision, query, showArchived, showEntered, days) {
        val (found, any) = withContext(Dispatchers.Default) { model.mainRows(days, query, showArchived, showEntered) to model.hasHabits() }
        loaded = found
        hasHabits = any
    }
    val rows = loaded ?: emptyList()
    val openChains = model.openChains
    val items = remember(rows, openChains) { buildListItems(rows, openChains) }
    var editingChain by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<EditTarget?>(null) }
    var creating by remember { mutableStateOf(false) }

    fun doneTimeItem(row: HabitRow, cell: Cell, tint: Color): List<CellMenuItem> {
        val done = cell.kind == CellKind.YES || cell.kind == CellKind.VALUE
        if (!row.inChain || row.type.isTimeOfDay || !done) return emptyList()
        return listOf(CellMenuItem(FA_CLOCK, "Done time…", tint) { editing = EditTarget.DoneTime(row, cell.date) })
    }

    fun menuFor(row: HabitRow, cell: Cell): List<CellMenuItem> {
        val tint = Color(0xFF000000 or row.color.toLong().and(0xFFFFFF))
        return if (row.type.isTimeOfDay || row.type == HabitType.NUMERICAL) {
            listOf(
                CellMenuItem(FA_PEN, "Enter value…", tint) {
                    editing = if (row.type.isTimeOfDay) EditTarget.Time(row, cell.date)
                    else EditTarget.Number(row, cell.date)
                }
            ) + listOf(
                CellMenuItem(FA_FORWARD, "Skip", tint, cell.kind == CellKind.SKIP) {
                    model.skipDay(row.id, cell.date)
                },
                CellMenuItem(FA_TIMES, "Clear", CONTRAST_60, cell.kind == CellKind.UNKNOWN) {
                    if (row.type.isTimeOfDay) model.setTime(row.id, cell.date, null)
                    else model.setNumber(row.id, cell.date, null)
                }
            ) + doneTimeItem(row, cell, tint)
        } else {
            listOf(
                CellMenuItem(FA_CHECK, "Yes", tint, cell.kind == CellKind.YES || cell.kind == CellKind.YES_AUTO) {
                    model.setState(row.id, cell.date, Entry.YES_MANUAL)
                },
                CellMenuItem(FA_TIMES, "No", CONTRAST_80, cell.kind == CellKind.NO) {
                    model.setState(row.id, cell.date, Entry.NO)
                },
                CellMenuItem(FA_FORWARD, "Skip", tint, cell.kind == CellKind.SKIP) {
                    model.setState(row.id, cell.date, Entry.SKIP)
                },
                CellMenuItem(FA_QUESTION, "Unknown", CONTRAST_60, cell.kind == CellKind.UNKNOWN) {
                    model.setState(row.id, cell.date, Entry.UNKNOWN)
                },
                CellMenuItem(FA_COMMENT, "Note…", CONTRAST_80) {
                    editing = EditTarget.Note(row, cell.date)
                }
            ) + doneTimeItem(row, cell, tint)
        }
    }

    fun onCell(row: HabitRow, cell: Cell) {
        when {
            row.type.isTimeOfDay -> editing = EditTarget.Time(row, cell.date)
            row.type == HabitType.NUMERICAL -> editing = EditTarget.Number(row, cell.date)
            else -> model.toggle(row.id, cell.date)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopBar(model, onNew = { creating = true }, onNewChain = { editingChain = NEW_CHAIN })
        HorizontalDivider()
        UpdateBanner(model)
        UpdateNote(model)
        if (loaded == null) {
            Box(modifier = Modifier.fillMaxSize())
        } else if (rows.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    when {
                        query.isNotBlank() -> "No habits match your search."
                        hasHabits && !showEntered -> "Every habit already has an entry today."
                        hasHabits -> "Every habit is archived."
                        model.syncConfigured -> "No habits yet. They appear here after the first sync."
                        else -> "No habits yet."
                    },
                    color = Color.Gray
                )
            }
        } else {
            DayHeader(model.today(), days)
            HorizontalDivider()
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(items, key = { it.key }) { item ->
                    when (item) {
                        is ListItem.Header -> CategoryHeader(item.title)
                        is ListItem.Habit -> {
                            val row = item.row
                            HabitRowView(
                                row,
                                onOpen = { model.openHabitId = row.id },
                                menuFor = { menuFor(row, it) },
                                onCell = { onCell(row, it) }
                            )
                            HorizontalDivider(color = Color(0xFFE0E0E0))
                        }
                        is ListItem.Chain -> {
                            val chain = item.chain
                            ChainRowView(
                                chain,
                                open = !chain.oneStep || chain.uuid in openChains,
                                days = days,
                                onToggle = { model.toggleChain(chain.uuid) },
                                onEdit = { editingChain = chain.uuid },
                                menuFor = ::menuFor,
                                onCell = ::onCell,
                                onDone = { row, cell ->
                                    if (row.type.isTimeOfDay || row.type == HabitType.NUMERICAL) {
                                        onCell(row, cell)
                                    } else {
                                        model.setState(row.id, cell.date, Entry.YES_MANUAL)
                                    }
                                },
                                onSkip = { row, cell -> model.skipDay(row.id, cell.date) }
                            )
                            HorizontalDivider(color = Color(0xFFE0E0E0))
                        }
                        is ListItem.Step -> {
                            val step = item.chain.steps[item.index]
                            val row = step.row
                            HabitRowView(
                                row,
                                onOpen = { model.openHabitId = row.id },
                                menuFor = { menuFor(row, it) },
                                onCell = { onCell(row, it) },
                                step = item.index + 1,
                                locked = step.locked,
                                note = step.readyAt?.let { "ready at ${clock(it)}" }
                                    ?: step.doneAt?.takeIf { !row.type.isTimeOfDay }?.let { "done ${clock(it)}" }
                            )
                            HorizontalDivider(color = Color(0xFFE0E0E0))
                        }
                    }
                }
            }
        }
    }

    editing?.let { target ->
        val id = target.row.id
        val date = target.date
        val note = model.currentNote(id, date)
        val close = { editing = null }
        if (target is EditTarget.DoneTime) {
            DoneTimeDialog(
                target.row.name,
                model.doneTime(id, date),
                onDismiss = close,
                onSave = { model.setDoneTime(id, date, it); close() }
            )
        } else if (target is EditTarget.Note) {
            NoteDialog(target.row.name, date, note, onDismiss = close, onSave = { model.setNote(id, date, it); close() })
        } else {
            ValueDialog(
                title = target.row.name,
                date = date,
                isTime = target is EditTarget.Time,
                unitLabel = target.row.unit.ifEmpty { "Value" },
                initial = model.currentValue(id, date),
                initialNote = note,
                onDismiss = close,
                onNote = { model.setNote(id, date, it); close() },
                onSkip = { model.skipDay(id, date, it); close() },
                onSave = { value, notes ->
                    if (target is EditTarget.Time) model.setTime(id, date, value?.toInt(), notes)
                    else model.setNumber(id, date, value, notes)
                    close()
                }
            )
        }
    }
    if (creating) EditorDialog(model, null, onClose = { creating = false })
    editingChain?.let { uuid ->
        ChainDialog(model, uuid.takeIf { it != NEW_CHAIN }, onClose = { editingChain = null })
    }
    SyncResultDialog(model)
    model.error?.let { message ->
        AlertDialog(
            onDismissRequest = { model.error = null },
            confirmButton = { TextButton(onClick = { model.error = null }) { Text("OK") } },
            text = { Text(message) }
        )
    }
}

/** Shown when a newer version of the app is on GitHub. */
@Composable
private fun UpdateBanner(model: AppModel) {
    val info = model.update ?: return
    if (model.updateDismissed && !model.updateBusy) return
    Row(
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primary).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            model.updateStatus ?: "A new version of My Habits is available (build ${info.build}).",
            color = Color.White,
            modifier = Modifier.weight(1f)
        )
        if (!model.updateBusy) {
            Button(
                onClick = { model.installUpdate() },
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF00695C))
            ) { Text("Install and restart") }
            TextButton(onClick = { model.updateDismissed = true }) { Text("Later", color = Color.White) }
        }
    }
}

private val weekdayNames =listOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")

internal fun toJava(date: LocalDate): java.time.LocalDate = java.time.LocalDate.of(2000, 1, 1).plusDays(date.daysSince2000.toLong())

@Composable
private fun DayHeader(today: LocalDate, days: Int) {
    Row(
        modifier = Modifier.fillMaxWidth().background(Color(0xFFEEEEEE)).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(Modifier.weight(1f))
        for (i in 0 until days) {
            val d = toJava(today.minus(i))
            Column(modifier = Modifier.width(DAY_WIDTH), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(weekdayNames[d.dayOfWeek.value % 7], fontSize = 10.sp, color = CONTRAST_60, fontWeight = FontWeight.Bold)
                Text(d.dayOfMonth.toString(), fontSize = 10.sp, color = CONTRAST_60, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun HabitRowView(
    row: HabitRow,
    onOpen: () -> Unit,
    menuFor: (Cell) -> List<CellMenuItem>,
    onCell: (Cell) -> Unit,
    /** The number of the step, when the habit is listed under its chain. */
    step: Int? = null,
    locked: List<Boolean> = emptyList(),
    /** A short line under the name. */
    note: String? = null
) {
    val habitColor = Color(0xFF000000 or row.color.toLong().and(0xFFFFFF)).copy(alpha = 1f)
    Row(
        modifier = Modifier.fillMaxWidth().background(CARD_BG).height(56.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.width(5.dp).fillMaxSize().background(habitColor))
        Box(
            modifier = Modifier.weight(1f).fillMaxSize().clickable(onClick = onOpen).padding(start = if (step == null) 12.dp else 30.dp, end = 8.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Column {
                Text(
                    if (step == null) row.name else "$step.  ${row.name}",
                    color = if (row.archived || locked.firstOrNull() == true) habitColor.copy(alpha = 0.5f) else habitColor,
                    fontSize = 14.sp,
                    maxLines = if (note == null) 2 else 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (note != null) Text(note, color = CONTRAST_60, fontSize = 11.sp, maxLines = 1)
            }
        }
        for ((i, cell) in row.cells.withIndex()) {
            val faded = cell.kind == CellKind.UNKNOWN && locked.getOrElse(i) { false }
            Box(modifier = Modifier.alpha(if (faded) 0.35f else 1f)) {
                CellContextMenu(items = { menuFor(cell) }) {
                    CellView(cell, row, habitColor, onClick = { onCell(cell) })
                }
            }
        }
    }
}

/** One entry of the right-click menu on a habit cell. [current] marks the cell's present state. */
internal class CellMenuItem(
    val glyph: String,
    val label: String,
    val tint: Color,
    val current: Boolean = false,
    val onPick: () -> Unit
)

/**
 * Right-click menu for a cell: a soft, rounded card whose options each carry a round tinted
 * icon, with a pill-shaped highlight on hover and a gentle tint on the current state.
 */
@Composable
internal fun CellContextMenu(items: () -> List<CellMenuItem>, content: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var click by remember { mutableStateOf(Offset.Zero) }
    var height by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    Box(
        modifier = Modifier
            .onSizeChanged { height = it.height }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                            click = event.changes.first().position
                            open = true
                        }
                    }
                }
            }
    ) {
        content()
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            offset = with(density) { DpOffset(click.x.toDp(), (click.y - height).toDp()) },
            shape = RoundedCornerShape(22.dp),
            containerColor = Color.White,
            tonalElevation = 0.dp,
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, Color(0xFFEDEDED))
        ) {
            Column(modifier = Modifier.padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                for (item in items()) {
                    CellMenuRow(item) {
                        open = false
                        item.onPick()
                    }
                }
            }
        }
    }
}

@Composable
private fun CellMenuRow(item: CellMenuItem, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val background by animateColorAsState(
        when {
            hovered -> item.tint.copy(alpha = 0.16f)
            item.current -> item.tint.copy(alpha = 0.08f)
            else -> Color.Transparent
        }
    )
    Row(
        modifier = Modifier
            .width(168.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(background)
            .hoverable(source)
            .clickable(interactionSource = source, indication = null, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier.size(28.dp).clip(CircleShape).background(item.tint.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Text(item.glyph, color = item.tint, fontFamily = FontAwesome, fontSize = 12.sp)
        }
        Text(
            item.label,
            color = Color(0xFF333333),
            fontSize = 14.sp,
            fontWeight = if (item.current) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1
        )
    }
}

@Composable
internal fun CellView(cell: Cell, row: HabitRow, habitColor: Color, onClick: () -> Unit) {
    // Same glyphs, sizes and colours as the phone's checkmark button.
    val color = when (cell.kind) {
        CellKind.YES, CellKind.SKIP, CellKind.VALUE -> habitColor
        CellKind.YES_AUTO -> habitColor.copy(alpha = 0.45f)
        CellKind.NO -> CONTRAST_60
        CellKind.UNKNOWN -> Color(0xFFD8D8D8)
    }
    val glyph = when (cell.kind) {
        CellKind.YES, CellKind.YES_AUTO -> FA_CHECK
        CellKind.NO -> FA_TIMES
        CellKind.SKIP -> FA_FORWARD
        CellKind.UNKNOWN -> FA_QUESTION
        CellKind.VALUE -> null
    }
    Box(
        modifier = Modifier.width(DAY_WIDTH).fillMaxSize().clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (glyph != null) {
            Text(
                glyph,
                color = color,
                fontFamily = FontAwesome,
                fontSize = if (cell.kind == CellKind.UNKNOWN) 12.sp else 14.sp
            )
        } else {
            Text(cell.text, color = color, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
        if (cell.notes.isNotBlank()) {
            // Like the phone, a dot in the corner marks a day that has a note.
            Box(modifier = Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 12.dp).size(7.dp).clip(CircleShape).background(habitColor))
        }
    }
}

private fun dayLabel(date: LocalDate): String {
    val d = toJava(date)
    return "${weekdayNames[d.dayOfWeek.value % 7]} ${d.dayOfMonth}"
}

@Composable
private fun NotesField(value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = onChange, label = { Text("Notes") }, minLines = 2, maxLines = 4)
}

/** The note of one day of a yes/no habit. */
@Composable
internal fun NoteDialog(title: String, date: LocalDate, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var notes by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(dayLabel(date), color = Color.Gray)
                NotesField(notes) { notes = it }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(notes) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * The value and note of one day. [onNote] is called when only the note was edited, so saving a
 * note never rewrites (or invents) the value.
 */
@Composable
internal fun ValueDialog(
    title: String,
    date: LocalDate,
    isTime: Boolean,
    unitLabel: String,
    initial: Double?,
    initialNote: String,
    onDismiss: () -> Unit,
    onNote: (String) -> Unit,
    onSkip: (String) -> Unit,
    onSave: (Double?, String) -> Unit
) {
    if (isTime) {
        TimeDialog(title, date, initial, initialNote, onDismiss, onNote, onSkip, onSave)
        return
    }
    val initialText = remember { initial?.let { AppModel.formatNumber(it) } ?: "" }
    var text by remember { mutableStateOf(initialText) }
    var notes by remember { mutableStateOf(initialNote) }
    val parsed: Double? = text.trim().replace(',', '.').toDoubleOrNull()
    val valid = text.isBlank() || parsed != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(dayLabel(date), color = Color.Gray)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    isError = !valid,
                    label = { Text(unitLabel) }
                )
                NotesField(notes) { notes = it }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = { if (text == initialText) onNote(notes) else onSave(if (text.isBlank()) null else parsed, notes) }
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onSkip(notes) }) { Text("Skip") }
                TextButton(onClick = { onSave(null, notes) }) { Text("Clear") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

/** A clock-face time picker, like the phone's, with a switch to typing the hours and minutes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(
    title: String,
    date: LocalDate,
    initial: Double?,
    initialNote: String,
    onDismiss: () -> Unit,
    onNote: (String) -> Unit,
    onSkip: (String) -> Unit,
    onSave: (Double?, String) -> Unit
) {
    val start = remember { initial?.toInt() ?: java.time.LocalTime.now().let { it.hour * 60 + it.minute } }
    val state = rememberTimePickerState(initialHour = start / 60, initialMinute = start % 60, is24Hour = true)
    var typing by remember { mutableStateOf(false) }
    var notes by remember { mutableStateOf(initialNote) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(dayLabel(date), color = Color.Gray)
                if (typing) TimeInput(state) else TimePicker(state)
                NotesField(notes) { notes = it }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val picked = state.hour * 60 + state.minute
                    if (picked == start && notes != initialNote) onNote(notes) else onSave(picked.toDouble(), notes)
                }
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { typing = !typing }) { Text(if (typing) "Clock" else "Keyboard") }
                TextButton(onClick = { onSkip(notes) }) { Text("Skip") }
                TextButton(onClick = { onSave(null, notes) }) { Text("Clear") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}
