package org.isoron.uhabits.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.isoron.uhabits.core.models.ChainDay

private fun opaque(rgb: Int) = Color(0xFF000000 or rgb.toLong().and(0xFFFFFF))

/**
 * The line of a chain. Closed (only possible for a one-step chain) it stands for the step to do
 * next: today's column and the skip button act on it, and the earlier days show the whole chain.
 */
@Composable
internal fun ChainRowView(
    chain: ChainRow,
    open: Boolean,
    days: Int,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    menuFor: (HabitRow, Cell) -> List<CellMenuItem>,
    onCell: (HabitRow, Cell) -> Unit,
    onDone: (HabitRow, Cell) -> Unit,
    onSkip: (HabitRow, Cell) -> Unit
) {
    val step = if (open) null else chain.current?.let { chain.steps[it].row }
    val color = opaque(step?.color ?: chain.color)
    val readyAt = chain.current?.let { chain.steps[it].readyAt }
    val wait = readyAt?.let { " · ready at ${clock(it)}" }.orEmpty()
    val subtitle = when {
        chain.steps.isEmpty() -> "No habits yet"
        step != null -> "${chain.name} · step ${chain.current!! + 1} of ${chain.steps.size}$wait"
        chain.current == null -> "All steps finished"
        else -> "Next: ${chain.steps[chain.current].row.name}$wait"
    }
    Row(
        modifier = Modifier.fillMaxWidth().background(CARD_BG).height(56.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.width(5.dp).fillMaxSize().background(color))
        Column(
            modifier = Modifier.weight(1f).fillMaxSize()
                .clickable(enabled = chain.oneStep, onClick = onToggle)
                .padding(start = 12.dp, end = 8.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                step?.name ?: chain.name,
                color = color,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(subtitle, color = CONTRAST_60, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val today = step?.cells?.firstOrNull()
        if (step != null && today != null) {
            RowButton(FA_FORWARD, "Skip") { onSkip(step, today) }
        }
        RowButton(FA_PEN, "Edit chain", onEdit)
        for (i in 0 until days) {
            if (i == 0 && step != null && today != null) {
                Box(modifier = Modifier.alpha(if (readyAt != null) 0.35f else 1f)) {
                    CellContextMenu(items = { menuFor(step, today) }) {
                        CellView(today, step, color, onClick = { onDone(step, today) })
                    }
                }
            } else {
                ChainDayView(chain.days.getOrNull(i), opaque(chain.color))
            }
        }
    }
}

@Composable
private fun RowButton(glyph: String, label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(32.dp).clip(CircleShape).clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(glyph, color = CONTRAST_60, fontFamily = FontAwesome, fontSize = 13.sp)
    }
}

/** A day of a whole chain: a check when every step is done, else how many are. */
@Composable
private fun ChainDayView(day: ChainDay?, color: Color) {
    Box(modifier = Modifier.width(DAY_WIDTH).fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
            day == null -> Text(FA_QUESTION, color = Color(0xFFD8D8D8), fontFamily = FontAwesome, fontSize = 12.sp)
            day.total == 0 -> Text(FA_FORWARD, color = color, fontFamily = FontAwesome, fontSize = 14.sp)
            day.done == day.total -> Text(FA_CHECK, color = color, fontFamily = FontAwesome, fontSize = 14.sp)
            else -> Text(
                "${day.done}/${day.total}",
                color = if (day.done > 0) color else CONTRAST_60,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/** Creates a chain (when [uuid] is null) or edits one. Nothing changes until Save. */
@Composable
internal fun ChainDialog(model: AppModel, uuid: String?, onClose: () -> Unit) {
    var data by remember { mutableStateOf(uuid?.let { model.chainFor(it) } ?: ChainData()) }
    val candidates = remember { model.chainCandidates(uuid) }
    val names = remember { candidates.associate { it.id to it.name } }
    var message by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var waitFor by remember { mutableStateOf<Long?>(null) }

    fun move(index: Int, by: Int) {
        val ids = data.stepIds.toMutableList()
        ids.add(index + by, ids.removeAt(index))
        data = data.copy(stepIds = ids)
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (uuid == null) "New chain" else "Edit chain", modifier = Modifier.weight(1f))
                Box {
                    RowButton(FA_MORE, "Chain options") { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        for ((oneStep, label) in listOf(false to "Show all steps", true to "One step at a time")) {
                            DropdownMenuItem(
                                text = { Text(label) },
                                trailingIcon = { Text(if (data.oneStep == oneStep) "✓" else "") },
                                onClick = {
                                    data = data.copy(oneStep = oneStep)
                                    menu = false
                                }
                            )
                        }
                        if (uuid != null) {
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Delete chain…") },
                                onClick = {
                                    menu = false
                                    confirmDelete = true
                                }
                            )
                        }
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.width(420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    data.name,
                    { data = data.copy(name = it) },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    if (data.oneStep) "Shows one step at a time" else "Shows all steps",
                    color = Color.Gray,
                    fontSize = 12.sp
                )
                data.stepIds.forEachIndexed { index, id ->
                    if (index > 0) {
                        val minutes = data.waits[id] ?: 0
                        TextButton(onClick = { waitFor = id }, modifier = Modifier.padding(start = 16.dp).height(32.dp)) {
                            Text(
                                if (minutes == 0) "+ wait" else "wait ${formatWait(minutes)}",
                                color = if (minutes == 0) Color.Gray else Color(0xFF00897B),
                                fontSize = 12.sp
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${index + 1}.  ${names[id].orEmpty()}",
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (index > 0) RowButton(FA_UP, "Move up") { move(index, -1) }
                        if (index < data.stepIds.lastIndex) {
                            RowButton(FA_DOWN, "Move down") { move(index, 1) }
                        } else {
                            Box(Modifier.size(32.dp))
                        }
                        RowButton(FA_TIMES, "Remove from chain") { data = data.copy(stepIds = data.stepIds - id) }
                    }
                }
                val free = candidates.filter { it.id !in data.stepIds }
                Box {
                    OutlinedButton(onClick = { adding = true }, enabled = free.isNotEmpty()) { Text("Add habit") }
                    DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
                        for (candidate in free) {
                            DropdownMenuItem(
                                text = { Text(candidate.name) },
                                onClick = {
                                    data = data.copy(stepIds = data.stepIds + candidate.id)
                                    adding = false
                                }
                            )
                        }
                    }
                }
                message?.let { Text(it, color = Color(0xFFD32F2F), fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val error = model.saveChain(uuid, data)
                if (error != null) message = error else onClose()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
    waitFor?.let { id ->
        WaitDialog(
            data.waits[id] ?: 0,
            onDismiss = { waitFor = null },
            onSave = {
                data = data.copy(waits = data.waits + (id to it))
                waitFor = null
            }
        )
    }
    if (confirmDelete && uuid != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this chain?") },
            text = { Text("Its habits and their history are kept.") },
            confirmButton = {
                TextButton(onClick = {
                    model.deleteChain(uuid)
                    onClose()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
        )
    }
}

/** A time of day in minutes since midnight; times past midnight wrap around. */
internal fun clock(minutes: Int): String = AppModel.formatTime(minutes % (24 * 60))

internal fun formatWait(minutes: Int): String = listOfNotNull(
    (minutes / 60).takeIf { it > 0 }?.let { "$it h" },
    (minutes % 60).takeIf { it > 0 }?.let { "$it min" }
).joinToString(" ")

/** How long to wait before a step. Empty or zero means no wait. */
@Composable
private fun WaitDialog(initial: Int, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    var hours by remember { mutableStateOf(if (initial >= 60) "${initial / 60}" else "") }
    var minutes by remember { mutableStateOf(if (initial % 60 > 0) "${initial % 60}" else "") }
    val h = if (hours.isBlank()) 0 else hours.trim().toIntOrNull()
    val m = if (minutes.isBlank()) 0 else minutes.trim().toIntOrNull()
    val valid = h != null && m != null && h in 0..23 && m in 0..59
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Wait after the step before") },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(hours, { hours = it }, label = { Text("Hours") }, singleLine = true, modifier = Modifier.width(110.dp))
                OutlinedTextField(minutes, { minutes = it }, label = { Text("Minutes") }, singleLine = true, modifier = Modifier.width(110.dp))
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onSave(h!! * 60 + m!!) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** Corrects when a chain step was done. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DoneTimeDialog(title: String, initial: Int?, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    val start = remember { initial ?: java.time.LocalTime.now().let { it.hour * 60 + it.minute } }
    val state = rememberTimePickerState(initialHour = start / 60, initialMinute = start % 60, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$title: done at") },
        text = { TimeInput(state) },
        confirmButton = { TextButton(onClick = { onSave(state.hour * 60 + state.minute) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
