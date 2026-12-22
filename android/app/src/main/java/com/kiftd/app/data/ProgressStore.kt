package com.kiftd.app.data

import com.kiftd.app.util.Logger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class ProgressStore(private val db: AppDatabase) {
    private val dao get() = db.playProgressDao()

    suspend fun get(folderId: String): PlayProgressEntity? = dao.get(folderId)

    suspend fun save(
        folderId: String,
        fileId: String,
        position: Double,
        duration: Double,
        fileName: String = "",
        folderName: String = ""
    ) {
        dao.upsert(
            PlayProgressEntity(
                folderId = folderId,
                fileId = fileId,
                fileName = fileName,
                folderName = folderName,
                position = position,
                duration = duration,
                updatedAt = nowUtc(),
                dirty = true
            )
        )
    }

    suspend fun getAllSorted(): List<PlayProgressEntity> = dao.getAllSorted()

    suspend fun delete(folderId: String) = dao.delete(folderId)

    /**
     * Two-way sync with the server: push local dirty records (LWW on the server),
     * then merge the full server list back. Each pushed record's dirty flag is
     * cleared individually (matching updatedAt) so a concurrent save of the same
     * record is not lost; afterwards the server value wins only when strictly
     * newer.
     */
    suspend fun syncWithServer(api: ApiClient) {
        val dirty = dao.getDirty()
        Logger.i("Sync", "start push=${dirty.size} dirty records")
        val records = dirty.map {
            SyncRecord(
                folderId = it.folderId,
                fileId = it.fileId,
                position = it.position,
                duration = it.duration,
                updatedAt = it.updatedAt
            )
        }
        val remote = api.syncPlayHistory(records)
        for (r in records) dao.clearDirty(r.folderId, r.updatedAt)

        var inserted = 0
        var replaced = 0
        for (r in remote) {
            val local = dao.get(r.folderId)
            when {
                local == null -> {
                    dao.upsert(r.toEntity(dirty = false))
                    inserted++
                }

                local.updatedAt < r.updatedAt -> {
                    dao.upsert(r.toEntity(dirty = false))
                    replaced++
                }
                // local same-or-newer: keep it (any pending push was just confirmed)
            }
        }
        Logger.i("Sync", "done remote=${remote.size} inserted=$inserted replaced=$replaced")
    }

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
