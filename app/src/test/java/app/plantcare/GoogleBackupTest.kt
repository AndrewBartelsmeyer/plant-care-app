package app.plantcare

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate

/** A stand-in for Drive and Sheets that keeps files in memory. */
private class FakeGoogle : Dispatcher() {
    class F(val meta: JSONObject, var bytes: ByteArray = ByteArray(0), var rows: JSONArray = JSONArray())
    val files = linkedMapOf<String, F>()
    var rejectNextToken = false
    var failDownloads = false

    private fun ok(o: JSONObject) = MockResponse().setBody(o.toString())
    fun live(kind: String) = files.filterValues {
        !it.meta.optBoolean("trashed") && it.meta.getJSONObject("appProperties").getString("plantCare") == kind
    }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        val path = url.encodedPath
        if (request.getHeader("Authorization")?.startsWith("Bearer ") != true || rejectNextToken) {
            rejectNextToken = false
            return MockResponse().setResponseCode(401)
        }
        return when {
            request.method == "GET" && path == "/drive/v3/files" -> {
                val kind = Regex("value='(\\w+)'").find(url.queryParameter("q")!!)!!.groupValues[1]
                ok(JSONObject().put("files", JSONArray(live(kind).map { (id, f) -> JSONObject(f.meta.toString()).put("id", id) })))
            }
            request.method == "POST" && path == "/drive/v3/files" -> create(JSONObject(request.body.readUtf8()))
            path == "/upload/drive/v3/files" -> {
                val raw = request.body.readByteArray()
                val text = String(raw, Charsets.ISO_8859_1)
                val meta = JSONObject(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1))
                val start = text.lastIndexOf("\r\n\r\n") + 4
                create(meta, raw.copyOfRange(start, text.indexOf("\r\n--", start)))
            }
            request.method == "PATCH" -> {
                val f = files.getValue(path.substringAfterLast('/'))
                val o = JSONObject(request.body.readUtf8())
                if (o.has("trashed")) f.meta.put("trashed", true)
                o.optJSONObject("appProperties")?.let { p -> p.keys().forEach { f.meta.getJSONObject("appProperties").put(it, p.get(it)) } }
                ok(JSONObject())
            }
            url.queryParameter("alt") == "media" ->
                if (failDownloads) MockResponse().setResponseCode(500)
                else MockResponse().setBody(Buffer().write(files.getValue(path.substringAfterLast('/')).bytes))
            path.endsWith(":batchUpdate") -> {
                val reqs = JSONObject(request.body.readUtf8()).getJSONArray("requests")
                val f = files.getValue(path.substringAfterLast('/').removeSuffix(":batchUpdate"))
                f.rows = reqs.getJSONObject(1).getJSONObject("updateCells").getJSONArray("rows")
                ok(JSONObject())
            }
            "/values/" in path -> {
                val f = files.getValue(url.pathSegments[2])
                assertEquals("'Sheet1'!A1:ZZ", url.pathSegments.last())
                ok(JSONObject().put("values", JSONArray((0 until f.rows.length()).map { i ->
                    val cells = f.rows.getJSONObject(i).getJSONArray("values")
                    JSONArray((0 until cells.length()).map { j ->
                        cells.getJSONObject(j).optJSONObject("userEnteredValue")?.let { it.get(it.keys().next()) } ?: ""
                    })
                })))
            }
            path.startsWith("/v4/spreadsheets/") -> ok(JSONObject("""{"sheets":[{"properties":{"title":"Sheet1"}}]}"""))
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun create(meta: JSONObject, bytes: ByteArray = ByteArray(0)): MockResponse {
        val id = "id${files.size}"
        files[id] = F(meta, bytes)
        return ok(JSONObject().put("id", id))
    }
}

@RunWith(RobolectricTestRunner::class)
class GoogleBackupTest {
    private val google = FakeGoogle()
    private val server = MockWebServer().apply { dispatcher = google; start() }
    private val photos = PhotoStore(ApplicationProvider.getApplicationContext<Context>())
    private val base = server.url("").toString().removeSuffix("/")
    private val phone = GoogleBackup(photos, "phone-1", base, base)
    private val otherPhone = GoogleBackup(photos, "phone-2", base, base)
    private val tokens = TokenProvider { "token" }
    private fun plant(id: String, photo: String = "") = Plant("plant-id-$id", "=Plant $id", "Den", LocalDate.of(2026, 1, 2),
        "Weekly", 7, "Monthly", null, 30, photo, "6 in terracotta")

