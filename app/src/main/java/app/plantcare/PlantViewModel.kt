package app.plantcare

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    /** Room keys (lowercase) in the order the user chose. Stored on this phone only. */
    val roomOrder: List<String> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val lastSynced: Long? = null,
)

/** A one-shot message for the snackbar, optionally with an Undo action. */
data class UserMessage(val text: String, val undo: (() -> Unit)? = null)

class PlantViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val settingsStore = SettingsStore(app)
    private val layoutPrefs = app.getSharedPreferences("layout", android.content.Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(UiState(settingsStore.load(), roomOrder = loadRoomOrder(),
        sort = runCatching { SortMode.valueOf(layoutPrefs.getString(KEY_SORT, null) ?: "") }.getOrDefault(SortMode.WATER)))
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _messages = MutableStateFlow<UserMessage?>(null)
    val messages: StateFlow<UserMessage?> = _messages.asStateFlow()

    private var tokenProvider: TokenProvider? = null
    private var repo: SheetsRepository? = null
    private var suggester: CareSuggester? = null
    private var potColumnTried = false
    private var suggesterKey: String? = null
    private var pollJob: Job? = null
    private var drive: DrivePhotos? = null

    /** The plant open in the detail/edit screens, tracked by row + name. */
    // Kept in saved state: Android may close the app while the camera is open.
    private val _selected = MutableStateFlow(
        saved.get<String>(KEY_SEL_NAME)?.let { (saved.get<Int>(KEY_SEL_ROW) ?: 0) to it }
    )
    val selected: StateFlow<Pair<Int, String>?> = _selected.asStateFlow()

    /** Plants whose photo is uploading, keyed like [selected]. */
    private val _photoBusy = MutableStateFlow<Set<Pair<Int, String>>>(emptySet())
    val photoBusy: StateFlow<Set<Pair<Int, String>>> = _photoBusy.asStateFlow()

    /** Called by the Activity on each (re)creation so sign-in UI can be shown. */
    fun attach(tokens: TokenProvider) {
        tokenProvider = tokens
        drive = DrivePhotos(getApplication(), tokens)
        rebuildRepo()
    }

    fun select(plant: Plant) {
        _selected.value = plant.row to plant.name
        saved[KEY_SEL_ROW] = plant.row
        saved[KEY_SEL_NAME] = plant.name
    }

    /** Why the last photo save failed; stays on screen until dismissed. */
    private val _photoError = MutableStateFlow<String?>(null)
    val photoError: StateFlow<String?> = _photoError.asStateFlow()
    fun photoErrorShown() { _photoError.value = null }

    /**
     * Saves a photo for the plant open in the detail screen. Waits for the plant list if
     * the app was restarted while the camera or gallery was open.
     */
    fun setPhotoForSelected(uri: android.net.Uri) {
        viewModelScope.launch {
            val plant = withTimeoutOrNull(30_000) {
                state.first { findSelected(it.plants, _selected.value) != null }
                    .let { findSelected(it.plants, _selected.value) }
            }
            if (plant == null) _photoError.value = "Couldn't save the photo: the plant wasn't found in the sheet"
            else setPhoto(plant, uri)
        }
    }

    /** Finds the selected plant in the current list, even if its row moved. */
    fun findSelected(plants: List<Plant>, key: Pair<Int, String>?): Plant? {
        key ?: return null
        return plants.firstOrNull { it.row == key.first && it.name == key.second }
            ?: plants.firstOrNull { it.name == key.second }
    }

    // ---- Edit ----

    /** Saves edits to the sheet. Returns null on success, or an error message. */
    suspend fun saveEdits(plant: Plant, fields: PlantFields): String? {
        val r = repo ?: return "Connect a spreadsheet in Settings first."
        val cols = _state.value.columns ?: return "The sheet hasn't loaded yet."
        return try {
            val row = r.updatePlant(plant, cols, fields)
            val updated = plant.copy(
                row = row, name = fields.name, room = fields.room, lastWatered = fields.lastWatered,
                waterInstructions = fields.waterInstructions, waterIntervalDays = fields.waterIntervalDays,
                fertilizerInstructions = fields.fertilizerInstructions, lastFertilized = fields.lastFertilized,
                fertilizerIntervalDays = if (cols.fertilizerInterval != null) fields.fertilizerIntervalDays else plant.fertilizerIntervalDays,
                potDetails = if (cols.potDetails != null) fields.potDetails else plant.potDetails,
            )
            replacePlant(plant) { updated }
            _selected.value = updated.row to updated.name
            _messages.value = UserMessage("Saved ${fields.name.shortName()}")
            refresh(silent = true)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
    }

    // ---- Photos ----

    /** Uploads [uri] as the plant's photo, replacing (and trashing) any previous one. */
    fun setPhoto(plant: Plant, uri: android.net.Uri, justAdded: Boolean = false) {
        val r = repo ?: run { _photoError.value = "Couldn't save the photo: not connected to the sheet yet"; return }
        val d = drive ?: run { _photoError.value = "Couldn't save the photo: not signed in to Google"; return }
        _photoError.value = null
        val key = plant.row to plant.name
        _photoBusy.update { it + key }
        viewModelScope.launch {
            try {
                val jpeg = DrivePhotos.prepareJpeg(getApplication(), uri)
                val newId = d.upload(jpeg, plant.name)
                val link = DrivePhotos.linkFor(newId)
                r.setPhoto(plant, link)
                plant.photoFileId?.let { old -> if (old != newId) d.trash(old) }
                replacePlant(plant) { it.copy(photo = link) }
                _messages.value = UserMessage("Photo saved")
                refresh(silent = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A plant just added has no details screen open to show the error, so use the list.
                if (justAdded) fail("Added ${plant.name.shortName()}, but couldn't save its photo: ${e.message ?: e}")
                else _photoError.value = "Couldn't save the photo: ${e.message ?: e}"
            } finally {
                _photoBusy.update { it - key }
            }
        }
    }

    fun removePhoto(plant: Plant) {
        val r = repo ?: return
        val d = drive ?: return
        viewModelScope.launch {
            try {
                r.setPhoto(plant, "")
                plant.photoFileId?.let { d.trash(it) }
                replacePlant(plant) { it.copy(photo = "") }
                _messages.value = UserMessage("Photo removed")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _photoError.value = "Couldn't remove the photo: ${e.message ?: e}"
            }
        }
    }

    suspend fun loadPhoto(fileId: String): ByteArray =
        drive?.download(fileId) ?: throw SheetsException("Not signed in")

    // Small decoded photos for the list, kept in memory; the full JPEGs are cached on disk.
    private val thumbs = android.util.LruCache<String, android.graphics.Bitmap>(120)
    private val thumbDownloads = kotlinx.coroutines.sync.Semaphore(3)

    fun cachedThumbnail(fileId: String): android.graphics.Bitmap? = thumbs.get(fileId)

    /** A list-sized version of the photo, or null if it can't be loaded. */
    suspend fun thumbnail(fileId: String, maxPx: Int): android.graphics.Bitmap? {
        thumbs.get(fileId)?.let { return it }
        val d = drive ?: return null
        val bytes = try {
            thumbDownloads.withPermit { d.download(fileId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        val bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        thumbs.put(fileId, bmp)
        return bmp
    }

    /** Call once [m] has gone from the screen: clearing it sooner would cancel showing it. */
    fun messageShown(m: UserMessage) { _messages.compareAndSet(m, null) }

    fun setSort(mode: SortMode) {
        layoutPrefs.edit().putString(KEY_SORT, mode.name).apply()
        _state.update { it.copy(sort = mode) }
    }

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
                var snap = r.load()
                if (snap.columns.potDetails == null && !potColumnTried) {
                    // Add the "Pot details" column the first time the sheet loads without one.
                    potColumnTried = true
                    try {
                        r.addPotDetailsColumn(snap.columns)
                        snap = r.load()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Not fatal: the app still works; pot details just won't be saved.
                    }
                }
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

    /** Room names in the user's order (rooms not yet ordered go last, A–Z). */
    val rooms: List<String>
        get() = roomGroups(_state.value).mapNotNull { (_, list) -> list.first().room.trim().ifEmpty { null } }

    /** Plants grouped by room, in the user's room order, with "No room" last. */
    fun roomGroups(s: UiState): List<Pair<String, List<Plant>>> {
        val rank = s.roomOrder.withIndex().associate { (i, key) -> key to i }
        return s.plants.groupBy { it.room.trim().lowercase() }.entries
            .sortedWith(compareBy<Map.Entry<String, List<Plant>>>({ it.key.isEmpty() }, { rank[it.key] ?: Int.MAX_VALUE }, { it.key }))
            .map { (_, list) -> list.first().room.trim().ifEmpty { "No room" } to list }
    }

    /** Saves a new room order on this phone. Rooms not in [rooms] keep their old place after these. */
    fun setRoomOrder(rooms: List<String>) {
        val keys = rooms.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        val order = keys + _state.value.roomOrder.filter { it !in keys }
        layoutPrefs.edit().putString(KEY_ROOM_ORDER, order.joinToString("\n")).apply()
        _state.update { it.copy(roomOrder = order) }
    }

    private fun loadRoomOrder(): List<String> =
        layoutPrefs.getString(KEY_ROOM_ORDER, null)?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()

    /** True when the chosen AI provider has a key. */
    val hasAiKey get() = _state.value.settings.activeAiKey.isNotBlank()

    /** "Claude" or "Gemini", for button labels. */
    val aiName get() = _state.value.settings.aiProvider.label

    /** The last photo shrunk for the AI, so asking again doesn't redo the work. */
    private var aiPhoto: Pair<android.net.Uri, ByteArray>? = null

    suspend fun suggest(name: String, room: String, potDetails: String, photo: android.net.Uri?): CareSuggestion {
        val settings = _state.value.settings
        if (settings.activeAiKey.isBlank()) {
            throw SuggestionException("Add your ${settings.aiProvider.label} API key in Settings to get suggestions.")
        }
        // Reuse the client until the provider, key, or model changes.
        val config = listOf(settings.aiProvider.name, settings.activeAiKey, settings.geminiModel).joinToString("|")
        val s = suggester.takeIf { suggesterKey == config } ?: when (settings.aiProvider) {
            AiProvider.CLAUDE -> ClaudeSuggester(settings.anthropicApiKey)
            AiProvider.GEMINI -> GeminiSuggester(getApplication(), settings.geminiApiKey, settings.geminiModel)
        }.also {
            suggester = it
            suggesterKey = config
        }
        // A few complete rows as style examples.
        val examples = _state.value.plants
            .filter { it.waterInstructions.isNotBlank() && it.waterIntervalDays != null }
            .sortedByDescending { (if (it.fertilizerInstructions.isNotBlank()) 1 else 0) }
            .take(4)
        val jpeg = photo?.let { uri ->
            aiPhoto?.takeIf { it.first == uri }?.second ?: try {
                withContext(Dispatchers.Default) {
                    SuggestionPrompt.shrinkPhoto(DrivePhotos.prepareJpeg(getApplication(), uri))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw SuggestionException("Couldn't read the photo. Try choosing it again.", e)
            }.also { aiPhoto = uri to it }
        }
        return s.suggest(SuggestionRequest(name, room, potDetails, jpeg, examples))
    }

    /**
     * Writes the new plant to the sheet, then uploads [photo] for it, if any.
     * Returns null on success, or an error message.
     */
    suspend fun addPlant(p: PlantFields, photo: android.net.Uri? = null): String? {
        val r = repo ?: return "Connect a spreadsheet in Settings first."
        return try {
            var plant = p
            if (p.fertilizerIntervalDays != null && _state.value.columns?.fertilizerInterval == null) {
                plant = p.copy(fertilizerIntervalDays = null) // no column to put it in
            }
            if (p.potDetails.isNotBlank() && _state.value.columns?.potDetails == null) {
                plant = plant.copy(potDetails = "") // no column to put it in
            }
            val row = r.addPlant(plant)
            _messages.value = UserMessage("Added ${p.name.shortName()}")
            if (photo != null) {
                // Uploads in the background; the plant shows a spinner until it's done.
                setPhoto(
                    Plant(row, plant.name, plant.room, plant.lastWatered, plant.waterInstructions, plant.waterIntervalDays,
                        plant.fertilizerInstructions, plant.lastFertilized, plant.fertilizerIntervalDays, potDetails = plant.potDetails),
                    photo,
                    justAdded = true,
                )
            }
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
        private const val KEY_SEL_ROW = "selected_row"
        private const val KEY_SEL_NAME = "selected_name"
        private const val KEY_ROOM_ORDER = "room_order"
        private const val KEY_SORT = "sort"
    }
}

/** "Emerald Queen Fern (Nephrolepsis Obliterata)" -> "Emerald Queen Fern" */
fun String.shortName(): String = substringBefore(" (").trim().ifEmpty { this }
