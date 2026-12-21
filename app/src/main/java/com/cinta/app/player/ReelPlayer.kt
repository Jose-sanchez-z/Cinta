package com.cinta.app.player

import android.content.Context
import androidx.compose.runtime.*
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer

/** A feed owns one decoder only while its navigation entry is resumed. */
class ReelPlayer(context: Context) : Player.Listener {
    val engine =
        ExoPlayer.Builder(context.applicationContext)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
    var rendered by mutableStateOf<String?>(null)
        private set

    var failed by mutableStateOf(false)
        private set

    var playing by mutableStateOf(false)
        private set

    var ended by mutableStateOf(false)
        private set

    var duration by mutableLongStateOf(0L)
        private set

    val source
        get() = engine.currentMediaItem?.mediaId

    private var closed = false

    init {
        engine.addListener(this)
    }

    fun select(uri: String, position: Long, play: Boolean) {
        if (closed) return
        if (source != uri) {
            rendered = null
            failed = false
            ended = false
            duration = 0L
            engine.setMediaItem(MediaItem.Builder().setMediaId(uri).setUri(uri).build(), position)
            engine.prepare()
        }
        engine.playWhenReady = play
    }

    fun release() {
        closed = true
        engine.removeListener(this)
        engine.pause()
        engine.release()
    }

    override fun onRenderedFirstFrame() {
        rendered = source
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        playing = isPlaying
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        ended = playbackState == Player.STATE_ENDED
        if (playbackState == Player.STATE_READY) duration = engine.duration.coerceAtLeast(0)
    }

    override fun onPlayerError(error: PlaybackException) {
        failed = true
    }
}
