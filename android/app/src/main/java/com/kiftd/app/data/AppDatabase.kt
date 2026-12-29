package com.kiftd.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "play_progress")
data class PlayProgressEntity(
    @PrimaryKey val folderId: String,
    val fileId: String,
    val fileName: String = "",
    val folderName: String = "",
    val position: Double,
    val duration: Double,
    val updatedAt: String,
    val dirty: Boolean
)

@Dao
interface PlayProgressDao {
    @Query("SELECT * FROM play_progress WHERE folderId = :folderId")
    suspend fun get(folderId: String): PlayProgressEntity?

    @Query("SELECT * FROM play_progress WHERE dirty = 1")
    suspend fun getDirty(): List<PlayProgressEntity>

    @Query("SELECT * FROM play_progress ORDER BY updatedAt DESC")
    suspend fun getAllSorted(): List<PlayProgressEntity>

    @Upsert
    suspend fun upsert(record: PlayProgressEntity)

    @Query("UPDATE play_progress SET dirty = 0 WHERE folderId = :folderId AND updatedAt = :updatedAt")
    suspend fun clearDirty(folderId: String, updatedAt: String)

    @Query("DELETE FROM play_progress WHERE folderId = :folderId")
    suspend fun delete(folderId: String)
}

@Entity(tableName = "offline_file")
data class OfflineFileEntity(
    @PrimaryKey val fileId: String,
    val folderId: String,
    val folderName: String,
    val name: String,
    val size: Long,
    val path: String = "",
    val status: Int = ST_DOWNLOADING,
    val target: Int = TARGET_CACHE
) {
    companion object {
        const val ST_DOWNLOADING = 0
        const val ST_DONE = 1
        const val ST_FAILED = 2
        const val TARGET_CACHE = 0   // offline video cache in app storage
        const val TARGET_SAVE = 1    // save to public Download directory
    }
}

@Dao
interface OfflineFileDao {
    @Query("SELECT * FROM offline_file WHERE fileId = :fileId")
    suspend fun get(fileId: String): OfflineFileEntity?

    @Query("SELECT * FROM offline_file WHERE status = 1 AND target = 0 ORDER BY name")
    suspend fun getCompletedCache(): List<OfflineFileEntity>

    @Query("SELECT fileId FROM offline_file WHERE status = 1 AND target = 0")
    suspend fun getCachedIds(): List<String>

    @Query("SELECT fileId FROM offline_file WHERE status = 2 AND target = 0")
    suspend fun getFailedIds(): List<String>

    @Upsert
    suspend fun upsert(record: OfflineFileEntity)

    @Query("DELETE FROM offline_file WHERE fileId = :fileId")
    suspend fun delete(fileId: String)
}

@Entity(tableName = "read_progress")
data class ReadProgressEntity(
    @PrimaryKey val folderId: String,
    val fileId: String,
    val fileName: String = "",
    val folderName: String = "",
    val page: Int,
    val totalPages: Int,
    val updatedAt: String,
    val dirty: Boolean
)

@Dao
interface ReadProgressDao {
    @Query("SELECT * FROM read_progress WHERE folderId = :folderId")
    suspend fun get(folderId: String): ReadProgressEntity?

    @Query("SELECT * FROM read_progress WHERE dirty = 1")
    suspend fun getDirty(): List<ReadProgressEntity>

    @Query("SELECT * FROM read_progress ORDER BY updatedAt DESC")
    suspend fun getAllSorted(): List<ReadProgressEntity>

    @Upsert
    suspend fun upsert(record: ReadProgressEntity)

    @Query("UPDATE read_progress SET dirty = 0 WHERE folderId = :folderId AND updatedAt = :updatedAt")
    suspend fun clearDirty(folderId: String, updatedAt: String)

    @Query("DELETE FROM read_progress WHERE folderId = :folderId")
    suspend fun delete(folderId: String)
}

/** Status of a PDF's page-image cache: 0 = caching/queued, 1 = done, 2 = failed. */
@Entity(tableName = "pdf_cache")
data class PdfCacheEntity(
    @PrimaryKey val fileId: String,
    val folderId: String,
    val name: String,
    val totalPages: Int,
    val status: Int,
    // Page geometry from /pages, kept so the reader can open offline with
    // correct aspect ratios before any page image is downloaded.
    val width: Int = 1400,
    val heights: String = ""
) {
    companion object {
        const val ST_CACHING = 0
        const val ST_DONE = 1
        const val ST_FAILED = 2
    }
}

@Dao
interface PdfCacheDao {
    @Query("SELECT * FROM pdf_cache WHERE fileId = :fileId")
    suspend fun get(fileId: String): PdfCacheEntity?

    @Query("SELECT fileId FROM pdf_cache WHERE status = 1")
    suspend fun getDoneIds(): List<String>

    @Query("SELECT fileId FROM pdf_cache WHERE status = 2")
    suspend fun getFailedIds(): List<String>

    @Query("SELECT * FROM pdf_cache WHERE status = 1 ORDER BY name")
    suspend fun getDone(): List<PdfCacheEntity>

    @Upsert
    suspend fun upsert(record: PdfCacheEntity)

    @Query("UPDATE pdf_cache SET status = :status WHERE fileId = :fileId")
    suspend fun setStatus(fileId: String, status: Int)

    @Query("DELETE FROM pdf_cache WHERE fileId = :fileId")
    suspend fun delete(fileId: String)
}

@Database(
    entities = [
        PlayProgressEntity::class, OfflineFileEntity::class,
        ReadProgressEntity::class, PdfCacheEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun playProgressDao(): PlayProgressDao
    abstract fun offlineFileDao(): OfflineFileDao
    abstract fun readProgressDao(): ReadProgressDao
    abstract fun pdfCacheDao(): PdfCacheDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        // Explicit 3->4 migration: fallbackToDestructiveMigration would wipe the
        // user's offline caches and progress on upgrade.
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `read_progress` (" +
                        "`folderId` TEXT NOT NULL, `fileId` TEXT NOT NULL, " +
                        "`fileName` TEXT NOT NULL, `folderName` TEXT NOT NULL, " +
                        "`page` INTEGER NOT NULL, `totalPages` INTEGER NOT NULL, " +
                        "`updatedAt` TEXT NOT NULL, `dirty` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`folderId`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `pdf_cache` (" +
                        "`fileId` TEXT NOT NULL, `folderId` TEXT NOT NULL, " +
                        "`name` TEXT NOT NULL, `totalPages` INTEGER NOT NULL, " +
                        "`status` INTEGER NOT NULL, `width` INTEGER NOT NULL, " +
                        "`heights` TEXT NOT NULL, PRIMARY KEY(`fileId`))"
                )
            }
        }

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "kiftd.db"
                )
                    .addMigrations(MIGRATION_3_4)
                    .fallbackToDestructiveMigration()
                    .build().also { instance = it }
            }
    }
}
