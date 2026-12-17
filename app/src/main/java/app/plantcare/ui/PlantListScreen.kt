package app.plantcare.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.outlined.Spa
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.plantcare.FertilizerStatus
import app.plantcare.Plant
import app.plantcare.PlantViewModel
import app.plantcare.SortMode
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PlantListScreen(
    viewModel: PlantViewModel,
    onAdd: () -> Unit,
    onSettings: () -> Unit,
    onOpen: (Plant) -> Unit,
    roomListState: LazyListState,
    flatListState: LazyListState,
    /** False while a pop-up covers the list; the pop-up shows messages then. */
    active: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val message by viewModel.messages.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val today = LocalDate.now()

    var reorderingRooms by remember { mutableStateOf(false) }

    LaunchedEffect(message, active) {
        if (!active) return@LaunchedEffect
        val m = message ?: return@LaunchedEffect
        val result = snackbar.showSnackbar(
            message = m.text,
            actionLabel = if (m.undo != null) "Undo" else null,
            duration = if (m.undo != null) SnackbarDuration.Long else SnackbarDuration.Short,
        )
        viewModel.messageShown(m)
        if (result == SnackbarResult.ActionPerformed) m.undo?.invoke()
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Plants")
                        val due = state.plants.count { (it.waterOverdueDays(today) ?: -1) >= 0 }
                        if (state.plants.isNotEmpty()) {
                            Text(
                                "${state.plants.size} ${if (state.plants.size == 1) "plant" else "plants"} · $due need water",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (state.sort == SortMode.ROOM) {
                        IconButton(onClick = { reorderingRooms = true }) { Icon(Icons.Filled.SwapVert, "Reorder rooms") }
                    }
                    IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, "Settings") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onAdd,
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text("Add plant") },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            SingleChoiceSegmentedButtonRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                SortMode.entries.forEachIndexed { i, mode ->
                    SegmentedButton(
                        selected = state.sort == mode,
                        onClick = { viewModel.setSort(mode) },
                        shape = SegmentedButtonDefaults.itemShape(i, SortMode.entries.size),
                    ) { Text(mode.label) }
                }
            }

            val problem = state.backupProblem
            if (problem != null) BackupCard(problem, "Open Settings", onSettings)
            else if (state.remindToBackUp) {
                BackupCard("Your plants have no recent backup. If you lose this phone, you could lose them.", "Back up", onSettings, viewModel::snoozeReminder)
            }

            Box(Modifier.fillMaxSize()) {
                val contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 96.dp)
                if (state.loaded && state.plants.isEmpty()) {
                    EmptyList(onAdd, onSettings)
                } else if (state.sort == SortMode.ROOM) {
                    val groups = viewModel.roomGroups(state)
                        .map { (room, list) -> room to list.sortedWith(waterComparator(today)) }
                    LazyColumn(state = roomListState, contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        groups.forEach { (room, plants) ->
                            stickyHeader(key = "room:$room") {
                                Text(
                                    room,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surface)
                                        .padding(horizontal = 4.dp, vertical = 6.dp),
                                )
                            }
                            items(plants, key = { it.id }) { plant ->
                                PlantCard(plant, today, showRoom = false, viewModel, onOpen)
                            }
                        }
                    }
                } else {
                    val sorted = when (state.sort) {
                        SortMode.FERTILIZER -> state.plants.sortedWith(
                            compareByDescending<Plant> { it.fertilizerStatus(today).needScore }.thenBy { it.name.lowercase() }
                        )
                        else -> state.plants.sortedWith(waterComparator(today))
                    }
                    LazyColumn(state = flatListState, contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(sorted, key = { it.id }) { plant ->
                            PlantCard(plant, today, showRoom = true, viewModel, onOpen)
                        }
                    }
                }
            }
        }
    }

    if (reorderingRooms) {
        RoomOrderDialog(
            rooms = viewModel.rooms,
            onSave = { viewModel.setRoomOrder(it); reorderingRooms = false },
            onDismiss = { reorderingRooms = false },
        )
    }
}

/** Shown before the first plant is added. */
@Composable
private fun EmptyList(onAdd: () -> Unit, onSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.Spa, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Text("No plants yet", style = MaterialTheme.typography.titleLarge)
        Text(
            "Your plants are stored on this phone. No account needed.",
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FilledTonalButton(onClick = onAdd) { Text("Add your first plant") }
        TextButton(onClick = onSettings) { Text("Restore a backup or import a list") }
    }
}

@Composable
private fun BackupCard(text: String, action: String, onAction: () -> Unit, onLater: (() -> Unit)? = null) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 4.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.align(Alignment.End)) {
                if (onLater != null) TextButton(onClick = onLater) { Text("Later") }
                TextButton(onClick = onAction) { Text(action) }
            }
        }
    }
}

