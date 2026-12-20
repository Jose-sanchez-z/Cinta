package com.cinta.app.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.*
import com.cinta.app.*
import com.cinta.app.data.Item
import com.cinta.app.domain.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

object SessionState {
    val audio = MutableStateFlow(false)
    val loop = MutableStateFlow<Pair<Long, Long>?>(null)
    var visible = false
    var current: String? = null
}

fun media(ctx: Cinta, item: Item): MediaItem {
    val builder =
        MediaItem.Builder()
            .setMediaId(item.id)
            .setUri(item.source)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(item.title).build())
    if (item.subtitle.isNotEmpty()) {
        val file = File(ctx.filesDir, item.subtitle)
        val mime = if (file.extension == "srt") MimeTypes.APPLICATION_SUBRIP else MimeTypes.TEXT_VTT
        builder.setSubtitleConfigurations(
            listOf(
                MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(file))
                    .setMimeType(mime)
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build()
            )
        )
    }
    return builder.build()
}

class Playback : MediaSessionService() {
    private lateinit var session: MediaSession
    private lateinit var engine: ExoPlayer
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var last = 0L

    private fun store() {
        val id = engine.currentMediaItem?.mediaId ?: return
        val duration = engine.duration
        if (duration <= 0) return
        val pos = engine.currentPosition
        val pct = percent(pos, duration)
        val app = application as Cinta
        app.io.launch { app.library.save(id, pos, pct) }
    }

    override fun onCreate() {
        super.onCreate()
        engine =
            ExoPlayer.Builder(this)
                .setAudioAttributes(AudioAttributes.DEFAULT, true)
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .setHandleAudioBecomingNoisy(true)
                .build()
        val intent =
            PendingIntent.getActivity(
                this,
                42,
                Intent(this, MainActivity::class.java).setAction("com.cinta.app.PLAYER"),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        session = MediaSession.Builder(this, engine).setSessionActivity(intent).build()
        engine.addListener(
            object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    SessionState.current = mediaItem?.mediaId
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!isPlaying) store()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) store()
                }
            }
        )
        scope.launch {
            while (isActive) {
                val loop = SessionState.loop.value
                if (engine.isPlaying) {
                    if (loop != null && engine.currentPosition >= loop.second)
                        engine.seekTo(loop.first)
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - last > 3000) {
                        store()
                        last = now
                    }
                }
                delay(if (loop == null) 500 else 60)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        store()
        scope.cancel()
        session.release()
        engine.release()
        SessionState.current = null
        SessionState.audio.value = false
        SessionState.loop.value = null
        super.onDestroy()
    }
}
