package app.plantcare

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.LocalDate
import java.time.Month
import java.time.temporal.ChronoUnit

/** One plant, stored in [PlantDatabase]. */
@Entity(tableName = "plants")
data class Plant(
    /** Permanent ID (a UUID), the same on this phone and in every backup. */
    @PrimaryKey val id: String,
    val name: String,
    val room: String,
    val lastWatered: LocalDate?,
    val waterInstructions: String,
    val waterIntervalDays: Int?,
    val fertilizerInstructions: String,
    val lastFertilized: LocalDate?,
    /** Null = estimated from the instructions (see [FertilizerSchedule]). */
    val fertilizerIntervalDays: Int?,
    /** File name in [PhotoStore], or "" for no photo. */
    val photo: String = "",
    /** e.g. "6 in terracotta, drainage hole". Added in database version 2. */
    @ColumnInfo(defaultValue = "") val potDetails: String = "",
) {
    /** [photo], or null when there's no photo. */
    val photoFileId: String? get() = photo.ifBlank { null }

    fun toFields() = PlantFields(
        name, room, lastWatered, waterInstructions, waterIntervalDays,
        fertilizerInstructions, lastFertilized, fertilizerIntervalDays, potDetails,
    )

    fun daysSinceWatered(today: LocalDate = LocalDate.now()): Long? =
        lastWatered?.let { ChronoUnit.DAYS.between(it, today) }

    /**
     * Days past due for watering. Positive = overdue, 0 = due today, negative = not due yet.
     * Null when the plant has no last-watered date or no interval.
     */
    fun waterOverdueDays(today: LocalDate = LocalDate.now()): Long? {
        val since = daysSinceWatered(today) ?: return null
        val interval = waterIntervalDays ?: return null
        return since - interval
    }

    fun daysSinceFertilized(today: LocalDate = LocalDate.now()): Long? =
        lastFertilized?.let { ChronoUnit.DAYS.between(it, today) }

    val fertilizerSchedule: FertilizerSchedule
        get() = FertilizerSchedule.from(fertilizerIntervalDays, fertilizerInstructions)

    /** Fertilizer status for today, used for display and the "fertilizer need" sort. */
    fun fertilizerStatus(today: LocalDate = LocalDate.now()): FertilizerStatus {
        val schedule = fertilizerSchedule
        if (schedule.intervalDays == null && lastFertilized == null) return FertilizerStatus.NotTracked
        if (!schedule.isInSeason(today.month)) return FertilizerStatus.OffSeason
        val since = daysSinceFertilized(today) ?: return FertilizerStatus.NeverFertilized
        val interval = schedule.intervalDays ?: return FertilizerStatus.NoInterval(since)
        return FertilizerStatus.Scheduled(since - interval, schedule.intervalGuessed)
    }
}

sealed interface FertilizerStatus {
    /** Value used for sorting by fertilizer need: higher = needs it more. */
    val needScore: Long

    data class Scheduled(val overdueDays: Long, val intervalGuessed: Boolean) : FertilizerStatus {
        override val needScore get() = overdueDays
    }
    data object NeverFertilized : FertilizerStatus {
        override val needScore get() = 10_000L
    }
    data class NoInterval(val daysSince: Long) : FertilizerStatus {
        // Assume roughly monthly so these sort sensibly among scheduled plants.
        override val needScore get() = daysSince - 30
    }
    data object OffSeason : FertilizerStatus {
        override val needScore get() = -10_000L
    }
    data object NotTracked : FertilizerStatus {
        override val needScore get() = -20_000L
    }
}

/**
 * A fertilizer interval plus an optional growing season. The interval comes from the
 * plant's own interval when set; otherwise it's estimated from the free-text
 * instructions ("Monthly", "Every 1-2 months", "Once in spring + once in summer", ...).
 * The season is also read from the instructions ("spring & summer only", "May-September").
 */
data class FertilizerSchedule(
    val intervalDays: Int?,
    val intervalGuessed: Boolean,
    val activeMonths: Set<Month>?,
) {
    fun isInSeason(month: Month) = activeMonths?.contains(month) ?: true

    companion object {
        private val MONTHS = Month.entries.associateBy { it.name.lowercase().take(3) }

        fun from(explicitInterval: Int?, instructions: String): FertilizerSchedule {
            val text = instructions.lowercase()
            val guessed = if (explicitInterval == null) guessInterval(text) else null
            return FertilizerSchedule(
                intervalDays = explicitInterval ?: guessed,
                intervalGuessed = explicitInterval == null && guessed != null,
                activeMonths = guessSeason(text),
            )
        }

        private fun guessInterval(text: String): Int? {
            if (text.isBlank()) return null
            Regex("""every\s+(\d+)(?:\s*-\s*\d+)?\s+week""").find(text)?.let { return it.groupValues[1].toInt() * 7 }
            Regex("""every\s+(\d+)(?:\s*-\s*\d+)?\s+month""").find(text)?.let { return it.groupValues[1].toInt() * 30 }
            if ("biweekly" in text || "every other week" in text) return 14
            if ("weekly" in text) return 7
            if ("monthly" in text || "every month" in text) return 30
            if ("once in spring" in text || "twice a year" in text) return 90
            if ("quarterly" in text) return 90
            if ("yearly" in text || "annually" in text || "once a year" in text) return 365
            return null
        }

        private fun guessSeason(text: String): Set<Month>? {
            // Explicit month range like "May-September" or "Apr - Aug"
            val range = Regex("""\b([a-z]{3})[a-z]*\s*(?:-|–|to|through)\s*([a-z]{3})[a-z]*\b""").findAll(text)
                .mapNotNull { m ->
                    val a = MONTHS[m.groupValues[1]]
                    val b = MONTHS[m.groupValues[2]]
                    if (a != null && b != null) a to b else null
                }.firstOrNull()
            if (range != null) {
                val (start, end) = range
                val months = mutableSetOf<Month>()
                var m = start
                while (true) {
                    months += m
                    if (m == end) break
                    m = m.plus(1)
                }
                return months
            }
            val spring = "spring" in text
            val summer = "summer" in text
            val fall = "fall" in text || "autumn" in text
            if (spring || summer || fall) {
                val months = mutableSetOf<Month>()
                if (spring) months += setOf(Month.MARCH, Month.APRIL, Month.MAY)
                if (summer) months += setOf(Month.JUNE, Month.JULY, Month.AUGUST)
                if (fall) months += setOf(Month.SEPTEMBER, Month.OCTOBER, Month.NOVEMBER)
                // "spring & summer" -> growing season runs through early fall
                if (spring && summer && !fall) months += Month.SEPTEMBER
                return months
            }
            return null
        }
    }
}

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
) {
    /** These fields as a plant. [id] and [photo] aren't editable in the form. */
    fun toPlant(id: String, photo: String = "") = Plant(
        id, name.trim(), room.trim(), lastWatered, waterInstructions.trim(), waterIntervalDays,
        fertilizerInstructions.trim(), lastFertilized, fertilizerIntervalDays, photo, potDetails.trim(),
    )
}

/** "Emerald Queen Fern (Nephrolepsis Obliterata)" -> "Emerald Queen Fern" */
fun String.shortName(): String = substringBefore(" (").trim().ifEmpty { this }
