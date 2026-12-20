package com.cinta.app.ui

import android.content.*
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.net.Uri
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.*
import androidx.media3.session.MediaController
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.cinta.app.*
import com.cinta.app.data.*
import com.cinta.app.domain.*
import com.cinta.app.offline.*
import com.cinta.app.player.*
import java.io.File
import kotlin.math.*
import kotlinx.coroutines.*

private fun MediaController.disable(type: Int, off: Boolean) {
    trackSelectionParameters =
        trackSelectionParameters.buildUpon().setTrackTypeDisabled(type, off).build()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(item: Item, at: Long) {
    val a = host
    val p = a.controller ?: return
    val vm = model
    val n = nav
    val config = prefs
    val next =
        LocalItems.current
            .filter { it.video && it.folder == item.folder }
            .sortedBy { natural(it.title) }
            .dropWhile { it.id != item.id }
            .getOrNull(1)
    val sound = a.getSystemService(AudioManager::class.java)
    val audio by SessionState.audio.collectAsStateWithLifecycle()
    val ab by SessionState.loop.collectAsStateWithLifecycle()
    var start by remember { mutableStateOf<Long?>(null) }
    var visible by remember { mutableStateOf(true) }
    var locked by rememberSaveable { mutableStateOf(false) }
    var panel by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var pos by remember { mutableLongStateOf(item.position) }
    var duration by remember { mutableLongStateOf(item.duration) }
    var seek by remember { mutableStateOf<Long?>(null) }
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(p.playbackParameters.speed) }
    var aspect by rememberSaveable { mutableIntStateOf(0) }
    var orientation by rememberSaveable { mutableIntStateOf(0) }
    var captionsOn by remember { mutableStateOf(true) }
    var interaction by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf(false) }
    fun reset() {
        interaction++
    }
    fun jump(target: Long) {
        p.seekTo(target.coerceIn(0, duration.coerceAtLeast(0)))
        reset()
    }
    fun mode(value: Boolean) {
        SessionState.audio.value = value
        p.disable(C.TRACK_TYPE_VIDEO, value)
        if (value) p.play()
    }
    fun back() {
        when {
            locked -> message = "Mantén pulsado el candado para desbloquear"
            panel -> panel = false
            visible -> visible = false
            else -> n.popBackStack()
        }
    }
    BackHandler { back() }
    val window = a.window
    DisposableEffect(item.id, p) {
        SessionState.visible = true
        val brightness = window.attributes.screenBrightness
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val listener =
            object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) {
                    error = true
                    visible = true
                }
            }
        p.addListener(listener)
        if (p.currentMediaItem?.mediaId != item.id) {
            mode(false)
            SessionState.loop.value = null
            p.disable(C.TRACK_TYPE_TEXT, false)
            p.setMediaItem(
                media(vm.app, item),
                if (at >= 0) at else if (item.done) 0 else item.position,
            )
        } else {
            if (at >= 0) jump(at)
            p.disable(C.TRACK_TYPE_VIDEO, SessionState.audio.value)
        }
        p.prepare()
        p.play()
        onDispose {
            p.removeListener(listener)
            SessionState.visible = false
            window.attributes = window.attributes.apply { screenBrightness = brightness }
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            bars.show(WindowInsetsCompat.Type.systemBars())
            a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (
                !SessionState.audio.value &&
                    p.currentMediaItem?.mediaId == item.id &&
                    !a.isChangingConfigurations
            ) {
                p.pause()
                val last = p.currentPosition
                vm.app.io.launch { vm.db.save(item.id, last, percent(last, duration)) }
            }
        }
    }
    LaunchedEffect(orientation) {
        a.requestedOrientation =
            listOf(
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
                ActivityInfo.SCREEN_ORIENTATION_LOCKED,
            )[orientation]
    }
    LaunchedEffect(p) {
        while (isActive) {
            pos = p.currentPosition
            if (p.duration > 0) duration = p.duration
            playing = p.isPlaying
            if (p.playbackState == Player.STATE_ENDED) {
                val loop = SessionState.loop.value
                if (loop != null) {
                    jump(loop.first)
                    p.play()
                } else if (config[continuous] == true && next != null) {
                    n.popBackStack()
                    n.show(next, 0)
                    break
                } else visible = true
            }
            delay(250)
        }
    }
    LaunchedEffect(visible, playing, panel, seek != null, interaction) {
        if (visible && playing && !panel && seek == null) {
            delay(3000)
            visible = false
        }
    }
    LaunchedEffect(message) {
        if (message.isNotBlank()) {
            delay(1100)
            message = ""
        }
    }
    val scope = rememberCoroutineScope()
    fun subtitle(uri: Uri?, offset: Long) {
        scope.launch {
            try {
                val new =
                    withContext(Dispatchers.IO) {
                        val dir = File(a.filesDir, "subtitles").apply { mkdirs() }
                        val source = File(dir, item.id + ".original")
                        val ext =
                            if (uri != null) {
                                val name =
                                    a.contentResolver
                                        .query(
                                            uri,
                                            arrayOf(OpenableColumns.DISPLAY_NAME),
                                            null,
                                            null,
                                            null,
                                        )
                                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                                        .orEmpty()
                                val suffix = name.substringAfterLast('.').lowercase()
                                require(suffix in listOf("srt", "vtt"))
                                val bytes =
                                    requireNotNull(a.contentResolver.openInputStream(uri)).use {
                                        it.bounded(4 * MB)
                                    }
                                source.writeBytes(bytes)
                                suffix
                            } else item.subtitle.substringAfterLast('.')
                        val path = "subtitles/${item.id}.$ext"
                        File(a.filesDir, path).writeText(shiftSubtitles(source.readText(), offset))
                        vm.db.change(item.id) { it.copy(subtitle = path, offset = offset) }
                        item.copy(subtitle = path, offset = offset)
                    }
                if (p.currentMediaItem?.mediaId == item.id) {
                    p.setMediaItem(media(vm.app, new), p.currentPosition)
                    captionsOn = true
                    p.disable(C.TRACK_TYPE_TEXT, false)
                    p.prepare()
                }
            } catch (e: Exception) {
                vm.message("Selecciona un archivo SRT o VTT válido de hasta 4 MB")
            }
        }
    }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            it?.let { subtitle(it, 0) }
        }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    player = p
                }
            },
            modifier =
                (if (aspect == 3) Modifier.align(Alignment.Center).aspectRatio(16f / 9)
                else Modifier.fillMaxSize()),
            onRelease = { it.player = null },
            update = { v ->
                v.resizeMode =
                    when (aspect) {
                        0 -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                        1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        else -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                    }
                v.subtitleView?.setFixedTextSize(
                    android.util.TypedValue.COMPLEX_UNIT_SP,
                    (config[captions] ?: 19).toFloat(),
                )
            },
        )
        if (audio)
            Column(
                Modifier.align(Alignment.Center).offset(y = (-70).dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Rounded.Headphones, null, tint = accent, modifier = Modifier.size(52.dp))
                Text("Solo audio")
            }
        if (!a.pip) {
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(locked) {
                        detectTapGestures(
                            onTap = { if (locked) back() else visible = !visible },
                            onDoubleTap = {
                                if (!locked) {
                                    val right = it.x > size.width / 2
                                    jump(pos + if (right) 10000 else -10000)
                                    message = if (right) "+10 s" else "−10 s"
                                }
                            },
                            onLongPress = {
                                if (!locked) {
                                    p.setPlaybackSpeed(2f)
                                    message = "2×"
                                }
                            },
                            onPress = {
                                try {
                                    tryAwaitRelease()
                                } finally {
                                    if (!locked) p.setPlaybackSpeed(speed)
                                }
                            },
                        )
                    }
                    .pointerInput(locked) {
                        if (!locked)
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                var scale = 1f
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.changes.size > 1) {
                                        scale *= event.calculateZoom()
                                        if (scale > 1.12f) aspect = 1
                                        else if (scale < .88f) aspect = 0
                                        event.changes.forEach { it.consume() }
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                    }
                    .pointerInput(locked) {
                        if (locked) return@pointerInput
                        var left = false
                        var amount = 0f
                        var horizontal: Boolean? = null
                        var level = 0f
                        var initial = 0L
                        val stream = AudioManager.STREAM_MUSIC
                        val max = sound.getStreamMaxVolume(stream)
                        detectDragGestures(
                            onDragStart = {
                                left = it.x < size.width / 2
                                amount = 0f
                                horizontal = null
                                initial = pos
                                level =
                                    if (left)
                                        window.attributes.screenBrightness.takeIf { b -> b >= 0 }
                                            ?: (android.provider.Settings.System.getInt(
                                                a.contentResolver,
                                                "screen_brightness",
                                                128,
                                            ) / 255f)
                                    else sound.getStreamVolume(stream).toFloat() / max
                            },
                            onDragEnd = {
                                seek?.let { jump(it) }
                                seek = null
                            },
                            onDragCancel = { seek = null },
                        ) { change, delta ->
                            change.consume()
                            if (horizontal == null) horizontal = abs(delta.x) > abs(delta.y)
                            if (horizontal == true) {
                                amount += delta.x / size.width
                                seek =
                                    (initial + (amount * minOf(180000L, duration)).toLong())
                                        .coerceIn(0, duration)
                            } else {
                                amount -= delta.y / size.height
                                val v = (level + amount).coerceIn(if (left) .01f else 0f, 1f)
                                if (left)
                                    window.attributes =
                                        window.attributes.apply { screenBrightness = v }
                                else
                                    runCatching {
                                        sound.setStreamVolume(stream, (max * v).roundToInt(), 0)
                                    }
                                message =
                                    (if (left) "Brillo " else "Volumen ") +
                                        (v * 100).roundToInt() +
                                        " %"
                            }
                        }
                    }
            )
            if (locked)
                Icon(
                    Icons.Rounded.Lock,
                    "Mantén pulsado para desbloquear",
                    Modifier.align(Alignment.BottomStart)
                        .safeDrawingPadding()
                        .padding(16.dp)
                        .size(52.dp)
                        .background(high, round)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onLongPress = {
                                    locked = false
                                    visible = true
                                },
                                onTap = { back() },
                            )
                        }
                        .padding(14.dp),
                )
            if (visible && !locked) {
                Box(
                    Modifier.fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.Black.copy(.76f),
                                    Color.Transparent,
                                    Color.Black.copy(.86f),
                                )
                            )
                        )
                )
                Row(Modifier.safeDrawingPadding(), verticalAlignment = Alignment.CenterVertically) {
                    Action(Icons.Rounded.ArrowBack, "Volver") { back() }
                    Text(
                        item.title,
                        Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Action(Icons.Rounded.PictureInPictureAlt, "Ventana flotante") { a.small() }
                    Action(Icons.Rounded.ScreenRotation, "Girar") {
                        orientation = (orientation + 1) % 4
                        message =
                            listOf("Automática", "Horizontal", "Vertical", "Fija")[orientation]
                    }
                }
                Row(
                    Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(22.dp),
                ) {
                    Action(Icons.Rounded.Replay10, "Retroceder") { jump(pos - 10000) }
                    FilledIconButton(
                        {
                            if (playing) p.pause()
                            else {
                                if (p.playbackState == Player.STATE_ENDED) jump(0)
                                p.play()
                            }
                        },
                        Modifier.size(60.dp),
                    ) {
                        Icon(
                            if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            "Reproducir o pausar",
                        )
                    }
                    Action(Icons.Rounded.Forward10, "Avanzar") { jump(pos + 10000) }
                }
                Column(
                    Modifier.align(Alignment.BottomCenter)
                        .safeDrawingPadding()
                        .padding(horizontal = 12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(clock(seek ?: pos), fontSize = 12.sp)
                        Slider(
                            (seek ?: pos)
                                .toFloat()
                                .coerceIn(0f, duration.coerceAtLeast(1).toFloat()),
                            { seek = it.toLong() },
                            Modifier.weight(1f).padding(horizontal = 10.dp),
                            valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                            onValueChangeFinished = {
                                seek?.let { jump(it) }
                                seek = null
                            },
                        )
                        Text(clock(duration), fontSize = 12.sp)
                    }
                    Options {
                        Action(Icons.Rounded.LockOpen, "Bloquear") {
                            locked = true
                            visible = false
                        }
                        TextButton({ panel = true }) { Text("${speed}×") }
                        Action(Icons.Rounded.AspectRatio, "Encuadre") {
                            aspect = (aspect + 1) % 4
                            message = listOf("Ajustar", "Rellenar", "Estirar", "16:9")[aspect]
                        }
                        Action(Icons.Rounded.Subtitles, "Subtítulos") { panel = true }
                        Action(Icons.Rounded.NoteAlt, "Notas") { panel = true }
                        Action(Icons.Rounded.MoreHoriz, "Más opciones") { panel = true }
                    }
                }
            }
            if (seek != null || message.isNotEmpty() || error)
                Text(
                    if (error) "No se pudo reproducir el archivo"
                    else seek?.let(::clock) ?: message,
                    Modifier.align(Alignment.Center)
                        .offset(y = (-58).dp)
                        .background(high, round)
                        .padding(12.dp),
                )
        }
    }

    if (panel) {
        var adding by remember { mutableStateOf<Long?>(null) }
        var editing by remember { mutableStateOf<Note?>(null) }
        ModalBottomSheet(
            { panel = false },
            containerColor = com.cinta.app.ui.panel,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.padding(horizontal = 20.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 32.dp)
            ) {
                Label("Velocidad · ${speed}×")
                Slider(
                    speed,
                    {
                        speed = (it * 20).roundToInt() / 20f
                        p.setPlaybackSpeed(speed)
                    },
                    valueRange = .5f..2f,
                )
                Options {
                    listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { v ->
                        Choice("$v×", v == speed) {
                            speed = v
                            p.setPlaybackSpeed(v)
                        }
                    }
                }
                SwitchLine("Solo audio en segundo plano", audio) { mode(it) }
                Label("Bucle A–B")
                Options {
                    Choice(start?.let { "A · " + clock(it) } ?: "Fijar A", start != null) {
                        start = pos
                        SessionState.loop.value = null
                    }
                    Choice(ab?.let { "B · " + clock(it.second) } ?: "Fijar B", ab != null) {
                        if (start != null && pos > start!! + 200) {
                            SessionState.loop.value = start!! to pos
                            jump(start!!)
                        } else vm.message("Fija A antes de B")
                    }
                    TextButton({
                        start = null
                        SessionState.loop.value = null
                    }) {
                        Text("Quitar")
                    }
                }
                Label("Notas")
                TextButton({ adding = pos }) { Text("+ Nota en ${clock(pos)}") }
                LocalNotes.current
                    .filter { it.item == item.id }
                    .forEach { note ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                {
                                    jump(note.time)
                                    panel = false
                                },
                                Modifier.weight(1f),
                            ) {
                                Text(clock(note.time) + "  " + note.text)
                            }
                            Action(Icons.Rounded.Edit, "Editar") {
                                editing = note
                                adding = note.time
                            }
                            Action(Icons.Rounded.Delete, "Eliminar") {
                                vm.io { vm.db.remove(note) }
                            }
                        }
                    }
                Label("Subtítulos")
                SwitchLine("Mostrar subtítulos", captionsOn) {
                    captionsOn = it
                    p.disable(C.TRACK_TYPE_TEXT, !it)
                }
                TextButton({ picker.launch(arrayOf("*/*")) }) { Text("Cargar SRT o VTT") }
                Meta("Tamaño · ${config[captions]?:19} sp")
                Slider(
                    (config[captions] ?: 19).toFloat(),
                    { vm.pref(captions, it.toInt()) },
                    valueRange = 12f..36f,
                )
                if (item.subtitle.isNotEmpty())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ subtitle(null, item.offset - 250) }) { Text("−250 ms") }
                        Text("${item.offset} ms")
                        TextButton({ subtitle(null, item.offset + 250) }) { Text("+250 ms") }
                    }
            }
            adding?.let { timestamp ->
                Input(
                    "Nota · " + clock(timestamp),
                    editing?.text.orEmpty(),
                    {
                        adding = null
                        editing = null
                    },
                ) { text ->
                    val note =
                        editing?.copy(text = text)
                            ?: Note(item = item.id, time = timestamp, text = text)
                    if (text.isNotEmpty()) vm.io { vm.db.note(note) }
                }
            }
        }
    }
}
