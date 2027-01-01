package org.isoron.uhabits.desktop

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.isoron.uhabits.core.models.HabitList.Order
import java.nio.file.Paths

private val BAR = Color(0xFF333333)

private fun chooseSyncFolder(model: AppModel) {
    val path = pickFolder() ?: return
    try {
        model.chooseFolder(Paths.get(path))
    } catch (e: Exception) {
        model.error = "Cannot use that folder: ${e.message}"
    }
}

/** The phone's toolbar: the title, then search, sync, add, filter and the overflow menu. */
@Composable
internal fun TopBar(model: AppModel, onNew: () -> Unit, onNewChain: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().background(BAR).height(56.dp).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (model.searching) {
            SearchField(
                model.searchQuery,
                focusRequests = model.searchFocusRequests,
                onChange = { model.searchQuery = it },
                onClose = model::closeSearch,
                modifier = Modifier.weight(1f)
            )
        } else {
            Text("Habits", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            BarButton(FA_SEARCH, "Search (Ctrl+F)") { model.openSearch() }
        }
        SyncButton(model)
        BarButton(FA_PLUS, "Add habit", onClick = onNew)
        FilterButton(model)
        OverflowButton(model, onNewChain)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BarButton(glyph: String, label: String, busy: Boolean = false, alert: Boolean = false, onClick: () -> Unit) {
    TooltipArea(
        tooltip = {
            Text(
                label,
                color = Color.White,
                fontSize = 12.sp,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xFF616161)).padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    ) {
        Box(modifier = Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            if (busy) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            } else {
                Text(glyph, color = Color.White, fontFamily = FontAwesome, fontSize = 17.sp)
            }
            if (alert) {
                Box(modifier = Modifier.align(Alignment.TopEnd).padding(7.dp).size(8.dp).clip(CircleShape).background(Color(0xFFEF5350)))
            }
        }
    }
}

/** One line of a toolbar menu. [checked] draws a check box on the right, like the phone. */
@Composable
private fun MenuLine(text: String, checked: Boolean? = null, trailing: String = "", enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text) },
        enabled = enabled,
        onClick = onClick,
        trailingIcon = when {
            checked != null -> {
                { Text(if (checked) "☑" else "☐", fontSize = 18.sp) }
            }
            trailing.isNotEmpty() -> {
                { Text(trailing) }
            }
            else -> null
        },
        modifier = Modifier.widthIn(min = 220.dp)
    )
}

/** Small grey text in a toolbar menu. */
@Composable
private fun MenuNote(text: String) {
    Text(text, color = Color.Gray, fontSize = 11.sp, modifier = Modifier.width(260.dp).padding(horizontal = 12.dp, vertical = 4.dp))
}

@Composable
private fun SyncButton(model: AppModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        BarButton(FA_SYNC, "Sync", busy = model.syncing, alert = model.syncFailed) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            fun pick(action: () -> Unit) {
                open = false
                action()
            }
            if (!model.syncConfigured) {
                MenuLine("Set up sync…") { pick { chooseSyncFolder(model) } }
            } else {
                MenuNote("Using ${model.server?.let { "my server: $it" } ?: "your Habits folder: ${model.folder}"}")
                HorizontalDivider()
                MenuLine("Upload", enabled = !model.syncing) { pick { model.uploadNow() } }
                MenuLine("Download", enabled = !model.syncing) { pick { model.downloadNow() } }
                MenuLine("Upload and download", enabled = !model.syncing) { pick { model.syncBothNow() } }
                val status = listOfNotNull(
                    model.syncStatus.takeIf { it.isNotEmpty() },
                    model.uploadStatus.takeIf { it.isNotEmpty() }?.let { "↑ $it" },
                    model.downloadStatus.takeIf { it.isNotEmpty() }?.let { "↓ $it" }
                )
                if (status.isNotEmpty()) {
                    HorizontalDivider()
                    for (line in status) MenuNote(line)
                }
            }
        }
    }
}

