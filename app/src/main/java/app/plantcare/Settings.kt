package app.plantcare

import android.content.Context

enum class AiProvider(val label: String) { CLAUDE("Claude"), GEMINI("Gemini") }

data class AppSettings(
    val spreadsheetId: String,
    val sheetName: String,
    val anthropicApiKey: String,
    val aiProvider: AiProvider = AiProvider.CLAUDE,
    val geminiApiKey: String = "",
    val geminiModel: String = GeminiSuggester.DEFAULT_MODEL,
) {
    val isSheetConfigured get() = spreadsheetId.isNotBlank() && sheetName.isNotBlank()

    /** The key for the chosen provider. */
    val activeAiKey: String
        get() = when (aiProvider) {
            AiProvider.CLAUDE -> anthropicApiKey
            AiProvider.GEMINI -> geminiApiKey
        }
}

/** Stored in app-private SharedPreferences (not readable by other apps; excluded from backup). */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load() = AppSettings(
        spreadsheetId = prefs.getString(KEY_SHEET_ID, "") ?: "",
        sheetName = prefs.getString(KEY_SHEET_NAME, "Plants") ?: "Plants",
        anthropicApiKey = prefs.getString(KEY_API_KEY, "") ?: "",
        aiProvider = runCatching { AiProvider.valueOf(prefs.getString(KEY_PROVIDER, null) ?: "") }
            .getOrDefault(AiProvider.CLAUDE),
        geminiApiKey = prefs.getString(KEY_GEMINI_KEY, "") ?: "",
        geminiModel = prefs.getString(KEY_GEMINI_MODEL, null)?.takeIf { it.isNotBlank() } ?: GeminiSuggester.DEFAULT_MODEL,
    )

    fun save(s: AppSettings) {
        prefs.edit()
            .putString(KEY_SHEET_ID, extractSpreadsheetId(s.spreadsheetId))
            .putString(KEY_SHEET_NAME, s.sheetName.trim())
            .putString(KEY_API_KEY, s.anthropicApiKey.trim())
            .putString(KEY_PROVIDER, s.aiProvider.name)
            .putString(KEY_GEMINI_KEY, s.geminiApiKey.trim())
            .putString(KEY_GEMINI_MODEL, s.geminiModel.trim())
            .apply()
    }

    companion object {
        private const val KEY_SHEET_ID = "spreadsheet_id"
        private const val KEY_SHEET_NAME = "sheet_name"
        private const val KEY_API_KEY = "anthropic_api_key"
        private const val KEY_PROVIDER = "ai_provider"
        private const val KEY_GEMINI_KEY = "gemini_api_key"
        private const val KEY_GEMINI_MODEL = "gemini_model"

        /** Accepts either a bare ID or a full docs.google.com URL. */
        fun extractSpreadsheetId(input: String): String {
            val t = input.trim()
            return Regex("""/spreadsheets/d/([a-zA-Z0-9_-]+)""").find(t)?.groupValues?.get(1) ?: t
        }
    }
}
