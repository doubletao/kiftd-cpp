package com.kiftd.app.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.ui.graphics.Color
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun PlayerScreen(
    file: FileItem,
    folderId: String,
    folderName: String,
    session: SessionStore,
    progressStore: ProgressStore,
    localPath: String? = null,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var errorText by remember { mutableStateOf<String?>(null) }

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
                playerView.player = player
                playerView
            }
        )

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
