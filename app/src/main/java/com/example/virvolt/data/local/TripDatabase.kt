package com.example.virvolt.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "trips")
data class TripEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val durationSec: Long,
    val distanceKm: Float,
    val maxSpeedKmh: Float,
    val avgSpeedKmh: Float,
    val startOdoRaw: Long?,
    val endOdoRaw: Long?,
    val deviceAddress: String,
    val trackJson: String = "",
    val elevationGainM: Float = 0f,
    val startBatteryPercent: Int? = null,
    val endBatteryPercent: Int? = null
)

@Entity(tableName = "destinations")
data class SavedDestinationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val label: String,
    val address: String,
    val latitude: Double,
    val longitude: Double,
    val isFavorite: Boolean,
    val lastUsedMs: Long,
    val useCount: Int = 1
)

@Dao
interface TripDao {
    @Query("SELECT * FROM trips ORDER BY startTimeMs DESC")
    fun observeAll(): Flow<List<TripEntity>>

    @Insert
    suspend fun insert(trip: TripEntity): Long

    @Query("DELETE FROM trips WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM trips")
    suspend fun deleteAll()
}

@Dao
interface DestinationDao {
    @Query("SELECT * FROM destinations WHERE isFavorite = 1 ORDER BY label COLLATE NOCASE ASC")
    fun observeFavorites(): Flow<List<SavedDestinationEntity>>

    @Query("SELECT * FROM destinations WHERE isFavorite = 0 ORDER BY lastUsedMs DESC LIMIT :limit")
    fun observeRecentHistory(limit: Int = 15): Flow<List<SavedDestinationEntity>>

    @Query(
        """
        SELECT * FROM destinations
        WHERE isFavorite = :isFavorite
          AND latitude BETWEEN :minLat AND :maxLat
          AND longitude BETWEEN :minLon AND :maxLon
        LIMIT 1
        """
    )
    suspend fun findNearby(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
        isFavorite: Boolean
    ): SavedDestinationEntity?

    @Query("SELECT * FROM destinations WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): SavedDestinationEntity?

    @Insert
    suspend fun insert(destination: SavedDestinationEntity): Long

    @Update
    suspend fun update(destination: SavedDestinationEntity)

    @Query("DELETE FROM destinations WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM destinations WHERE isFavorite = 0")
    suspend fun clearHistory()
}

@Database(
    entities = [TripEntity::class, SavedDestinationEntity::class],
    version = 3,
    exportSchema = false
)
abstract class VirvoltDatabase : RoomDatabase() {
    abstract fun tripDao(): TripDao
    abstract fun destinationDao(): DestinationDao

    companion object {
        @Volatile
        private var instance: VirvoltDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `destinations` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `label` TEXT NOT NULL,
                        `address` TEXT NOT NULL,
                        `latitude` REAL NOT NULL,
                        `longitude` REAL NOT NULL,
                        `isFavorite` INTEGER NOT NULL,
                        `lastUsedMs` INTEGER NOT NULL,
                        `useCount` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `trackJson` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `elevationGainM` REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `startBatteryPercent` INTEGER")
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `endBatteryPercent` INTEGER")
            }
        }

        fun getInstance(context: Context): VirvoltDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    VirvoltDatabase::class.java,
                    "virvolt_trips.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
