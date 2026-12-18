package app.plantcare.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.plantcare.Plant
import app.plantcare.PlantFields
import app.plantcare.PlantViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPlantScreen(viewModel: PlantViewModel, template: Plant? = null, onDone: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    // "New plant like this" starts with the template plant's room and care already filled in.
    val form = rememberSaveable(saver = PlantFormState.Saver) {
        PlantFormState(PlantFields("", template?.room ?: "", LocalDate.now(), "", null, "", null, null))
            .apply { template?.let { applyCare(it, water = true, fert = true) } }
    }

    var photo by rememberSaveable { mutableStateOf<android.net.Uri?>(null) }
    // What the last suggestion was for (name and photo), so it isn't asked twice.
    var suggestedFor by rememberSaveable { mutableStateOf("") }
    var suggesting by remember { mutableStateOf(false) }
    var suggestError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }

    fun requestSuggestions() {
        val n = form.name.trim()
        if ((n.isEmpty() && photo == null) || suggesting) return
        suggesting = true
        suggestError = null
        scope.launch {
            try {
                val s = viewModel.suggest(n, form.room, form.potDetails.trim(), photo)
                // Tidy the name (adds the botanical name) unless the user edited it meanwhile.
                if (form.name.trim() == n) s.name?.let { form.name = it }
                if ("pot" !in form.touched && form.potDetails.isBlank()) s.potDetails?.let { form.potDetails = it }
                if ("water" !in form.touched) s.waterInstructions?.let { form.waterInstructions = it }
                if ("waterInterval" !in form.touched) s.waterIntervalDays?.let { form.waterInterval = it.toString() }
                if ("fert" !in form.touched) s.fertilizerInstructions?.let { form.fertInstructions = it }
                if ("fertInterval" !in form.touched) s.fertilizerIntervalDays?.let { form.fertInterval = it.toString() }
                suggestedFor = form.name.trim() + "|" + photo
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
        if (form.name.isBlank() || saving) return
        saving = true
        saveError = null
        scope.launch {
            val err = viewModel.addPlant(form.toFields(), photo)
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
                onNameDone = {
                    // Auto-suggest once the name is entered.
                    if (viewModel.hasAiKey && form.name.trim() + "|" + photo != suggestedFor) requestSuggestions()
                },
                afterRoom = {
                    if (template != null) {
                        Hint("Room and care copied from ${template.name}. Change anything you like.")
                    }
                    SimilarPlantHint(form, state.plants)
                    NewPlantPhoto(photo) { picked ->
                        photo = picked
                        // Ask straight away when a photo is the first thing given.
                        if (picked != null && viewModel.hasAiKey && suggestedFor.isEmpty()) requestSuggestions()
                    }
                    if (photo == null) Hint("Optional. A photo is saved with the plant and helps ${viewModel.aiName} suggest care.")
                    FilledTonalButton(
                        onClick = { requestSuggestions() },
                        enabled = (form.name.isNotBlank() || photo != null) && !suggesting && viewModel.hasAiKey,
                    ) {
                        if (suggesting) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.AutoAwesome, null, Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(if (suggesting) "Asking ${viewModel.aiName}…" else "Suggest care with ${viewModel.aiName}")
                    }
                    if (!viewModel.hasAiKey) {
                        Hint("Add a ${viewModel.aiName} API key in Settings to get suggested care values.")
                    }
                    suggestError?.let { Hint(it, error = true) }
                    CopyCareButton(form, state.plants, viewModel)
                },
            )

            saveError?.let { Hint(it, error = true) }

            Button(
                onClick = { save() },
                enabled = form.name.isNotBlank() && !saving,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (saving) "Saving…" else "Add to sheet") }
        }
    }
}
