package com.kiftd.app.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
}