@Composable
private fun FilterButton(model: AppModel) {
    var open by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    Box {
        BarButton(FA_FILTER, "Filter") {
            sorting = false
            open = true
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (!sorting) {
                MenuLine("Hide archived", checked = !model.showArchived) { model.showArchived = !model.showArchived }
                MenuLine("Hide entered", checked = !model.showEntered) { model.showEntered = !model.showEntered }
                MenuLine("Sort", trailing = "▸") { sorting = true }
            } else {
                val current = model.primaryOrder
                fun arrow(first: Order, reversed: Order) = when (current) {
                    first -> "↓"
                    reversed -> "↑"
                    else -> ""
                }
                fun line(text: String, first: Order, reversed: Order): Pair<String, () -> Unit> =
                    text to { model.sortBy(first, reversed) }
                MenuLine("Manually", trailing = if (current == Order.BY_POSITION) "✓" else "") {
                    model.sortManually()
                    open = false
                }
                val orders = listOf(
                    line("By name", Order.BY_NAME_ASC, Order.BY_NAME_DESC) to arrow(Order.BY_NAME_ASC, Order.BY_NAME_DESC),
                    line("By color", Order.BY_COLOR_ASC, Order.BY_COLOR_DESC) to arrow(Order.BY_COLOR_ASC, Order.BY_COLOR_DESC),
                    line("By score", Order.BY_SCORE_DESC, Order.BY_SCORE_ASC) to arrow(Order.BY_SCORE_DESC, Order.BY_SCORE_ASC),
                    line("By status", Order.BY_STATUS_ASC, Order.BY_STATUS_DESC) to arrow(Order.BY_STATUS_ASC, Order.BY_STATUS_DESC)
                )
                for ((item, mark) in orders) {
                    MenuLine(item.first, trailing = mark) {
                        item.second()
                        open = false
                    }
                }
            }
        }
    }
}

@Composable
private fun OverflowButton(model: AppModel, onNewChain: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    var serverForm by remember { mutableStateOf(false) }
    Box {
        BarButton(FA_MORE, "More") { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            fun pick(action: () -> Unit) {
                open = false
                action()
            }
            MenuLine("New chain…") { pick(onNewChain) }
            HorizontalDivider()
            MenuNote("Sync method (choose one)")
            MenuLine("Habits folder…", trailing = if (model.folder != null) "✓" else "") { pick { chooseSyncFolder(model) } }
            MenuLine("My server…", trailing = if (model.server != null) "✓" else "") { pick { serverForm = true } }
            HorizontalDivider()
            MenuLine("Check for updates") { pick { model.checkForUpdateNow() } }
            MenuLine("About") { pick { about = true } }
        }
    }
    if (serverForm) ServerDialog(model) { serverForm = false }
    if (about) {
        AlertDialog(
            onDismissRequest = { about = false },
            title = { Text("My Habits") },
            text = {
                Text(
                    "Version: ${System.getProperty("jpackage.app-version") ?: "running from source"}\n" +
                        "Database: ${model.dbPath}\n" +
                        "Syncing with: ${model.server ?: model.folder ?: "nothing"}"
                )
            },
            confirmButton = { TextButton(onClick = { about = false }) { Text("OK") } }
        )
    }
}

@Composable
private fun ServerDialog(model: AppModel, onClose: () -> Unit) {
    var address by remember { mutableStateOf(model.server.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Sync with my server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(address, { address = it }, label = { Text("Server address") }, singleLine = true)
                OutlinedTextField(
                    password,
                    { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation()
                )
                problem?.let { Text(it, color = Color(0xFFD32F2F), fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = address.isNotBlank() && password.isNotEmpty(),
                onClick = {
                    try {
                        model.chooseServer(address, password)
                        onClose()
                    } catch (e: IllegalArgumentException) {
                        problem = e.message
                    }
                }
            ) { Text("Use this server") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}

/** The answer to "Check for updates", shown under the toolbar for a few seconds. */
@Composable
internal fun UpdateNote(model: AppModel) {
    val note = model.updateNote ?: return
    Text(note, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().background(Color(0xFFB2DFDB)).padding(horizontal = 16.dp, vertical = 6.dp))
}

@Composable
internal fun SyncResultDialog(model: AppModel) {
    val result = model.syncResult ?: return
    AlertDialog(
        onDismissRequest = { model.syncResult = null },
        title = { Text(result.title) },
        text = { Text(result.text, modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = { model.syncResult = null }) { Text("OK") } }
    )
}

/** Search box that replaces the title. Matches what the phone matches, see HabitMatcher. */
@Composable
private fun SearchField(value: String, focusRequests: Int, onChange: (String) -> Unit, onClose: () -> Unit, modifier: Modifier) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(focusRequests) { focus.requestFocus() }
    Row(
        modifier = modifier.padding(end = 8.dp).height(36.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xFF4A4A4A))
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text("Search", color = CONTRAST_60, fontSize = 14.sp)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 14.sp, fontFamily = AppFont),
                cursorBrush = SolidColor(Color.White),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent {
                    if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) {
                        onClose()
                        true
                    } else {
                        false
                    }
                }
            )
        }
        Spacer(Modifier.width(4.dp))
        Text(
            FA_TIMES,
            color = CONTRAST_60,
            fontFamily = FontAwesome,
            fontSize = 14.sp,
            modifier = Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClose).padding(horizontal = 9.dp, vertical = 6.dp)
        )
    }
}
