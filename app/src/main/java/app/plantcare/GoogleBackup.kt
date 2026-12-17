package app.plantcare

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

/** Supplies a Google OAuth access token with the drive.file scope. */
fun interface TokenProvider {
    suspend fun accessToken(forceRefresh: Boolean): String
}

open class GoogleException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Backing up needs the user: to sign in again, or to choose which copy to keep. */
class NeedsAttentionException(message: String) : GoogleException(message)

/** The backup found in the user's Drive. */
data class RemoteBackup(val sheetId: String, val plantCount: Int, val savedAt: Instant?, val installId: String?)

data class RestoreResult(val plants: List<Plant>, val photosMissing: Int)

/**
 * One-way backup to the user's own Google account: a "Plant Care Backup" folder in Drive
 * holding a spreadsheet of the plants and the photos. The phone always holds the real data;
 * nothing is read back unless the user restores.
 *
 * Uses only the drive.file scope, so the app can see nothing in Drive but files it created.
 */
class GoogleBackup(
    private val photos: PhotoStore,
    /** Identifies this installation, to notice when two phones share one backup. */
    private val installId: String,
    private val driveBase: String = "https://www.googleapis.com",
    private val sheetsBase: String = "https://sheets.googleapis.com",
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
    private val json = "application/json; charset=utf-8".toMediaType()

    /** The existing backup, or null if this account doesn't have one. */
    suspend fun find(tokens: TokenProvider): RemoteBackup? {
        val f = files(tokens, "appProperties has { key='$KIND' and value='sheet' }").firstOrNull() ?: return null
        val props = f.optJSONObject("appProperties") ?: JSONObject()
        return RemoteBackup(
            sheetId = f.getString("id"),
            plantCount = props.optString("plants").toIntOrNull() ?: 0,
            savedAt = props.optString("savedAt").toLongOrNull()?.let(Instant::ofEpochMilli),
            installId = props.optString("installId").ifBlank { null },
        )
    }

    /**
     * Makes the backup match [plants]. Unless [takeOver], refuses to overwrite a backup made
     * by another installation, or to replace a backup that has plants with an empty one.
     */
    suspend fun backUp(tokens: TokenProvider, plants: List<Plant>, includePhotos: Boolean, takeOver: Boolean = false) = lock.withLock {
        val existing = find(tokens)
        if (existing != null && !takeOver && existing.plantCount > 0) {
            if (existing.installId != installId) {
                throw NeedsAttentionException("Your Google backup was made by another phone or an earlier install. Open Settings to restore it or replace it.")
            }
            if (plants.isEmpty()) {
                throw NeedsAttentionException("This phone has no plants but your Google backup has ${existing.plantCount}. Open Settings to restore it or replace it.")
            }
        }
        val folder = folder(tokens)
        val sheetId = existing?.sheetId ?: createSheet(tokens, folder)

        // Photos first, so the spreadsheet never lists a photo that isn't there yet.
        if (includePhotos) {
            val remote = remotePhotos(tokens)
            plants.forEach { p ->
                val name = p.photoFileId ?: return@forEach
                if (name !in remote && photos.exists(name)) uploadPhoto(tokens, folder, name, p.name)
            }
        }
        writeSheet(tokens, sheetId, plants)
        setProperties(tokens, sheetId, JSONObject()
            .put("plants", plants.size.toString())
            .put("installId", installId)
            .put("savedAt", System.currentTimeMillis().toString()))
        if (includePhotos) {
            // Photos no plant uses any more go to Drive's trash, where they can be recovered for 30 days.
            val used = plants.mapNotNullTo(mutableSetOf()) { it.photoFileId }
            remotePhotos(tokens).filterKeys { it !in used }.values.flatten().forEach { trash(tokens, it) }
        }
    }

    /** Reads the backup and downloads its photos. Doesn't change this phone's plants. */
    suspend fun read(tokens: TokenProvider, backup: RemoteBackup): RestoreResult = lock.withLock {
        val (title, _) = plantTab(tokens, backup.sheetId)
        val url = "$sheetsBase/v4/spreadsheets/${backup.sheetId}/values/".toHttpUrl().newBuilder()
            .addPathSegment("'${title.replace("'", "''")}'!A1:ZZ")
            .addQueryParameter("valueRenderOption", "UNFORMATTED_VALUE")
            .addQueryParameter("dateTimeRenderOption", "SERIAL_NUMBER")
            .build()
        val values = callJson(tokens) { url(url).get() }.optJSONArray("values") ?: JSONArray()
        val rows = (0 until values.length()).map { i ->
            val r = values.getJSONArray(i)
            (0 until r.length()).map { j -> r.opt(j).takeUnless { it == JSONObject.NULL || it == "" } }
        }
        val plants = PlantTable.parse(rows)

        val remote = remotePhotos(tokens)
        var missing = 0
        val withPhotos = plants.map { p ->
            val name = p.photoFileId
            when {
                name == null || photos.exists(name) -> p
                name !in remote -> { missing++; p.copy(photo = "") }
                else -> {
                    val ok = try {
                        photos.write(name, call(tokens) { url("$driveBase/drive/v3/files/${remote.getValue(name).first()}?alt=media").get() })
                        true
                    } catch (e: IOException) {
                        false
                    }
                    // Keep the reference: restoring again can still fetch it.
                    if (!ok) missing++
                    p
                }
            }
        }
        RestoreResult(withPhotos, missing)
    }

    // ---- Drive ----

    private suspend fun files(tokens: TokenProvider, query: String): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        var page: String? = null
        do {
            val url = "$driveBase/drive/v3/files".toHttpUrl().newBuilder()
                .addQueryParameter("q", "$query and trashed = false")
                .addQueryParameter("fields", "nextPageToken,files(id,appProperties)")
                .addQueryParameter("orderBy", "modifiedTime desc")
                .addQueryParameter("pageSize", "1000")
                .apply { page?.let { addQueryParameter("pageToken", it) } }
                .build()
            val o = callJson(tokens) { url(url).get() }
            o.optJSONArray("files")?.let { a -> (0 until a.length()).mapTo(out, a::getJSONObject) }
            page = o.optString("nextPageToken").ifBlank { null }
        } while (page != null)
        return out
    }

    /** Photo file name on the phone -> Drive file IDs. */
    private suspend fun remotePhotos(tokens: TokenProvider): Map<String, List<String>> =
        files(tokens, "appProperties has { key='$KIND' and value='photo' }")
            .groupBy({ it.optJSONObject("appProperties")?.optString("photo") ?: "" }, { it.getString("id") })

    private suspend fun folder(tokens: TokenProvider): String =
        files(tokens, "appProperties has { key='$KIND' and value='folder' }").firstOrNull()?.getString("id")
            ?: create(tokens, JSONObject()
                .put("name", FOLDER_NAME)
                .put("mimeType", "application/vnd.google-apps.folder")
                .put("appProperties", JSONObject().put(KIND, "folder")))

    private suspend fun createSheet(tokens: TokenProvider, folder: String): String =
        create(tokens, JSONObject()
            .put("name", FOLDER_NAME)
            .put("mimeType", "application/vnd.google-apps.spreadsheet")
            .put("parents", JSONArray().put(folder))
            .put("appProperties", JSONObject().put(KIND, "sheet").put("installId", installId).put("plants", "0")))

    private suspend fun create(tokens: TokenProvider, meta: JSONObject): String =
        callJson(tokens) { url("$driveBase/drive/v3/files?fields=id").post(meta.body()) }.getString("id")

    private suspend fun uploadPhoto(tokens: TokenProvider, folder: String, name: String, plantName: String) {
        val meta = JSONObject()
            .put("name", "${plantName.shortName()} ${LocalDate.now()}.jpg")
            .put("mimeType", "image/jpeg")
            .put("parents", JSONArray().put(folder))
            .put("appProperties", JSONObject().put(KIND, "photo").put("photo", name))
        val body = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(meta.body())
            .addPart(photos.read(name).toRequestBody("image/jpeg".toMediaType()))
            .build()
        call(tokens) { url("$driveBase/upload/drive/v3/files?uploadType=multipart&fields=id").post(body) }
    }

    private suspend fun setProperties(tokens: TokenProvider, id: String, props: JSONObject) {
        call(tokens) { url("$driveBase/drive/v3/files/$id?fields=id").patch(JSONObject().put("appProperties", props).body()) }
    }

    private suspend fun trash(tokens: TokenProvider, id: String) {
        call(tokens) { url("$driveBase/drive/v3/files/$id?fields=id").patch(JSONObject().put("trashed", true).body()) }
    }

    // ---- Sheets ----

    private suspend fun plantTab(tokens: TokenProvider, sheetId: String): Pair<String, Int> {
        val o = callJson(tokens) { url("$sheetsBase/v4/spreadsheets/$sheetId?fields=sheets.properties(sheetId,title)").get() }
        val tabs = o.getJSONArray("sheets").let { a -> (0 until a.length()).map { a.getJSONObject(it).getJSONObject("properties") } }
        // Tab 0 is the one created with the spreadsheet, even if the user has since added or moved tabs.
        val p = tabs.firstOrNull { it.optInt("sheetId", 0) == 0 } ?: tabs.first()
        return p.getString("title") to p.optInt("sheetId", 0)
    }

    /** Replaces the whole tab in one request, so a lost connection can't leave it half written. */
    private suspend fun writeSheet(tokens: TokenProvider, sheetId: String, plants: List<Plant>) {
        val (_, tab) = plantTab(tokens, sheetId)
        val width = PlantTable.HEADER.size
        val rows = JSONArray().put(JSONObject().put("values", JSONArray(PlantTable.HEADER.map {
            JSONObject().put("userEnteredValue", JSONObject().put("stringValue", it))
                .put("userEnteredFormat", JSONObject().put("textFormat", JSONObject().put("bold", true)))
        })))
        plants.forEach { p -> rows.put(JSONObject().put("values", JSONArray(PlantTable.row(p).map(::cell)))) }

        val requests = JSONArray()
            .put(JSONObject().put("updateSheetProperties", JSONObject()
                .put("properties", JSONObject().put("sheetId", tab).put("gridProperties", JSONObject()
                    .put("rowCount", plants.size + 1 + SPARE_ROWS).put("columnCount", width).put("frozenRowCount", 1)))
                .put("fields", "gridProperties(rowCount,columnCount,frozenRowCount)")))
            .put(JSONObject().put("updateCells", JSONObject()
                .put("range", JSONObject().put("sheetId", tab)) // the whole tab: cells not listed are cleared
                .put("rows", rows)
                .put("fields", "userEnteredValue,userEnteredFormat(numberFormat,textFormat)")))
        call(tokens) {
            url("$sheetsBase/v4/spreadsheets/$sheetId:batchUpdate").post(JSONObject().put("requests", requests).body())
        }
    }

    /** Typed cells: text is never interpreted as a formula. */
    private fun cell(v: Any?): JSONObject = when (v) {
        null -> JSONObject()
        is LocalDate -> JSONObject()
            .put("userEnteredValue", JSONObject().put("numberValue", ChronoUnit.DAYS.between(LocalDate.of(1899, 12, 30), v)))
            .put("userEnteredFormat", JSONObject().put("numberFormat", JSONObject().put("type", "DATE").put("pattern", "yyyy-mm-dd")))
        is Number -> JSONObject().put("userEnteredValue", JSONObject().put("numberValue", v))
        else -> JSONObject().put("userEnteredValue", JSONObject().put("stringValue", v.toString().take(MAX_CELL)))
    }

    // ---- HTTP ----

    private fun JSONObject.body(): RequestBody = toString().toRequestBody(json)

    private suspend fun callJson(tokens: TokenProvider, build: Request.Builder.() -> Request.Builder) =
        JSONObject(call(tokens, build).decodeToString())

    /** Runs a request, refreshing the OAuth token once if Google rejects it. */
    private suspend fun call(tokens: TokenProvider, request: Request.Builder.() -> Request.Builder): ByteArray {
        var token = tokens.accessToken(forceRefresh = false)
        for (attempt in 0..1) {
            val (code, bytes) = withContext(Dispatchers.IO) {
                try {
                    http.newCall(Request.Builder().request().header("Authorization", "Bearer $token").build()).execute()
                        .use { it.code to (it.body?.bytes() ?: ByteArray(0)) }
                } catch (e: IOException) {
                    throw GoogleException("Couldn't reach Google. Check your connection.", e)
                }
            }
            if (code in 200..299) return bytes
            val text = bytes.decodeToString()
            val scopeMissing = code == 403 && "insufficient" in text.lowercase()
            if ((code == 401 || scopeMissing) && attempt == 0) {
                token = tokens.accessToken(forceRefresh = true)
                continue
            }
            val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault(text.take(200))
            throw when {
                code == 401 || scopeMissing -> NeedsAttentionException("Google needs you to sign in again. Open Settings and tap Back up now.")
                "storageQuotaExceeded" in text -> NeedsAttentionException("Your Google storage is full, so the backup couldn't finish.")
                else -> GoogleException("Google error $code: $msg")
            }
        }
        throw GoogleException("Not signed in to Google")
    }

    companion object {
        const val FOLDER_NAME = "Plant Care Backup"
        private const val KIND = "plantCare"
        private const val SPARE_ROWS = 20
        private const val MAX_CELL = 49_000 // Sheets allows 50,000 characters per cell

        /** One Google operation at a time, whether started from the screen or in the background. */
        private val lock = Mutex()
    }
}
