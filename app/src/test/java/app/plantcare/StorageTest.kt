package app.plantcare

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class StorageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, PlantDatabase::class.java).build()
    private val dao = db.plants()
    private val photos = PhotoStore(context)
    private fun plant(id: String, photo: String = "") =
        Plant(id, "Plant $id", "Den", LocalDate.of(2026, 1, 2), "Weekly", 7, "", null, null, photo, "4 in pot")

    @After fun close() = db.close()

    @Test fun savesAndUpdatesOneField() = runBlocking {
        dao.save(plant("a"))
        dao.setLastFertilized("a", LocalDate.of(2026, 5, 6))
        assertEquals(plant("a").copy(lastFertilized = LocalDate.of(2026, 5, 6)), dao.watchAll().first().single())
        dao.setLastWatered("a", null)
        assertEquals(null, dao.get("a")!!.lastWatered)
    }

    @Test fun restoreReplacesOrMerges() = runBlocking {
        dao.saveAll(listOf(plant("a"), plant("b")))
        dao.restore(listOf(plant("b").copy(name = "New b"), plant("c")), replace = false)
        assertEquals(setOf("a", "b", "c"), dao.all().map { it.id }.toSet())
        assertEquals("New b", dao.get("b")!!.name)
        dao.restore(listOf(plant("c")), replace = true)
        assertEquals(listOf("c"), dao.all().map { it.id })
    }

    @Test fun backupFileRoundTrip() = runBlocking {
        val photo = photos.save(byteArrayOf(1, 2, 3))
        val plants = listOf(plant("a", photo), plant("b", "gone.jpg"))
        val out = ByteArrayOutputStream()
        BackupFile.write(out, plants, listOf("den", "kitchen"), photos)
        photos.deleteUnused(emptySet())
        assertFalse(photos.exists(photo))

        val c = BackupFile.read(ByteArrayInputStream(out.toByteArray()), photos)
        assertEquals(plants, c.plants)
        assertEquals(listOf("den", "kitchen"), c.roomOrder)
        assertArrayEquals(byteArrayOf(1, 2, 3), photos.read(photo))
    }

    @Test fun ignoresFilesEscapingThePhotoFolder() = runBlocking {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("photos/../../evil.jpg")); z.write(1); z.closeEntry()
            z.putNextEntry(ZipEntry("plants.json")); z.write("""{"format":1,"plants":[]}""".toByteArray()); z.closeEntry()
        }
        assertTrue(BackupFile.read(ByteArrayInputStream(out.toByteArray()), photos).plants.isEmpty())
        assertFalse(java.io.File(context.filesDir.parentFile, "evil.jpg").exists())
    }

    @Test fun rejectsOtherAndDamagedFiles() = runBlocking {
        fun zip(name: String, text: String) = ByteArrayOutputStream().also { o ->
            ZipOutputStream(o).use { it.putNextEntry(ZipEntry(name)); it.write(text.toByteArray()); it.closeEntry() }
        }.toByteArray()
        listOf(zip("x.txt", "hi"), zip("plants.json", "{"), zip("plants.json", """{"format":99,"plants":[]}"""),
            zip("plants.json", """{"format":1,"plants":[{"name":"A","lastWatered":"soon"}]}""")).forEach {
            try { BackupFile.read(ByteArrayInputStream(it), photos); fail("accepted") } catch (e: ImportException) { }
        }
    }
}
