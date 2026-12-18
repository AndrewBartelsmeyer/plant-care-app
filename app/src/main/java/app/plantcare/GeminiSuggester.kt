package app.plantcare

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Gemini via the Generative Language REST API, with a key from Google AI Studio.
 * Sends the app's package name and signing-certificate SHA-1 so the key can be
 * restricted to this app in Google Cloud.
 */
class GeminiSuggester(
    context: Context,
    private val apiKey: String,
    private val model: String,
    /** Changed only by tests. */
    private val endpoint: String = "https://generativelanguage.googleapis.com",
) : CareSuggester {
    override val displayName = "Gemini"

    private val packageName = context.packageName
    private val certSha1 = signingCertSha1(context)
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    override suspend fun suggest(request: SuggestionRequest): CareSuggestion =
        withContext(Dispatchers.IO) {
            val parts = JSONArray()
            request.photo?.let {
                parts.put(JSONObject().put("inlineData", JSONObject()
                    .put("mimeType", "image/jpeg")
                    .put("data", android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP))))
            }
            parts.put(JSONObject().put("text", SuggestionPrompt.user(request)))
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", SuggestionPrompt.SYSTEM))))
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
                .toString()

            // Google's free models are sometimes overloaded (503). Retry a couple of times,
            // then try the lighter Flash-Lite model before giving up.
            val chosen = model.trim()
            val models = listOf(chosen) + listOf(FALLBACK_MODEL).filter { it != chosen }
            for (m in models) {
                for (attempt in 0..2) {
                    val (code, text) = post(m, body)
                    if (code == 503 || code == 500) {
                        if (attempt < 2) delay(1_000L + attempt * 2_000L)
                        continue
                    }
                    // The fallback model name may not exist; just report that Gemini is busy.
                    if (code == 404 && m != chosen) break
                    return@withContext handle(code, text, m)
                }
            }
            throw SuggestionException("Gemini is busy right now (Google's servers are overloaded). Try again in a minute, or switch to Claude in Settings.")
        }

    private fun post(model: String, body: String): Pair<Int, String> {
        val request = Request.Builder()
            .url("$endpoint/v1beta/models/$model:generateContent")
            .header("x-goog-api-key", apiKey.trim())
            .header("X-Android-Package", packageName)
            .apply { certSha1?.let { header("X-Android-Cert", it) } }
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return try {
            http.newCall(request).execute().use { it.code to (it.body?.string() ?: "") }
        } catch (e: IOException) {
            throw SuggestionException("Couldn't reach Gemini. Check your connection.", e)
        }
    }

    private fun handle(code: Int, text: String, model: String): CareSuggestion {
            if (code !in 200..299) {
                val err = runCatching { JSONObject(text).getJSONObject("error") }.getOrNull()
                val msg = err?.optString("message").orEmpty()
                val status = err?.optString("status").orEmpty()
                throw SuggestionException(
                    when {
                        code == 429 -> "Gemini's free-tier limit was reached; try again later."
                        code == 404 -> "Gemini model \"$model\" wasn't found. Check the model name in Settings."
                        msg.contains("API key not valid", true) || msg.contains("API_KEY_INVALID") ->
                            "Gemini API key was rejected. Check it in Settings."
                        code == 401 -> "Gemini didn't accept the key yet. New keys can take a minute to start working."
                        code == 403 || status == "PERMISSION_DENIED" ->
                            "Gemini refused the request: $msg (check the key's restrictions in Google Cloud)"
                        else -> "Gemini API error $code: ${msg.ifBlank { text.take(200) }}"
                    }
                )
            }

            val json = JSONObject(text)
            val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
            if (candidate == null) {
                val blocked = json.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty()
                throw SuggestionException(
                    if (blocked.isNotBlank()) "Gemini declined to answer for this plant." else "Gemini returned no answer."
                )
            }
            val reply = candidate.optJSONObject("content")?.optJSONArray("parts")?.let { parts ->
                (0 until parts.length()).joinToString("") { i ->
                    val p = parts.optJSONObject(i)
                    // Skip thought summaries if the model includes any.
                    if (p == null || p.optBoolean("thought", false)) "" else p.optString("text", "")
                }
            }.orEmpty()
            if (reply.isBlank() && candidate.optString("finishReason") == "SAFETY") {
                throw SuggestionException("Gemini declined to answer for this plant.")
            }
            return SuggestionPrompt.parse(reply, displayName)
    }

    companion object {
        /** A "latest" alias, so the app keeps working as Google releases new Flash models. */
        const val DEFAULT_MODEL = "gemini-flash-latest"

        /** Lighter model tried when the chosen one is overloaded. */
        const val FALLBACK_MODEL = "gemini-flash-lite-latest"

        /** SHA-1 of the app's signing certificate, as uppercase hex (what Google Cloud expects). */
        private fun signingCertSha1(context: Context): String? = runCatching {
            val pm = context.packageManager
            val signature = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                    .signingInfo?.apkContentsSigners?.firstOrNull()
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures?.firstOrNull()
            } ?: return@runCatching null
            MessageDigest.getInstance("SHA-1").digest(signature.toByteArray())
                .joinToString("") { "%02X".format(it) }
        }.getOrNull()
    }
}
