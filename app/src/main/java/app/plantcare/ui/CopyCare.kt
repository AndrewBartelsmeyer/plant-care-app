package app.plantcare.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.plantcare.Plant
import app.plantcare.PlantViewModel

/** Copies a plant's care (instructions and intervals, never names, dates or photos) into the form. */
fun PlantFormState.applyCare(p: Plant, water: Boolean, fert: Boolean) {
    if (water) {
        waterInstructions = p.waterInstructions
        waterInterval = p.waterIntervalDays?.toString() ?: ""
        touched += setOf("water", "waterInterval")
    }
    if (fert) {
        fertInstructions = p.fertilizerInstructions
        fertInterval = p.fertilizerIntervalDays?.toString() ?: ""
        touched += setOf("fert", "fertInterval")
    }
}

private fun PlantFormState.careDiffers(p: Plant, water: Boolean, fert: Boolean): Boolean {
    fun differs(cur: String, new: String) = cur.isNotBlank() && cur.trim() != new.trim()
    return (water && (differs(waterInstructions, p.waterInstructions) ||
        differs(waterInterval, p.waterIntervalDays?.toString() ?: ""))) ||
        (fert && (differs(fertInstructions, p.fertilizerInstructions) ||
            differs(fertInterval, p.fertilizerIntervalDays?.toString() ?: "")))
}

private fun PlantFormState.hasSameCare(p: Plant) = !careDiffers(p, true, true) &&
    waterInstructions.isNotBlank() && waterInstructions.trim() == p.waterInstructions.trim()

private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

/** Too common to say two plants are alike ("Snake plant", "Corn plant"). */
private val NAME_STOP = setOf("plant", "plants")
private fun nameWords(s: String) = words(s).filterNot { it in NAME_STOP }

/**
 * An existing plant whose name contains every word typed so far, or whose common name is
 * all in what was typed ("pothos" matches "Golden Pothos (Epipremnum aureum)"; "golden pothos" matches "Pothos"). Prefers the closest match.
 */
fun findSimilarPlant(name: String, plants: List<Plant>): Plant? {
    val typed = nameWords(name)
    if (typed.joinToString("").length < 3) return null
    return plants
        .filter { p ->
            if (!p.hasCare) return@filter false
            val w = nameWords(p.name)
            val base = nameWords(p.name.substringBefore("("))
            // "pothos" matches "Pothos (Epipremnum aureum)", and "golden pothos" matches "Pothos".
            val typedInName = typed.all { t -> w.any { it == t || (t.length >= 4 && it.startsWith(t)) } }
            val nameInTyped = base.isNotEmpty() && base.joinToString("").length >= 3 && base.all { it in typed }
            typedInName || nameInTyped
        }
        // Closest first: the fewest words that differ between what was typed and the plant's common name.
        .minByOrNull { p -> nameWords(p.name.substringBefore("(")).toSet().let { b -> (typed.toSet() - b).size + (b - typed.toSet()).size } }
}

private val Plant.hasCare get() = waterInstructions.isNotBlank() || waterIntervalDays != null ||
    fertilizerInstructions.isNotBlank() || fertilizerIntervalDays != null

/** "Same as your Pothos in Kitchen? Copy its care" chip, shown on the Add screen. */
@Composable
fun SimilarPlantHint(form: PlantFormState, plants: List<Plant>) {
    var dismissed by rememberSaveable { mutableStateOf(setOf<String>()) }
    val match = findSimilarPlant(form.name, plants) ?: return
    if (match.id in dismissed || form.hasSameCare(match)) return
    var confirm by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        AssistChip(
            onClick = { if (form.careDiffers(match, true, true)) confirm = true else form.applyCare(match, true, true) },
            label = {
                val where = match.room.ifBlank { null }?.let { " in $it" } ?: ""
                Text("Same as your ${match.name.substringBefore("(").trim()}$where? Copy its care", maxLines = 2)
            },
            leadingIcon = { Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)) },
            modifier = Modifier.weight(1f, fill = false),
        )
        IconButton(onClick = { dismissed += match.id }) { Icon(Icons.Filled.Close, "Dismiss suggestion") }
    }
    if (confirm) ReplaceDialog(match, onDismiss = { confirm = false }) { confirm = false; form.applyCare(match, true, true) }
}

/** "Copy care from…" button and its plant picker, for the Add and Edit forms. */
@Composable
fun CopyCareButton(form: PlantFormState, plants: List<Plant>, viewModel: PlantViewModel, excludeId: String? = null) {
    var open by remember { mutableStateOf(false) }
    val candidates = plants.filter { it.id != excludeId && it.hasCare }
    OutlinedButton(onClick = { open = true }, enabled = candidates.isNotEmpty()) {
        Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Copy care from…")
    }
    if (open) CopyCareDialog(form, candidates, viewModel) { open = false }
}

@Composable
private fun CopyCareDialog(form: PlantFormState, plants: List<Plant>, viewModel: PlantViewModel, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var water by remember { mutableStateOf(true) }
    var fert by remember { mutableStateOf(true) }
    var pending by remember { mutableStateOf<Plant?>(null) }
    val shown = plants
        .filter { p -> words(query).all { t -> words(p.name + " " + p.room).any { it.startsWith(t) } } }
        .sortedWith(compareBy({ it.room.lowercase() }, { it.name.lowercase() }))

    fun pick(p: Plant) {
        if (form.careDiffers(p, water, fert)) pending = p
        else { form.applyCare(p, water, fert); onDismiss() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Copy care from") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search plants or rooms") },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = water, onCheckedChange = { if (it || fert) water = it })
                    Text("Watering")
                    Spacer(Modifier.width(12.dp))
                    Checkbox(checked = fert, onCheckedChange = { if (it || water) fert = it })
                    Text("Fertilizing")
                }
                HorizontalDivider()
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    var lastRoom: String? = null
                    shown.forEach { p ->
                        if (p.room != lastRoom) {
                            lastRoom = p.room
                            item(key = "room:${p.room}") {
                                Text(
                                    p.room.ifBlank { "No room" },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                                )
                            }
                        }
                        item(key = p.id) { PickerRow(p, viewModel) { pick(p) } }
                    }
                    if (shown.isEmpty()) item { Text("No plants match.", Modifier.padding(vertical = 12.dp)) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )

    pending?.let { p ->
        ReplaceDialog(p, onDismiss = { pending = null }) {
            form.applyCare(p, water, fert); pending = null; onDismiss()
        }
    }
}

@Composable
private fun PickerRow(p: Plant, viewModel: PlantViewModel, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val id = p.photoFileId
        if (id != null) Thumbnail(id, viewModel, size = 40.dp)
        else Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val parts = listOfNotNull(
                p.waterIntervalDays?.let { "water every $it d" },
                p.fertilizerSchedule.intervalDays?.let { "fertilize every $it d" },
            )
            if (parts.isNotEmpty()) {
                Text(
                    parts.joinToString(" · ").replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ReplaceDialog(p: Plant, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Replace care?") },
        text = { Text("This replaces the care you've already entered with ${p.name.substringBefore("(").trim()}'s.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Replace") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
