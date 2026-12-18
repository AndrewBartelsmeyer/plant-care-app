package app.plantcare

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/** Supplies a Google OAuth access token with the spreadsheets scope. */
fun interface TokenProvider {
    suspend fun accessToken(forceRefresh: Boolean): String
}

class SheetsException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Where each field lives in the sheet, found by matching header names so the app keeps
 * working if columns are reordered. Indices are 0-based; null = column not present.
 */
data class ColumnMap(
    val name: Int,
    val room: Int?,
    val lastWatered: Int?,
    val daysSinceWater: Int?,
    val waterInstructions: Int?,
    val waterInterval: Int?,
    val fertilizerInstructions: Int?,
    val lastFertilized: Int?,
    val fertilizerInterval: Int?,
    val photo: Int?,
    val potDetails: Int?,
    /** First column with no header and no data in any row (where a new column can go). */
    val firstFreeColumn: Int,
) {
    companion object {
        fun fromHeader(header: List<String>, rows: List<List<Any?>>): ColumnMap {
            val h = header.map { it.trim().lowercase() }
            fun find(vararg predicates: (String) -> Boolean): Int? =
                predicates.firstNotNullOfOrNull { p -> h.indexOfFirst(p).takeIf { it >= 0 } }

            val fert = { s: String -> s.startsWith("fertiliz") || s.startsWith("fertilis") || s.startsWith("fert ") }
            val name = find({ it == "plant" }, { it == "name" }, { it.startsWith("plant") })
                ?: throw SheetsException("Couldn't find a \"Plant\" column in the header row")
            val widest = maxOf(header.size, rows.maxOfOrNull { it.size } ?: 0)
            return ColumnMap(
                name = name,
                room = find({ it == "room" }, { it.contains("room") || it.contains("location") }),
                lastWatered = find({ it.contains("last water") }),
                daysSinceWater = find({ it.contains("days since") && it.contains("water") }),
                waterInstructions = find({ it.contains("water") && it.contains("instruction") }),
                waterInterval = find({ it.contains("water") && (it.contains("interval") || it.contains("frequency")) }),
                fertilizerInstructions = find({ fert(it) && it.contains("instruction") }),
                lastFertilized = find({ it.contains("last fertili") }),
                fertilizerInterval = find({ fert(it) && (it.contains("interval") || it.contains("frequency")) }),
                photo = find({ it.startsWith("photo") || it.startsWith("picture") || it == "image" }),
                potDetails = find({ it.startsWith("pot") }),
                firstFreeColumn = widest,
            )
        }
    }
}

data class SheetSnapshot(
    val plants: List<Plant>,
    val columns: ColumnMap,
    /** 1-based number of the last row that has any data (header = 1). */
    val lastUsedRow: Int,
)

/** The editable fields of a plant (used for adding and editing). */
data class PlantFields(
    val name: String,
    val room: String,
    val lastWatered: LocalDate?,
    val waterInstructions: String,
    val waterIntervalDays: Int?,
    val fertilizerInstructions: String,
    val lastFertilized: LocalDate?,
    val fertilizerIntervalDays: Int?,
    val potDetails: String = "",
)

/**
 * Talks to the Google Sheets REST API (v4). The sheet is the source of truth: every read
 * goes to the sheet, and every write goes straight to it, so edits made in the Sheets UI
 * and in the app both show up everywhere after a refresh.
 */
