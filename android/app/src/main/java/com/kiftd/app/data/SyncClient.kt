package com.kiftd.app.data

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
 * Protocol: see doc/SYNC_VIEWING.md. The server holds a single in-memory room
 * state; every client is an equal "remote control". Messages received from the
 * server are dispatched to [onRemote] so the player screen can apply them.
 */
class SyncClient(private val http: OkHttpClient, private val serverUrl: String) {

    private val json = Json { ignoreUnknownKeys = true }

    var active by mutableStateOf(false)
        private set
    var memberCount by mutableStateOf(0)
        private set

    /** Set by PlayerScreen to receive remote-initiated operations. */
    var onRemote: ((SyncMessage) -> Unit)? = null

    private var ws: WebSocket? = null
    private var applyingRemote = false

    fun join() {
        if (active) return
        val base = serverUrl.trimEnd('/')
        val wsUrl = base
            .replaceFirst("http://", "ws://")
            .replaceFirst("https://", "wss://") + "/api/sync"
        Logger.i("Sync", "connecting $wsUrl")
        val request = Request.Builder().url(wsUrl).build()
        ws = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Logger.i("Sync", "connected")
                active = true
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = runCatching {
                    json.decodeFromString(SyncMessage.serializer(), text)
                }.getOrNull() ?: return
                handleServerMessage(msg)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Logger.e("Sync", "failure: ${t.message}", t)
                reset()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Logger.i("Sync", "closed code=$code reason=$reason")
                reset()
            }
        })
    }

    fun leave() {
        Logger.i("Sync", "leave")
        ws?.close(1000, "leave")
        ws = null
        reset()
    }

    private fun reset() {
        active = false
        memberCount = 0
        ws = null
    }

    private fun handleServerMessage(msg: SyncMessage) {
        when (msg.t) {
            "state" -> {
                memberCount = msg.n ?: 1
            }
            "play", "pause", "resume", "seek", "sync" -> {
                if (msg.n != null) memberCount = msg.n
            }
            else -> return
        }
        // Dispatch on main thread so Compose state updates are safe
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            onRemote?.invoke(msg)
        }
    }

    // ---- Send helpers (called from player event listeners) ----

    fun sendPlay(fid: String, sid: String, pos: Double) {
        send("""{"t":"play","fid":"$fid","sid":"$sid","pos":$pos}""")
    }

    fun sendPause(pos: Double) = send("""{"t":"pause","pos":$pos}""")

    fun sendResume(pos: Double) = send("""{"t":"resume","pos":$pos}""")

    fun sendSeek(pos: Double) = send("""{"t":"seek","pos":$pos}""")

    fun sendSync(pos: Double) = send("""{"t":"sync","pos":$pos}""")

    private fun send(payload: String) {
        if (!active) return
        ws?.send(payload)
    }

    // ---- Remote-operation guard ----

    /** Run [fn] while suppressing local event echo (prevents sync loops). */
    fun applyRemote(fn: () -> Unit) {
        applyingRemote = true
        try {
            fn()
        } finally {
            // Reset on next main-loop pass so ExoPlayer listeners fired by fn
            // see the flag, then clear for subsequent local operations.
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                applyingRemote = false
            }
        }
    }

    fun isApplyingRemote(): Boolean = applyingRemote

    /** True if a remote-initiated navigation just happened (suppress autoplay echo). */
    var pendingRemoteNav = false
}
