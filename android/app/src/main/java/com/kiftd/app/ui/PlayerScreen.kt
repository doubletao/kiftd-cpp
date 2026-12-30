package com.kiftd.app.ui

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.kiftd.app.data.FileItem
import com.kiftd.app.data.ProgressStore
import com.kiftd.app.data.SessionStore
import com.kiftd.app.data.SyncClient
import com.kiftd.app.data.SyncMessage
import com.kiftd.app.util.Logger
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class GestureMode { NONE, BRIGHTNESS, VOLUME, SEEK }

/** One playable episode: the file plus its local cache path when available. */
data class Episode(val file: FileItem, val localPath: String?)

@Composable
fun PlayerScreen(
    file: FileItem,
    folderId: String,
    folderName: String,
    session: SessionStore,
    progressStore: ProgressStore,
    syncClient: SyncClient,
    localPath: String? = null,
    playlist: List<Episode>? = null,
    skipIntroSec: Double = 0.0,
    skipOutroSec: Double = 0.0,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var errorText by remember { mutableStateOf<String?>(null) }
    var gestureMode by remember { mutableStateOf(GestureMode.NONE) }
    var gestureText by remember { mutableStateOf<String?>(null) }
    var seekPreviewMs by remember { mutableStateOf(-1L) }
    var locked by remember { mutableStateOf(false) }
    // Follows the PlayerView controller so the custom top bar hides/shows with it
    var controllerVisible by remember { mutableStateOf(true) }
    // Set by the AndroidView so gesture-layer taps can toggle the controller
    var playerViewInstance by remember { mutableStateOf<PlayerView?>(null) }

    val scope = rememberCoroutineScope()
    // Episode playlist in server (natural) order; a single file when not provided.
    val episodes = playlist ?: listOf(Episode(file, localPath))
    // Episode currently loaded in the player; updated on media transitions.
    var currentFile by remember { mutableStateOf(file) }

    fun resetGesture() {
        gestureMode = GestureMode.NONE
        gestureText = null
        seekPreviewMs = -1L
    }

    BackHandler { onClose() }

    // Landscape, immersive, screen stays awake while watching
    DisposableEffect(Unit) {
        val activity = context as? Activity
        val window = activity?.window
        val prevOrientation = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val insetsController = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        insetsController?.hide(WindowInsetsCompat.Type.systemBars())
        insetsController?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            activity?.requestedOrientation =
                prevOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            insetsController?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Local cache plays from disk (no cookie needed); network playback needs the
    // session cookie attached manually because OkHttp's jar does not cover ExoPlayer.
    val player = remember {
        Logger.i("Player", "create file=${file.name} id=${file.id} episodes=${episodes.size}")
        val cookie = session.cookie
        val httpFactory = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
            .setDefaultRequestProperties(
                if (cookie.isNotEmpty()) mapOf("Cookie" to "kiftd_user=$cookie") else emptyMap()
            )
        // One factory for the whole playlist: file:// reads from disk, http(s)
        // goes through the cookie-attached factory (mixed cached/network episodes).
        val mediaFactory = DefaultDataSource.Factory(context, httpFactory)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(mediaFactory))
            .build()
            .also { exo ->
                exo.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        Logger.e("Player", "onPlayerError ${error.errorCodeName}: ${error.message}", error)
                        errorText = error.errorCodeName
                    }

                    // ---- Sync viewing: notify peers of play/pause ----
                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        if (!syncClient.active || syncClient.isApplyingRemote()) return
                        val pos = exo.currentPosition / 1000.0
                        val fid = episodes.getOrNull(exo.currentMediaItemIndex)?.file?.id ?: return
                        val roomFid = syncClient.roomFileId
                        if (playWhenReady) {
                            // Only claim the room when it is empty or already on this file;
                            // a room playing another video is left alone (no cross-video nav).
                            if (roomFid == null || roomFid == fid) {
                                syncClient.sendPlay(fid, folderId, pos)
                            }
                        } else if (roomFid == fid) {
                            syncClient.sendPause(fid, pos)
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_READY -> Logger.i("Player", "STATE_READY duration=${exo.duration}ms")
                            Player.STATE_ENDED -> {
                                Logger.i("Player", "STATE_ENDED")
                                // Series over: record the finished watch so it is not resumed.
                                val ep = episodes.getOrNull(exo.currentMediaItemIndex)
                                val pos = exo.currentPosition
                                val dur = exo.duration
                                if (ep != null) {
                                    CoroutineScope(Dispatchers.IO).launch {
                                        progressStore.save(
                                            folderId, ep.file.id,
                                            pos / 1000.0,
                                            if (dur > 0) dur / 1000.0 else 0.0,
                                            fileName = ep.file.name,
                                            folderName = folderName
                                        )
                                    }
                                }
                            }
                            Player.STATE_BUFFERING -> Logger.d("Player", "STATE_BUFFERING")
                        }
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        val ep = episodes.getOrNull(exo.currentMediaItemIndex) ?: return
                        currentFile = ep.file
                        errorText = null
                        Logger.i("Player", "episode -> ${ep.file.name} reason=$reason")
                    }

                    // Natural auto-advance: oldPosition still holds where the
                    // previous episode ended — record it as complete (the 15s
                    // timer alone would leave it up to 15s short).
                    // Also captures user-initiated seeks (gesture + seek bar)
                    // for sync viewing broadcast.
                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int
                    ) {
                        // Sync: broadcast user seek to peers
                        if (reason == Player.DISCONTINUITY_REASON_SEEK &&
                            syncClient.active && !syncClient.isApplyingRemote()
                        ) {
                            val fid = episodes.getOrNull(exo.currentMediaItemIndex)?.file?.id
                            if (fid != null && syncClient.roomFileId == fid) {
                                syncClient.sendSeek(fid, newPosition.positionMs / 1000.0)
                            }
                        }
                        if (reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION) return
                        // Sync: next episode is now playing
                        if (syncClient.active && !syncClient.isApplyingRemote()) {
                            episodes.getOrNull(newPosition.mediaItemIndex)?.file?.id?.let { fid ->
                                syncClient.sendPlay(fid, folderId, newPosition.positionMs / 1000.0)
                            }
                        }
                        val prev = episodes.getOrNull(oldPosition.mediaItemIndex) ?: return
                        val pos = oldPosition.positionMs
                        Logger.i("Player", "auto-advance save ${prev.file.name} pos=${pos}ms")
                        CoroutineScope(Dispatchers.IO).launch {
                            progressStore.save(
                                folderId, prev.file.id,
                                pos / 1000.0, pos / 1000.0,
                                fileName = prev.file.name,
                                folderName = folderName
                            )
                        }
                    }
                })
            }
    }

    fun saveProgressNow() {
        val ep = episodes.getOrNull(player.currentMediaItemIndex) ?: Episode(currentFile, null)
        val position = player.currentPosition
        val duration = player.duration
        Logger.i(
            "Player",
            "save pos=${position}ms dur=${if (duration > 0) duration else "unset"}ms file=${ep.file.name}"
        )
        CoroutineScope(Dispatchers.IO).launch {
            progressStore.save(
                folderId, ep.file.id,
                position / 1000.0,
                if (duration > 0) duration / 1000.0 else 0.0,
                fileName = ep.file.name,
                folderName = folderName
            )
        }
    }

    fun switchEpisode(dir: Int) {
        val idx = player.currentMediaItemIndex + dir
        if (idx !in episodes.indices) return
        val target = episodes[idx]
        Logger.i("Player", "switchEpisode dir=$dir idx=$idx file=${target.file.name}")
        scope.launch {
            // Read the pre-switch record first so a previous watch of the target
            // episode survives the save of the current one.
            val saved = progressStore.get(folderId)
            saveProgressNow()
            val startMs = if (
                saved != null && saved.fileId == target.file.id && saved.position > 5.0 &&
                (saved.duration <= 0.0 || saved.position < saved.duration - 5.0)
            ) {
                Logger.i("Player", "switch resume ${saved.position}s")
                (saved.position * 1000).toLong()
            } else {
                0L
            }
            player.seekTo(idx, startMs)
        }
    }

    // ---- Sync viewing: apply a remote-initiated operation ----
    // Same-video play/pause/seek/sync are applied directly. Cross-video 'play'
    // is ignored here (PlayerScreen cannot swap the playlist); BrowseScreen
    // handles navigation if needed in a future iteration.
    fun handleRemoteSync(msg: SyncMessage) {
        val vid = syncClient
        // Only act on messages for the currently loaded file
        val currentFid = episodes.getOrNull(player.currentMediaItemIndex)?.file?.id
        when (msg.t) {
            "state" -> {
                // On join: if someone is playing the same file, align to them
                if (msg.fid != null && msg.fid == currentFid && msg.pos != null) {
                    vid.applyRemote {
                        if (kotlin.math.abs(player.currentPosition / 1000.0 - msg.pos) > 1.5) {
                            player.seekTo((msg.pos * 1000).toLong())
                        }
                        if (msg.playing == true && !player.playWhenReady) player.play()
                        if (msg.playing == false && player.playWhenReady) player.pause()
                    }
                }
                // Different file: leave the player on its current video; no
                // cross-video navigation here (documented limitation).
            }
            "play" -> {
                if (msg.fid != null && msg.fid == currentFid) {
                    vid.applyRemote {
                        msg.pos?.let {
                            if (kotlin.math.abs(player.currentPosition / 1000.0 - it) > 1.5) {
                                player.seekTo((it * 1000).toLong())
                            }
                        }
                        if (!player.playWhenReady) player.play()
                    }
                }
                // Different file: cross-video navigation not supported in-player
            }
            "pause" -> {
                if (msg.fid == currentFid && msg.pos != null) {
                    vid.applyRemote {
                        if (kotlin.math.abs(player.currentPosition / 1000.0 - msg.pos) > 1.5) {
                            player.seekTo((msg.pos * 1000).toLong())
                        }
                        if (player.playWhenReady) player.pause()
                    }
                }
            }
            "resume" -> {
                if (msg.fid == currentFid) {
                    vid.applyRemote {
                        msg.pos?.let {
                            if (kotlin.math.abs(player.currentPosition / 1000.0 - it) > 1.5) {
                                player.seekTo((it * 1000).toLong())
                            }
                        }
                        if (!player.playWhenReady) player.play()
                    }
                }
            }
            "seek" -> {
                if (msg.fid == currentFid && msg.pos != null) {
                    vid.applyRemote {
                        if (kotlin.math.abs(player.currentPosition / 1000.0 - msg.pos) > 1.5) {
                            player.seekTo((msg.pos * 1000).toLong())
                        }
                    }
                }
            }
            "sync" -> {
                // Heartbeat: correct drift if > 2s
                if (msg.fid == currentFid && msg.pos != null) {
                    val drift = kotlin.math.abs(player.currentPosition / 1000.0 - msg.pos)
                    if (drift > 2.0) {
                        vid.applyRemote {
                            player.seekTo((msg.pos * 1000).toLong())
                        }
                    }
                }
            }
        }
    }

    // Gesture zones live in separate non-overlapping boxes so each touch hits
    // exactly one detector (Compose allows only one top-level detector per
    // pointerInput). Drag detectors consume nothing until touch-slop is
    // exceeded, so taps in those zones still reach PlayerView's seek bar and
    // buttons; the middle column handles tap (toggle controller) and
    // double-tap (play/pause) itself.
    val gesturesEnabled = !locked && errorText == null

    val brightnessModifier = if (gesturesEnabled) {
        Modifier.pointerInput(player) {
            val window = (context as? Activity)?.window
            var totalDy = 0f
            var baseBrightness = 0.5f

            fun readBrightness(): Float {
                val current = window?.attributes?.screenBrightness ?: -1f
                return if (current >= 0f) current else Settings.System.getFloat(
                    context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128f
                ) / 255f
            }

            detectDragGestures(
                onDragStart = {
                    totalDy = 0f
                    baseBrightness = readBrightness()
                    gestureMode = GestureMode.BRIGHTNESS
                },
                onDrag = { change, amount ->
                    totalDy += amount.y
                    change.consume()
                    // Upward drag brightens; applied live every frame
                    val next = (baseBrightness - totalDy / size.height).coerceIn(0.01f, 1f)
                    window?.let { w ->
                        w.attributes = w.attributes.apply { screenBrightness = next }
                    }
                    gestureText = "Brightness ${(next * 100).toInt()}%"
                },
                onDragEnd = {
                    Logger.i("Player", "gesture brightness done")
                    resetGesture()
                },
                onDragCancel = { resetGesture() }
            )
        }
    } else {
        Modifier
    }

    val volumeModifier = if (gesturesEnabled) {
        Modifier.pointerInput(player) {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            var totalDy = 0f
            var baseVolume = 0

            detectDragGestures(
                onDragStart = {
                    totalDy = 0f
                    baseVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    gestureMode = GestureMode.VOLUME
                },
                onDrag = { change, amount ->
                    totalDy += amount.y
                    change.consume()
                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val vol = (baseVolume - totalDy / size.height * max).roundToInt()
                        .coerceIn(0, max)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0)
                    gestureText = "Volume $vol/$max"
                },
                onDragEnd = {
                    Logger.i("Player", "gesture volume done")
                    resetGesture()
                },
                onDragCancel = { resetGesture() }
            )
        }
    } else {
        Modifier
    }

    val seekModifier = if (gesturesEnabled) {
        Modifier.pointerInput(player) {
            var totalDx = 0f
            var baseSeekMs = 0L

            detectDragGestures(
                onDragStart = {
                    totalDx = 0f
                    seekPreviewMs = -1L
                    baseSeekMs = player.currentPosition
                    gestureMode = GestureMode.SEEK
                },
                onDrag = { change, amount ->
                    totalDx += amount.x
                    change.consume()
                    // Preview only while dragging; applied on release
                    val dur = player.duration
                    if (dur > 0) {
                        val target = (baseSeekMs + (totalDx / size.width * dur).toLong())
                            .coerceIn(0L, dur)
                        seekPreviewMs = target
                        gestureText =
                            "${formatTime(target / 1000.0)} / ${formatTime(dur / 1000.0)}"
                    }
                },
                onDragEnd = {
                    if (seekPreviewMs >= 0) {
                        Logger.i(
                            "Player",
                            "gesture seek ${player.currentPosition}ms -> ${seekPreviewMs}ms"
                        )
                        player.seekTo(seekPreviewMs)
                    }
                    resetGesture()
                },
                onDragCancel = { resetGesture() }
            )
        }
    } else {
        Modifier
    }

    val tapModifier = if (gesturesEnabled) {
        Modifier.pointerInput(player) {
            detectTapGestures(
                onDoubleTap = {
                    Logger.i("Player", "double tap -> play/pause playing=${player.isPlaying}")
                    if (player.isPlaying) player.pause() else player.play()
                },
                onTap = {
                    playerViewInstance?.let { pv ->
                        Logger.i("Player", "tap -> toggle controller visible=$controllerVisible")
                        if (controllerVisible) pv.hideController() else pv.showController()
                    }
                }
            )
        }
    } else {
        Modifier
    }

    LaunchedEffect(player) {
        val startIndex = episodes.indexOfFirst { it.file.id == file.id }.coerceAtLeast(0)
        val items = episodes.map { ep ->
            val uri = ep.localPath?.let { "file://$it" }
                ?: (session.serverUrl + "/api/files/" + ep.file.id + "/preview")
            MediaItem.fromUri(uri)
        }
        Logger.i("Player", "media items=${items.size} start=$startIndex")

        val saved = progressStore.get(folderId)
        Logger.i(
            "Player",
            "resume check folder=$folderId saved=" +
                (saved?.let { "file=${it.fileId} pos=${it.position}" } ?: "none")
        )
        var startMs = 0L
        if (saved != null && saved.fileId == file.id && saved.position > 5.0 &&
            (saved.duration <= 0.0 || saved.position < saved.duration - 5.0)
        ) {
            Logger.i("Player", "seekTo ${saved.position}s")
            startMs = (saved.position * 1000).toLong()
        }
        player.setMediaItems(items, startIndex, startMs)
        player.prepare()
        player.playWhenReady = true
    }

    // Periodic save while playing (id/name follow the loaded episode)
    LaunchedEffect(player) {
        while (true) {
            delay(15_000)
            if (player.isPlaying) {
                val ep = episodes.getOrNull(player.currentMediaItemIndex)
                    ?: Episode(currentFile, null)
                val duration = player.duration
                progressStore.save(
                    folderId, ep.file.id,
                    player.currentPosition / 1000.0,
                    if (duration > 0) duration / 1000.0 else 0.0,
                    fileName = ep.file.name,
                    folderName = folderName
                )
            }
        }
    }

    // ---- Sync viewing: receive remote operations ----
    DisposableEffect(syncClient) {
        syncClient.onRemote = { msg -> handleRemoteSync(msg) }
        syncClient.onStateEmpty = {
            val fid = episodes.getOrNull(player.currentMediaItemIndex)?.file?.id
            if (fid != null && syncClient.active) {
                syncClient.sendPlay(fid, folderId, player.currentPosition / 1000.0)
            }
        }
        onDispose {
            syncClient.onRemote = null
            syncClient.onStateEmpty = null
            // Leaving the player exits watch-together; there is no sync UI outside it.
            syncClient.leave()
        }
    }

    // ---- Sync viewing: 5s heartbeat to correct drift ----
    LaunchedEffect(player, syncClient.active) {
        if (!syncClient.active) return@LaunchedEffect
        while (true) {
            delay(5_000)
            if (syncClient.active && !syncClient.isApplyingRemote()) {
                val fid = episodes.getOrNull(player.currentMediaItemIndex)?.file?.id
                if (fid != null && syncClient.roomFileId == fid) {
                    syncClient.sendSync(fid, player.currentPosition / 1000.0)
                }
            }
        }
    }

    // Folder skip intro/outro re-applied per episode: jump past the intro once
    // near the start; when the remaining time reaches the outro threshold, move
    // to the next episode (or end playback on the last one), web parity.
    LaunchedEffect(player, currentFile.id) {
        if (skipIntroSec <= 0 && skipOutroSec <= 0) return@LaunchedEffect
        var introSkipped = false
        var outroFired = false
        while (true) {
            delay(500)
            val dur = player.duration
            val pos = player.currentPosition
            if (!introSkipped) {
                introSkipped = true
                val introMs = (skipIntroSec * 1000).toLong()
                if (skipIntroSec > 0 && pos < introMs && (dur <= 0 || introMs < dur)) {
                    Logger.i("Player", "skip intro -> ${skipIntroSec}s")
                    player.seekTo(introMs)
                }
            }
            if (!outroFired && skipOutroSec > 0 && player.isPlaying && dur > 0 && pos < dur &&
                (dur - pos) <= (skipOutroSec * 1000).toLong()
            ) {
                outroFired = true
                Logger.i("Player", "skip outro -> next (pos=$pos dur=$dur)")
                if (player.currentMediaItemIndex < episodes.lastIndex) {
                    switchEpisode(1)
                } else {
                    player.seekTo(dur)
                }
            }
        }
    }

    // Final save + release when leaving the screen
    DisposableEffect(player) {
        onDispose {
            saveProgressNow()
            player.release()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                val playerView = PlayerView(viewContext)
                playerView.useController = true
                playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                // Episode navigation lives in the top bar (disabled at the ends like
                // the web player); the built-in buttons lack playlist semantics.
                playerView.setShowPreviousButton(false)
                playerView.setShowNextButton(false)
                playerView.setControllerVisibilityListener(
                    PlayerView.ControllerVisibilityListener { visibility ->
                        controllerVisible = visibility == View.VISIBLE
                    }
                )
                playerView.player = player
                playerView
            },
            update = { playerView ->
                playerViewInstance = playerView
                // Locked: hide the controller so its buttons cannot be hit either
                if (locked && playerView.useController) playerView.useController = false
                if (!locked && !playerView.useController) {
                    playerView.useController = true
                    playerView.showController()
                }
            }
        )

        // Gesture zones (no-op while locked): drag lives in the side columns
        // (brightness/volume) and the bottom strip (seek); the middle column
        // only handles taps. Zones are disjoint so one touch hits one detector,
        // and while the controller is visible its center button band is left
        // uncovered so taps still reach PlayerView's buttons.
        Box(
            Modifier
                .fillMaxWidth(0.2f)
                .fillMaxHeight(0.8f)
                .align(Alignment.TopStart)
                .then(brightnessModifier)
        )
        Box(
            Modifier
                .fillMaxWidth(0.2f)
                .fillMaxHeight(0.8f)
                .align(Alignment.TopEnd)
                .then(volumeModifier)
        )
        Box(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.2f)
                .align(Alignment.BottomStart)
                .then(seekModifier)
        )
        if (controllerVisible) {
            Column(
                Modifier
                    .fillMaxWidth(0.6f)
                    .fillMaxHeight(0.8f)
                    .align(Alignment.TopCenter)
            ) {
                Box(Modifier.fillMaxWidth().weight(35f).then(tapModifier))
                // Center band (play/pause & co.): no detector, taps pass through
                Box(Modifier.fillMaxWidth().weight(30f))
                Box(Modifier.fillMaxWidth().weight(15f).then(tapModifier))
            }
        } else {
            Box(
                Modifier
                    .fillMaxWidth(0.6f)
                    .fillMaxHeight(0.8f)
                    .align(Alignment.TopCenter)
                    .then(tapModifier)
            )
        }

        // Live gesture feedback pill
        gestureText?.let { text ->
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(top = 72.dp),
                Alignment.TopCenter
            ) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        when (gestureMode) {
                            GestureMode.BRIGHTNESS -> Icons.Default.BrightnessHigh
                            GestureMode.VOLUME -> Icons.Default.VolumeUp
                            else -> Icons.Default.Schedule
                        },
                        null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall
                    )
                }
            }
        }

        // Top bar follows the controller's visibility; hides while locked so
        // nothing but the unlock button is hittable
        if (!locked && controllerVisible) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.5f))
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                }
                Text(
                    currentFile.name,
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 16.dp)
                )
                if (episodes.size > 1) {
                    val idx = episodes.indexOfFirst { it.file.id == currentFile.id }
                        .coerceAtLeast(0)
                    IconButton(onClick = { switchEpisode(-1) }, enabled = idx > 0) {
                        Icon(Icons.Default.SkipPrevious, "Previous episode", tint = Color.White)
                    }
                    Text(
                        "${idx + 1} / ${episodes.size}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    IconButton(
                        onClick = { switchEpisode(1) },
                        enabled = idx < episodes.lastIndex
                    ) {
                        Icon(Icons.Default.SkipNext, "Next episode", tint = Color.White)
                    }
                }
                // Watch-together toggle
                IconButton(onClick = {
                    if (syncClient.active) {
                        syncClient.leave()
                    } else {
                        syncClient.join()
                    }
                }) {
                    Icon(
                        Icons.Default.Groups,
                        if (syncClient.active) "Leave watch together" else "Join watch together",
                        tint = if (syncClient.active) Color(0xFF667EEA) else Color.White
                    )
                }
                if (syncClient.active && syncClient.memberCount > 1) {
                    Text(
                        "${syncClient.memberCount}",
                        color = Color(0xFF667EEA),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(end = 4.dp)
                    )
                }
                syncClient.lastError?.let { err ->
                    Text(
                        err,
                        color = Color(0xFFFF6B6B),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(end = 4.dp)
                    )
                }
                IconButton(onClick = {
                    locked = true
                    resetGesture()
                    Logger.i("Player", "locked")
                }) {
                    Icon(Icons.Default.Lock, "Lock", tint = Color.White)
                }
            }
        }

        // Touch shield while locked: consumes everything except the unlock button
        if (locked && errorText == null) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) { detectTapGestures { } }
                )
                IconButton(
                    onClick = {
                        locked = false
                        Logger.i("Player", "unlocked")
                    },
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(24.dp)
                ) {
                    Icon(
                        Icons.Default.Lock,
                        "Unlock",
                        tint = Color.White,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(12.dp)
                    )
                }
            }
        }

        if (errorText != null) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    "Playback failed: $errorText",
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedButton(onClick = onClose, modifier = Modifier.padding(top = 16.dp)) {
                    Text("Close", color = Color.White)
                }
            }
        }
    }
}
