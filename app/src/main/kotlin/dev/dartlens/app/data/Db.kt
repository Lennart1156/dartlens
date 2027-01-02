package dev.dartlens.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "calibrations")
data class CalibrationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val cameraId: String,
    val calibWidth: Int,
    val calibHeight: Int,
    /** Ten numbers: centre, top20, right6, bottom3, left11 (normalised x,y). */
    val points: String,
    val quality: Double,
    val createdAtMs: Long,
    val autoDetected: Boolean,
    val fingerprint: ByteArray?,
    val fingerprintWidth: Int,
    val fingerprintHeight: Int,
    val notes: String,
    val active: Boolean = false,
    /** Radial lens distortion of the calibration (see LensDistortion in core). */
    val distortionK1: Double = 0.0,
    val distortionK2: Double = 0.0
)

@Entity(tableName = "games")
data class GameEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mode: String,
    val playerNames: String,
    val doubleOut: Boolean,
    val countUpRounds: Int,
    val atcIncludeBull: Boolean,
    val createdAtMs: Long,
    val finished: Boolean,
    val startScore: Int = 0,
    val doubleIn: Boolean = false,
    val masterOut: Boolean = false,
    val legsToWin: Int = 1,
    val setsToWin: Int = 1,
    val practiceDrill: String = "AROUND_THE_CLOCK",
    val practiceTarget: String = "",
    val practiceRounds: Int = 5,
    val practiceSeed: Int = 1,
    val bobIncludesBull: Boolean = true,
    val botPlayer: Int = -1,
    val botAverage: Double = 0.0,
    val updatedAtMs: Long = 0
)

@Entity(tableName = "throws")
data class ThrowEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val gameId: Long,
    val segmentLabel: String,
    val score: Int,
    val source: String,
    val confidence: Double,
    val autoAccepted: Boolean,
    val recovered: Boolean,
    val boardXmm: Double,
    val boardYmm: Double,
    val dartId: Long,
    val createdAtMs: Long,
    /** Segment the scanner detected before a manual correction, if any. */
    val originalLabel: String?
)

@Entity(tableName = "devices")
data class DeviceEntity(
    @PrimaryKey val address: String,
    val name: String,
    val role: String,
    val firstSeenMs: Long,
    val lastSeenMs: Long
)

@Entity(tableName = "evaluations")
data class EvaluationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val detectedLabel: String,
    val correctedLabel: String?,
    val boardXmm: Double,
    val boardYmm: Double,
    val confidence: Double,
    val createdAtMs: Long,
    val kind: String
)

@Dao
interface CalibrationDao {
    @Query("SELECT * FROM calibrations ORDER BY createdAtMs DESC")
    fun all(): Flow<List<CalibrationEntity>>

    @Query("SELECT * FROM calibrations WHERE active = 1 LIMIT 1")
    suspend fun active(): CalibrationEntity?

    @Query("SELECT * FROM calibrations ORDER BY createdAtMs DESC")
    suspend fun list(): List<CalibrationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(e: CalibrationEntity): Long

    @Query("UPDATE calibrations SET active = 0")
    suspend fun clearActive()

    @Query("UPDATE calibrations SET active = 1 WHERE id = :id")
    suspend fun markActive(id: Long)

    @Query("DELETE FROM calibrations WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM calibrations")
    suspend fun clearAll()
}

@Dao
interface GameDao {
    @Query("SELECT * FROM games ORDER BY createdAtMs DESC")
    fun all(): Flow<List<GameEntity>>

    @Query("SELECT * FROM games WHERE id = :id")
    suspend fun get(id: Long): GameEntity?

    @Query("SELECT * FROM games WHERE finished = 0 ORDER BY createdAtMs DESC LIMIT 1")
    suspend fun current(): GameEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(e: GameEntity): Long

    @Query("UPDATE games SET finished = :finished WHERE id = :id")
    suspend fun setFinished(id: Long, finished: Boolean)

