package com.kiftd.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class LoginRequest(val username: String, val password: String)

@Serializable
data class OkResponse(val ok: Boolean = false, val error: String? = null)

@Serializable
data class MeResponse(val username: String = "", val role: String = "", val error: String? = null)

@Serializable
data class FolderBrief(val id: String = "", val name: String = "")

@Serializable
data class FolderItem(
    val id: String,
    val name: String,
    val creator: String = "",
    @SerialName("created_at") val createdAt: String = ""
)

@Serializable
data class FileItem(
    val id: String,
    val name: String,
    val size: Long = 0,
    val creator: String = "",
    @SerialName("created_at") val createdAt: String = ""
)

@Serializable
data class Pagination(
    val page: Int = 1,
    @SerialName("page_size") val pageSize: Int = 100,
    @SerialName("total_files") val totalFiles: Long = 0,
    @SerialName("total_pages") val totalPages: Int = 0
)

@Serializable
data class FolderResponse(
    val folder: FolderBrief,
    val breadcrumb: List<FolderBrief> = emptyList(),
    val folders: List<FolderItem> = emptyList(),
    val files: List<FileItem> = emptyList(),
    val pagination: Pagination = Pagination(),
    @SerialName("skip_intro") val skipIntro: Double = 0.0,
    @SerialName("skip_outro") val skipOutro: Double = 0.0
)

@Serializable
data class SyncRecord(
    @SerialName("folder_id") val folderId: String,
    @SerialName("file_id") val fileId: String,
    val position: Double,
    val duration: Double,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class SyncRequest(val records: List<SyncRecord>)

@Serializable
data class PlayHistoryItem(
    @SerialName("folder_id") val folderId: String,
    @SerialName("folder_name") val folderName: String = "",
    @SerialName("file_id") val fileId: String,
    @SerialName("file_name") val fileName: String = "",
    val position: Double,
    val duration: Double,
    @SerialName("updated_at") val updatedAt: String
)

fun PlayHistoryItem.toEntity(dirty: Boolean = false) = PlayProgressEntity(
    folderId = folderId,
    fileId = fileId,
    fileName = fileName,
    folderName = folderName,
    position = position,
    duration = duration,
    updatedAt = updatedAt,
    dirty = dirty
)

@Serializable
data class PdfPagesMeta(
    val pages: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val heights: List<Int> = emptyList()
)

@Serializable
data class ReadSyncRecord(
    @SerialName("folder_id") val folderId: String,
    @SerialName("file_id") val fileId: String,
    val page: Int,
    @SerialName("total_pages") val totalPages: Int,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class ReadSyncRequest(val records: List<ReadSyncRecord>)

@Serializable
data class ReadHistoryItem(
    @SerialName("folder_id") val folderId: String,
    @SerialName("folder_name") val folderName: String = "",
    @SerialName("file_id") val fileId: String,
    @SerialName("file_name") val fileName: String = "",
    val page: Int,
    @SerialName("total_pages") val totalPages: Int,
    @SerialName("updated_at") val updatedAt: String
)

fun ReadHistoryItem.toEntity(dirty: Boolean = false) = ReadProgressEntity(
    folderId = folderId,
    fileId = fileId,
    fileName = fileName,
    folderName = folderName,
    page = page,
    totalPages = totalPages,
    updatedAt = updatedAt,
    dirty = dirty
)

fun PdfCacheEntity.toMeta(): PdfPagesMeta {
    val h = heights.split(",").mapNotNull { it.toIntOrNull() }
    return PdfPagesMeta(
        pages = totalPages,
        width = width,
        height = h.firstOrNull() ?: 0,
        heights = h
    )
}

@Serializable
data class CreateShareResponse(
    val id: String,
    @SerialName("file_name") val fileName: String = ""
)

@Serializable
data class ShareItem(
    val id: String,
    @SerialName("file_id") val fileId: String = "",
    @SerialName("file_name") val fileName: String = "",
    @SerialName("expire_at") val expireAt: String = "",
    @SerialName("created_at") val createdAt: String = ""
)

@Serializable
data class TranscodeTask(
    val key: String = "",
    val kind: String = "video",
    @SerialName("file_id") val fileId: String = "",
    @SerialName("folder_id") val folderId: String = "",
    @SerialName("file_name") val fileName: String = "",
    val status: String = "pending",
    val preset: String = "",
    val error: String? = null
)

@Serializable
data class TranscodePreset(
    val resolution: Int = 0,
    val crf: Int = 0,
    val preset: String = ""
)

@Serializable
data class TranscodeConfig(
    val enabled: Boolean = false,
    val presets: Map<String, TranscodePreset> = emptyMap(),
    val profile: String = ""
)

@Serializable
data class ZipStatusResponse(val status: String = "none")

@Serializable
data class ZipDeleteResponse(val deleted: Boolean = false, val cancelled: Boolean = false)

// ---- Sync viewing (WebSocket) ----

@Serializable
data class SyncMessage(
    val t: String,
    val fid: String? = null,
    val sid: String? = null,
    val pos: Double? = null,
    val playing: Boolean? = null,
    val n: Int? = null
)
