package com.kiftd.app.data

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kiftd.app.util.Logger
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * WebSocket client for the "watch together" sync feature.
 *
 * Protocol: see doc/SYNC_VIEWING.md. The server keeps one in-memory room per
 * user; every client is an equal "remote control". Messages received from the
 * server are dispatched to [onRemote] so the player screen can apply them.
 */
class SyncClient(
    private val http: OkHttpClient,
    private val serverUrlProvider: () -> String
) {

    private val json = Json { ignoreUnknownKeys = true }
    private val mainHandler = Handler(Looper.getMainLooper())

    var active by mutableStateOf(false)
        private set
    var memberCount by mutableStateOf(0)
        private set
    /** Last connection error shown in the player top bar, null when healthy. */
    var lastError by mutableStateOf<String?>(null)
        private set

    /** File the room is currently playing, null when the room is empty. */
    var roomFileId: String? = null
        private set

    /** Set by PlayerScreen to receive remote-initiated operations. */
    var onRemote: ((SyncMessage) -> Unit)? = null

    /** Invoked when the server reports an empty room right after joining. */
    var onStateEmpty: (() -> Unit)? = null

    @Volatile
    private var ws: WebSocket? = null
    @Volatile
    private var attempt = 0
    private var remoteOpUntil = 0L

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    /** Connect; returns true if a connection attempt was actually started. */
    fun join(): Boolean {
        if (active || ws != null) return false
        val base = serverUrlProvider().trimEnd('/')
        if (base.isEmpty()) {
            Logger.e("Sync", "join ignored: server url is empty")
            runOnMain { lastError = "Server URL not configured" }
            return false
        }
        val wsUrl = base
            .replaceFirst("http://", "ws://")
            .replaceFirst("https://", "wss://") + "/api/sync"
        val request = try {
            Request.Builder().url(wsUrl).build()
        } catch (e: IllegalArgumentException) {
            Logger.e("Sync", "invalid url $wsUrl: ${e.message}", e)
            runOnMain { lastError = "Invalid server URL" }
            return false
        }
        Logger.i("Sync", "connecting $wsUrl")
        val token = ++attempt
        val socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Logger.i("Sync", "connected")
                runOnMain {
                    if (attempt != token) return@runOnMain
                    active = true
                    lastError = null
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (attempt != token) return
                val msg = runCatching {
                    json.decodeFromString(SyncMessage.serializer(), text)
                }.getOrNull() ?: return
                handleServerMessage(token, msg)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Logger.e("Sync", "failure: ${t.message}", t)
                reset(token, t.message ?: "connection failed")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Logger.i("Sync", "closed code=$code reason=$reason")
                reset(token, null)
            }
        })
        ws = socket
        return true
    }

    fun leave() {
        Logger.i("Sync", "leave")
        attempt++
        val socket = ws
        ws = null
        socket?.close(1000, "leave")
        runOnMain {
            active = false
            memberCount = 0
            roomFileId = null
            lastError = null
        }
    }

    private fun reset(token: Int, error: String?) {
        runOnMain {
            if (attempt != token) return@runOnMain
            ws = null
            active = false
            memberCount = 0
            roomFileId = null
            if (error != null) lastError = error
        }
    }

    private fun handleServerMessage(token: Int, msg: SyncMessage) {
        runOnMain {
            if (attempt != token) return@runOnMain
            when (msg.t) {
                "state" -> {
                    roomFileId = msg.fid
                    memberCount = msg.n ?: 1
                    if (msg.fid.isNullOrEmpty() && onStateEmpty != null) {
                        onStateEmpty?.invoke()
                    }
                }
                "members" -> {
                    memberCount = msg.n ?: memberCount
                    return@runOnMain
                }
                "play", "pause", "resume", "seek", "sync" -> {
                    if (msg.t == "play") roomFileId = msg.fid
                    if (msg.n != null) memberCount = msg.n
                }
                else -> return@runOnMain
            }
            onRemote?.invoke(msg)
        }
    }

    // ---- Send helpers (called from player event listeners) ----

    fun sendPlay(fid: String, sid: String, pos: Double) {
        roomFileId = fid
        send(SyncMessage(t = "play", fid = fid, sid = sid, pos = pos))
    }

    fun sendPause(fid: String, pos: Double) = send(SyncMessage(t = "pause", fid = fid, pos = pos))

    fun sendResume(fid: String, pos: Double) = send(SyncMessage(t = "resume", fid = fid, pos = pos))

    fun sendSeek(fid: String, pos: Double) = send(SyncMessage(t = "seek", fid = fid, pos = pos))

    fun sendSync(fid: String, pos: Double) = send(SyncMessage(t = "sync", fid = fid, pos = pos))

    private fun send(msg: SyncMessage) {
        if (!active) return
        val payload = runCatching {
            json.encodeToString(SyncMessage.serializer(), msg)
        }.getOrNull() ?: return
        ws?.send(payload)
    }

    // ---- Remote-operation guard ----

    /** Run [fn] while suppressing local event echo for a short window. */
    fun applyRemote(fn: () -> Unit) {
        remoteOpUntil = SystemClock.uptimeMillis() + REMOTE_ECHO_WINDOW_MS
        fn()
    }

    fun isApplyingRemote(): Boolean = SystemClock.uptimeMillis() < remoteOpUntil

    private companion object {
        const val REMOTE_ECHO_WINDOW_MS = 600L
    }
}