    @Query("DELETE FROM games WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM throws WHERE gameId = :gameId ORDER BY id ASC")
    fun throwsOf(gameId: Long): Flow<List<ThrowEntity>>

    @Query("SELECT * FROM throws WHERE gameId = :gameId ORDER BY id ASC")
    suspend fun throwsOfNow(gameId: Long): List<ThrowEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertThrow(t: ThrowEntity): Long

    @Query("DELETE FROM throws WHERE id = (SELECT id FROM throws WHERE gameId = :gameId ORDER BY id DESC LIMIT 1)")
    suspend fun deleteLastThrow(gameId: Long)

    @Query("UPDATE throws SET segmentLabel = :label, source = 'CORRECTED' WHERE id = :id")
    suspend fun correctThrow(id: Long, label: String)

    @Query("SELECT * FROM throws")
    fun allThrows(): Flow<List<ThrowEntity>>

    @Query("SELECT * FROM games ORDER BY createdAtMs DESC")
    suspend fun listNow(): List<GameEntity>

    @Query("SELECT * FROM throws")
    suspend fun allThrowsNow(): List<ThrowEntity>

    @Query("SELECT * FROM games WHERE finished = 0 ORDER BY updatedAtMs DESC, createdAtMs DESC")
    suspend fun unfinished(): List<GameEntity>

    @Query("DELETE FROM games")
    suspend fun clearAllGames()

    @Query("DELETE FROM throws")
    suspend fun clearAllThrows()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertThrows(list: List<ThrowEntity>)

    @Query("UPDATE games SET updatedAtMs = :ms WHERE id = :id")
    suspend fun touch(id: Long, ms: Long)
}

@Dao
interface DeviceDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(d: DeviceEntity)

    @Query("SELECT * FROM devices ORDER BY lastSeenMs DESC")
    fun all(): Flow<List<DeviceEntity>>

    @Query("DELETE FROM devices WHERE lastSeenMs < :cutoff")
    suspend fun prune(cutoff: Long)
}

@Dao
interface EvaluationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(e: EvaluationEntity)

    @Query("SELECT * FROM evaluations ORDER BY createdAtMs DESC LIMIT 500")
    fun recent(): Flow<List<EvaluationEntity>>

    @Query("SELECT * FROM evaluations ORDER BY createdAtMs DESC LIMIT 500")
    suspend fun recentNow(): List<EvaluationEntity>

    @Query("DELETE FROM evaluations")
    suspend fun clearAll()
}

@Database(
    entities = [CalibrationEntity::class, GameEntity::class, ThrowEntity::class, DeviceEntity::class, EvaluationEntity::class],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun calibrations(): CalibrationDao
    abstract fun games(): GameDao
    abstract fun devices(): DeviceDao
    abstract fun evaluations(): EvaluationDao

    companion object {
        /** Version 1 -> 2: lens distortion on calibrations and full game configuration. Existing rows keep defaults. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE calibrations ADD COLUMN distortionK1 REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE calibrations ADD COLUMN distortionK2 REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE games ADD COLUMN startScore INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE games ADD COLUMN doubleIn INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE games ADD COLUMN masterOut INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE games ADD COLUMN legsToWin INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE games ADD COLUMN setsToWin INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE games ADD COLUMN practiceDrill TEXT NOT NULL DEFAULT 'AROUND_THE_CLOCK'")
                db.execSQL("ALTER TABLE games ADD COLUMN practiceTarget TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE games ADD COLUMN practiceRounds INTEGER NOT NULL DEFAULT 5")
                db.execSQL("ALTER TABLE games ADD COLUMN practiceSeed INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE games ADD COLUMN bobIncludesBull INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE games ADD COLUMN updatedAtMs INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Version 2 -> 3: bot opponent settings on games. Existing rows get no bot. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE games ADD COLUMN botPlayer INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE games ADD COLUMN botAverage REAL NOT NULL DEFAULT 0.0")
            }
        }

        fun open(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "dartlens.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
    }
}
