package app.plantcare

import android.content.Context

data class AppSettings(
    val spreadsheetId: String,
    val sheetName: String,
    val anthropicApiKey: String,
) {
    val isSheetConfigured get() = spreadsheetId.isNotBlank() && sheetName.isNotBlank()
}

/** Stored in app-private SharedPreferences (not readable by other apps; excluded from backup). */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load() = AppSettings(
        spreadsheetId = prefs.getString(KEY_SHEET_ID, "") ?: "",
        sheetName = prefs.getString(KEY_SHEET_NAME, "Plants") ?: "Plants",
        anthropicApiKey = prefs.getString(KEY_API_KEY, "") ?: "",
    )

    fun save(s: AppSettings) {
        prefs.edit()
            .putString(KEY_SHEET_ID, extractSpreadsheetId(s.spreadsheetId))
            .putString(KEY_SHEET_NAME, s.sheetName.trim())
            .putString(KEY_API_KEY, s.anthropicApiKey.trim())
            .apply()
    }

    companion object {
        private const val KEY_SHEET_ID = "spreadsheet_id"
        private const val KEY_SHEET_NAME = "sheet_name"
        private const val KEY_API_KEY = "anthropic_api_key"

        /** Accepts either a bare ID or a full docs.google.com URL. */
        fun extractSpreadsheetId(input: String): String {
            val t = input.trim()
            return Regex("""/spreadsheets/d/([a-zA-Z0-9_-]+)""").find(t)?.groupValues?.get(1) ?: t
        }
    }
}
