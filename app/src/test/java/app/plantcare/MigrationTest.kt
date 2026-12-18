package app.plantcare

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** People's plants must survive app updates that change the database. */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    @Test fun version1PlantsKeepEverythingAndGainPotDetails() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath("migration-test.db").apply { parentFile?.mkdirs(); delete() }
        // A database exactly as version 1 of the app left it (from app/schemas/.../1.json).
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `plants` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `room` TEXT NOT NULL, `lastWatered` INTEGER, `waterInstructions` TEXT NOT NULL, `waterIntervalDays` INTEGER, `fertilizerInstructions` TEXT NOT NULL, `lastFertilized` INTEGER, `fertilizerIntervalDays` INTEGER, `photo` TEXT NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '88f49cc6518a7dd7feca3ff73c48f447')")
            db.execSQL("INSERT INTO plants VALUES ('id-1', 'Fern', 'Den', 20454, 'Keep moist', 4, 'Monthly', NULL, 30, 'a.jpg')")
            db.version = 1
        }

        val room = Room.databaseBuilder(context, PlantDatabase::class.java, file.path)
            .addMigrations(PlantDatabase.MIGRATION_1_2).build()
        val p = room.plants().get("id-1")!!
        assertEquals("Fern", p.name)
        assertEquals(java.time.LocalDate.ofEpochDay(20454), p.lastWatered)
        assertEquals("a.jpg", p.photo)
        assertEquals("", p.potDetails)
        room.plants().save(p.copy(potDetails = "6 in clay"))
        assertEquals("6 in clay", room.plants().get("id-1")!!.potDetails)
        room.close()
    }
}
