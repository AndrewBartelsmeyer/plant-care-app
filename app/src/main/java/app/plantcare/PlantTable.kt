package app.plantcare

import java.io.IOException
import java.time.LocalDate
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

/** A problem with a file or spreadsheet being imported, worded for the user. */
class ImportException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Plants as rows of a table: used for CSV files and the Google Sheets backup. Reading finds
 * columns by their header, so it copes with reordered columns and with people's own sheets.
 */
object PlantTable {
    val HEADER = listOf(
        "Plant", "Room", "Pot details", "Last watered", "Water instructions", "Water interval (days)",
        "Fertilizer instructions", "Last fertilized", "Fertilizer interval (days)", "Plant ID", "Photo file",
    )

    /** Cells are String, Int, LocalDate or null, in [HEADER] order. */
    fun row(p: Plant): List<Any?> = listOf(
        p.name, p.room.ifBlank { null }, p.potDetails.ifBlank { null }, p.lastWatered, p.waterInstructions.ifBlank { null }, p.waterIntervalDays,
        p.fertilizerInstructions.ifBlank { null }, p.lastFertilized, p.fertilizerIntervalDays, p.id, p.photo.ifBlank { null },
    )

    private class Columns(header: List<String>) {
        private val h = header.map { it.trim().lowercase() }
        private fun find(vararg tests: (String) -> Boolean): Int? =
            tests.firstNotNullOfOrNull { t -> h.indexOfFirst(t).takeIf { it >= 0 } }
        private fun fert(s: String) = s.startsWith("fertili") || s.startsWith("fert ")
        private fun every(s: String) = "interval" in s || "frequency" in s || "every" in s

        val id = find({ it == "plant id" })
        val photoFile = find({ it == "photo file" })
        val name = find({ it == "plant" }, { it == "name" }, { it.startsWith("plant") && it != "plant id" })
        val room = find({ it == "room" }, { "room" in it || "location" in it })
        val pot = find({ it.startsWith("pot") })
        val lastWatered = find({ "last water" in it })
        val water = find({ "water" in it && "instruction" in it })
        val waterEvery = find({ "water" in it && every(it) })
        val fertilizer = find({ fert(it) && "instruction" in it })
        val lastFertilized = find({ "last fertili" in it })
        val fertilizerEvery = find({ fert(it) && every(it) })
    }

    /** Cells may be text or numbers (Google Sheets sends dates as day numbers). */
    fun parse(rows: List<List<Any?>>, locale: Locale = Locale.getDefault()): List<Plant> {
        // Allow a title row or two above the header.
        val headerAt = rows.take(5).indexOfFirst { r -> Columns(r.map { it?.toString() ?: "" }).name != null }
        if (headerAt < 0) throw ImportException("Couldn't find a \"Plant\" column. The first row must hold column names, including \"Plant\".")
        val c = Columns(rows[headerAt].map { it?.toString() ?: "" })
        val body = rows.drop(headerAt + 1)
        val dayFirst = isDayFirst(body.flatMap { listOf(it.text(c.lastWatered), it.text(c.lastFertilized)) }, locale)

        val seen = mutableSetOf<String>()
        return body.mapNotNull { r ->
            val name = r.text(c.name)
            if (name.isEmpty()) return@mapNotNull null
            // A row copied in the spreadsheet repeats its ID; give the copy its own.
            val id = r.text(c.id).takeIf { ID.matches(it) && seen.add(it) } ?: UUID.randomUUID().toString()
            Plant(
                id = id,
                name = name,
                room = r.text(c.room),
                lastWatered = r.date(c.lastWatered, dayFirst),
                waterInstructions = r.text(c.water),
                waterIntervalDays = r.days(c.waterEvery),
                fertilizerInstructions = r.text(c.fertilizer),
                lastFertilized = r.date(c.lastFertilized, dayFirst),
                fertilizerIntervalDays = r.days(c.fertilizerEvery),
                photo = r.text(c.photoFile).takeIf(PhotoStore::isValidName) ?: "",
                potDetails = r.text(c.pot),
            )
        }
    }

    private val ID = Regex("[A-Za-z0-9-]{8,64}")
    private val SHEETS_EPOCH: LocalDate = LocalDate.of(1899, 12, 30)
    private val SLASHED = Regex("""(\d{1,2})[/.\-](\d{1,2})[/.\-](\d{4}|\d{2})""")

