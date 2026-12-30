package com.cinta.app.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.cinta.app.Cinta
import com.cinta.app.data.Item
import com.cinta.app.domain.clock
import com.cinta.app.player.media
import com.cinta.app.vault.VaultDataSourceFactory
import com.cinta.app.vault.VaultManager
import com.cinta.app.vault.VaultVideo
import java.io.File
import kotlinx.coroutines.delay

sealed interface SplitEntry {
    val id: String
    val title: String
    val duration: Long
    val isVault: Boolean

    data class Normal(val item: Item) : SplitEntry {
        override val id: String get() = item.id
        override val title: String get() = item.title
        override val duration: Long get() = item.duration
        override val isVault: Boolean get() = false
    }

    data class Vault(val video: VaultVideo) : SplitEntry {
        override val id: String get() = video.id
        override val title: String get() = video.name
        override val duration: Long get() = video.duration
        override val isVault: Boolean get() = true
    }
}

private fun splitErrorMessage(error: PlaybackException): String =
    when (error.errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        -> "Este teléfono no puede reproducir dos videos a la vez o el formato no es compatible."
        else -> "No se pudo reproducir este video en pantalla dividida."
    }

@Composable
fun SplitVideoPickerDialog(
    title: String = "Elegir segundo video",
    options: List<SplitEntry>,
    onPick: (SplitEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            if (options.isEmpty()) {
                Text("No hay otro video disponible para dividir la pantalla.")
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(options, key = { it.id }) { entry ->
                        Row(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .clickable { onPick(entry) }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (entry.isVault) Icons.Rounded.Lock else Icons.Rounded.Movie,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(24.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    entry.title,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Meta(clock(entry.duration), lines = 1)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
    )
}

@OptIn(UnstableApi::class)
private fun prepareSplitPlayer(
    context: Context,
    player: ExoPlayer,
    entry: SplitEntry,
    startPositionMs: Long,
    vaultKey: ByteArray,
    onError: (String) -> Unit,
) {
    try {
        when (entry) {
            is SplitEntry.Normal -> {
                val app = context.applicationContext as Cinta
                player.setMediaItem(media(app, entry.item), startPositionMs.coerceAtLeast(0L))
            }
            is SplitEntry.Vault -> {
                val file =
                    File(File(VaultManager.vaultRoot(context), "blobs"), File(entry.video.blob).name)
                val factory = VaultDataSourceFactory(file, vaultKey)
                val source =
                    ProgressiveMediaSource.Factory(factory)
                        .createMediaSource(
                            MediaItem.Builder()
                                .setUri("cinta-vault://${entry.video.id}")
                                .setMimeType(entry.video.mime)
                                .build()
                        )
                player.setMediaSource(source, startPositionMs.coerceAtLeast(0L))
            }
        }
        player.prepare()
        player.playWhenReady = true
    } catch (t: Throwable) {
        onError(
            "Este teléfono no puede reproducir dos videos a la vez."
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
fun SplitPlayerScreen(
    first: SplitEntry,
    second: SplitEntry,
    firstStartPosition: Long = 0L,
    onExit: (remaining: SplitEntry, positionMs: Long) -> Unit,
) {
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val hasVault = first.isVault || second.isVault

    // Copia local de la clave de la bóveda para no limpiar la del padre al salir.
    val vaultKey = remember(hasVault) {
        if (hasVault) VaultManager.keySnapshot() ?: ByteArray(0) else ByteArray(0)
    }

    var activeAudio by remember { mutableIntStateOf(0) }
    var swapped by remember { mutableStateOf(false) }

    var error0 by remember { mutableStateOf<String?>(null) }
    var error1 by remember { mutableStateOf<String?>(null) }

    // handleAudioFocus = false para que ambos puedan reproducirse sin quitarse el foco.
    val player0 = remember {
        ExoPlayer.Builder(ctx)
            .setAudioAttributes(AudioAttributes.DEFAULT, false)
            .build()
    }
    val player1 = remember {
        ExoPlayer.Builder(ctx)
            .setAudioAttributes(AudioAttributes.DEFAULT, false)
            .build()
    }

    fun exitWith(slot: Int) {
        val chosen = if (slot == 0) first else second
        val position =
            runCatching {
                (if (slot == 0) player0.currentPosition else player1.currentPosition)
                    .coerceAtLeast(0L)
            }.getOrDefault(0L)
        onExit(chosen, position)
    }

    // El botón atrás siempre sale primero de la pantalla dividida.
    BackHandler {
        if (hasVault) VaultManager.touch()
        exitWith(activeAudio)
    }

    // Mantener FLAG_SECURE mientras haya un video de la bóveda en pantalla dividida.
    DisposableEffect(hasVault) {
        val window = activity?.window
        val hadSecure =
            window != null &&
                (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (hasVault && window != null && !hadSecure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            if (hasVault && window != null && !hadSecure) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    // Liberar ambos reproductores al salir y limpiar la clave local de memoria.
    DisposableEffect(Unit) {
        val listener0 =
            object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    error0 = splitErrorMessage(error)
                }
            }
        val listener1 =
            object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    error1 = splitErrorMessage(error)
                }
            }
        player0.addListener(listener0)
        player1.addListener(listener1)
        prepareSplitPlayer(ctx, player0, first, firstStartPosition, vaultKey) { error0 = it }
        prepareSplitPlayer(ctx, player1, second, 0L, vaultKey) { error1 = it }
        onDispose {
            player0.removeListener(listener0)
            player1.removeListener(listener1)
            runCatching { player0.release() }
            runCatching { player1.release() }
            vaultKey.fill(0)
            if (hasVault) VaultManager.touch()
        }
    }

    // Solo suena uno a la vez.
    LaunchedEffect(activeAudio) {
        player0.volume = if (activeAudio == 0) 1f else 0f
        player1.volume = if (activeAudio == 1) 1f else 0f
    }

    LaunchedEffect(hasVault) {
        if (!hasVault) return@LaunchedEffect
        while (true) {
            VaultManager.touch()
            delay(1000)
        }
    }

    val scrubProvider0 =
        rememberScrubThumbnailProvider(first.id) {
            when (first) {
                is SplitEntry.Normal ->
                    ScrubThumbnailProvider(
                        ScrubSource.UriSource(ctx.applicationContext, Uri.parse(first.item.source))
                    )
                is SplitEntry.Vault -> {
                    val file =
                        File(
                            File(VaultManager.vaultRoot(ctx), "blobs"),
                            File(first.video.blob).name,
                        )
                    ScrubThumbnailProvider(ScrubSource.VaultSource(file, vaultKey))
                }
            }
        }
    val scrubProvider1 =
        rememberScrubThumbnailProvider(second.id) {
            when (second) {
                is SplitEntry.Normal ->
                    ScrubThumbnailProvider(
                        ScrubSource.UriSource(ctx.applicationContext, Uri.parse(second.item.source))
                    )
                is SplitEntry.Vault -> {
                    val file =
                        File(
                            File(VaultManager.vaultRoot(ctx), "blobs"),
                            File(second.video.blob).name,
                        )
                    ScrubThumbnailProvider(ScrubSource.VaultSource(file, vaultKey))
                }
            }
        }

    val paneA: @Composable (Modifier) -> Unit = { mod ->
        SplitVideoPane(
            entry = first,
            player = player0,
            hasAudio = activeAudio == 0,
            error = error0,
            scrubProvider = scrubProvider0,
            onSelectAudio = { activeAudio = 0 },
            onCloseSelf = { exitWith(1) },
            onExitSplit = { exitWith(0) },
            modifier = mod,
        )
    }
    val paneB: @Composable (Modifier) -> Unit = { mod ->
        SplitVideoPane(
            entry = second,
            player = player1,
            hasAudio = activeAudio == 1,
            error = error1,
            scrubProvider = scrubProvider1,
            onSelectAudio = { activeAudio = 1 },
            onCloseSelf = { exitWith(0) },
            onExitSplit = { exitWith(1) },
            modifier = mod,
        )
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (landscape) {
            Row(Modifier.fillMaxSize().safeDrawingPadding()) {
                val firstMod = Modifier.weight(1f).fillMaxHeight()
                if (!swapped) paneA(firstMod) else paneB(firstMod)
                SplitDividerBar(
                    landscape = true,
                    onSwap = { swapped = !swapped },
                    onExit = { exitWith(activeAudio) },
                )
                val secondMod = Modifier.weight(1f).fillMaxHeight()
                if (!swapped) paneB(secondMod) else paneA(secondMod)
            }
        } else {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                val firstMod = Modifier.weight(1f).fillMaxWidth()
                if (!swapped) paneA(firstMod) else paneB(firstMod)
                SplitDividerBar(
                    landscape = false,
                    onSwap = { swapped = !swapped },
                    onExit = { exitWith(activeAudio) },
                )
                val secondMod = Modifier.weight(1f).fillMaxWidth()
                if (!swapped) paneB(secondMod) else paneA(secondMod)
            }
        }
    }
}

@Composable
private fun SplitDividerBar(
    landscape: Boolean,
    onSwap: () -> Unit,
    onExit: () -> Unit,
) {
    if (landscape) {
        Column(
            modifier = Modifier.fillMaxHeight().width(40.dp).background(Color(0xFF141822)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            IconButton(onClick = onSwap) {
                Icon(
                    Icons.Rounded.SwapHoriz,
                    contentDescription = "Intercambiar videos",
                    tint = Color.White,
                )
            }
            Spacer(Modifier.height(8.dp))
            IconButton(onClick = onExit) {
                Icon(
                    Icons.Rounded.Fullscreen,
                    contentDescription = "Salir de pantalla dividida",
                    tint = Color.White,
                )
            }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth().height(40.dp).background(Color(0xFF141822)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            IconButton(onClick = onSwap) {
                Icon(
                    Icons.Rounded.SwapVert,
                    contentDescription = "Intercambiar videos",
                    tint = Color.White,
                )
            }
            Spacer(Modifier.width(12.dp))
            IconButton(onClick = onExit) {
                Icon(
                    Icons.Rounded.Fullscreen,
                    contentDescription = "Salir de pantalla dividida",
                    tint = Color.White,
                )
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun SplitVideoPane(
    entry: SplitEntry,
    player: ExoPlayer,
    hasAudio: Boolean,
    error: String?,
    scrubProvider: ScrubThumbnailProvider?,
    onSelectAudio: () -> Unit,
    onCloseSelf: () -> Unit,
    onExitSplit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pos by remember(entry.id) { mutableLongStateOf(0L) }
    var duration by remember(entry.id) { mutableLongStateOf(entry.duration.coerceAtLeast(0L)) }
    var playing by remember(entry.id) { mutableStateOf(false) }
    var seek by remember(entry.id) { mutableStateOf<Long?>(null) }

    LaunchedEffect(player, entry.id) {
        while (true) {
            pos = player.currentPosition.coerceAtLeast(0L)
            if (player.duration > 0L) duration = player.duration
            playing = player.isPlaying
            delay(300)
        }
    }

    val borderColor = if (hasAudio) accent else Color.White.copy(alpha = 0.14f)
    val borderWidth = if (hasAudio) 2.dp else 1.dp

    Box(
        modifier =
            modifier
                .background(Color.Black)
                .border(borderWidth, borderColor)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onSelectAudio,
                )
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    this.player = player
                }
            },
            update = { it.player = player },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize(),
        )

        // Barra superior: estado de audio, título y botón para cerrar este video.
        Row(
            modifier =
                Modifier.align(Alignment.TopStart)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (hasAudio) Icons.Rounded.VolumeUp else Icons.Rounded.VolumeOff,
                contentDescription = if (hasAudio) "Audio activo" else "Silenciado",
                tint = if (hasAudio) accent else Color.White.copy(alpha = 0.7f),
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                entry.title,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onCloseSelf, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "Cerrar este video",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        // Aviso si el teléfono no puede decodificar ambos videos a la vez.
        if (error != null) {
            Column(
                modifier =
                    Modifier.align(Alignment.Center)
                        .padding(16.dp)
                        .background(
                            Color(0xE61B1F2B),
                            RoundedCornerShape(14.dp),
                        )
                        .padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = Color(0xFFFBBF24),
                    modifier = Modifier.size(28.dp),
                )
                Text(
                    error,
                    color = Color.White,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onCloseSelf) { Text("Cerrar este") }
                    TextButton(onClick = onExitSplit) { Text("Salir") }
                }
            }
        }

        // Controles inferiores propios: pausa y barra de progreso con vista previa.
        Row(
            modifier =
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    if (player.isPlaying) player.pause()
                    else {
                        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                        player.play()
                    }
                },
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = "Reproducir o pausar",
                    tint = Color.White,
                )
            }
            Text(clock(seek ?: pos), color = Color.White, fontSize = 11.sp)
            ScrubPreviewSlider(
                position = pos,
                duration = duration,
                seekPosition = seek,
                onSeekChange = { seek = it },
                onSeekFinish = {
                    seek?.let { player.seekTo(it.coerceIn(0L, duration.coerceAtLeast(0L))) }
                    seek = null
                },
                provider = scrubProvider,
                previewWidth = 112.dp,
                previewHeight = 63.dp,
                modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
            )
            Text(clock(duration), color = Color.White, fontSize = 11.sp)
        }
    }
}