/** Lets the user move rooms up and down; the order is saved on this phone. */
@Composable
private fun RoomOrderDialog(rooms: List<String>, onSave: (List<String>) -> Unit, onDismiss: () -> Unit) {
    val order = remember { mutableStateListOf(*rooms.toTypedArray()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reorder rooms") },
        text = {
            if (order.isEmpty()) {
                Text("No rooms yet. Add a room to a plant first.")
            } else {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    itemsIndexed(order, key = { _, room -> room }) { i, room ->
                        Row(
                            Modifier.fillMaxWidth().animateItem(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(room, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            IconButton(
                                onClick = { order.add(i - 1, order.removeAt(i)) },
                                enabled = i > 0,
                            ) { Icon(Icons.Filled.KeyboardArrowUp, "Move $room up") }
                            IconButton(
                                onClick = { order.add(i + 1, order.removeAt(i)) },
                                enabled = i < order.lastIndex,
                            ) { Icon(Icons.Filled.KeyboardArrowDown, "Move $room down") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(order.toList()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Most overdue first; plants with no schedule go last. */
private fun waterComparator(today: LocalDate) =
    compareByDescending<Plant> { it.waterOverdueDays(today) ?: Long.MIN_VALUE }.thenBy { it.name.lowercase() }

internal val DATE_FMT = DateTimeFormatter.ofPattern("MMM d, yyyy")

@Composable
private fun PlantCard(plant: Plant, today: LocalDate, showRoom: Boolean, viewModel: PlantViewModel, onOpen: (Plant) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable { onOpen(plant) },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row {
                plant.photoFileId?.let { fileId ->
                    Thumbnail(fileId, viewModel)
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        plant.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (showRoom && plant.room.isNotBlank()) {
                        Text(plant.room, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(8.dp))
                    val (waterText, waterColor) = waterStatus(plant, today)
                    StatusLine(Icons.Outlined.WaterDrop, waterText, waterColor)
                    val (fertText, fertColor) = fertilizerStatus(plant, today)
                    StatusLine(Icons.Outlined.Spa, fertText, fertColor)
                }
            }

            Spacer(Modifier.height(10.dp))
            CareButtons(plant, today, viewModel)
        }
    }
}

/** The one-tap Watered / Fertilized buttons. */
@Composable
internal fun CareButtons(plant: Plant, today: LocalDate, viewModel: PlantViewModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        val wateredToday = plant.lastWatered == today
        FilledTonalButton(onClick = { viewModel.markWatered(plant) }, modifier = Modifier.weight(1f)) {
            Icon(Icons.Outlined.WaterDrop, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (wateredToday) "Watered ✓" else "Watered")
        }
        val fertilizedToday = plant.lastFertilized == today
        OutlinedButton(onClick = { viewModel.markFertilized(plant) }, modifier = Modifier.weight(1f)) {
            Icon(Icons.Outlined.Spa, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (fertilizedToday) "Fertilized ✓" else "Fertilized")
        }
    }
}

@Composable
internal fun StatusLine(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        Icon(icon, null, tint = color, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, color = color, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun Detail(label: String, value: String) {
    Row(Modifier.padding(vertical = 2.dp)) {
        Text("$label: ", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

private val Overdue = Color(0xFFC62828)
private val DueSoon = Color(0xFFEF6C00)
private val Fine = Color(0xFF2E7D32)

@Composable
internal fun waterStatus(plant: Plant, today: LocalDate): Pair<String, Color> {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val overdue = plant.waterOverdueDays(today)
    return when {
        plant.lastWatered == null -> "Never watered" to Overdue
        overdue == null -> "Watered ${plant.daysSinceWatered(today)} days ago (no interval set)" to muted
        overdue > 0 -> "Water: ${days(overdue)} overdue" to Overdue
        overdue == 0L -> "Water due today" to DueSoon
        overdue == -1L -> "Water due tomorrow" to DueSoon
        else -> "Water in ${days(-overdue)}" to Fine
    }
}

@Composable
internal fun fertilizerStatus(plant: Plant, today: LocalDate): Pair<String, Color> {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    return when (val s = plant.fertilizerStatus(today)) {
        FertilizerStatus.NotTracked -> "No fertilizer schedule" to muted
        FertilizerStatus.OffSeason -> "Fertilizer: off-season" to muted
        FertilizerStatus.NeverFertilized -> "Never fertilized" to DueSoon
        is FertilizerStatus.NoInterval -> "Fertilized ${days(s.daysSince)} ago" to muted
        is FertilizerStatus.Scheduled -> {
            val est = if (s.intervalGuessed) " (est.)" else ""
            when {
                s.overdueDays > 0 -> "Fertilize: ${days(s.overdueDays)} overdue$est" to Overdue
                s.overdueDays == 0L -> "Fertilize today$est" to DueSoon
                else -> "Fertilize in ${days(-s.overdueDays)}$est" to Fine
            }
        }
    }
}

private fun days(n: Long) = if (n == 1L) "1 day" else "$n days"

private val THUMB_SIZE = 64.dp

/** A small rounded photo; shows a plain tile while it loads or if it can't be loaded. */
@Composable
internal fun Thumbnail(fileId: String, viewModel: PlantViewModel, size: Dp = THUMB_SIZE) {
    val px = with(LocalDensity.current) { THUMB_SIZE.roundToPx() }
    var bitmap by remember(fileId) { mutableStateOf(viewModel.cachedThumbnail(fileId)) }
    LaunchedEffect(fileId) {
        if (bitmap == null) bitmap = viewModel.thumbnail(fileId, px)
    }
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        bitmap?.let {
            Image(
                it.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
