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
    val pagination: Pagination = Pagination()
)
