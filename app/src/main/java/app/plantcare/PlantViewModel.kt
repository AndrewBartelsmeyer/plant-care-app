package app.plantcare

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

enum class SortMode(val label: String) {
    WATER("Water"),
    ROOM("Room"),
    FERTILIZER("Fertilizer"),
}

data class UiState(
    val settings: AppSettings,
    val plants: List<Plant> = emptyList(),
    val columns: ColumnMap? = null,
    val sort: SortMode = SortMode.WATER,
    val loading: Boolean = false,
    val error: String? = null,
    val lastSynced: Long? = null,
)

/** A one-shot message for the snackbar, optionally with an Undo action. */
data class UserMessage(val text: String, val undo: (() -> Unit)? = null)

class PlantViewModel(app: Application) : AndroidViewModel(app) {
    private val settingsStore = SettingsStore(app)
    private val _state = MutableStateFlow(UiState(settingsStore.load()))
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _messages = MutableStateFlow<UserMessage?>(null)
    val messages: StateFlow<UserMessage?> = _messages.asStateFlow()

    private var tokenProvider: TokenProvider? = null
    private var repo: SheetsRepository? = null
    private var suggester: ClaudeSuggester? = null
    private var suggesterKey: String? = null
    private var pollJob: Job? = null

    /** Called by the Activity on each (re)creation so sign-in UI can be shown. */
    fun attach(tokens: TokenProvider) {
        tokenProvider = tokens
        rebuildRepo()
    }

    fun messageShown() { _messages.value = null }

    fun setSort(mode: SortMode) = _state.update { it.copy(sort = mode) }

    fun saveSettings(s: AppSettings) {
        settingsStore.save(s)
        _state.update { it.copy(settings = settingsStore.load(), plants = emptyList(), columns = null, error = null) }
        rebuildRepo()
        refresh()
    }

    private fun rebuildRepo() {
        val s = _state.value.settings
        val tokens = tokenProvider
        repo = if (s.isSheetConfigured && tokens != null) SheetsRepository(s.spreadsheetId, s.sheetName, tokens) else null
    }

    /** Re-reads the sheet so changes made in Google Sheets show up in the app. */
    fun refresh(silent: Boolean = false) {
        val r = repo ?: return
        viewModelScope.launch {
            if (!silent) _state.update { it.copy(loading = true) }
            try {
                val snap = r.load()
                _state.update {
                    it.copy(plants = snap.plants, columns = snap.columns, loading = false, error = null,
                        lastSynced = System.currentTimeMillis())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = if (silent && it.plants.isNotEmpty()) it.error else e.message ?: e.toString()) }
            }
        }
    }

    /** Polls the sheet while the app is on screen. */
    fun startAutoRefresh() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            refresh()
            while (true) {
                delay(POLL_INTERVAL_MS)
                refresh(silent = true)
            }
        }
    }

    fun stopAutoRefresh() {
        pollJob?.cancel()
        pollJob = null
    }

    fun markWatered(plant: Plant) {
        val col = _state.value.columns?.lastWatered ?: return fail("No \"Last watered\" column in the sheet")
        setDate(plant, col, LocalDate.now(), plant.lastWatered, "watered") { p, d -> p.copy(lastWatered = d) }
    }

    fun markFertilized(plant: Plant) {
        val col = _state.value.columns?.lastFertilized ?: return fail("No \"Last fertilized\" column in the sheet")
        setDate(plant, col, LocalDate.now(), plant.lastFertilized, "fertilized") { p, d -> p.copy(lastFertilized = d) }
    }

    private fun setDate(
        plant: Plant,
        column: Int,
        newDate: LocalDate,
        oldDate: LocalDate?,
        verb: String,
        apply: (Plant, LocalDate?) -> Plant,
    ) {
        val r = repo ?: return
        val cols = _state.value.columns ?: return
        // Optimistic update so the button feels instant.
        replacePlant(plant) { apply(it, newDate) }
        viewModelScope.launch {
            try {
                val row = r.setDate(plant, cols, column, newDate)
                val written = apply(plant, newDate).copy(row = row)
                _messages.value = UserMessage("${plant.name.shortName()} $verb today") {
                    viewModelScope.launch {
                        try {
                            replacePlant(written) { apply(it, oldDate) }
                            r.setDate(written, cols, column, oldDate)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            fail("Undo failed: ${e.message}")
                            refresh(silent = true)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                replacePlant(plant) { apply(it, oldDate) }
                fail("Couldn't update the sheet: ${e.message}")
                refresh(silent = true)
            }
        }
    }

    private fun replacePlant(target: Plant, transform: (Plant) -> Plant) = _state.update { s ->
        s.copy(plants = s.plants.map { if (it.row == target.row && it.name == target.name) transform(it) else it })
    }

    private fun fail(msg: String) { _messages.value = UserMessage(msg) }

    // ---- Add plant ----

    val rooms: List<String>
        get() = _state.value.plants.map { it.room.trim() }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }.sortedBy { it.lowercase() }

    val hasClaudeKey get() = _state.value.settings.anthropicApiKey.isNotBlank()

    suspend fun suggest(name: String, room: String): CareSuggestion {
        val key = _state.value.settings.anthropicApiKey
        if (key.isBlank()) throw SuggestionException("Add your Anthropic API key in Settings to get suggestions.")
        val s = suggester.takeIf { suggesterKey == key } ?: ClaudeSuggester(key).also {
            suggester = it
            suggesterKey = key
        }
        // A few complete rows as style examples.
        val examples = _state.value.plants
            .filter { it.waterInstructions.isNotBlank() && it.waterIntervalDays != null }
            .sortedByDescending { (if (it.fertilizerInstructions.isNotBlank()) 1 else 0) }
            .take(4)
        return s.suggest(name, room, examples)
    }

    /** Writes the new plant to the sheet. Returns null on success, or an error message. */
    suspend fun addPlant(p: NewPlant): String? {
        val r = repo ?: return "Connect a spreadsheet in Settings first."
        return try {
            var plant = p
            if (p.fertilizerIntervalDays != null && _state.value.columns?.fertilizerInterval == null) {
                plant = p.copy(fertilizerIntervalDays = null) // no column to put it in
            }
            r.addPlant(plant)
            _messages.value = UserMessage("Added ${p.name.shortName()}")
            refresh(silent = true)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
    }

    fun addFertilizerIntervalColumn() {
        val r = repo ?: return
        val cols = _state.value.columns ?: return
        if (cols.fertilizerInterval != null) return
        viewModelScope.launch {
            try {
                r.addFertilizerIntervalColumn(cols)
                _messages.value = UserMessage("Added a \"Fertilizer interval\" column to the sheet")
                refresh(silent = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("Couldn't add the column: ${e.message}")
            }
        }
    }

    companion object {
        private const val POLL_INTERVAL_MS = 60_000L
    }
}

/** "Emerald Queen Fern (Nephrolepsis Obliterata)" -> "Emerald Queen Fern" */
fun String.shortName(): String = substringBefore(" (").trim().ifEmpty { this }
