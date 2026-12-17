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

    @Query("UPDATE play_progress SET dirty = 0")
    suspend fun clearDirty()

    @Query("DELETE FROM play_progress WHERE folderId = :folderId")
    suspend fun delete(folderId: String)
}

@Database(entities = [PlayProgressEntity::class], version = 2, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun playProgressDao(): PlayProgressDao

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
