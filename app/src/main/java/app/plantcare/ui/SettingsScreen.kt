package app.plantcare.ui

import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.plantcare.AiProvider
import app.plantcare.AppSettings
import app.plantcare.BackupQuestion
import app.plantcare.BackupStatus
import app.plantcare.GeminiSuggester
import app.plantcare.PlantViewModel
import kotlinx.coroutines.delay
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: PlantViewModel, onDone: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BackupSection(viewModel)
            HorizontalDivider()
            AiSection(state.settings, viewModel::saveSettings)
        }
    }
}

@Composable
private fun SectionTitle(text: String, guide: Guide? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleMedium)
        if (guide != null) HelpButton(guide)
    }
}

@Composable
private fun BackupSection(viewModel: PlantViewModel) {
    val status by viewModel.backupStatus.collectAsStateWithLifecycle()
    val busy by viewModel.backupBusy.collectAsStateWithLifecycle()
    val result by viewModel.backupResult.collectAsStateWithLifecycle()
    val question by viewModel.question.collectAsStateWithLifecycle()
    val idle = busy == null

    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) viewModel.saveBackupFile(uri)
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.openFile(uri)
    }

    Hint("Your plants are stored on this phone. Back them up so you don't lose them with it.")

    busy?.let {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(it)
        }
    }
    result?.let { (text, isError) ->
        Text(text, color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
    }

    SectionTitle("Google backup (optional)", Guide.GOOGLE)
    if (!status.googleOn) {
        Hint("Keeps a copy in your own Google Drive and Sheets, updated automatically.")
        Button(onClick = viewModel::connectGoogle, enabled = idle) { Text("Connect Google") }
    } else {
        Hint("On. Last backed up ${ago(status.lastGoogle)}.")
        status.error?.let { Hint(it, error = true) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Include photos", Modifier.weight(1f))
            Switch(checked = status.includePhotos, onCheckedChange = viewModel::setIncludePhotos)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = viewModel::backUpToGoogle, enabled = idle) { Text("Back up now") }
            OutlinedButton(onClick = viewModel::restoreFromGoogle, enabled = idle) { Text("Restore") }
            TextButton(onClick = viewModel::disconnectGoogle, enabled = idle) { Text("Turn off") }
        }
    }

    SectionTitle("Backup file and import", Guide.FILES)
    Hint("Last backup file: ${ago(status.lastFile)}.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { saveFile.launch("plant-care-${LocalDate.now()}.zip") }, enabled = idle) { Text("Save backup file") }
        OutlinedButton(onClick = { openFile.launch(arrayOf("*/*")) }, enabled = idle) { Text("Open a file") }
    }

    question?.let { QuestionDialog(it, viewModel) }
}

private fun ago(time: Long?): String =
    if (time == null) "never"
    else if (System.currentTimeMillis() - time < DateUtils.MINUTE_IN_MILLIS) "just now"
    else DateUtils.getRelativeTimeSpanString(time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

@Composable
private fun QuestionDialog(q: BackupQuestion, viewModel: PlantViewModel) {
    fun plants(n: Int) = if (n == 1) "1 plant" else "$n plants"
    val cancel = @Composable { TextButton(onClick = viewModel::dismissQuestion) { Text("Cancel") } }
    when (q) {
        is BackupQuestion.ExistingBackup -> AlertDialog(
            onDismissRequest = viewModel::dismissQuestion,
            title = { Text("Backup found") },
            text = {
                val saved = q.backup.savedAt?.let { ", saved ${ago(it.toEpochMilli())}" } ?: ""
                Text("This Google account already has a backup with ${plants(q.backup.plantCount)}$saved.\n\n" +
                    "Restore it to this phone, or replace it with the plants on this phone?")
            },
            confirmButton = { TextButton(onClick = viewModel::restoreFromGoogle) { Text("Restore") } },
            dismissButton = {
                Row {
                    cancel()
                    TextButton(onClick = viewModel::replaceGoogleBackup) { Text("Replace backup") }
                }
            },
        )
        is BackupQuestion.ReplaceOrMerge -> AlertDialog(
            onDismissRequest = viewModel::dismissQuestion,
            title = { Text("Restore ${plants(q.incoming.size)}?") },
            text = {
                Text("You already have plants on this phone.\n\n" +
                    "Add: keeps them, and updates any that are also in the backup.\n\n" +
                    "Replace all: deletes the plants on this phone first. This can't be undone.")
            },
            confirmButton = { TextButton(onClick = { viewModel.applyIncoming(q, replace = false) }) { Text("Add") } },
            dismissButton = {
                Row {
                    cancel()
                    TextButton(onClick = { viewModel.applyIncoming(q, replace = true) }) {
                        Text("Replace all", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
        )
    }
}

@Composable
private fun AiSection(current: AppSettings, save: (AppSettings) -> Unit) {
    // Keys are kept out of rememberSaveable, which Android may write to disk unencrypted.
    var draft by remember { mutableStateOf(current) }
    LaunchedEffect(draft) { delay(400); save(draft) }
    val latest by rememberUpdatedState(draft)
    DisposableEffect(Unit) { onDispose { save(latest) } }

    SectionTitle("AI suggestions (optional)")
    Hint("Suggests care for a new plant from its name, using your own key. Choose one:")
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        val order = listOf(AiProvider.GEMINI, AiProvider.CLAUDE)
        order.forEachIndexed { i, p ->
            SegmentedButton(
                selected = draft.aiProvider == p,
                onClick = { draft = draft.copy(aiProvider = p) },
                shape = SegmentedButtonDefaults.itemShape(i, order.size),
            ) { Text(p.label) }
        }
    }
    when (draft.aiProvider) {
        AiProvider.CLAUDE -> {
            KeyField("Claude API key", draft.anthropicApiKey, Guide.CLAUDE) { draft = draft.copy(anthropicApiKey = it) }
            Hint("Pay as you go: a small fraction of a cent per suggestion. Tap ? for how to get a key.")
        }
        AiProvider.GEMINI -> {
            KeyField("Gemini API key", draft.geminiApiKey, Guide.GEMINI) { draft = draft.copy(geminiApiKey = it) }
            Hint("Has a free tier. Tap ? for how to get a key.")
            OutlinedTextField(
                value = draft.geminiModel,
                onValueChange = { draft = draft.copy(geminiModel = it) },
                label = { Text("Gemini model") },
                supportingText = { Text("Leave as ${GeminiSuggester.DEFAULT_MODEL} unless you need another.") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    Hint("Asking for a suggestion sends the new plant's name, room, pot details and photo (if any), and the care details of up to four of your plants, to ${draft.aiProvider.label}. Your key is stored encrypted on this phone.")
}

@Composable
private fun KeyField(label: String, value: String, guide: Guide, onChange: (String) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = value,
            onValueChange = { onChange(it.trim()) },
            label = { Text(label) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.weight(1f),
        )
        HelpButton(guide)
    }
}