    @After fun stop() = server.shutdown()

    @Test fun backsUpAndRestoresOnANewPhone() = runBlocking {
        assertNull(phone.find(tokens))
        val photo = photos.save(byteArrayOf(9, 8, 7))
        val plants = listOf(plant("a", photo), plant("b"))
        phone.backUp(tokens, plants, includePhotos = true)
        photos.deleteUnused(emptySet())

        val found = otherPhone.find(tokens)!!
        assertEquals(2, found.plantCount)
        assertEquals("phone-1", found.installId)
        val r = otherPhone.read(tokens, found)
        assertEquals(plants, r.plants)
        assertEquals(0, r.photosMissing)
        assertArrayEquals(byteArrayOf(9, 8, 7), photos.read(photo))
    }

    @Test fun secondBackupReusesFilesAndTrashesOldPhotos() = runBlocking {
        val old = photos.save(byteArrayOf(1)); val new = photos.save(byteArrayOf(2))
        phone.backUp(tokens, listOf(plant("a", old)), true)
        phone.backUp(tokens, listOf(plant("a", new)), true)
        assertEquals(1, google.live("sheet").size)
        assertEquals(1, google.live("folder").size)
        assertEquals(listOf(new), google.live("photo").values.map { it.meta.getJSONObject("appProperties").getString("photo") })
    }

    @Test fun keepsDrivePhotosMissingFromThisPhone() = runBlocking {
        val name = photos.save(byteArrayOf(1))
        phone.backUp(tokens, listOf(plant("a", name)), true)
        photos.deleteUnused(emptySet())
        phone.backUp(tokens, listOf(plant("a", name)), true)
        assertEquals(1, google.live("photo").size)
    }

    @Test fun wontOverwriteAnotherPhonesBackupUnlessTold() = runBlocking {
        phone.backUp(tokens, listOf(plant("a")), true)
        needsAttention { otherPhone.backUp(tokens, listOf(plant("b")), true) }
        assertEquals("plant-id-a", phone.read(tokens, phone.find(tokens)!!).plants.single().id)
        otherPhone.backUp(tokens, listOf(plant("b")), true, takeOver = true)
        assertEquals("plant-id-b", phone.read(tokens, phone.find(tokens)!!).plants.single().id)
        needsAttention { phone.backUp(tokens, listOf(plant("a")), true) }
    }

    @Test fun anEmptyPhoneWontWipeTheBackup() = runBlocking {
        phone.backUp(tokens, listOf(plant("a")), true)
        needsAttention { phone.backUp(tokens, emptyList(), true) }
        assertEquals(1, phone.find(tokens)!!.plantCount)
    }

    @Test fun failedPhotoDownloadKeepsThePlantAndCanBeRetried() = runBlocking {
        val name = photos.save(byteArrayOf(5))
        phone.backUp(tokens, listOf(plant("a", name)), true)
        photos.deleteUnused(emptySet())
        google.failDownloads = true
        val r = phone.read(tokens, phone.find(tokens)!!)
        assertEquals(1, r.photosMissing)
        assertEquals(name, r.plants.single().photo)
        google.failDownloads = false
        assertEquals(0, phone.read(tokens, phone.find(tokens)!!).photosMissing)
        assertTrue(photos.exists(name))
    }

    @Test fun refreshesAnExpiredToken() = runBlocking {
        google.rejectNextToken = true
        val asked = mutableListOf<Boolean>()
        phone.backUp({ force -> asked += force; "t" }, listOf(plant("a")), true)
        assertTrue(true in asked)
        assertEquals(1, phone.find(tokens)!!.plantCount)
    }

    private suspend fun needsAttention(block: suspend () -> Unit) {
        try { block() } catch (e: NeedsAttentionException) { return }
        fail("Should have asked the user")
    }
}
