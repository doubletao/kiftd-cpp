package com.kiftd.app.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class ProgressStore(private val db: AppDatabase) {
    private val dao get() = db.playProgressDao()

    suspend fun get(folderId: String): PlayProgressEntity? = dao.get(folderId)

    suspend fun save(folderId: String, fileId: String, position: Double, duration: Double) {
        dao.upsert(
            PlayProgressEntity(
                folderId = folderId,
                fileId = fileId,
                position = position,
                duration = duration,
                updatedAt = nowUtc(),
                dirty = true
            )
        )
    }

    suspend fun getDirty(): List<PlayProgressEntity> = dao.getDirty()

    suspend fun getAll(): List<PlayProgressEntity> = dao.getAll()

    suspend fun applyRemote(records: List<PlayProgressEntity>) {
        records.forEach { dao.upsert(it.copy(dirty = false)) }
    }

    suspend fun markSynced() = dao.clearDirty()

    companion object {
        // "YYYY-MM-DD HH:MM:SS" in UTC: lexicographic order matches the server's
        // datetime('now') values, which is what the LWW sync comparison relies on.
        fun nowUtc(): String {
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            return fmt.format(Date())
        }
    }
}
