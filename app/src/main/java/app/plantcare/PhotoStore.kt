package app.plantcare

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Plant photos as JPEG files in the app's private storage. A file never changes once saved
 * (a new photo gets a new name), so backups only need to copy names they haven't seen.
 */
class PhotoStore(private val context: Context) {
    private val dir = File(context.filesDir, DIR).apply { mkdirs() }

    private fun file(name: String): File {
        require(isValidName(name)) { "Bad photo name" }
        return File(dir, name)
    }

    fun exists(name: String) = isValidName(name) && file(name).exists()

    suspend fun read(name: String): ByteArray = withContext(Dispatchers.IO) {
        if (!exists(name)) throw IOException("The photo isn't on this phone. Restoring a backup may bring it back.")
        file(name).readBytes()
    }

    /** Saves under a new name and returns it. */
    suspend fun save(jpeg: ByteArray): String = newName().also { write(it, jpeg) }

    /** Writes to a temporary file first, so a crash can't leave half a photo. */
    suspend fun write(name: String, jpeg: ByteArray) = withContext(Dispatchers.IO) {
        val target = file(name)
        val tmp = File(dir, "$name.tmp")
        tmp.writeBytes(jpeg)
        if (!tmp.renameTo(target)) { tmp.delete(); throw IOException("Couldn't save the photo on this phone") }
    }

    /** Deletes files that no plant uses. Only call when no save or restore is running. */
    suspend fun deleteUnused(inUse: Set<String>) = withContext(Dispatchers.IO) {
        dir.listFiles()?.forEach { if (it.name !in inUse) it.delete() }
        Unit
    }

    /** Reads an image, fixes its rotation, scales it to at most 1600px, and encodes JPEG. */
    suspend fun prepareJpeg(uri: Uri): ByteArray = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) throw IOException("Couldn't read that image")
        var sample = 1
        while (longest / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IOException("Couldn't read that image")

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

    companion object {
        const val DIR = "photos"
        private const val MAX_SIDE = 1600
        private val NAME = Regex("[A-Za-z0-9-]{1,64}\\.jpg")

        /** Names also arrive from backup files and spreadsheets, so they're never trusted as paths. */
        fun isValidName(name: String) = NAME.matches(name)
        fun newName() = "${UUID.randomUUID()}.jpg"
    }
}
