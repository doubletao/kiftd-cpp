package com.kiftd.app.data

import com.kiftd.app.util.Logger

/**
 * Local reading progress (PDF) with the same dirty-flag sync model as
 * [ProgressStore]: saves write Room with dirty=true, [syncWithServer] pushes
 * them to POST /api/read-history/sync (LWW) and merges the server list back.
 */
class ReadProgressStore(private val db: AppDatabase) {
    private val dao get() = db.readProgressDao()

    suspend fun get(folderId: String): ReadProgressEntity? = dao.get(folderId)

    suspend fun save(
        folderId: String,
        fileId: String,
        page: Int,
        totalPages: Int,
        fileName: String = "",
        folderName: String = ""
    ) {
        dao.upsert(
            ReadProgressEntity(
                folderId = folderId,
                fileId = fileId,
                fileName = fileName,
                folderName = folderName,
                page = page,
                totalPages = totalPages,
                updatedAt = ProgressStore.nowUtc(),
                dirty = true
            )
        )
    }

    suspend fun getAllSorted(): List<ReadProgressEntity> = dao.getAllSorted()

    suspend fun delete(folderId: String) = dao.delete(folderId)

    /**
     * Push local dirty records (server applies LWW), then merge the full
     * server list back. Each pushed record's dirty flag is cleared individually
     * (matching updatedAt) so a concurrent save is not lost.
     */
    suspend fun syncWithServer(api: ApiClient) {
        val dirty = dao.getDirty()
        Logger.i("ReadSync", "start push=${dirty.size} dirty records")
        val records = dirty.map {
            ReadSyncRecord(
                folderId = it.folderId,
                fileId = it.fileId,
                page = it.page,
                totalPages = it.totalPages,
                updatedAt = it.updatedAt
            )
        }
        val remote = api.syncReadHistory(records)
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
        Logger.i("ReadSync", "done remote=${remote.size} inserted=$inserted replaced=$replaced")
    }
}