    private fun List<Any?>.text(i: Int?): String {
        val v = if (i == null) null else getOrNull(i)
        return when (v) {
            null -> ""
            is Number -> if (v.toDouble() % 1.0 == 0.0) v.toLong().toString() else v.toString()
            else -> v.toString().trim()
        }
    }

    private fun List<Any?>.days(i: Int?): Int? =
        Regex("""\d+""").find(text(i))?.value?.toIntOrNull()?.takeIf { it in 1..3650 }

    private fun List<Any?>.date(i: Int?, dayFirst: Boolean): LocalDate? {
        val v = if (i == null) null else getOrNull(i)
        if (v is Number) return v.toLong().takeIf { it in 1..100_000 }?.let(SHEETS_EPOCH::plusDays)
        return parseDate(text(i), dayFirst)
    }

    fun parseDate(s: String, dayFirst: Boolean): LocalDate? {
        runCatching { return LocalDate.parse(s) }
        SLASHED.matchEntire(s)?.destructured?.let { (a, b, y) ->
            val year = y.toInt().let { if (it < 100) 2000 + it else it }
            val (day, month) = if (dayFirst) a.toInt() to b.toInt() else b.toInt() to a.toInt()
            return runCatching { LocalDate.of(year, month, day) }.getOrNull()
        }
        return LONG_DATES.firstNotNullOfOrNull { f -> runCatching { LocalDate.parse(s, f) }.getOrNull() }
    }

    private val LONG_DATES = listOf("MMM d, yyyy", "MMMM d, yyyy", "d MMM yyyy", "d MMMM yyyy").map {
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(it).toFormatter(Locale.ENGLISH)
    }

    /** Is 3/4 the 3rd of April? Decided by any date in the file that can only be read one way, else by the phone's region. */
    fun isDayFirst(dates: List<String>, locale: Locale): Boolean {
        dates.forEach { s ->
            val (a, b) = SLASHED.matchEntire(s)?.destructured ?: return@forEach
            if (a.toInt() > 12) return true
            if (b.toInt() > 12) return false
        }
        val pattern = DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.SHORT, null, IsoChronology.INSTANCE, locale)
        return pattern.indexOf('d') in 0 until pattern.indexOf('M')
    }

    // ---- CSV ----

    fun toCsv(plants: List<Plant>): String = buildString {
        append('\uFEFF') // so Excel reads accents correctly
        (listOf<List<Any?>>(HEADER) + plants.map(::row)).forEach { r ->
            append(r.joinToString(",") { csvCell(it) }).append("\r\n")
        }
    }

    private fun csvCell(v: Any?): String {
        var s = when (v) {
            null -> return ""
            is LocalDate -> DateTimeFormatter.ISO_LOCAL_DATE.format(v)
            is Number -> return v.toString()
            else -> v.toString()
        }
        // Spreadsheets run text starting with these as a formula; a leading ' prevents it.
        if (s.isNotEmpty() && s[0] in "=+-@") s = "'$s"
        return if (s.any { it in ",\"\r\n" }) "\"${s.replace("\"", "\"\"")}\"" else s
    }

    fun fromCsv(text: String, locale: Locale = Locale.getDefault()): List<Plant> {
        val rows = csvRows(text.removePrefix("\uFEFF"))
        return parse(rows.map { r -> r.map { if (it.length > 1 && it[0] == '\'' && it[1] in "=+-@") it.drop(1) else it } }, locale)
    }

    /** Handles quotes, line breaks inside quotes, and comma, semicolon or tab separators. */
    internal fun csvRows(text: String): List<List<String>> {
        val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() } ?: return emptyList()
        val sep = listOf(',', ';', '\t').maxBy { c -> firstLine.count { it == c } }
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        fun endCell() { row.add(cell.toString()); cell.clear() }
        fun endRow() { endCell(); if (row.any { it.isNotBlank() }) rows.add(row); row = mutableListOf() }
        while (i < text.length) {
            val ch = text[i]
            when {
                quoted && ch == '"' && text.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
                ch == '"' && (quoted || cell.isEmpty()) -> quoted = !quoted
                quoted -> cell.append(ch)
                ch == sep -> endCell()
                ch == '\n' -> endRow()
                ch == '\r' -> if (text.getOrNull(i + 1) != '\n') endRow()
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }
}
