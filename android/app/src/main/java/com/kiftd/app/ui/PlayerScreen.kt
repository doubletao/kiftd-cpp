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
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Schedule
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
import com.kiftd.app.util.Logger
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class GestureMode { NONE, BRIGHTNESS, VOLUME, SEEK }

@Composable
fun PlayerScreen(
    file: FileItem,
    folderId: String,
    folderName: String,
    session: SessionStore,
    progressStore: ProgressStore,
    localPath: String? = null,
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
        Logger.i("Player", "create file=${file.name} id=${file.id} local=${localPath != null}")
        val mediaFactory = if (localPath != null) {
            DefaultDataSource.Factory(context)
        } else {
            val cookie = session.cookie
            DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(15_000)
                .setReadTimeoutMs(30_000)
                .setDefaultRequestProperties(
                    if (cookie.isNotEmpty()) mapOf("Cookie" to "kiftd_user=$cookie") else emptyMap()
                )
        }
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(mediaFactory))
            .build()
            .also { exo ->
                exo.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        Logger.e("Player", "onPlayerError ${error.errorCodeName}: ${error.message}", error)
                        errorText = error.errorCodeName
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_READY -> Logger.i("Player", "STATE_READY duration=${exo.duration}ms")
                            Player.STATE_ENDED -> Logger.i("Player", "STATE_ENDED")
                            Player.STATE_BUFFERING -> Logger.d("Player", "STATE_BUFFERING")
                        }
                    }
                })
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
        val uri = localPath?.let { "file://$it" }
            ?: (session.serverUrl + "/api/files/" + file.id + "/preview")
        Logger.i("Player", "media uri=$uri")
        player.setMediaItem(MediaItem.fromUri(uri))

        val saved = progressStore.get(folderId)
        Logger.i(
            "Player",
            "resume check folder=$folderId saved=" +
                (saved?.let { "file=${it.fileId} pos=${it.position}" } ?: "none")
        )
        if (saved != null && saved.fileId == file.id && saved.position > 5.0 &&
            (saved.duration <= 0.0 || saved.position < saved.duration - 5.0)
        ) {
            Logger.i("Player", "seekTo ${saved.position}s")
            player.seekTo((saved.position * 1000).toLong())
        }
        player.prepare()
        player.playWhenReady = true
    }

    // Periodic save while playing
    LaunchedEffect(player) {
        while (true) {
            delay(15_000)
            if (player.isPlaying) {
                val duration = player.duration
                progressStore.save(
                    folderId, file.id,
                    player.currentPosition / 1000.0,
                    if (duration > 0) duration / 1000.0 else 0.0,
                    fileName = file.name,
                    folderName = folderName
                )
            }
        }
    }

    // Folder skip intro/outro: jump past the intro once near the start; when the
    // remaining time reaches the outro threshold, end playback (web parity).
    LaunchedEffect(player) {
        if (skipIntroSec <= 0 && skipOutroSec <= 0) return@LaunchedEffect
        var introSkipped = false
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
            if (skipOutroSec > 0 && dur > 0 && pos < dur &&
                (dur - pos) <= (skipOutroSec * 1000).toLong()
            ) {
                Logger.i("Player", "skip outro -> end (pos=$pos dur=$dur)")
                player.seekTo(dur)
            }
        }
    }

    // Final save + release when leaving the screen
    DisposableEffect(player) {
        onDispose {
            val position = player.currentPosition
            val duration = player.duration
            Logger.i(
                "Player",
                "dispose pos=${position}ms dur=${if (duration > 0) duration else "unset"}ms, saving"
            )
            CoroutineScope(Dispatchers.IO).launch {
                progressStore.save(
                    folderId, file.id,
                    position / 1000.0,
                    if (duration > 0) duration / 1000.0 else 0.0,
                    fileName = file.name,
                    folderName = folderName
                )
            }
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
                    file.name,
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 16.dp)
                )
                Spacer(Modifier.weight(1f))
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
