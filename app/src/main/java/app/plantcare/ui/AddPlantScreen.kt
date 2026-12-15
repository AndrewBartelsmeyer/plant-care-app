package app.plantcare.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.plantcare.NewPlant
import app.plantcare.PlantViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPlantScreen(viewModel: PlantViewModel, onDone: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var name by rememberSaveable { mutableStateOf("") }
    var room by rememberSaveable { mutableStateOf("") }
    var waterInstructions by rememberSaveable { mutableStateOf("") }
    var waterInterval by rememberSaveable { mutableStateOf("") }
    var fertInstructions by rememberSaveable { mutableStateOf("") }
    var fertInterval by rememberSaveable { mutableStateOf("") }
    var wateredToday by rememberSaveable { mutableStateOf(true) }
    var fertilizedToday by rememberSaveable { mutableStateOf(false) }

    // Fields the user typed into themselves; Claude's suggestions never overwrite these.
    var touched by rememberSaveable { mutableStateOf(setOf<String>()) }
    var suggestedFor by rememberSaveable { mutableStateOf("") }
    var suggesting by remember { mutableStateOf(false) }
    var suggestError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }

    val hasFertIntervalColumn = state.columns?.fertilizerInterval != null

    fun requestSuggestions() {
        val n = name.trim()
        if (n.isEmpty() || suggesting) return
        suggesting = true
        suggestError = null
        scope.launch {
            try {
                val s = viewModel.suggest(n, room)
                // Tidy the name (adds the botanical name) unless the user edited it meanwhile.
                if (name.trim() == n) s.name?.let { name = it }
                if ("water" !in touched) s.waterInstructions?.let { waterInstructions = it }
                if ("waterInterval" !in touched) s.waterIntervalDays?.let { waterInterval = it.toString() }
                if ("fert" !in touched) s.fertilizerInstructions?.let { fertInstructions = it }
                if ("fertInterval" !in touched) s.fertilizerIntervalDays?.let { fertInterval = it.toString() }
                suggestedFor = name.trim()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                suggestError = e.message ?: e.toString()
            } finally {
                suggesting = false
            }
        }
    }

    fun save() {
        if (name.isBlank() || saving) return
        saving = true
        saveError = null
        scope.launch {
            val today = LocalDate.now()
            val err = viewModel.addPlant(
                NewPlant(
                    name = name.trim(),
                    room = room.trim(),
                    lastWatered = if (wateredToday) today else null,
                    waterInstructions = waterInstructions.trim(),
                    waterIntervalDays = waterInterval.trim().toIntOrNull(),
                    fertilizerInstructions = fertInstructions.trim(),
                    lastFertilized = if (fertilizedToday) today else null,
                    fertilizerIntervalDays = fertInterval.trim().toIntOrNull(),
                )
            )
            saving = false
            if (err == null) onDone() else saveError = err
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Add plant") },
                navigationIcon = {
                    IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    TextButton(onClick = { save() }, enabled = name.isNotBlank() && !saving) {
                        Text(if (saving) "Saving…" else "Save")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it; touched = touched + "name" },
                label = { Text("Plant name or type") },
                placeholder = { Text("e.g. Pothos, Monstera deliciosa") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = {
                    // Auto-suggest once the name is entered.
                    if (viewModel.hasClaudeKey && name.trim() != suggestedFor) requestSuggestions()
                }),
                modifier = Modifier.fillMaxWidth(),
            )

            RoomField(room, viewModel.rooms) { room = it }

            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(
                    onClick = { requestSuggestions() },
                    enabled = name.isNotBlank() && !suggesting && viewModel.hasClaudeKey,
                ) {
                    if (suggesting) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.AutoAwesome, null, Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(if (suggesting) "Asking Claude…" else "Suggest care with Claude")
                }
            }
            if (!viewModel.hasClaudeKey) {
                Hint("Add an Anthropic API key in Settings to get suggested care values.")
            }
            suggestError?.let { Hint(it, error = true) }

            OutlinedTextField(
                value = waterInstructions,
                onValueChange = { waterInstructions = it; touched = touched + "water" },
                label = { Text("Water instructions") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = waterInterval,
                onValueChange = { v -> waterInterval = v.filter(Char::isDigit); touched = touched + "waterInterval" },
                label = { Text("Water interval (days)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = fertInstructions,
                onValueChange = { fertInstructions = it; touched = touched + "fert" },
                label = { Text("Fertilizer instructions") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            if (hasFertIntervalColumn) {
                OutlinedTextField(
                    value = fertInterval,
                    onValueChange = { v -> fertInterval = v.filter(Char::isDigit); touched = touched + "fertInterval" },
                    label = { Text("Fertilizer interval (days)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            CheckRow("Watered today", wateredToday) { wateredToday = it }
            CheckRow("Fertilized today", fertilizedToday) { fertilizedToday = it }

            saveError?.let { Hint(it, error = true) }

            Button(
                onClick = { save() },
                enabled = name.isNotBlank() && !saving,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (saving) "Saving…" else "Add to sheet") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoomField(value: String, rooms: List<String>, onChange: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val options = rooms.filter { value.isBlank() || it.contains(value.trim(), ignoreCase = true) }
    ExposedDropdownMenuBox(expanded = expanded && options.isNotEmpty(), onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = value,
            onValueChange = { onChange(it); expanded = true },
            label = { Text("Room") },
            singleLine = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryEditable, true),
        )
        ExposedDropdownMenu(expanded = expanded && options.isNotEmpty(), onDismissRequest = { expanded = false }) {
            options.forEach { r ->
                DropdownMenuItem(text = { Text(r) }, onClick = { onChange(r); expanded = false })
            }
        }
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label)
    }
}

@Composable
internal fun Hint(text: String, error: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
