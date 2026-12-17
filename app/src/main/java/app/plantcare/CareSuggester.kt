package app.plantcare

import org.json.JSONObject

data class CareSuggestion(
    val name: String?,
    val waterInstructions: String?,
    val waterIntervalDays: Int?,
    val fertilizerInstructions: String?,
    val fertilizerIntervalDays: Int?,
)

class SuggestionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Suggests care values for a new plant. Implemented by Claude and Gemini. */
interface CareSuggester {
    /** Short name shown on the button, e.g. "Claude". */
    val displayName: String

    suspend fun suggest(plantName: String, room: String, examples: List<Plant>): CareSuggestion
}

/** The prompt and reply parsing shared by every provider, so they behave the same. */
object SuggestionPrompt {
    val SYSTEM = """
        You help maintain a list of houseplants and their care. Given a plant's common or botanical
        name, return care values for an indoor specimen as a single JSON object and nothing else:
        {
          "name": string,                 // tidy display name; add the botanical name in parentheses if known, e.g. "Snake plant (Dracaena trifasciata)"
          "waterInstructions": string,    // one or two short sentences: when to water, how much (oz or tbsp for the pot size typical of that plant), seasonal notes
          "waterIntervalDays": integer,   // typical days between waterings indoors
          "fertilizerInstructions": string, // short: how often, what kind/strength, which seasons
          "fertilizerIntervalDays": integer // days between feedings during the growing season, or null if it shouldn't be fertilized
        }
        Match the tone and length of any examples given. If the name is ambiguous, assume the most
        common houseplant by that name.
    """.trimIndent()

    fun user(name: String, room: String, examples: List<Plant>): String = buildString {
        if (examples.isNotEmpty()) appendLine("Here are some plants already in my list, as examples of the style I use:")
        examples.forEach { p ->
            val o = JSONObject()
                .put("name", p.name)
                .put("waterInstructions", p.waterInstructions)
                .put("waterIntervalDays", p.waterIntervalDays ?: JSONObject.NULL)
                .put("fertilizerInstructions", p.fertilizerInstructions)
                .put("fertilizerIntervalDays", p.fertilizerIntervalDays ?: JSONObject.NULL)
            appendLine(o.toString())
        }
        if (examples.isNotEmpty()) appendLine()
        append("New plant: \"").append(name).append("\"")
        if (room.isNotBlank()) append(" (it will live in: ").append(room).append(")")
        appendLine()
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
        )
    }
}
