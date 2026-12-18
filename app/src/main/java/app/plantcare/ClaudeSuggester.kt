package app.plantcare

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Base64

/** Claude Haiku (small and fast) via the Anthropic Java SDK. */
class ClaudeSuggester(apiKey: String, endpoint: String? = null) : CareSuggester {
    override val displayName = "Claude"

    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .apply { if (endpoint != null) baseUrl(endpoint) } // tests only
        .build()

    override suspend fun suggest(request: SuggestionRequest): CareSuggestion =
        withContext(Dispatchers.IO) {
            val params = MessageCreateParams.builder()
                .model(MODEL)
                .maxTokens(1024L)
                // Low effort keeps the response quick; this is a simple lookup.
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                .system(SuggestionPrompt.SYSTEM)
                .addUserMessageOfContentBlockParams(content(request))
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

    // The photo goes before the text, which is what Claude handles best.
    private fun content(r: SuggestionRequest): List<ContentBlockParam> = listOfNotNull(
        r.photo?.let {
            ContentBlockParam.ofImage(
                Base64ImageSource.builder()
                    .mediaType(Base64ImageSource.MediaType.IMAGE_JPEG)
                    .data(Base64.getEncoder().encodeToString(it))
                    .build()
            )
        },
        ContentBlockParam.ofText(SuggestionPrompt.user(r)),
    )

    companion object {
        const val MODEL = "claude-haiku-5-5"
    }
}
