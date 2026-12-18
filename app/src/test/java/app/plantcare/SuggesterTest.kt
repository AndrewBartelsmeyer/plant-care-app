package app.plantcare

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.util.Base64

/** Checks what's sent to Claude and Gemini, using a stand-in server. */
@RunWith(RobolectricTestRunner::class)
class SuggesterTest {
    private val server = MockWebServer().apply { start() }
    private val base = server.url("").toString().removeSuffix("/")
    private val photo = byteArrayOf(-1, -40, -1, 1, 2, 3) // contents don't matter here
    private val example = Plant("id-1", "Pothos", "Den", LocalDate.of(2026, 1, 1), "When dry", 7, "Monthly", null, 30,
        potDetails = "4 in plastic")
    private val reply = """{"name":"Fern (Nephrolepis)","waterInstructions":"Keep moist","waterIntervalDays":4,
        "fertilizerInstructions":"Monthly","fertilizerIntervalDays":30,"potDetails":"6 in clay pot"}"""

    @After fun stop() = server.shutdown()

    private fun request(photo: ByteArray?) = SuggestionRequest("Fern", "Bathroom", "6 in terracotta", photo, listOf(example))

    @Test fun claudeGetsPhotoThenText() = runBlocking {
        server.enqueue(MockResponse().setHeader("content-type", "application/json").setBody(JSONObject()
            .put("id", "msg_1").put("type", "message").put("role", "assistant").put("model", ClaudeSuggester.MODEL)
            .put("content", org.json.JSONArray().put(JSONObject().put("type", "text").put("text", reply)))
            .put("stop_reason", "end_turn").put("stop_sequence", JSONObject.NULL)
            .put("usage", JSONObject().put("input_tokens", 1).put("output_tokens", 1)).toString()))

        val s = ClaudeSuggester("test-key", base).suggest(request(photo))
        assertEquals(4, s.waterIntervalDays)
        assertEquals("6 in clay pot", s.potDetails)

        val sent = JSONObject(server.takeRequest().body.readUtf8())
        val content = sent.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        val image = content.getJSONObject(0)
        assertEquals("image", image.getString("type"))
        assertEquals("image/jpeg", image.getJSONObject("source").getString("media_type"))
        assertEquals(Base64.getEncoder().encodeToString(photo), image.getJSONObject("source").getString("data"))
        val text = content.getJSONObject(1).getString("text")
        assertTrue(text, "Pot: 6 in terracotta" in text && "photo of it is attached" in text && "4 in plastic" in text)
    }

    @Test fun claudeWithoutPhotoSendsOnlyText() = runBlocking {
        server.enqueue(MockResponse().setHeader("content-type", "application/json").setBody(
            """{"id":"m","type":"message","role":"assistant","model":"x","content":[{"type":"text","text":${JSONObject.quote(reply)}}],
               "stop_reason":"end_turn","stop_sequence":null,"usage":{"input_tokens":1,"output_tokens":1}}"""))
        ClaudeSuggester("test-key", base).suggest(request(null))
        val content = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals(1, content.length())
        assertFalse("attached" in content.getJSONObject(0).getString("text"))
    }

    @Test fun geminiGetsPhotoAsInlineData() = runBlocking {
        server.enqueue(MockResponse().setBody(JSONObject().put("candidates", org.json.JSONArray().put(
            JSONObject().put("content", JSONObject().put("parts", org.json.JSONArray().put(JSONObject().put("text", reply)))))).toString()))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val s = GeminiSuggester(context, "test-key", "gemini-test", base).suggest(request(photo))
        assertEquals("Fern (Nephrolepis)", s.name)

        val sent = server.takeRequest()
        assertEquals("/v1beta/models/gemini-test:generateContent", sent.path)
        val parts = JSONObject(sent.body.readUtf8()).getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        val inline = parts.getJSONObject(0).getJSONObject("inlineData")
        assertEquals("image/jpeg", inline.getString("mimeType"))
        assertEquals(Base64.getEncoder().encodeToString(photo), inline.getString("data"))
        assertTrue("Pot: 6 in terracotta" in parts.getJSONObject(1).getString("text"))
    }

    @Test fun photoAloneAsksToIdentify() {
        val text = SuggestionPrompt.user(SuggestionRequest("", "", "", photo, emptyList()))
        assertTrue(text, "Identify it" in text && "Pot:" !in text)
    }
}
