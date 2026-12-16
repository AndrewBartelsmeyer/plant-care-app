package app.plantcare

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Stores plant photos in the user's Google Drive, in a "Plant Care Photos" folder.
 * Uses the drive.file scope, so the app can only see files it created itself.
 * Downloaded photos are cached on the device.
 */
class DrivePhotos(private val context: Context, private val tokens: TokenProvider) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
    private val cacheDir = File(context.filesDir, "photos").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("drive", Context.MODE_PRIVATE)

    /** Uploads a JPEG and returns its Drive file ID. */
    suspend fun upload(jpeg: ByteArray, plantName: String): String {
        val folder = folderId()
        val meta = JSONObject()
            .put("name", "${plantName.shortName()} ${java.time.LocalDate.now()}.jpg")
            .put("mimeType", "image/jpeg")
            .put("parents", org.json.JSONArray().put(folder))
        val body = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(meta.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addPart(jpeg.toRequestBody("image/jpeg".toMediaType()))
            .build()
        val url = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id"
        val json = call { Request.Builder().url(url).header("Authorization", "Bearer $it").post(body).build() }
        val id = JSONObject(json.decodeToString()).getString("id")
        cacheFile(id).writeBytes(jpeg)
        return id
    }

    /** Returns the photo's bytes, from the device cache when possible. */
    suspend fun download(fileId: String): ByteArray {
        val cached = cacheFile(fileId)
        if (cached.exists()) return withContext(Dispatchers.IO) { cached.readBytes() }
        val url = "https://www.googleapis.com/drive/v3/files/$fileId?alt=media"
        val bytes = call { Request.Builder().url(url).header("Authorization", "Bearer $it").get().build() }
        withContext(Dispatchers.IO) { cached.writeBytes(bytes) }
        return bytes
    }

    /** Moves a replaced photo to the Drive trash (recoverable for 30 days). */
    suspend fun trash(fileId: String) {
        val url = "https://www.googleapis.com/drive/v3/files/$fileId"
        val body = """{"trashed":true}""".toRequestBody("application/json; charset=utf-8".toMediaType())
        runCatching {
            call { Request.Builder().url(url).header("Authorization", "Bearer $it").patch(body).build() }
        }
        cacheFile(fileId).delete()
    }

    private suspend fun folderId(): String {
        prefs.getString(KEY_FOLDER, null)?.let { return it }
        // Look for a folder this app created earlier (e.g. before a reinstall).
        val q = "name = '$FOLDER_NAME' and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
        val searchUrl = "https://www.googleapis.com/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("fields", "files(id)")
            .addQueryParameter("spaces", "drive")
            .build()
        val found = JSONObject(call {
            Request.Builder().url(searchUrl).header("Authorization", "Bearer $it").get().build()
        }.decodeToString()).optJSONArray("files")
        val id = if (found != null && found.length() > 0) {
            found.getJSONObject(0).getString("id")
        } else {
            val meta = JSONObject()
                .put("name", FOLDER_NAME)
                .put("mimeType", "application/vnd.google-apps.folder")
                .toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            JSONObject(call {
                Request.Builder().url("https://www.googleapis.com/drive/v3/files?fields=id")
                    .header("Authorization", "Bearer $it").post(meta).build()
            }.decodeToString()).getString("id")
        }
        prefs.edit().putString(KEY_FOLDER, id).apply()
        return id
    }

    private fun cacheFile(fileId: String) = File(cacheDir, "$fileId.jpg")

    /** Runs a request, refreshing the OAuth token once on 401. */
    private suspend fun call(build: (token: String) -> Request): ByteArray {
        var token = tokens.accessToken(forceRefresh = false)
        repeat(2) { attempt ->
            val result: Pair<Int, ByteArray> = withContext(Dispatchers.IO) {
                http.newCall(build(token)).execute().use { r: Response -> r.code to (r.body?.bytes() ?: ByteArray(0)) }
            }
            val (code, bytes) = result
            val scopeMissing = code == 403 && bytes.decodeToString().contains("insufficient", ignoreCase = true)
            when {
                code in 200..299 -> return bytes
                // 401: token expired. 403 "insufficient scopes": Drive access wasn't granted;
                // asking again shows Google's permission screen.
                (code == 401 || scopeMissing) && attempt == 0 -> token = tokens.accessToken(forceRefresh = true)
                else -> {
                    val text = bytes.decodeToString()
                    val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }
                        .getOrDefault(text.take(200))
                    if (code == 404) prefs.edit().remove(KEY_FOLDER).apply()
                    throw SheetsException(
                        if (scopeMissing)
                            "Plant Care doesn't have permission to use Google Drive. Try again, and on Google's permission screen tick the box for Drive files."
                        else if (code == 403 && msg.contains("Drive API", ignoreCase = true))
                            "The Google Drive API isn't enabled in your Cloud project ($msg)"
                        else "Google Drive error $code: $msg"
                    )
                }
            }
        }
        throw SheetsException("Not authorized with Google")
    }

    companion object {
        private const val FOLDER_NAME = "Plant Care Photos"
        private const val KEY_FOLDER = "folder_id"
        private const val MAX_SIDE = 1600

        fun linkFor(fileId: String) = "https://drive.google.com/file/d/$fileId/view"

        /** Reads an image, fixes its rotation, scales it to at most 1600px, and encodes JPEG. */
        suspend fun prepareJpeg(context: Context, uri: Uri): ByteArray = withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            if (longest <= 0) throw SheetsException("Couldn't read that image")
            var sample = 1
            while (longest / (sample * 2) >= MAX_SIDE) sample *= 2
            val decoded = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: throw SheetsException("Couldn't read that image")

            val orientation = resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
            val degrees = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(decoded.width, decoded.height))
            val matrix = Matrix().apply {
                postScale(scale, scale)
                postRotate(degrees)
            }
            val bitmap = if (scale < 1f || degrees != 0f) {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            } else decoded
            ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                out.toByteArray()
            }
        }
    }
}
