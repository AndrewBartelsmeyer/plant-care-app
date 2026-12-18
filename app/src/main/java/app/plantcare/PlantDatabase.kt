package app.plantcare

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate

/** The plants, stored on this phone. This is the app's source of truth; backups are copies of it. */
@Dao
interface PlantDao {
    @Query("SELECT * FROM plants ORDER BY name COLLATE NOCASE")
    fun watchAll(): Flow<List<Plant>>

    @Query("SELECT * FROM plants ORDER BY name COLLATE NOCASE")
    suspend fun all(): List<Plant>

    @Query("SELECT * FROM plants WHERE id = :id")
    suspend fun get(id: String): Plant?

    @Upsert
    suspend fun save(plant: Plant)

    @Upsert
    suspend fun saveAll(plants: List<Plant>)

    @Query("UPDATE plants SET lastWatered = :date WHERE id = :id")
    suspend fun setLastWatered(id: String, date: LocalDate?)

    @Query("UPDATE plants SET lastFertilized = :date WHERE id = :id")
    suspend fun setLastFertilized(id: String, date: LocalDate?)

    @Query("UPDATE plants SET photo = :photo WHERE id = :id")
    suspend fun setPhoto(id: String, photo: String)

    @Query("DELETE FROM plants WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM plants")
    suspend fun deleteAll()

    /** Applies a restore in one step, so a failure can't leave half the plants behind. */
    @Transaction
    suspend fun restore(plants: List<Plant>, replace: Boolean) {
        if (replace) deleteAll()
        saveAll(plants)
    }
}

class DateConverter {
    @TypeConverter fun toDays(date: LocalDate?): Long? = date?.toEpochDay()
    @TypeConverter fun fromDays(days: Long?): LocalDate? = days?.let(LocalDate::ofEpochDay)
}

/**
 * When changing [Plant]'s stored fields, raise the version and add a migration: people's
 * only copy of their plants may be in this database. Never use a destructive migration.
 */
@Database(entities = [Plant::class], version = 2)
@TypeConverters(DateConverter::class)
abstract class PlantDatabase : RoomDatabase() {
    abstract fun plants(): PlantDao

    companion object {
        const val FILE = "plants.db"

        /** Adds Pot details. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE plants ADD COLUMN potDetails TEXT NOT NULL DEFAULT ''")
            }
        }
        @Volatile private var instance: PlantDatabase? = null

        fun get(context: Context): PlantDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, PlantDatabase::class.java, FILE)
                .addMigrations(MIGRATION_1_2)
                .build().also { instance = it }
        }
    }
}
