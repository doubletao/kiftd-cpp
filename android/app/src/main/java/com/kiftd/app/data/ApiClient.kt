package com.kiftd.app.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.kiftd.app.util.Logger

class ApiException(message: String) : IOException(message)

class ApiClient(private val session: SessionStore) {

    private val json = Json { ignoreUnknownKeys = true }

    // Shared with Downloader so downloads reuse the session cookie jar
    internal val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .cookieJar(object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                cookies.firstOrNull { it.name == "kiftd_user" }?.let {
                    session.cookie = it.value
                }
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                val value = session.cookie
                if (value.isEmpty()) return emptyList()
                return listOf(
                    Cookie.Builder()
                        .name("kiftd_user")
                        .value(value)
                        .domain(url.host)
                        .path("/")
                        .build()
                )
            }
        })
        .build()

    internal fun serverUrl(): String = session.serverUrl.trimEnd('/')

    private fun absolute(path: String): String = session.serverUrl.trimEnd('/') + path

    private suspend fun call(method: String, path: String, body: String? = null): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val requestBody = body?.toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = Request.Builder().url(absolute(path)).method(method, requestBody).build()
            val started = System.currentTimeMillis()
            try {
                http.newCall(request).execute().use { resp ->
                    val text = resp.body?.string() ?: ""
                    val ms = System.currentTimeMillis() - started
                    if (resp.code >= 400) {
                        Logger.e("Api", "$method $path -> ${resp.code} (${ms}ms) ${text.take(300)}")
                    } else {
                        Logger.i("Api", "$method $path -> ${resp.code} (${ms}ms)")
                    }
                    resp.code to text
                }
            } catch (e: IOException) {
                Logger.e("Api", "$method $path failed after ${System.currentTimeMillis() - started}ms", e)
                throw ApiException(e.message ?: "network error")
            }
        }

    private fun errorOf(text: String, code: Int): String =
        runCatching { json.decodeFromString(OkResponse.serializer(), text).error }
            .getOrNull() ?: "HTTP $code"

    suspend fun login(username: String, password: String): String? {
        val body = json.encodeToString(LoginRequest.serializer(), LoginRequest(username, password))
        val (code, text) = call("POST", "/api/auth/login", body)
        if (code != 200) return errorOf(text, code)
        return null
    }

    suspend fun me(): MeResponse {
        val (code, text) = call("GET", "/api/auth/me")
        if (code != 200) throw ApiException("not logged in")
        return json.decodeFromString(MeResponse.serializer(), text)
    }

    suspend fun logout() {
        runCatching { call("POST", "/api/auth/logout") }
        session.clearCookie()
    }

    suspend fun folders(folderId: String, page: Int = 1, pageSize: Int = 100): FolderResponse {
        val (code, text) = call("GET", "/api/folders/$folderId?page=$page&page_size=$pageSize")
        if (code != 200) throw ApiException(errorOf(text, code))
        return json.decodeFromString(FolderResponse.serializer(), text)
    }

    suspend fun syncPlayHistory(records: List<SyncRecord>): List<PlayHistoryItem> {
        val body = json.encodeToString(SyncRequest.serializer(), SyncRequest(records))
        val (code, text) = call("POST", "/api/play-history/sync", body)
        if (code != 200) throw ApiException(errorOf(text, code))
        return json.decodeFromString(ListSerializer(PlayHistoryItem.serializer()), text)
    }

    suspend fun deleteFile(fileId: String) {
        val (code, text) = call("DELETE", "/api/files/$fileId")
        if (code != 200) throw ApiException(errorOf(text, code))
    }

    suspend fun deleteFolder(folderId: String) {
        val (code, text) = call("DELETE", "/api/folders/$folderId")
        if (code != 200) throw ApiException(errorOf(text, code))
    }

    suspend fun createShare(fileId: String): String {
        val body = json.encodeToString(ShareRequest.serializer(), ShareRequest(fileId))
        val (code, text) = call("POST", "/api/shares", body)
        if (code != 201 && code != 200) throw ApiException(errorOf(text, code))
        return json.decodeFromString(CreateShareResponse.serializer(), text).id
    }

    suspend fun myShares(): List<ShareItem> {
        val (code, text) = call("GET", "/api/shares/mine")
        if (code != 200) throw ApiException(errorOf(text, code))
        return json.decodeFromString(ListSerializer(ShareItem.serializer()), text)
    }

    suspend fun deleteShare(shareId: String) {
        val (code, text) = call("DELETE", "/api/shares/$shareId")
        if (code != 200) throw ApiException(errorOf(text, code))
    }

    suspend fun transcodeConfig(): TranscodeConfig {
        val (code, text) = call("GET", "/api/config/transcode")
        if (code != 200) throw ApiException(errorOf(text, code))
        return json.decodeFromString(TranscodeConfig.serializer(), text)
    }

    suspend fun submitTranscode(fileId: String, preset: String) {
        val body = json.encodeToString(TranscodeRequest.serializer(), TranscodeRequest(preset))
        val (code, text) = call("POST", "/api/files/$fileId/transcode", body)
        if (code != 201 && code != 200) throw ApiException(errorOf(text, code))
    }

    suspend fun transcodeTasks(): List<TranscodeTask> {
        val (code, text) = call("GET", "/api/transcode/tasks")
        if (code != 200) throw ApiException(errorOf(text, code))
        return json.decodeFromString(ListSerializer(TranscodeTask.serializer()), text)
    }

    suspend fun cancelTranscode(fileId: String) {
        val (code, text) = call("DELETE", "/api/files/$fileId/transcode")
        if (code != 200) throw ApiException(errorOf(text, code))
    }

    suspend fun zipStatus(folderId: String): String {
        val (code, text) = call("GET", "/api/folders/$folderId/zip/status")
        if (code != 200) throw ApiException(errorOf(text, code))
        return json.decodeFromString(ZipStatusResponse.serializer(), text).status
    }

    suspend fun createZip(folderId: String) {
        val (code, text) = call("POST", "/api/folders/$folderId/zip")
        if (code != 201 && code != 200) throw ApiException(errorOf(text, code))
    }

    suspend fun deleteZip(folderId: String) {
        val (code, text) = call("DELETE", "/api/folders/$folderId/zip")
        if (code != 200) throw ApiException(errorOf(text, code))
        json.decodeFromString(ZipDeleteResponse.serializer(), text)
    }

    suspend fun moveFile(fileId: String, folderId: String) {
        val body = json.encodeToString(MoveFileRequest.serializer(), MoveFileRequest(folderId))
        val (code, text) = call("PUT", "/api/files/$fileId", body)
        if (code != 200) throw ApiException(errorOf(text, code))
    }

    suspend fun moveFolder(folderId: String, parentId: String) {
        val body = json.encodeToString(MoveFolderRequest.serializer(), MoveFolderRequest(parentId))
        val (code, text) = call("PUT", "/api/folders/$folderId", body)
        if (code != 200) throw ApiException(errorOf(text, code))
    }

    suspend fun transcodeStatus(fileId: String): String {
        val (code, text) = call("GET", "/api/files/$fileId/transcode/status")
        if (code != 200) throw ApiException(errorOf(text, code))
        return json.decodeFromString(StatusResponse.serializer(), text).status
    }

    suspend fun setFolderSkip(folderId: String, skipIntro: Double, skipOutro: Double) {
        val body = json.encodeToString(
            FolderSkipRequest.serializer(),
            FolderSkipRequest(skipIntro, skipOutro)
        )
        val (code, text) = call("PUT", "/api/folders/$folderId/skip", body)
        if (code != 200) throw ApiException(errorOf(text, code))
    }

    suspend fun pdfPages(fileId: String): PdfPagesMeta {
        val (code, text) = call("GET", "/api/files/$fileId/pages")
        if (code != 200) throw ApiException(errorOf(text, code))
        return json.decodeFromString(PdfPagesMeta.serializer(), text)
    }

    fun pdfPageUrl(fileId: String, page: Int): String = absolute("/api/files/$fileId/page/$page")

    suspend fun syncReadHistory(records: List<ReadSyncRecord>): List<ReadHistoryItem> {
        val body = json.encodeToString(ReadSyncRequest.serializer(), ReadSyncRequest(records))
        val (code, text) = call("POST", "/api/read-history/sync", body)
        if (code != 200) throw ApiException(errorOf(text, code))
        return json.decodeFromString(ListSerializer(ReadHistoryItem.serializer()), text)
    }

    suspend fun deletePlayHistory(folderId: String) {
        val (code, text) = call("DELETE", "/api/play-history/$folderId")
        if (code != 200) throw ApiException(errorOf(text, code))
    }

    suspend fun deleteReadHistory(folderId: String) {
        val (code, text) = call("DELETE", "/api/read-history/$folderId")
        if (code != 200) throw ApiException(errorOf(text, code))
    }
}

@Serializable
data class ShareRequest(val file_id: String)

@Serializable
data class TranscodeRequest(val preset: String, val audio_index: Int = 0, val subtitle_index: Int = -1)

@Serializable
data class MoveFileRequest(@SerialName("folder_id") val folderId: String)

@Serializable
data class MoveFolderRequest(@SerialName("parent_id") val parentId: String)

@Serializable
data class StatusResponse(val status: String = "none")

@Serializable
data class FolderSkipRequest(
    @SerialName("skip_intro") val skipIntro: Double,
    @SerialName("skip_outro") val skipOutro: Double
)
