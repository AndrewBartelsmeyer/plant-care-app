package app.plantcare.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.plantcare.Plant
import app.plantcare.PlantViewModel
import kotlinx.coroutines.launch

/** Edit every field of a plant. Only changed fields are written to the sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditPlantScreen(viewModel: PlantViewModel, plant: Plant, onDone: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    // Keep the version being edited fixed, even if a background refresh updates the list.
    val original = remember { plant }
    val form = rememberPlantFormState { original.toFields() }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }

    fun save() {
        if (form.name.isBlank() || saving) return
        saving = true
        saveError = null
        scope.launch {
            val err = viewModel.saveEdits(original, form.toFields())
            saving = false
            if (err == null) onDone() else saveError = err
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Edit plant") },
                navigationIcon = {
                    IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Cancel") }
                },
                actions = {
                    TextButton(onClick = { save() }, enabled = form.name.isNotBlank() && !saving) {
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
            PlantFormFields(
                form = form,
                rooms = viewModel.rooms,
                showFertilizerInterval = state.columns?.fertilizerInterval != null,
                afterRoom = { CopyCareButton(form, state.plants, viewModel, excludeRow = plant.row) },
            )
            saveError?.let { Hint(it, error = true) }
            Button(
                onClick = { save() },
                enabled = form.name.isNotBlank() && !saving,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (saving) "Saving…" else "Save changes") }
        }
    }
}
