package app.plantcare.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Spa
import androidx.compose.material.icons.outlined.WaterDrop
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
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
fun PlantListScreen(viewModel: PlantViewModel, onAdd: () -> Unit, onSettings: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val message by viewModel.messages.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val today = LocalDate.now()

    LaunchedEffect(message) {
        val m = message ?: return@LaunchedEffect
        viewModel.messageShown()
        val result = snackbar.showSnackbar(
            message = m.text,
            actionLabel = if (m.undo != null) "Undo" else null,
            duration = SnackbarDuration.Short,
        )
        if (result == SnackbarResult.ActionPerformed) m.undo?.invoke()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Plants")
                        val due = state.plants.count { (it.waterOverdueDays(today) ?: -1) >= 0 }
                        if (state.plants.isNotEmpty()) {
                            Text(
                                "${state.plants.size} plants · $due need water",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refresh() }) { Icon(Icons.Filled.Refresh, "Refresh from sheet") }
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

            state.error?.let { err ->
                Text(
                    err,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(8.dp))
                        .padding(12.dp),
                )
            }

            PullToRefreshBox(
                isRefreshing = state.loading,
                onRefresh = { viewModel.refresh() },
                modifier = Modifier.fillMaxSize(),
            ) {
                val contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 96.dp)
                if (state.sort == SortMode.ROOM) {
                    val groups = state.plants
                        .groupBy { it.room.trim().lowercase() }
                        .toSortedMap()
                        .values
                        .map { list -> list.first().room.trim().ifEmpty { "No room" } to list.sortedWith(waterComparator(today)) }
                    LazyColumn(contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                            items(plants, key = { "${it.row}:${it.name}" }) { plant ->
                                PlantCard(plant, today, showRoom = false, viewModel)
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
                    LazyColumn(contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(sorted, key = { "${it.row}:${it.name}" }) { plant ->
                            PlantCard(plant, today, showRoom = true, viewModel)
                        }
                    }
                }
            }
        }
    }
}

/** Most overdue first; plants with no schedule go last. */
private fun waterComparator(today: LocalDate) =
    compareByDescending<Plant> { it.waterOverdueDays(today) ?: Long.MIN_VALUE }.thenBy { it.name.lowercase() }

private val DATE_FMT = DateTimeFormatter.ofPattern("MMM d, yyyy")

@Composable
private fun PlantCard(plant: Plant, today: LocalDate, showRoom: Boolean, viewModel: PlantViewModel) {
    var expanded by rememberSaveable(plant.row, plant.name) { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth().animateContentSize().clickable { expanded = !expanded },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                plant.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = if (expanded) 4 else 2,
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

            if (expanded) {
                Spacer(Modifier.height(8.dp))
                Detail("Last watered", plant.lastWatered?.format(DATE_FMT) ?: "—")
                Detail("Water every", plant.waterIntervalDays?.let { "$it days" } ?: "—")
                if (plant.waterInstructions.isNotBlank()) Detail("Watering", plant.waterInstructions)
                Detail("Last fertilized", plant.lastFertilized?.format(DATE_FMT) ?: "—")
                plant.fertilizerSchedule.intervalDays?.let {
                    Detail("Fertilize every", "$it days" + if (plant.fertilizerSchedule.intervalGuessed) " (estimated from instructions)" else "")
                }
                if (plant.fertilizerInstructions.isNotBlank()) Detail("Fertilizing", plant.fertilizerInstructions)
                Detail("Sheet row", plant.row.toString())
            }

            Spacer(Modifier.height(10.dp))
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
    }
}

@Composable
private fun StatusLine(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        Icon(icon, null, tint = color, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, color = color, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Detail(label: String, value: String) {
    Row(Modifier.padding(vertical = 2.dp)) {
        Text("$label: ", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

private val Overdue = Color(0xFFC62828)
private val DueSoon = Color(0xFFEF6C00)
private val Fine = Color(0xFF2E7D32)

@Composable
private fun waterStatus(plant: Plant, today: LocalDate): Pair<String, Color> {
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
private fun fertilizerStatus(plant: Plant, today: LocalDate): Pair<String, Color> {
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
