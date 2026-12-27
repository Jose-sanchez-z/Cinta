package com.cinta.app

import android.app.*
import android.content.*
import android.content.res.Configuration
import android.os.Bundle
import android.util.Rational
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.media3.session.*
import com.cinta.app.data.*
import com.cinta.app.player.*
import com.cinta.app.ui.*
import com.cinta.app.vault.VaultManager
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : FragmentActivity() {
    val model by viewModels<Model>()
    var share by mutableStateOf<String?>(null)
    var resumeId by mutableStateOf<String?>(null)
    var pip by mutableStateOf(false)
    var controller by mutableStateOf<MediaController?>(null)
    private val future by lazy {
        MediaController.Builder(this, SessionToken(this, ComponentName(this, Playback::class.java)))
            .buildAsync()
    }
    private val screenReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) VaultManager.onScreenOff()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) VaultManager.resetForRecreation()
        VaultManager.init(this)
        runCatching {
            ContextCompat.registerReceiver(
                this,
                screenReceiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        enableEdgeToEdge()
        future.addListener(
            {
                runCatching { controller = future.get() }
                    .onFailure { model.message("Error al conectar el reproductor") }
            },
            ContextCompat.getMainExecutor(this),
        )
        if (savedInstanceState == null) receive(intent)
        setContent { CintaUI(this) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(i: Intent) {
        if (i.action == Intent.ACTION_SEND) {
            val text = i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
            share = Regex("""https?://[^\s<>]+""").find(text)?.value?.trimEnd('.', ',', ')') ?: ""
        }
        if (i.action == "com.cinta.app.PLAYER") resumeId = SessionState.current
    }

    fun small() {
        val size = controller?.videoSize
        val ratio =
            if (size != null && size.height > 0) (size.width * 100 / size.height).coerceIn(43, 235)
            else 178
        if (
            !runCatching {
                    enterPictureInPictureMode(
                        PictureInPictureParams.Builder()
                            .setAspectRatio(Rational(ratio, 100))
                            .build()
                    )
                }
                .getOrDefault(false)
        )
            model.message("PiP no disponible")
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (
            SessionState.visible &&
                model.prefs.value[autoPip] == true &&
                !SessionState.audio.value &&
                controller?.isPlaying == true
        )
            small()
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        pip = inPip
    }

    override fun onStart() {
        super.onStart()
        if (!isChangingConfigurations) VaultManager.onAppForeground()
    }

    override fun onStop() {
        if (!SessionState.audio.value && !isChangingConfigurations) controller?.pause()
        if (!isChangingConfigurations) VaultManager.onAppBackground()
        super.onStop()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenReceiver) }
        MediaController.releaseFuture(future)
        super.onDestroy()
    }
}
