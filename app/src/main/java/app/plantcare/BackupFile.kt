package app.plantcare

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * A backup the user saves wherever they like: a .zip with plants.json (what the app reads
 * back), plants.csv (for opening in a spreadsheet) and the photos.
 */
object BackupFile {
    private const val FORMAT = 1
    private const val MAX_TEXT = 20 * 1024 * 1024
    private const val MAX_PHOTO = 20 * 1024 * 1024
    private const val MAX_PHOTOS = 5_000

    data class Contents(val plants: List<Plant>, val roomOrder: List<String>, val savedAt: Instant?)

    suspend fun write(out: OutputStream, plants: List<Plant>, roomOrder: List<String>, photos: PhotoStore) = withContext(Dispatchers.IO) {
        ZipOutputStream(out.buffered()).use { zip ->
            fun entry(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
            val json = JSONObject()
                .put("format", FORMAT)
                .put("savedAt", Instant.now().toString())
                .put("roomOrder", JSONArray(roomOrder))
                .put("plants", JSONArray(plants.map(::toJson)))
            entry("plants.json", json.toString(2).toByteArray())
            entry("plants.csv", PlantTable.toCsv(plants).toByteArray())
            plants.mapNotNull { it.photoFileId }.distinct().filter(photos::exists)
                .forEach { entry("photos/$it", photos.read(it)) }
        }
    }

    /**
     * Reads a backup. Photos not on this phone are saved as they're read; plants are only
     * returned, so nothing the user has changes until the caller applies them.
     */
    suspend fun read(input: InputStream, photos: PhotoStore): Contents = withContext(Dispatchers.IO) {
        var contents: Contents? = null
        var count = 0
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val photo = e.name.removePrefix("photos/")
                when {
                    e.name == "plants.json" -> contents = fromJson(zip.readLimited(MAX_TEXT).decodeToString())
                    e.name.startsWith("photos/") && PhotoStore.isValidName(photo) -> {
                        if (++count > MAX_PHOTOS) throw ImportException("That backup has too many photos.")
                        val bytes = zip.readLimited(MAX_PHOTO)
                        if (!photos.exists(photo)) photos.write(photo, bytes)
                    }
                }
            }
        }
        contents ?: throw ImportException("That isn't a Plant Care backup file.")
    }

    private fun InputStream.readLimited(max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = read(buf)
            if (n < 0) return out.toByteArray()
            out.write(buf, 0, n)
            if (out.size() > max) throw ImportException("That backup contains a file that's too large.")
        }
    }

    private fun toJson(p: Plant) = JSONObject()
        .put("id", p.id).put("name", p.name).put("room", p.room)
        .put("lastWatered", p.lastWatered?.toString() ?: JSONObject.NULL)
        .put("waterInstructions", p.waterInstructions)
        .put("waterIntervalDays", p.waterIntervalDays ?: JSONObject.NULL)
        .put("fertilizerInstructions", p.fertilizerInstructions)
        .put("lastFertilized", p.lastFertilized?.toString() ?: JSONObject.NULL)
        .put("fertilizerIntervalDays", p.fertilizerIntervalDays ?: JSONObject.NULL)
        .put("photo", p.photo)
        .put("potDetails", p.potDetails)

    private fun fromJson(text: String): Contents = try {
        val o = JSONObject(text)
        if (o.getInt("format") > FORMAT) throw ImportException("That backup was made by a newer version of the app. Update the app, then try again.")
        val list = o.getJSONArray("plants")
        val order = o.optJSONArray("roomOrder") ?: JSONArray()
        Contents(
            plants = (0 until list.length()).map { i ->
                val p = list.getJSONObject(i)
                fun date(k: String) = if (p.isNull(k)) null else LocalDate.parse(p.getString(k))
                fun int(k: String) = if (p.isNull(k)) null else p.getInt(k)
                Plant(
                    id = p.optString("id").ifBlank { UUID.randomUUID().toString() },
                    name = p.getString("name"),
                    room = p.optString("room"),
                    lastWatered = date("lastWatered"),
                    waterInstructions = p.optString("waterInstructions"),
                    waterIntervalDays = int("waterIntervalDays"),
                    fertilizerInstructions = p.optString("fertilizerInstructions"),
                    lastFertilized = date("lastFertilized"),
                    fertilizerIntervalDays = int("fertilizerIntervalDays"),
                    photo = p.optString("photo").takeIf(PhotoStore::isValidName) ?: "",
                    potDetails = p.optString("potDetails"),
                )
            },
            roomOrder = (0 until order.length()).map(order::getString),
            savedAt = runCatching { Instant.parse(o.optString("savedAt")) }.getOrNull(),
        )
    } catch (e: JSONException) {
        throw ImportException("That backup file is damaged.", e)
    } catch (e: java.time.DateTimeException) {
        throw ImportException("That backup file is damaged.", e)
    }
}
