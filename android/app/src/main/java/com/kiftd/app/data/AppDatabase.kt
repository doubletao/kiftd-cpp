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

    @Upsert
    suspend fun upsert(record: OfflineFileEntity)

    @Query("DELETE FROM offline_file WHERE fileId = :fileId")
    suspend fun delete(fileId: String)
}

@Database(
    entities = [PlayProgressEntity::class, OfflineFileEntity::class],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun playProgressDao(): PlayProgressDao
    abstract fun offlineFileDao(): OfflineFileDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "kiftd.db"
                ).fallbackToDestructiveMigration().build().also { instance = it }
            }
    }
}
