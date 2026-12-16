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

/** Claude Haiku (small and fast) via the Anthropic Java SDK. */
class ClaudeSuggester(apiKey: String) : CareSuggester {
    override val displayName = "Claude"

    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .build()

    override suspend fun suggest(plantName: String, room: String, examples: List<Plant>): CareSuggestion =
        withContext(Dispatchers.IO) {
            val params = MessageCreateParams.builder()
                .model(MODEL)
                .maxTokens(1024L)
                // Low effort keeps the response quick; this is a simple lookup.
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                .system(SuggestionPrompt.SYSTEM)
                .addUserMessage(SuggestionPrompt.user(plantName, room, examples))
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
            SuggestionPrompt.parse(text, displayName)
        }

    companion object {
        const val MODEL = "claude-haiku-5-5"
    }
}
