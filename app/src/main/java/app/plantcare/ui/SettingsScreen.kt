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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.plantcare.AiProvider
import app.plantcare.AppSettings
import app.plantcare.GeminiSuggester
import app.plantcare.PlantViewModel
import app.plantcare.SheetsRepository

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: PlantViewModel, onDone: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val current = state.settings
    var sheet by rememberSaveable { mutableStateOf(current.spreadsheetId) }
    var tab by rememberSaveable { mutableStateOf(current.sheetName) }
    var key by rememberSaveable { mutableStateOf(current.anthropicApiKey) }
    var provider by rememberSaveable { mutableStateOf(current.aiProvider) }
    var geminiKey by rememberSaveable { mutableStateOf(current.geminiApiKey) }
    var geminiModel by rememberSaveable { mutableStateOf(current.geminiModel) }

    fun save() {
        viewModel.saveSettings(
            AppSettings(
                spreadsheetId = sheet,
                sheetName = tab.ifBlank { "Plants" },
                anthropicApiKey = key,
                aiProvider = provider,
                geminiApiKey = geminiKey,
                geminiModel = geminiModel.ifBlank { GeminiSuggester.DEFAULT_MODEL },
            )
        )
        onDone()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    if (current.isSheetConfigured) {
                        IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Google Sheet", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = sheet,
                onValueChange = { sheet = it },
                label = { Text("Spreadsheet URL or ID") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = tab,
                onValueChange = { tab = it },
                label = { Text("Tab name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Hint("You'll be asked to pick your Google account and allow access to Sheets the first time the app loads.")

            HorizontalDivider()
            Text("AI suggestions", style = MaterialTheme.typography.titleMedium)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                AiProvider.entries.forEachIndexed { i, p ->
                    SegmentedButton(
                        selected = provider == p,
                        onClick = { provider = p },
                        shape = SegmentedButtonDefaults.itemShape(i, AiProvider.entries.size),
                    ) { Text(p.label) }
                }
            }
            when (provider) {
                AiProvider.CLAUDE -> {
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        label = { Text("Anthropic API key") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Hint("Model: Claude Haiku 5.5. Paid per use (about $0.0002 per suggestion).")
                }
                AiProvider.GEMINI -> {
                    OutlinedTextField(
                        value = geminiKey,
                        onValueChange = { geminiKey = it },
                        label = { Text("Gemini API key (from Google AI Studio)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = geminiModel,
                        onValueChange = { geminiModel = it },
                        label = { Text("Gemini model") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Hint("Free tier when the key's Google Cloud project has no billing account. \"${GeminiSuggester.DEFAULT_MODEL}\" always points to Google's current Flash model.")
                }
            }
            Hint("Used only to suggest care values when adding a plant. Keys are stored on this device only.")

            val cols = state.columns
            if (cols != null) {
                HorizontalDivider()
                Text("Fertilizer schedule", style = MaterialTheme.typography.titleMedium)
                if (cols.fertilizerInterval == null) {
                    Hint(
                        "Your sheet has no \"Fertilizer interval\" column, so fertilizer timing is estimated from the " +
                            "instructions text (e.g. \"Monthly\" = 30 days). Add the column to set exact intervals " +
                            "per plant (it will go in column ${SheetsRepository.colLetter(cols.firstFreeColumn)})."
                    )
                    OutlinedButton(onClick = { viewModel.addFertilizerIntervalColumn() }) {
                        Text("Add \"Fertilizer interval\" column")
                    }
                } else {
                    Hint("Using the \"Fertilizer interval\" column in column ${SheetsRepository.colLetter(cols.fertilizerInterval)}.")
                }
            }

            Button(
                onClick = { save() },
                enabled = sheet.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save") }
        }
    }
}
