package com.cinta.app.ui

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.cinta.app.MainActivity
import com.cinta.app.data.*
import com.cinta.app.domain.clock
import com.cinta.app.player.ReelPlayer
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

@Composable
fun ReelViewer(id: String) {
    val catalog: ReelCatalog = viewModel(viewModelStoreOwner = host)
    val lists by catalog.lists.collectAsStateWithLifecycle()
    val feed = lists[id]
    if (feed == null || feed.clips.isEmpty()) {
        Page {
            Header("Reels")
            if (feed == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else Empty(Icons.Rounded.VideoLibrary, "Sin videos", feed.problem.orEmpty())
        }
        return
    }
    key(id) { ReelFeed(feed) }
}

private fun MainActivity.shareClip(clip: Item) {
    val uri = Uri.parse(clip.source)
    val send =
        Intent(Intent.ACTION_SEND).apply {
            type = "video/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(clip.title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    runCatching { startActivity(Intent.createChooser(send, "Compartir video")) }
        .onFailure { model.message("No se pudo compartir este video. Comprueba el acceso.") }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun ReelFeed(feed: ReelList) {
    val a = host
    val vm = model
    val n = nav
    val section = feed.section
    val scope = rememberCoroutineScope()
    val library by vm.items.collectAsStateWithLifecycle()
    var sort by rememberSaveable { mutableStateOf(section.defaultSort) }
    var seed by rememberSaveable { mutableIntStateOf(0) }
    var clips by remember(feed) { mutableStateOf(feed.clips) }
    var changing by remember { mutableStateOf(false) }
    val pager = rememberPagerState(pageCount = { clips.size })
    val index = pager.settledPage.coerceIn(clips.indices)
    val clip = clips[index]
    val saved = remember(library, clip.source) { library.firstOrNull { it.source == clip.source } }
    val favorite = saved?.favorite ?: clip.favorite
    var zoom by rememberSaveable { mutableStateOf(section.defaultResizeMode == ReelResize.ZOOM) }
    var loop by rememberSaveable { mutableStateOf(true) }
    var muted by rememberSaveable { mutableStateOf(false) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    var boost by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var paused by rememberSaveable { mutableStateOf(false) }
    var resumeSource by rememberSaveable { mutableStateOf("") }
    var resumePosition by rememberSaveable { mutableLongStateOf(0L) }
    var reaction by remember { mutableStateOf<ImageVector?>(null) }
    var feedback by remember { mutableIntStateOf(0) }
    var feedPlayer by remember { mutableStateOf<ReelPlayer?>(null) }
    var opening by remember { mutableStateOf(false) }
    var restoreOrder by remember { mutableStateOf(seed != 0) }
    val scrolling = pager.isScrollInProgress

    fun react(icon: ImageVector) {
        reaction = icon
        feedback++
    }
    LaunchedEffect(feedback) {
        delay(630)
        reaction = null
    }

    fun toggleFavorite() {
        vm.io { vm.db.reelItem(clip, true) }
        react(if (favorite) Icons.Rounded.FavoriteBorder else Icons.Rounded.Favorite)
    }

    val activeFavorite by rememberUpdatedState(newValue = { toggleFavorite() })

    fun back() {
        if (menu) menu = false
        else {
            feedPlayer?.engine?.pause()
            n.popBackStack()
        }
    }
    BackHandler { back() }

    // Keep the active URI in place even when sorting tens of thousands of clips.
    fun reorder(order: ReelSort, restoring: Boolean = false) {
        if (changing || scrolling) return
        val selected = clip.source
        changing = true
        scope.launch {
            try {
                if (!restoring) seed = Random.nextInt(1, Int.MAX_VALUE)
                val (sorted, page) =
                    withContext(Dispatchers.Default) {
                        val result = orderedReels(feed.clips, order, seed)
                        result to
                            if (restoring) index else result.indexOfFirst { it.source == selected }
                    }
                sort = order
                clips = sorted
                pager.requestScrollToPage(page.coerceIn(sorted.indices))
                snapshotFlow { pager.settledPage }.first { it == page }
            } finally {
                changing = false
                restoreOrder = false
            }
        }
    }
    LaunchedEffect(Unit) { if (restoreOrder) reorder(sort, true) }

    LifecycleResumeEffect(section.id) {
        val window = a.window
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        val behavior = bars.systemBarsBehavior
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        a.controller?.pause()
        val active = ReelPlayer(a)
        feedPlayer = active
        opening = false
        onPauseOrDispose {
            active.source?.let {
                resumeSource = it
                resumePosition = active.engine.currentPosition.coerceAtLeast(0)
            }
            boost = false
            feedPlayer = null
            active.release()
            bars.systemBarsBehavior = behavior
            bars.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    val reel = feedPlayer
    val player = reel?.engine
    LaunchedEffect(reel, muted, loop, speed, boost) {
        if (player != null) {
            player.volume = if (muted) 0f else 1f
            player.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            player.setPlaybackSpeed(if (boost) 2f else speed)
        }
    }
    LaunchedEffect(reel, scrolling, clip.source, changing, restoreOrder, paused, opening) {
        if (reel == null || changing || restoreOrder) return@LaunchedEffect
        if (scrolling || opening) {
            reel.engine.pause()
            return@LaunchedEffect
        }
        val same = resumeSource == clip.source
        if (!same) {
            paused = false
            resumeSource = clip.source
            resumePosition = 0
        }
        reel.select(clip.source, resumePosition, !paused || !same)
    }
    // A change to isScrollInProgress must not cancel our own auto-advance animation.
    LaunchedEffect(reel) {
        if (reel == null) return@LaunchedEffect
        snapshotFlow { reel.ended && !pager.isScrollInProgress && !changing && !opening }
            .collect { advance ->
                val page = pager.settledPage
                if (advance && clips.getOrNull(page)?.source == reel.source) {
                    if (loop || clips.size == 1) {
                        reel.engine.seekTo(0)
                        reel.engine.play()
                    } else if (page == clips.lastIndex) pager.scrollToPage(0)
                    else pager.animateScrollToPage(page + 1)
                }
            }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // One surface behind the pager. Only an idle, rendered page is transparent.
        if (player != null)
            AndroidView(
                factory = { ctx -> PlayerView(ctx).apply { useController = false } },
                modifier = Modifier.fillMaxSize(),
                update = { view ->
                    view.player = player
                    view.resizeMode =
                        if (zoom) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        else AspectRatioFrameLayout.RESIZE_MODE_FIT
                },
                onRelease = { it.player = null },
            )
        VerticalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
            key = { clips[it].source },
            userScrollEnabled = !changing && !opening,
            beyondViewportPageCount = 1,
        ) { page ->
            val row = clips[page]
            val cover = scrolling || page != index || reel?.rendered != row.source || reel.failed
            Box(
                Modifier.fillMaxSize().pointerInput(row.source, reel) {
                    detectTapGestures(
                        onTap = {
                            if (reel != null && reel.source == row.source) {
                                paused = reel.engine.playWhenReady
                                if (paused) reel.engine.pause() else reel.engine.play()
                                react(if (paused) Icons.Rounded.Pause else Icons.Rounded.PlayArrow)
                            }
                        },
                        onDoubleTap = { activeFavorite() },
                        onLongPress = { boost = true },
                        onPress = {
                            try {
                                tryAwaitRelease()
                            } finally {
                                boost = false
                            }
                        },
                    )
                }
            ) {
                if (cover) ReelCover(row, Modifier.fillMaxSize().background(Color.Black), zoom)
            }
        }
        Box(
            Modifier.fillMaxWidth()
                .height(230.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.9f)))
                )
        )
        val bubble = Color.Black.copy(.52f)
        Box(
            Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            ReelButton(Icons.AutoMirrored.Rounded.ArrowBack, "Volver", click = ::back)
            if (boost)
                Text(
                    "2×",
                    Modifier.align(Alignment.TopCenter)
                        .background(bubble, CircleShape)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            AnimatedVisibility(
                reaction != null,
                Modifier.align(Alignment.Center),
                enter = fadeIn() + scaleIn(initialScale = .7f),
                exit = fadeOut() + scaleOut(),
            ) {
                Icon(
                    reaction ?: Icons.Rounded.PlayArrow,
                    null,
                    Modifier.size(68.dp).background(bubble, CircleShape).padding(14.dp),
                    tint =
                        if (reaction == Icons.Rounded.Favorite) Color(0xFFFF6588) else Color.White,
                )
            }
            if (reel?.failed == true && !scrolling) {
                Text(
                    "No se pudo abrir el video. Comprueba el acceso a la carpeta o desliza para continuar.",
                    Modifier.align(Alignment.Center)
                        .padding(horizontal = 54.dp)
                        .background(bubble, round)
                        .padding(15.dp),
                )
            }
            Column(
                Modifier.align(Alignment.BottomEnd)
                    .padding(bottom = 68.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                ReelButton(
                    if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    if (favorite) "Quitar favorito" else "Favorito",
                    if (favorite) Color(0xffff6588) else Color.White,
                    ::toggleFavorite,
                )
                ReelButton(
                    if (muted) Icons.AutoMirrored.Rounded.VolumeOff
                    else Icons.AutoMirrored.Rounded.VolumeUp,
                    if (muted) "Activar sonido" else "Silenciar",
                ) {
                    muted = !muted
                }
                ReelButton(
                    if (zoom) Icons.Rounded.ZoomInMap else Icons.Rounded.ZoomOutMap,
                    if (zoom) "Ajustar" else "Llenar",
                ) {
                    zoom = !zoom
                }
                ReelButton(
                    if (loop) Icons.Rounded.RepeatOne else Icons.Rounded.SkipNext,
                    if (loop) "Avanzar al terminar" else "Repetir video",
                ) {
                    loop = !loop
                }
                ReelButton(
                    Icons.Rounded.Shuffle,
                    if (sort == ReelSort.RANDOM) "Recuperar orden" else "Aleatorio",
                    if (sort == ReelSort.RANDOM) accent else Color.White,
                ) {
                    reorder(
                        if (sort == ReelSort.RANDOM)
                            section.defaultSort.takeUnless { it == ReelSort.RANDOM }
                                ?: ReelSort.RECENT
                        else ReelSort.RANDOM
                    )
                }
                Box {
                    ReelButton(Icons.Rounded.MoreVert, "Más") { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(
                            { Text("Abrir en reproductor completo") },
                            enabled = !opening && !scrolling,
                            onClick = {
                                menu = false
                                val position = player?.currentPosition?.coerceAtLeast(0) ?: 0L
                                opening = true
                                player?.pause()
                                scope.launch {
                                    try {
                                        val full = vm.db.reelItem(clip, false)
                                        vm.db.change(full.id) {
                                            it.copy(
                                                duration =
                                                    reel?.duration?.takeIf { d -> d > 0 }
                                                        ?: it.duration
                                            )
                                        }
                                        vm.items.first { list -> list.any { it.id == full.id } }
                                        n.show(full, position)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        opening = false
                                        vm.message("No se pudo abrir el reproductor")
                                    }
                                }
                            },
                        )
                        DropdownMenuItem(
                            { Text("Compartir") },
                            {
                                menu = false
                                a.shareClip(clip)
                            },
                        )
                        HorizontalDivider()
                        Text(
                            "Velocidad · ${speed}×",
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        Slider(
                            speed,
                            { speed = it },
                            Modifier.width(244.dp).padding(horizontal = 16.dp),
                            valueRange = .5f..2f,
                            steps = 5,
                        )
                        Meta("   Orden")
                        ReelSort.entries.forEach { order ->
                            DropdownMenuItem(
                                {
                                    Text(
                                        order.label,
                                        color = if (sort == order) accent else Color.White,
                                    )
                                },
                                {
                                    menu = false
                                    reorder(order)
                                },
                            )
                        }
                    }
                }
            }
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
                Row(Modifier.padding(end = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        section.name,
                        Modifier.weight(1f, false)
                            .background(bubble, CircleShape)
                            .border(stroke, CircleShape)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        color = accent,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${index+1} / ${clips.size}",
                        Modifier.padding(start = 10.dp),
                        fontSize = 13.sp,
                    )
                }
                Text(
                    clip.title.substringBeforeLast('.'),
                    Modifier.padding(top = 8.dp, end = 64.dp),
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                key(clip.source, reel) { ReelSeek(reel) }
            }
        }
    }
}

@Composable
private fun ReelButton(
    icon: ImageVector,
    label: String,
    tint: Color = Color.White,
    click: () -> Unit,
) {
    IconButton(click, Modifier.size(48.dp).background(Color.Black.copy(.50f), CircleShape)) {
        Icon(icon, label, tint = tint)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReelSeek(reel: ReelPlayer?) {
    var position by remember { mutableLongStateOf(0) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    val duration = reel?.duration ?: 0L
    LaunchedEffect(reel) {
        if (reel != null)
            while (isActive) {
                position = reel.engine.currentPosition
                delay(200)
            }
    }
    Box(Modifier.fillMaxWidth().height(52.dp), contentAlignment = Alignment.Center) {
        val limit = duration.coerceAtLeast(1).toFloat()
        Slider(
            scrub ?: position.toFloat().coerceIn(0f, limit),
            { scrub = it },
            enabled = duration > 0,
            valueRange = 0f..limit,
            onValueChangeFinished = {
                scrub?.let {
                    reel?.engine?.seekTo(it.toLong())
                    position = it.toLong()
                }
                scrub = null
            },
            thumb = {
                Box(
                    Modifier.size(if (scrub == null) 9.dp else 16.dp)
                        .background(accent, CircleShape)
                )
            },
            track = { state ->
                Box(Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(.35f))) {
                    Box(
                        Modifier.fillMaxHeight()
                            .fillMaxWidth((state.value / limit).coerceIn(0f, 1f))
                            .background(accent)
                    )
                }
            },
        )
        scrub?.let {
            Text(
                clock(it.toLong()) + " / " + clock(duration),
                Modifier.offset(y = (-42).dp).background(high, round).padding(10.dp),
            )
        }
    }
}
