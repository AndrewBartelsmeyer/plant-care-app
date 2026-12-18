package app.plantcare

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.ByteArrayOutputStream

data class CareSuggestion(
    val name: String?,
    val waterInstructions: String?,
    val waterIntervalDays: Int?,
    val fertilizerInstructions: String?,
    val fertilizerIntervalDays: Int?,
    /** Only when a photo was sent and the pot shows in it. */
    val potDetails: String? = null,
)

class SuggestionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** What's known about the new plant. Needs a [name], a [photo], or both. */
class SuggestionRequest(
    val name: String,
    val room: String,
    val potDetails: String,
    /** A JPEG already made small by [SuggestionPrompt.shrinkPhoto], or null. */
    val photo: ByteArray?,
    /** A few of the user's plants, to copy their style. */
    val examples: List<Plant>,
)

/** Suggests care values for a new plant. Implemented by Claude and Gemini. */
interface CareSuggester {
    /** Short name shown on the button, e.g. "Claude". */
    val displayName: String

    suspend fun suggest(request: SuggestionRequest): CareSuggestion
}

/** The prompt and reply parsing shared by every provider, so they behave the same. */
object SuggestionPrompt {
    val SYSTEM = """
        You help someone look after their houseplants. Given a plant's name, a photo of it, or
        both, return care values for this indoor plant as a single JSON object and nothing else:
        {
          "name": string,                 // tidy display name; add the botanical name in parentheses if known, e.g. "Snake plant (Dracaena trifasciata)"
          "waterInstructions": string,    // one or two short sentences: when to water, how much (oz or tbsp for this pot), seasonal notes
          "waterIntervalDays": integer,   // typical days between waterings indoors
          "fertilizerInstructions": string, // short: how often, what kind/strength, which seasons
          "fertilizerIntervalDays": integer, // days between feedings during the growing season, or null if it shouldn't be fertilized
          "potDetails": string            // only if there's a photo and the pot shows in it: a short description such as "6 in plastic nursery pot, drainage holes"; otherwise null
        }
        Base the watering amount and frequency on the pot details when given (size, material,
        drainage), and on the photo when there is one (plant size, pot, soil, condition).
        If the photo and the name disagree, trust the name and mention nothing.
        Match the tone and length of any examples given. If the name is ambiguous, assume the
        most common houseplant by that name.
    """.trimIndent()

    fun user(r: SuggestionRequest): String = buildString {
        if (r.examples.isNotEmpty()) appendLine("Here are some of my plants, as examples of the style I use:")
        r.examples.forEach { p ->
            val o = JSONObject()
                .put("name", p.name)
                .put("waterInstructions", p.waterInstructions)
                .put("waterIntervalDays", p.waterIntervalDays ?: JSONObject.NULL)
                .put("fertilizerInstructions", p.fertilizerInstructions)
                .put("fertilizerIntervalDays", p.fertilizerIntervalDays ?: JSONObject.NULL)
            if (p.potDetails.isNotBlank()) o.put("potDetails", p.potDetails)
            appendLine(o.toString())
        }
        if (r.examples.isNotEmpty()) appendLine()
        if (r.name.isNotBlank()) appendLine("New plant: \"${r.name}\"")
        else appendLine("New plant: the one in the photo. Identify it as best you can.")
        if (r.room.isNotBlank()) appendLine("It will live in: ${r.room}")
        if (r.potDetails.isNotBlank()) appendLine("Pot: ${r.potDetails}")
        if (r.photo != null) appendLine("A photo of it is attached.")
        append("Reply with the JSON object for this plant.")
    }

    fun parse(text: String, provider: String): CareSuggestion {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        val bad = "$provider's reply wasn't in the expected format."
        if (start < 0 || end <= start) throw SuggestionException(bad)
        val o = try {
            JSONObject(text.substring(start, end + 1))
        } catch (e: Exception) {
            throw SuggestionException(bad, e)
        }
        fun str(k: String) = o.optString(k, "").trim().takeIf { it.isNotEmpty() && it != "null" }
        fun int(k: String) = if (o.isNull(k)) null else o.optDouble(k, Double.NaN).takeIf { !it.isNaN() }?.toInt()
        return CareSuggestion(
            name = str("name"),
            waterInstructions = str("waterInstructions"),
            waterIntervalDays = int("waterIntervalDays"),
            fertilizerInstructions = str("fertilizerInstructions"),
            fertilizerIntervalDays = int("fertilizerIntervalDays"),
            potDetails = str("potDetails"),
        )
    }

    /**
     * Shrinks a photo for sending to the AI. 1024 px on the long side is plenty to recognise
     * a plant and keeps each request small: about 1,000 input tokens, a fraction of a cent.
     */
    fun shrinkPhoto(jpeg: ByteArray, maxSide: Int = 1024): ByteArray {
        val full = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            ?: throw SuggestionException("Couldn't read the photo.")
        val scale = minOf(1f, maxSide.toFloat() / maxOf(full.width, full.height))
        val bitmap = if (scale < 1f) {
            Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true)
        } else full
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
            out.toByteArray()
        }
    }
}
