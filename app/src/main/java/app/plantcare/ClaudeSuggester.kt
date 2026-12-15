package app.plantcare

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class CareSuggestion(
    val name: String?,
    val waterInstructions: String?,
    val waterIntervalDays: Int?,
    val fertilizerInstructions: String?,
    val fertilizerIntervalDays: Int?,
)

class SuggestionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Asks Claude Haiku (small and fast) for care values for a new plant, using a few of the
 * existing rows as examples so the suggestions match the sheet's style.
 */
class ClaudeSuggester(apiKey: String) {
    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .build()

    suspend fun suggest(plantName: String, room: String, examples: List<Plant>): CareSuggestion =
        withContext(Dispatchers.IO) {
            val params = MessageCreateParams.builder()
                .model(MODEL)
                .maxTokens(1024L)
                // Low effort keeps the response quick; this is a simple lookup.
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                .system(SYSTEM_PROMPT)
                .addUserMessage(buildPrompt(plantName, room, examples))
                .build()

            val response = try {
                client.messages().create(params)
            } catch (e: UnauthorizedException) {
                throw SuggestionException("Anthropic API key was rejected. Check it in Settings.", e)
            } catch (e: RateLimitException) {
                throw SuggestionException("Claude is rate limited right now; try again in a moment.", e)
            } catch (e: AnthropicServiceException) {
                throw SuggestionException("Claude API error: ${e.message}", e)
            } catch (e: AnthropicIoException) {
                throw SuggestionException("Couldn't reach Claude. Check your connection.", e)
            }

            if (response.stopReason().map { it.toString() }.orElse("") == "refusal") {
                throw SuggestionException("Claude declined to answer for this plant.")
            }
            val text = response.content()
                .mapNotNull { block -> block.text().orElse(null)?.text() }
                .joinToString("")
            parse(text)
        }

    private fun buildPrompt(name: String, room: String, examples: List<Plant>): String = buildString {
        appendLine("Here are some plants already in my care spreadsheet, as examples of the style I use:")
        examples.forEach { p ->
            val o = JSONObject()
                .put("name", p.name)
                .put("waterInstructions", p.waterInstructions)
                .put("waterIntervalDays", p.waterIntervalDays ?: JSONObject.NULL)
                .put("fertilizerInstructions", p.fertilizerInstructions)
                .put("fertilizerIntervalDays", p.fertilizerIntervalDays ?: JSONObject.NULL)
            appendLine(o.toString())
        }
        appendLine()
        append("New plant: \"").append(name).append("\"")
        if (room.isNotBlank()) append(" (it will live in: ").append(room).append(")")
        appendLine()
        append("Reply with the JSON object for this plant.")
    }

    private fun parse(text: String): CareSuggestion {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) throw SuggestionException("Claude's reply wasn't in the expected format.")
        val o = try {
            JSONObject(text.substring(start, end + 1))
        } catch (e: Exception) {
            throw SuggestionException("Claude's reply wasn't in the expected format.", e)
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

    companion object {
        const val MODEL = "claude-haiku-5-5"

        private val SYSTEM_PROMPT = """
            You help maintain a houseplant care spreadsheet. Given a plant's common or botanical
            name, return care values for an indoor specimen as a single JSON object and nothing else:
            {
              "name": string,                 // tidy display name; add the botanical name in parentheses if known, e.g. "Snake plant (Dracaena trifasciata)"
              "waterInstructions": string,    // one or two short sentences: when to water, how much (oz or tbsp for the pot size typical of that plant), seasonal notes
              "waterIntervalDays": integer,   // typical days between waterings indoors
              "fertilizerInstructions": string, // short: how often, what kind/strength, which seasons
              "fertilizerIntervalDays": integer // days between feedings during the growing season, or null if it shouldn't be fertilized
            }
            Match the tone and length of the examples. If the name is ambiguous, assume the most
            common houseplant by that name.
        """.trimIndent()
    }
}
