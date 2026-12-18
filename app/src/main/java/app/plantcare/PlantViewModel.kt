package app.plantcare

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.time.LocalDate
import java.util.UUID

enum class SortMode(val label: String) {
    WATER("Water"),
    ROOM("Room"),
    FERTILIZER("Fertilizer"),
}

data class UiState(
    val settings: AppSettings,
    val plants: List<Plant> = emptyList(),
    /** False until the plants have been read from the database. */
    val loaded: Boolean = false,
    val sort: SortMode = SortMode.WATER,
    /** Room keys (lowercase) in the order the user chose. */
    val roomOrder: List<String> = emptyList(),
    val remindToBackUp: Boolean = false,
    /** Why the automatic Google backup has stopped working, if it has. */
    val backupProblem: String? = null,
)

/** A one-shot message for the snackbar, optionally with an Undo action. */
data class UserMessage(val text: String, val undo: (() -> Unit)? = null)

/** A question Settings needs answered before a backup or restore goes ahead. */
sealed interface BackupQuestion {
    /** Google already holds a backup this phone didn't make (or this phone is empty). */
    data class ExistingBackup(val backup: RemoteBackup) : BackupQuestion
    /** A backup has been read; should it replace this phone's plants or be added to them? */
    data class ReplaceOrMerge(val incoming: List<Plant>, val roomOrder: List<String>, val photosMissing: Int, val fromGoogle: Boolean) : BackupQuestion
}

class PlantViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val settingsStore = SettingsStore(app)
    private val layoutPrefs = app.getSharedPreferences("layout", Context.MODE_PRIVATE)
    private val dao = PlantDatabase.get(app).plants()
    private val backup = BackupManager.get(app)
    private val photos = backup.photos
    private var tokens: TokenProvider? = null

    private val _state = MutableStateFlow(UiState(settingsStore.load(), roomOrder = loadRoomOrder(),
        sort = runCatching { SortMode.valueOf(layoutPrefs.getString(KEY_SORT, null) ?: "") }.getOrDefault(SortMode.WATER)))
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _messages = MutableStateFlow<UserMessage?>(null)
    val messages: StateFlow<UserMessage?> = _messages.asStateFlow()

    /** ID of the plant open in the detail/edit screens. */
    // Kept in saved state: Android may close the app while the camera is open.
    val selected: StateFlow<String?> = saved.getStateFlow(KEY_SELECTED, null)

    /** IDs of plants whose photo is being saved. */
    private val _photoBusy = MutableStateFlow<Set<String>>(emptySet())
    val photoBusy: StateFlow<Set<String>> = _photoBusy.asStateFlow()

    private var suggester: CareSuggester? = null
    private var suggesterKey: String? = null

    init {
        viewModelScope.launch {
            // Clear files left by replaced photos, before anything can save a new one.
            val first = dao.all()
            photos.deleteUnused(first.mapNotNullTo(mutableSetOf()) { it.photoFileId })
            dao.watchAll().collect { list ->
                _state.update { it.copy(plants = list, loaded = true) }
                updateReminder()
            }
        }
        viewModelScope.launch { backup.status.collect { updateReminder() } }
    }

    /** Called by the Activity on each (re)creation so sign-in UI can be shown. */
    fun attach(provider: TokenProvider) { tokens = provider }

    fun select(plant: Plant) { saved[KEY_SELECTED] = plant.id }

    fun findSelected(plants: List<Plant>, id: String?): Plant? = plants.firstOrNull { it.id == id }

    // ---- Plants ----

    /** Returns null on success, or an error message. */
    suspend fun addPlant(p: PlantFields, photo: Uri? = null): String? {
        val photoName = photo?.let {
            try {
                photos.save(preparedPhoto(it))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return "Couldn't save the photo: ${e.message ?: e}. Remove it and try again."
            }
        }
        return change("Added ${p.name.shortName()}") {
            dao.save(p.toPlant(UUID.randomUUID().toString(), photoName ?: ""))
        }
    }

    /** The last photo read for a new plant, so it's read once for both the AI and saving. */
    private var lastPhoto: Pair<Uri, ByteArray>? = null

    private suspend fun preparedPhoto(uri: Uri): ByteArray =
        lastPhoto?.takeIf { it.first == uri }?.second
            ?: photos.prepareJpeg(uri).also { lastPhoto = uri to it }

    /** Returns null on success, or an error message. */
    suspend fun saveEdits(plant: Plant, fields: PlantFields): String? = change("Saved ${fields.name.shortName()}") {
        // The photo may have changed since the form was opened.
        dao.save(fields.toPlant(plant.id, dao.get(plant.id)?.photo ?: plant.photo))
    }

    fun deletePlant(plant: Plant) {
        viewModelScope.launch {
            // The photo file stays until the next start, so Undo can bring it back.
            change(null) { dao.delete(plant.id) }?.let { return@launch fail(it) }
            _messages.value = UserMessage("Deleted ${plant.name.shortName()}") {
                viewModelScope.launch { change(null) { dao.save(plant) }?.let(::fail) }
            }
        }
    }

    fun markWatered(plant: Plant) = setDate(plant, plant.lastWatered, "watered", dao::setLastWatered)

    fun markFertilized(plant: Plant) = setDate(plant, plant.lastFertilized, "fertilized", dao::setLastFertilized)

    private fun setDate(plant: Plant, old: LocalDate?, verb: String, set: suspend (String, LocalDate?) -> Unit) {
        viewModelScope.launch {
            change(null) { set(plant.id, LocalDate.now()) }?.let { return@launch fail(it) }
            _messages.value = UserMessage("${plant.name.shortName()} $verb today") {
                viewModelScope.launch { change(null) { set(plant.id, old) }?.let(::fail) }
            }
        }
    }

    /** Runs a database change, then queues a Google backup if that's on. */
    private suspend fun change(done: String?, block: suspend () -> Unit): String? = try {
        block()
        backup.changed()
        done?.let { _messages.value = UserMessage(it) }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "Couldn't save: ${e.message ?: e}"
    }

    private fun fail(msg: String) { _messages.value = UserMessage(msg) }

    /** Call once [m] has gone from the screen: clearing it sooner would cancel showing it. */
    fun messageShown(m: UserMessage) { _messages.compareAndSet(m, null) }

    // ---- Photos ----

    /** Why the last photo save failed; stays on screen until dismissed. */
    private val _photoError = MutableStateFlow<String?>(null)
    val photoError: StateFlow<String?> = _photoError.asStateFlow()
    fun photoErrorShown() { _photoError.value = null }

    /**
     * Saves a photo for the plant open in the detail screen. Waits for the plant list if
     * the app was restarted while the camera or gallery was open.
     */
    fun setPhotoForSelected(uri: Uri) {
        viewModelScope.launch {
            val plant = withTimeoutOrNull(10_000) { findSelected(state.first { it.loaded }.plants, selected.value) }
            if (plant == null) _photoError.value = "Couldn't save the photo: the plant wasn't found"
            else setPhoto(plant, uri)
        }
    }

    private suspend fun setPhoto(plant: Plant, uri: Uri) {
        _photoError.value = null
        _photoBusy.update { it + plant.id }
        try {
            val name = photos.save(photos.prepareJpeg(uri))
            dao.setPhoto(plant.id, name)
            backup.changed()
            _messages.value = UserMessage("Photo saved")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _photoError.value = "Couldn't save the photo: ${e.message ?: e}"
        } finally {
            _photoBusy.update { it - plant.id }
        }
    }

    fun removePhoto(plant: Plant) {
        viewModelScope.launch {
            change(null) { dao.setPhoto(plant.id, "") }?.let { return@launch fail(it) }
            _messages.value = UserMessage("Photo removed") {
                viewModelScope.launch { change(null) { dao.setPhoto(plant.id, plant.photo) }?.let(::fail) }
            }
        }
    }

    suspend fun loadPhoto(name: String): ByteArray = photos.read(name)

    // Small decoded photos for the list, kept in memory.
    private val thumbs = LruCache<String, Bitmap>(120)
    private val thumbLoads = Semaphore(3)

    fun cachedThumbnail(name: String): Bitmap? = thumbs.get(name)

    /** A list-sized version of the photo, or null if it can't be loaded. */
    suspend fun thumbnail(name: String, maxPx: Int): Bitmap? {
        thumbs.get(name)?.let { return it }
        val bmp = thumbLoads.withPermit {
            val bytes = try { photos.read(name) } catch (e: IOException) { return null }
            withContext(Dispatchers.Default) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            }
        } ?: return null
        thumbs.put(name, bmp)
        return bmp
    }

    // ---- List layout ----

    fun setSort(mode: SortMode) {
        layoutPrefs.edit().putString(KEY_SORT, mode.name).apply()
        _state.update { it.copy(sort = mode) }
    }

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

    /** Saves a new room order. Rooms not in [rooms] keep their old place after these. */
    fun setRoomOrder(rooms: List<String>) {
        val keys = rooms.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        val order = keys + _state.value.roomOrder.filter { it !in keys }
        layoutPrefs.edit().putString(KEY_ROOM_ORDER, order.joinToString("\n")).apply()
        _state.update { it.copy(roomOrder = order) }
    }

    private fun loadRoomOrder(): List<String> =
        layoutPrefs.getString(KEY_ROOM_ORDER, null)?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()

    // ---- AI suggestions ----

    fun saveSettings(s: AppSettings) {
        if (s == _state.value.settings) return
        settingsStore.save(s)
        _state.update { it.copy(settings = s) }
    }

    /** True when the chosen AI provider has a key. */
    val hasAiKey get() = _state.value.settings.activeAiKey.isNotBlank()

    /** "Claude" or "Gemini", for button labels. */
    val aiName get() = _state.value.settings.aiProvider.label

    suspend fun suggest(name: String, room: String, potDetails: String, photo: Uri?): CareSuggestion {
        val settings = _state.value.settings
        if (settings.activeAiKey.isBlank()) {
            throw SuggestionException("Add your ${settings.aiProvider.label} API key in Settings to get suggestions.")
        }
        // Reuse the client until the provider, key, or model changes.
        val config = listOf(settings.aiProvider.name, settings.activeAiKey, settings.geminiModel).joinToString("|")
        val s = suggester.takeIf { suggesterKey == config } ?: when (settings.aiProvider) {
            AiProvider.CLAUDE -> ClaudeSuggester(settings.anthropicApiKey.trim())
            AiProvider.GEMINI -> GeminiSuggester(getApplication(), settings.geminiApiKey.trim(),
                settings.geminiModel.trim().ifEmpty { GeminiSuggester.DEFAULT_MODEL })
        }.also {
            suggester = it
            suggesterKey = config
        }
        // A few complete plants as style examples.
        val examples = _state.value.plants
            .filter { it.waterInstructions.isNotBlank() && it.waterIntervalDays != null }
            .sortedByDescending { (if (it.fertilizerInstructions.isNotBlank()) 1 else 0) }
            .take(4)
        val jpeg = photo?.let {
            try {
                withContext(Dispatchers.Default) { SuggestionPrompt.shrinkPhoto(preparedPhoto(it)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw SuggestionException("Couldn't read the photo. Try choosing it again.", e)
            }
        }
        return s.suggest(SuggestionRequest(name, room, potDetails, jpeg, examples))
    }

    // ---- Backup ----

    val backupStatus: StateFlow<BackupStatus> = backup.status

    /** What a backup or restore is doing right now, e.g. "Backing up…", or null. */
    private val _backupBusy = MutableStateFlow<String?>(null)
    val backupBusy: StateFlow<String?> = _backupBusy.asStateFlow()

    private val _question = MutableStateFlow<BackupQuestion?>(null)
    val question: StateFlow<BackupQuestion?> = _question.asStateFlow()
    fun dismissQuestion() { _question.value = null }

    /** The result of the last backup or restore, shown in Settings until the next one. */
    private val _backupResult = MutableStateFlow<Pair<String, Boolean>?>(null)
    /** Text, and whether it's an error. */
    val backupResult: StateFlow<Pair<String, Boolean>?> = _backupResult.asStateFlow()

    private fun backupJob(label: String, block: suspend () -> String?) {
        if (_backupBusy.value != null) return
        _backupBusy.value = label
        _backupResult.value = null
        viewModelScope.launch {
            try {
                block()?.let { _backupResult.value = it to false }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _backupResult.value = (e.message ?: e.toString()) to true
            } finally {
                _backupBusy.value = null
            }
        }
    }

    /** Turns Google backup on: signs in, then backs up, or asks first if a backup already exists. */
    fun connectGoogle() = googleBackup("Connecting to Google…")

    fun backUpToGoogle() = googleBackup("Backing up to Google…")

    private fun googleBackup(label: String) = backupJob(label) {
        val t = tokens ?: return@backupJob null
        val existing = backup.google.find(t)
        if (existing != null && existing.plantCount > 0 &&
            (existing.installId != backup.installId || dao.all().isEmpty())) {
            _question.value = BackupQuestion.ExistingBackup(existing)
            return@backupJob null
        }
        _backupBusy.value = "Backing up to Google…"
        backup.backUp(t)
        backup.setGoogleOn(true)
        "Backed up to Google."
    }

    /** The user chose to overwrite an existing Google backup with this phone's plants. */
    fun replaceGoogleBackup() {
        _question.value = null
        backupJob("Backing up to Google…") {
            val t = tokens ?: return@backupJob null
            backup.backUp(t, takeOver = true)
            backup.setGoogleOn(true)
            "Backed up to Google."
        }
    }

    fun disconnectGoogle() {
        backup.setGoogleOn(false)
        _backupResult.value = "Google backup is off. Your existing backup is still in your Drive." to false
    }

    fun setIncludePhotos(on: Boolean) = backup.setIncludePhotos(on)

    fun restoreFromGoogle() {
        _question.value = null
        backupJob("Restoring from Google…") {
            val t = tokens ?: return@backupJob null
            val found = backup.google.find(t)
                ?: throw ImportException("There's no Plant Care backup in that Google account.")
            val r = backup.google.read(t, found)
            if (r.plants.isEmpty()) throw ImportException("That backup has no plants in it.")
            incoming(BackupQuestion.ReplaceOrMerge(r.plants, emptyList(), r.photosMissing, fromGoogle = true))
        }
    }

    fun saveBackupFile(uri: Uri) = backupJob("Saving backup…") {
        val plants = dao.all()
        withContext(Dispatchers.IO) {
            val out = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                ?: throw IOException("Couldn't write to that location.")
            BackupFile.write(out, plants, _state.value.roomOrder, photos)
        }
        backup.fileSaved()
        "Saved a backup of ${count(plants.size)}."
    }

    /** Opens a backup (.zip) or a spreadsheet saved as CSV. */
    fun openFile(uri: Uri) = backupJob("Reading file…") {
        val resolver = getApplication<Application>().contentResolver
        fun open() = resolver.openInputStream(uri) ?: throw IOException("Couldn't open that file.")
        val isZip = withContext(Dispatchers.IO) { open().use { it.read() == 'P'.code && it.read() == 'K'.code } }
        if (isZip) {
            val c = open().use { BackupFile.read(it, photos) }
            incoming(BackupQuestion.ReplaceOrMerge(c.plants, c.roomOrder, 0, fromGoogle = false))
        } else {
            val text = withContext(Dispatchers.IO) {
                open().use { s ->
                    val bytes = s.readNBytesCompat(MAX_CSV + 1)
                    if (bytes.size > MAX_CSV) throw ImportException("That file is too large to be a plant list.")
                    if (bytes.take(2000).any { it == 0.toByte() }) {
                        throw ImportException("That isn't a CSV file or a Plant Care backup. In Google Sheets, use File > Download > Comma-separated values.")
                    }
                    // Excel may save accents in the older Windows encoding rather than UTF-8.
                    bytes.decodeToString().let { if ('\uFFFD' in it) String(bytes, charset("windows-1252")) else it }
                }
            }
            val list = PlantTable.fromCsv(text)
            if (list.isEmpty()) throw ImportException("No plants found in that file.")
            // Adding twice shouldn't make duplicates.
            fun key(p: Plant) = p.name.lowercase() to p.room.lowercase()
            val have = dao.all()
            val keys = have.mapTo(mutableSetOf(), ::key)
            val ids = have.mapTo(mutableSetOf()) { it.id }
            val fresh = list.filter { it.id !in ids && key(it) !in keys }
                .map { if (photos.exists(it.photo)) it else it.copy(photo = "") }
            dao.saveAll(fresh)
            backup.changed()
            "Added ${count(fresh.size)}." + (list.size - fresh.size).let { if (it > 0) " Skipped ${count(it)} you already have." else "" }
        }
    }

    /** Applies a backup straight away on an empty phone; otherwise asks what to do with the plants already here. */
    private suspend fun incoming(q: BackupQuestion.ReplaceOrMerge): String? {
        if (dao.all().isEmpty()) return apply(q, replace = true)
        _question.value = q
        return null
    }

    fun applyIncoming(q: BackupQuestion.ReplaceOrMerge, replace: Boolean) {
        _question.value = null
        backupJob("Restoring…") { apply(q, replace) }
    }

    private suspend fun apply(q: BackupQuestion.ReplaceOrMerge, replace: Boolean): String = withContext(NonCancellable) {
        dao.restore(q.incoming, replace)
        if (q.roomOrder.isNotEmpty()) setRoomOrder(q.roomOrder)
        var text = "Restored ${count(q.incoming.size)}."
        if (q.photosMissing > 0) text += " ${q.photosMissing} photo(s) couldn't be downloaded; restore again to retry."
        if (q.fromGoogle) {
            // This phone now continues that backup.
            try {
                backup.backUp(tokens!!, takeOver = true)
                backup.setGoogleOn(true)
            } catch (e: Exception) {
                text += " Google backup isn't on yet: ${e.message}"
            }
        } else backup.changed()
        text
    }

    // ---- Backup reminder ----

    /** Shown when a few plants exist and the only copy is on this phone. */
    private fun updateReminder() {
        val st = backup.status.value
        val month = 30L * 24 * 60 * 60 * 1000
        val now = System.currentTimeMillis()
        val show = _state.value.plants.size >= 3 && !st.googleOn &&
            now - (st.lastFile ?: 0) > month && now - layoutPrefs.getLong(KEY_REMINDED, 0) > month
        _state.update { it.copy(remindToBackUp = show, backupProblem = st.error.takeIf { st.googleOn }) }
    }

    fun snoozeReminder() {
        layoutPrefs.edit().putLong(KEY_REMINDED, System.currentTimeMillis()).apply()
        updateReminder()
    }

    private fun count(n: Int) = if (n == 1) "1 plant" else "$n plants"

    companion object {
        private const val MAX_CSV = 5 * 1024 * 1024
        private const val KEY_SELECTED = "selected_id"
        private const val KEY_ROOM_ORDER = "room_order"
        private const val KEY_SORT = "sort"
        private const val KEY_REMINDED = "backup_reminded"
    }
}

/** InputStream.readNBytes needs Android 13. */
private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
