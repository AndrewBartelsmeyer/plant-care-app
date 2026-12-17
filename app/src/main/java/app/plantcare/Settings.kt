package app.plantcare

import android.content.Context

enum class AiProvider(val label: String) { CLAUDE("Claude"), GEMINI("Gemini") }

data class AppSettings(
    val anthropicApiKey: String = "",
    val aiProvider: AiProvider = AiProvider.GEMINI,
    val geminiApiKey: String = "",
    val geminiModel: String = GeminiSuggester.DEFAULT_MODEL,
) {
    /** The key for the chosen provider. */
    val activeAiKey: String
        get() = when (aiProvider) {
            AiProvider.CLAUDE -> anthropicApiKey
            AiProvider.GEMINI -> geminiApiKey
        }
}

/** App-private settings, excluded from Android's backup. API keys are encrypted. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secrets = SecretStore(prefs)

    fun load() = AppSettings(
        anthropicApiKey = secrets.get(KEY_CLAUDE),
        aiProvider = runCatching { AiProvider.valueOf(prefs.getString(KEY_PROVIDER, null) ?: "") }
            .getOrDefault(AiProvider.GEMINI),
        geminiApiKey = secrets.get(KEY_GEMINI),
        geminiModel = prefs.getString(KEY_GEMINI_MODEL, null)?.takeIf { it.isNotBlank() } ?: GeminiSuggester.DEFAULT_MODEL,
    )

    fun save(s: AppSettings) {
        secrets.put(KEY_CLAUDE, s.anthropicApiKey.trim())
        secrets.put(KEY_GEMINI, s.geminiApiKey.trim())
        prefs.edit()
            .putString(KEY_PROVIDER, s.aiProvider.name)
            .putString(KEY_GEMINI_MODEL, s.geminiModel.trim())
            .apply()
    }

    private companion object {
        const val KEY_CLAUDE = "anthropic_key_enc"
        const val KEY_GEMINI = "gemini_key_enc"
        const val KEY_PROVIDER = "ai_provider"
        const val KEY_GEMINI_MODEL = "gemini_model"
    }
}