class SheetsRepository(
    private val spreadsheetId: String,
    private val sheetName: String,
    private val tokens: TokenProvider,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val base = "https://sheets.googleapis.com/v4/spreadsheets/$spreadsheetId"
    private val json = "application/json; charset=utf-8".toMediaType()

    suspend fun load(): SheetSnapshot = withContext(Dispatchers.IO) {
        val url = "$base/values/${a1("A1:ZZ")}".toHttpUrl().newBuilder()
            .addQueryParameter("valueRenderOption", "UNFORMATTED_VALUE")
            .addQueryParameter("dateTimeRenderOption", "SERIAL_NUMBER")
            .addQueryParameter("majorDimension", "ROWS")
            .build()
        val body = execute { Request.Builder().url(url).header("Authorization", "Bearer $it").get().build() }
        val values = body.optJSONArray("values") ?: JSONArray()
        val rows: List<List<Any?>> = (0 until values.length()).map { i ->
            val r = values.getJSONArray(i)
            (0 until r.length()).map { j -> r.opt(j).takeUnless { it == JSONObject.NULL } }
        }
        if (rows.isEmpty()) throw SheetsException("The \"$sheetName\" tab is empty")
        val header = rows.first().map { it?.toString() ?: "" }
        val cols = ColumnMap.fromHeader(header, rows)

        var lastUsed = 1
        val plants = rows.drop(1).mapIndexedNotNull { idx, r ->
            val rowNumber = idx + 2
            if (r.any { it != null && it.toString().isNotBlank() }) lastUsed = rowNumber
            val name = r.str(cols.name)
            if (name.isBlank()) return@mapIndexedNotNull null
            Plant(
                row = rowNumber,
                name = name.trim(),
                room = r.str(cols.room).trim(),
                lastWatered = r.date(cols.lastWatered),
                waterInstructions = r.str(cols.waterInstructions).trim(),
                waterIntervalDays = r.int(cols.waterInterval),
                fertilizerInstructions = r.str(cols.fertilizerInstructions).trim(),
                lastFertilized = r.date(cols.lastFertilized),
                fertilizerIntervalDays = r.int(cols.fertilizerInterval),
                photo = r.str(cols.photo).trim(),
                potDetails = r.str(cols.potDetails).trim(),
            )
        }
        SheetSnapshot(plants, cols, lastUsed)
    }

    /**
     * Set a date cell for [plant]. Before writing, re-reads the plant's name cell to make sure
     * the row hasn't moved (e.g. someone sorted or inserted rows in the sheet); if it has,
     * the plant is located again by name. Returns the row actually written.
     */
    suspend fun setDate(plant: Plant, columns: ColumnMap, column: Int, date: LocalDate?): Int {
        val row = resolveRow(plant, columns)
        writeCell(row, column, date?.let { ISO.format(it) } ?: "")
        return row
    }

    /** Writes only the fields that differ between [plant] and [fields]. Returns the row written. */
    suspend fun updatePlant(plant: Plant, columns: ColumnMap, fields: PlantFields): Int {
        val c = columns
        val old = plant.toFields()
        val cells = mutableMapOf<Int, String>()
        fun text(col: Int?, before: String, after: String) {
            if (col != null && before.trim() != after.trim()) cells[col] = after.safeText() ?: ""
        }
        fun num(col: Int?, before: Int?, after: Int?) {
            if (col != null && before != after) cells[col] = after?.toString() ?: ""
        }
        fun date(col: Int?, before: LocalDate?, after: LocalDate?) {
            if (col != null && before != after) cells[col] = after?.let { ISO.format(it) } ?: ""
        }
        text(c.name, old.name, fields.name)
        text(c.room, old.room, fields.room)
        date(c.lastWatered, old.lastWatered, fields.lastWatered)
        text(c.waterInstructions, old.waterInstructions, fields.waterInstructions)
        num(c.waterInterval, old.waterIntervalDays, fields.waterIntervalDays)
        text(c.fertilizerInstructions, old.fertilizerInstructions, fields.fertilizerInstructions)
        date(c.lastFertilized, old.lastFertilized, fields.lastFertilized)
        num(c.fertilizerInterval, old.fertilizerIntervalDays, fields.fertilizerIntervalDays)
        text(c.potDetails, old.potDetails, fields.potDetails)
        if (cells.isEmpty()) return plant.row
        return updateCells(plant, columns, cells)
    }

    /** Sets the plant's Photo cell to [link] ("" clears it), adding a "Photo" column if needed. */
    suspend fun setPhoto(plant: Plant, link: String): Int {
        var columns = load().columns
        val col = columns.photo ?: run {
            val free = columns.firstFreeColumn
            writeCell(1, free, "Photo")
            columns = columns.copy(photo = free)
            free
        }
        return updateCells(plant, columns, mapOf(col to link))
    }

    /** Writes several cells on the plant's row in one request, after verifying the row. */
    private suspend fun updateCells(plant: Plant, columns: ColumnMap, cells: Map<Int, String>): Int {
        val row = resolveRow(plant, columns)
        val data = JSONArray()
        cells.forEach { (col, v) ->
            data.put(JSONObject()
                .put("range", a1("${colLetter(col)}$row"))
                .put("majorDimension", "ROWS")
                .put("values", JSONArray().put(JSONArray().put(v))))
        }
        batchUpdate(data)
        return row
    }

    /** Appends a new plant in the first empty row, following the sheet's existing layout. */
    suspend fun addPlant(p: PlantFields): Int {
        val snap = load()
        val c = snap.columns
        val row = snap.lastUsedRow + 1
        val width = listOfNotNull(
            c.name, c.room, c.lastWatered, c.daysSinceWater, c.waterInstructions,
            c.waterInterval, c.fertilizerInstructions, c.lastFertilized, c.fertilizerInterval, c.potDetails,
        ).max() + 1
        val cells = MutableList<Any?>(width) { null }
        fun put(col: Int?, v: Any?) { if (col != null && v != null) cells[col] = v }
        put(c.name, p.name.safeText())
        put(c.room, p.room.safeText())
        put(c.lastWatered, p.lastWatered?.let { ISO.format(it) })
        if (c.daysSinceWater != null && c.lastWatered != null) {
            put(c.daysSinceWater, "=DAYS(NOW(),${colLetter(c.lastWatered)}$row)")
        }
        put(c.waterInstructions, p.waterInstructions.safeText())
        put(c.waterInterval, p.waterIntervalDays)
        put(c.fertilizerInstructions, p.fertilizerInstructions.safeText())
        put(c.lastFertilized, p.lastFertilized?.let { ISO.format(it) })
        put(c.fertilizerInterval, p.fertilizerIntervalDays)
        put(c.potDetails, p.potDetails.safeText())

        // Write only the non-empty cells so nothing else on the row is touched.
        val data = JSONArray()
        cells.forEachIndexed { col, v ->
            if (v != null) {
                data.put(JSONObject()
                    .put("range", a1("${colLetter(col)}$row"))
                    .put("majorDimension", "ROWS")
                    .put("values", JSONArray().put(JSONArray().put(v))))
            }
        }
        batchUpdate(data)
        return row
    }

    /** Adds a "Pot details" header in the first free column. Returns its index. */
    suspend fun addPotDetailsColumn(columns: ColumnMap): Int {
        val col = columns.firstFreeColumn
        writeCell(1, col, "Pot details")
        return col
    }

    /** Adds a "Fertilizer interval" header in the first free column. Returns its index. */
    suspend fun addFertilizerIntervalColumn(columns: ColumnMap): Int {
        val col = columns.firstFreeColumn
        writeCell(1, col, "Fertilizer interval")
        return col
    }

    // ---- internals ----

    private suspend fun resolveRow(plant: Plant, columns: ColumnMap): Int {
        val current = withContext(Dispatchers.IO) {
            val url = "$base/values/${a1("${colLetter(columns.name)}${plant.row}")}".toHttpUrl()
            val body = execute { Request.Builder().url(url).header("Authorization", "Bearer $it").get().build() }
            body.optJSONArray("values")?.optJSONArray(0)?.optString(0)?.trim() ?: ""
        }
        if (current == plant.name) return plant.row
        val match = load().plants.firstOrNull { it.name == plant.name }
            ?: throw SheetsException("\"${plant.name}\" is no longer in the sheet. Pull to refresh.")
        return match.row
    }

    private suspend fun writeCell(row: Int, col: Int, value: String) = withContext(Dispatchers.IO) {
        val range = a1("${colLetter(col)}$row")
        val url = "$base/values/$range".toHttpUrl().newBuilder()
            .addQueryParameter("valueInputOption", "USER_ENTERED")
            .build()
        val payload = JSONObject()
            .put("range", range)
            .put("majorDimension", "ROWS")
            .put("values", JSONArray().put(JSONArray().put(value)))
            .toString()
        execute {
            Request.Builder().url(url).header("Authorization", "Bearer $it")
                .put(payload.toRequestBody(json)).build()
        }
    }

    private suspend fun batchUpdate(data: JSONArray) = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("valueInputOption", "USER_ENTERED")
            .put("data", data)
            .toString()
        execute {
            Request.Builder().url("$base/values:batchUpdate")
                .header("Authorization", "Bearer $it")
                .post(payload.toRequestBody(json)).build()
        }
    }

    /** Runs a request, refreshing the OAuth token once on 401. */
    private suspend fun execute(build: (token: String) -> Request): JSONObject {
        var token = tokens.accessToken(forceRefresh = false)
        repeat(2) { attempt ->
            val (code, text) = withContext(Dispatchers.IO) {
                http.newCall(build(token)).execute().use { it.code to (it.body?.string() ?: "") }
            }
            when {
                code in 200..299 -> return if (text.isBlank()) JSONObject() else JSONObject(text)
                code == 401 && attempt == 0 -> token = tokens.accessToken(forceRefresh = true)
                else -> {
                    val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }
                        .getOrDefault(text.take(200))
                    throw SheetsException(
                        when (code) {
                            403 -> "No access to the spreadsheet ($msg)"
                            404 -> "Spreadsheet or tab \"$sheetName\" not found ($msg)"
                            else -> "Sheets API error $code: $msg"
                        }
                    )
                }
            }
        }
        throw SheetsException("Not authorized with Google")
    }

    private fun a1(cells: String): String = "'${sheetName.replace("'", "''")}'!$cells"

    companion object {
        private val ISO: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
        private val SHEETS_EPOCH: LocalDate = LocalDate.of(1899, 12, 30)
        private val TEXT_DATE_FORMATS = listOf("M/d/yy", "M/d/yyyy", "yyyy-MM-dd", "M-d-yyyy")
            .map { DateTimeFormatter.ofPattern(it) }

        fun colLetter(index: Int): String {
            var n = index + 1
            val sb = StringBuilder()
            while (n > 0) {
                val rem = (n - 1) % 26
                sb.insert(0, ('A' + rem))
                n = (n - 1) / 26
            }
            return sb.toString()
        }

        private fun List<Any?>.cell(i: Int?): Any? = if (i == null) null else getOrNull(i)
        private fun List<Any?>.str(i: Int?): String = cell(i)?.toString() ?: ""

        private fun List<Any?>.int(i: Int?): Int? = when (val v = cell(i)) {
            is Number -> v.toInt()
            is String -> Regex("""\d+""").find(v)?.value?.toIntOrNull()
            else -> null
        }

        private fun List<Any?>.date(i: Int?): LocalDate? = when (val v = cell(i)) {
            is Number -> SHEETS_EPOCH.plusDays(v.toLong())
            is String -> v.trim().takeIf { it.isNotEmpty() }?.let { s ->
                TEXT_DATE_FORMATS.firstNotNullOfOrNull { f -> runCatching { LocalDate.parse(s, f) }.getOrNull() }
            }
            else -> null
        }

        /** Keep user text from being interpreted as a formula by USER_ENTERED. */
        private fun String.safeText(): String? {
            val t = trim()
            if (t.isEmpty()) return null
            return if (t.first() in "=+-@") "'$t" else t
        }
    }
}
