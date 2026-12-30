package com.cinta.app.ui

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.*
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.compose.*
import androidx.activity.result.IntentSenderRequest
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
import com.cinta.app.vault.*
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
fun PlayerScreen(initial: Item, at: Long) {
    val a = host
    val p = a.controller ?: return
    val vm = model
    val n = nav
    val config = prefs
    val liveVideos = LocalItems.current.filter { it.video }
    var currentId by rememberSaveable { mutableStateOf(initial.id) }
    var snapshot by remember { mutableStateOf(initial) }
    val found = liveVideos.firstOrNull { it.id == currentId }
    LaunchedEffect(found) {
        if (found != null) snapshot = found
    }
    val item = found ?: snapshot
    val sortMode = SortOrder.of(config[sortVideos])
    val playlist =
        remember(liveVideos, currentId, sortMode, item.id) {
            val byId = liveVideos.associateBy { it.id }
            val queued = PlayQueue.ids.mapNotNull { byId[it] }
            val base =
                if (queued.any { it.id == currentId }) queued
                else sortItems(liveVideos.filter { it.folder == item.folder }, sortMode)
            if (base.any { it.id == item.id }) base else base + item
        }
    val sound = a.getSystemService(AudioManager::class.java)
    val audio by SessionState.audio.collectAsStateWithLifecycle()
    val ab by SessionState.loop.collectAsStateWithLifecycle()
    var resumeAt by rememberSaveable { mutableLongStateOf(at) }
    var start by remember { mutableStateOf<Long?>(null) }
    var visible by remember { mutableStateOf(true) }
    var locked by rememberSaveable { mutableStateOf(false) }
    var panel by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var pos by remember { mutableLongStateOf(item.position) }
    var duration by remember { mutableLongStateOf(item.duration) }
    var seek by remember { mutableStateOf<Long?>(null) }
    var sliderScrubbing by remember { mutableStateOf(false) }
    val scrubProvider =
        rememberScrubThumbnailProvider(item.source) {
            ScrubThumbnailProvider(
                ScrubSource.UriSource(a.applicationContext, Uri.parse(item.source))
            )
        }
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(p.playbackParameters.speed) }
    var aspect by rememberSaveable { mutableIntStateOf(0) }
    var orientation by rememberSaveable { mutableIntStateOf(0) }
    var captionsOn by remember { mutableStateOf(true) }
    var interaction by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf(false) }
    var moveBusy by remember { mutableStateOf(false) }
    var showVaultAuth by remember { mutableStateOf(false) }
    var showSplitPicker by remember { mutableStateOf(false) }
    var splitSecond by remember { mutableStateOf<Item?>(null) }
    var splitStartPos by remember { mutableLongStateOf(0L) }
    var moveProgress by remember { mutableFloatStateOf(0f) }
    var awaitingDelete by remember { mutableStateOf<VaultVideo?>(null) }
    var deleteNeedsRetry by remember { mutableStateOf(false) }
    var deleteResult by remember { mutableStateOf<Int?>(null) }
    var writeGranted by remember { mutableStateOf<Boolean?>(null) }
    var resumeAfterCancel by remember { mutableStateOf(false) }
    val savedPositions = remember { mutableStateMapOf<String, Long>() }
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
    fun saveProgress(target: Item, position: Long, dur: Long) {
        vm.app.io.launch { vm.db.save(target.id, position, percent(position, dur)) }
    }
    fun switchTo(target: Item) {
        if (moveBusy || showVaultAuth) return
        if (target.id == item.id) return
        val last = p.currentPosition.coerceAtLeast(0L)
        val dur = if (duration > 0) duration else item.duration
        savedPositions[item.id] = last
        saveProgress(item, last, dur)
        SessionState.loop.value = null
        start = null
        seek = null
        error = false
        panel = false
        interaction++
        visible = true
        currentId = target.id
        pos = savedPositions[target.id] ?: if (target.done) 0 else target.position
        duration = target.duration
        vm.io { vm.db.open(target.id) }
    }
    fun step(delta: Int) {
        if (locked || moveBusy || showVaultAuth) return
        val index = playlist.indexOfFirst { it.id == item.id }
        val target = playlist.getOrNull(index + delta)
        if (target == null) {
            message = if (delta > 0) "Último video" else "Primer video"
            interaction++
            return
        }
        switchTo(target)
    }
    fun back() {
        when {
            panel -> panel = false
            moveBusy -> Unit
            else -> n.popBackStack()
        }
    }
    BackHandler { back() }
    val window = a.window
    DisposableEffect(Unit) {
        SessionState.visible = true
        val brightness = window.attributes.screenBrightness
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            SessionState.visible = false
            window.attributes = window.attributes.apply { screenBrightness = brightness }
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            bars.show(WindowInsetsCompat.Type.systemBars())
            a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    DisposableEffect(item.id, p) {
        val listener =
            object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) {
                    error = true
                    visible = true
                }
            }
        p.addListener(listener)
        val startPosition = resumeAt
        if (p.currentMediaItem?.mediaId != item.id) {
            mode(false)
            SessionState.loop.value = null
            p.disable(C.TRACK_TYPE_TEXT, false)
            val position =
                if (startPosition >= 0) startPosition
                else savedPositions[item.id] ?: if (item.done) 0 else item.position
            p.setMediaItem(media(vm.app, item), position)
        } else {
            if (startPosition >= 0) jump(startPosition)
            p.disable(C.TRACK_TYPE_VIDEO, SessionState.audio.value)
        }
        resumeAt = -1L
        p.prepare()
        p.play()
        onDispose {
            p.removeListener(listener)
            if (
                !SessionState.audio.value &&
                    p.currentMediaItem?.mediaId == item.id &&
                    !a.isChangingConfigurations
            ) {
                p.pause()
                val last = p.currentPosition.coerceAtLeast(0L)
                val dur = if (duration > 0) duration else item.duration
                savedPositions[item.id] = last
                saveProgress(item, last, dur)
            }
        }
    }
    LaunchedEffect(item.id) {
        pos = savedPositions[item.id] ?: if (item.done) 0 else item.position
        duration = item.duration
        seek = null
        sliderScrubbing = false
        error = false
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
    LaunchedEffect(item.id, p) {
        while (isActive) {
            pos = p.currentPosition.coerceAtLeast(0L)
            if (p.duration > 0) duration = p.duration
            playing = p.isPlaying
            if (p.playbackState == Player.STATE_ENDED) {
                val loop = SessionState.loop.value
                if (loop != null) {
                    jump(loop.first)
                    p.play()
                } else if (config[continuous] == true) {
                    val index = playlist.indexOfFirst { it.id == item.id }
                    val nextItem = playlist.getOrNull(index + 1)
                    if (nextItem != null) {
                        switchTo(nextItem)
                        break
                    } else visible = true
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
    val deleteLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            res -> deleteResult = res.resultCode
        }
    val legacyWriteLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            writeGranted = granted
        }

    fun resumeAfterFailedMove() {
        if (
            resumeAfterCancel &&
                VaultManager.isForeground() &&
                p.currentMediaItem?.mediaId == item.id
        ) {
            runCatching { p.play() }
        }
        resumeAfterCancel = false
    }

    fun failMove(video: VaultVideo?, reason: String) {
        scope.launch {
            if (video != null) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        VaultManager.withStore(a) { it.rollbackVideo(video.id) }
                    }
                }
            }
            withContext(Dispatchers.Main) {
                awaitingDelete = null
                moveBusy = false
                deleteNeedsRetry = false
                VaultManager.endPendingSave()
                VaultManager.lock()
                vm.message(reason)
            }
            resumeAfterFailedMove()
        }
    }

    fun finishMove(video: VaultVideo) {
        scope.launch {
            withContext(NonCancellable) {
                var pendingCleared = false
                withContext(Dispatchers.IO) {
                    pendingCleared =
                        runCatching {
                            VaultManager.withStore(a) { it.markPendingCleared(video.id) }
                        }.isSuccess
                    runCatching { VaultManager.purgeCintaEntry(vm.app, item.id, item.source) }
                }
                withContext(Dispatchers.Main) {
                    awaitingDelete = null
                    moveBusy = false
                    resumeAfterCancel = false
                    runCatching {
                        p.stop()
                        p.clearMediaItems()
                    }
                    SessionState.audio.value = false
                    SessionState.visible = false
                    VaultManager.endPendingSave()
                    VaultManager.lock()
                    vm.message(
                        if (pendingCleared) "Video movido a la bóveda"
                        else "Video guardado en la bóveda"
                    )
                    n.popBackStack()
                }
            }
            vm.scan()
        }
    }

    fun deleteDirect() {
        val video = awaitingDelete ?: return
        scope.launch {
            try {
                val deleted =
                    withContext(Dispatchers.IO) {
                        val rows =
                            a.contentResolver.delete(Uri.parse(item.source), null, null)
                        // Si ya no existe el original, la copia en la bóveda es la única.
                        rows > 0 || !VaultManager.sourceExists(a, item.source)
                    }
                withContext(Dispatchers.Main) {
                    if (deleted) deleteResult = Activity.RESULT_OK
                    else failMove(video, "No se pudo eliminar el original; se conservó")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (Build.VERSION.SDK_INT == 29 && e is RecoverableSecurityException) {
                        deleteNeedsRetry = true
                        try {
                            deleteLauncher.launch(
                                IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender)
                                    .build()
                            )
                        } catch (t: Throwable) {
                            deleteNeedsRetry = false
                            failMove(video, "No se pudo pedir permiso para borrar el original")
                        }
                    } else {
                        failMove(video, "No se pudo eliminar el original; se conservó")
                    }
                }
            }
        }
    }

    fun startOriginalDelete() {
        val video = awaitingDelete ?: return
        val uri = Uri.parse(item.source)
        when {
            Build.VERSION.SDK_INT >= 30 -> {
                try {
                    val sender =
                        MediaStore.createDeleteRequest(a.contentResolver, listOf(uri)).intentSender
                    deleteNeedsRetry = false
                    deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                } catch (e: Exception) {
                    failMove(video, "No se pudo pedir permiso para borrar el original")
                }
            }
            Build.VERSION.SDK_INT == 29 -> {
                deleteNeedsRetry = false
                deleteDirect()
            }
            else -> {
                if (
                    a.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                        PackageManager.PERMISSION_GRANTED
                ) {
                    deleteNeedsRetry = false
                    deleteDirect()
                } else {
                    deleteNeedsRetry = false
                    legacyWriteLauncher.launch(
                        android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                    )
                }
            }
        }
    }

    fun beginCopy() {
        if (moveBusy) return
        val uri = Uri.parse(item.source)
        moveBusy = true
        moveProgress = 0f
        awaitingDelete = null
        deleteNeedsRetry = false
        deleteResult = null
        writeGranted = null
        resumeAfterCancel = p.isPlaying
        runCatching { p.pause() }
        VaultManager.beginPendingSave()
        scope.launch {
            var committed: VaultVideo? = null
            try {
                val video =
                    VaultManager.stageAndCommit(
                        app = vm.app,
                        uri = uri,
                        title = item.title,
                        duration = item.duration,
                        width = item.width,
                        height = item.height,
                    ) { done ->
                        val total = item.size
                        moveProgress =
                            if (total > 0) {
                                (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            } else 0f
                    }
                committed = video
                withContext(Dispatchers.Main) {
                    awaitingDelete = video
                    moveProgress = 1f
                    startOriginalDelete()
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    val done = committed
                    if (done != null) {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                VaultManager.withStore(a) { it.rollbackVideo(done.id) }
                            }
                        }
                        awaitingDelete = null
                    }
                    moveBusy = false
                    VaultManager.endPendingSave()
                    if (done != null) VaultManager.lock()
                }
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    awaitingDelete = committed
                    failMove(
                        committed,
                        e.message?.takeIf { it.isNotBlank() }
                            ?: "No se pudo guardar en la bóveda",
                    )
                }
            }
        }
    }

    fun requestMove() {
        if (moveBusy) return
        runCatching { VaultManager.refresh(a) }
        if (VaultManager.isUnlocked()) {
            beginCopy()
        } else {
            VaultManager.touch()
            showVaultAuth = true
        }
    }

    val moveGesture = rememberUpdatedState(newValue = { requestMove() })
    val stepGesture = rememberUpdatedState(newValue = { delta: Int -> step(delta) })

    LaunchedEffect(deleteResult) {
        val result = deleteResult ?: return@LaunchedEffect
        deleteResult = null
        val video = awaitingDelete ?: return@LaunchedEffect
        when {
            result == Activity.RESULT_OK && deleteNeedsRetry -> {
                deleteNeedsRetry = false
                deleteDirect()
            }
            result == Activity.RESULT_OK -> finishMove(video)
            else -> failMove(video, "Se canceló el borrado del original; no se movió")
        }
    }
    LaunchedEffect(writeGranted) {
        val granted = writeGranted ?: return@LaunchedEffect
        writeGranted = null
        if (awaitingDelete == null) return@LaunchedEffect
        if (granted) deleteDirect()
        else failMove(awaitingDelete, "Permiso de escritura necesario; no se movió")
    }

    DisposableEffect(showVaultAuth) {
        if (showVaultAuth) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (showVaultAuth) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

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
    val secondItem = splitSecond
    if (secondItem != null) {
        SplitPlayerScreen(
            first = SplitEntry.Normal(item),
            second = SplitEntry.Normal(secondItem),
            firstStartPosition = splitStartPos,
            onExit = { remaining, remainingPos ->
                splitSecond = null
                if (remaining is SplitEntry.Normal) {
                    resumeAt = remainingPos
                    if (remaining.item.id != item.id) {
                        currentId = remaining.item.id
                        snapshot = remaining.item
                        pos = remainingPos
                        duration = remaining.item.duration
                        vm.io { vm.db.open(remaining.item.id) }
                    } else {
                        pos = remainingPos
                        jump(remainingPos)
                        p.play()
                    }
                }
            },
        )
        return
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
                                var fourStart: Float? = null
                                var fourTriggered = false
                                var fourSeen = false
                                var hadTwo = false
                                var finalized = false
                                var twoEligible = true
                                var pinching = false
                                var twoStartX = 0f
                                var twoStartY = 0f
                                var twoStartSpan = 0f
                                var lastTwoDx = 0f
                                var lastTwoDy = 0f
                                val swipeThreshold = maxOf(72.dp.toPx(), size.width * 0.16f)
                                fun metrics(event: PointerEvent): FloatArray {
                                    val pts = event.changes.filter { it.pressed }.map { it.position }
                                    if (pts.size < 2) return floatArrayOf(0f, 0f, 0f)
                                    val cx = pts.sumOf { it.x.toDouble() } / pts.size
                                    val cy = pts.sumOf { it.y.toDouble() } / pts.size
                                    val span =
                                        if (pts.size == 2)
                                            hypot(
                                                (pts[0].x - pts[1].x).toDouble(),
                                                (pts[0].y - pts[1].y).toDouble(),
                                            ).toFloat()
                                        else {
                                            var acc = 0.0
                                            for (pt in pts) {
                                                val dx = pt.x - cx
                                                val dy = pt.y - cy
                                                acc += dx * dx + dy * dy
                                            }
                                            sqrt(acc).toFloat()
                                        }
                                    return floatArrayOf(span, cx.toFloat(), cy.toFloat())
                                }
                                fun finishTwo() {
                                    if (finalized || !hadTwo) return
                                    finalized = true
                                    if (
                                        !fourSeen &&
                                            twoEligible &&
                                            !pinching &&
                                            abs(lastTwoDx) >= swipeThreshold &&
                                            abs(lastTwoDx) > abs(lastTwoDy) * 1.5f
                                    ) {
                                        stepGesture.value(if (lastTwoDx < 0f) 1 else -1)
                                    }
                                }
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val pressed = event.changes.count { it.pressed }
                                    if (pressed >= 4) {
                                        fourSeen = true
                                        twoEligible = false
                                        val span = metrics(event)[0]
                                        if (span > 0f) {
                                            val start = fourStart
                                            if (start == null) fourStart = span
                                            else if (!fourTriggered && span > start * 1.35f) {
                                                fourTriggered = true
                                                moveGesture.value()
                                            }
                                        }
                                        event.changes.forEach { it.consume() }
                                    } else if (fourSeen && pressed > 0) {
                                        fourStart = null
                                        event.changes.forEach { it.consume() }
                                    } else if (pressed == 3) {
                                        fourStart = null
                                        hadTwo = true
                                        twoEligible = false
                                        event.changes.forEach { it.consume() }
                                    } else if (pressed == 2) {
                                        fourStart = null
                                        val m = metrics(event)
                                        val span = m[0]
                                        val cx = m[1]
                                        val cy = m[2]
                                        if (!hadTwo) {
                                            hadTwo = true
                                            twoStartX = cx
                                            twoStartY = cy
                                            twoStartSpan = span
                                            lastTwoDx = 0f
                                            lastTwoDy = 0f
                                        } else {
                                            lastTwoDx = cx - twoStartX
                                            lastTwoDy = cy - twoStartY
                                            if (twoStartSpan > 0f) {
                                                val deltaSpan = span - twoStartSpan
                                                val minPinchPx = 24.dp.toPx()
                                                val ratio = span / twoStartSpan
                                                if (ratio > 1.12f && deltaSpan > minPinchPx) {
                                                    pinching = true
                                                    aspect = 1
                                                } else if (ratio < 0.88f && -deltaSpan > minPinchPx) {
                                                    pinching = true
                                                    aspect = 0
                                                }
                                            }
                                        }
                                        event.changes.forEach { it.consume() }
                                    } else if (pressed == 0) {
                                        if (hadTwo) {
                                            finishTwo()
                                            event.changes.forEach { it.consume() }
                                        }
                                    } else if (hadTwo) {
                                        // Un dedo se levantó de un gesto de dos: bloquear el arrastre de uno.
                                        finishTwo()
                                        event.changes.forEach { it.consume() }
                                    }
                                } while (event.changes.any { it.pressed })
                                finishTwo()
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
                                onTap = { message = "Mantén pulsado para desbloquear" },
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
                        ScrubPreviewSlider(
                            position = pos,
                            duration = duration,
                            seekPosition = if (sliderScrubbing) seek else null,
                            onSeekChange = {
                                sliderScrubbing = true
                                seek = it
                            },
                            onSeekFinish = {
                                seek?.let { jump(it) }
                                seek = null
                                sliderScrubbing = false
                            },
                            provider = scrubProvider,
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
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
                        TextButton({
                            val others = liveVideos.filter { it.id != item.id }
                            if (others.isEmpty()) {
                                message = "No hay otro video para dividir"
                            } else {
                                showSplitPicker = true
                            }
                        }) {
                            Icon(Icons.Rounded.Splitscreen, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Dividir")
                        }
                        Action(Icons.Rounded.Subtitles, "Subtítulos") { panel = true }
                        Action(Icons.Rounded.NoteAlt, "Notas") { panel = true }
                        Action(Icons.Rounded.MoreHoriz, "Más opciones") { panel = true }
                    }
                }
            }
            if ((seek != null && !sliderScrubbing) || message.isNotEmpty() || error)
                Text(
                    if (error) "No se pudo reproducir el archivo"
                    else seek?.let(::clock) ?: message,
                    Modifier.align(Alignment.Center)
                        .offset(y = (-58).dp)
                        .background(high, round)
                        .padding(12.dp),
                )
        }
        if (moveBusy) {
            val waiting = awaitingDelete != null
            Box(
                Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = .72f))
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Initial).changes.forEach {
                                    it.consume()
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        if (waiting) "Confirmando borrado del original…"
                        else "Guardando en la bóveda…"
                    )
                    LinearProgressIndicator(
                        progress = { if (waiting) 1f else moveProgress },
                        Modifier.width(220.dp),
                    )
                    if (!waiting) Meta("${(moveProgress * 100).roundToInt()} %")
                }
            }
        }
    }

    if (showSplitPicker) {
        val options =
            remember(liveVideos, item.id) {
                liveVideos.filter { it.id != item.id }.map { SplitEntry.Normal(it) }
            }
        SplitVideoPickerDialog(
            options = options,
            onPick = { picked ->
                showSplitPicker = false
                if (picked is SplitEntry.Normal) {
                    val last = p.currentPosition.coerceAtLeast(0L)
                    saveProgress(item, last, if (duration > 0) duration else item.duration)
                    p.pause()
                    splitStartPos = last
                    splitSecond = picked.item
                }
            },
            onDismiss = { showSplitPicker = false },
        )
    }

    if (showVaultAuth) {
        VaultAuthDialog(
            onDismiss = { showVaultAuth = false },
            onUnlocked = {
                showVaultAuth = false
                VaultManager.touch()
                beginCopy()
            },
        )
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
