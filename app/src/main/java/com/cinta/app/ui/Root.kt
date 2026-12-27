package com.cinta.app.ui

import android.Manifest.permission.*
import android.content.*
import android.net.Uri
import android.os.Build.VERSION.SDK_INT
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.*
import com.cinta.app.*
import com.cinta.app.R
import com.cinta.app.data.*
import com.cinta.app.domain.*
import com.cinta.app.offline.*
import com.cinta.app.player.*
import com.cinta.app.vault.VaultManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf

@Composable
fun CintaUI(a: MainActivity) {
    val vm = a.model
    val p by vm.prefs.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val notes by vm.notes.collectAsStateWithLifecycle()
    val n = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val color = p[theme] ?: 0
    val scheme =
        darkColorScheme(
            primary = accents[color],
            onPrimary = ink,
            secondary = secondary[color],
            background = ink,
            surface = panel,
            surfaceContainer = panel,
            surfaceContainerHigh = high,
            onSurface = Color(0xFFF4F6FC),
            onBackground = Color(0xFFF4F6FC),
            onSurfaceVariant = faint,
            outline = Color(0xff505667),
        )
    val font = FontFamily(Font(R.font.inter), Font(R.font.inter, FontWeight.Bold))
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            if (VaultManager.idleExpired()) VaultManager.lock()
        }
    }
    val permissions =
        when {
            SDK_INT >= 34 -> arrayOf(READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED)
            SDK_INT >= 33 -> arrayOf(READ_MEDIA_VIDEO)
            else -> arrayOf(READ_EXTERNAL_STORAGE)
        }
    var allowed by remember { mutableStateOf(false) }
    fun refresh() {
        allowed =
            permissions.any {
                a.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }
        if (allowed) vm.scan()
    }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refresh()
        }
    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose {}
    }
    val videos =
        remember(items, p, allowed) {
            items.filter {
                allowed &&
                    it.video &&
                    it.available &&
                    it.folder !in p[hidden].orEmpty() &&
                    it.duration >= (p[minClip] ?: 30) * 1000L
            }
        }
    val vault = remember(items) { items.filterNot { it.video } }
    val visible = remember(videos, vault) { videos + vault }
    MaterialTheme(
        colorScheme = scheme,
        typography =
            Typography(bodyLarge = LocalTextStyle.current.copy(fontFamily = font, fontSize = 16.sp)),
    ) {
        CompositionLocalProvider(
            LocalHost provides a,
            LocalNav provides n,
            LocalPrefs provides p,
            LocalItems provides visible,
            LocalNotes provides notes,
        ) {
            Surface(color = ink, modifier = Modifier.fillMaxSize()) {
                Box {
                    NavHost(
                        n,
                        startDestination = "root",
                        enterTransition = { fadeIn() },
                        exitTransition = { fadeOut() },
                    ) {
                        composable("root") {
                            Root(
                                videos,
                                vault,
                                allowed,
                                a.checkSelfPermission(permissions.first()) !=
                                    android.content.pm.PackageManager.PERMISSION_GRANTED,
                            ) {
                                launcher.launch(permissions)
                            }
                        }
                        composable("reels/{section}") { entry ->
                            ReelViewer(requireNotNull(entry.arguments?.getString("section")))
                        }
                        composable("search") { Page { Search() } }
                        composable("settings") { Page { Settings() } }
                        composable("storage") { Page { Storage() } }
                        composable("boveda") { BovedaScreen() }
                        composable("folder/{folder}") { entry ->
                            val folder = entry.arguments?.getString("folder").orEmpty()
                            Page {
                                Header(folder.substringAfterLast('/'))
                                val folderSort = SortOrder.of(prefs[sortFolders])
                                val list =
                                    remember(videos, folder, folderSort) {
                                        sortItems(
                                            videos.filter { it.folder == folder },
                                            folderSort,
                                        )
                                    }
                                val next = list.firstOrNull { !it.done }
                                if (next != null)
                                    TextButton({ n.show(next, queue = list) }) {
                                        Text("Continuar · ${next.title}", maxLines = 1)
                                    }
                                LibraryList(list, 1, sortFolders)
                            }
                        }
                        composable("item/{id}/{at}") { entry ->
                            val id = entry.arguments?.getString("id")
                            val item = items.find { it.id == id }
                            if (item == null) Page { Header("Contenido no disponible") }
                            else {
                                LaunchedEffect(id) { vm.db.open(item.id) }
                                if (item.video)
                                    PlayerScreen(
                                        item,
                                        entry.arguments?.getString("at")?.toLongOrNull() ?: -1,
                                    )
                                else Page { Detail(item) }
                            }
                        }
                    }
                    SnackbarHost(
                        snackbar,
                        Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
                    )
                    a.share?.let { ShareDialog(it) { a.share = null } }
                    LaunchedEffect(a.resumeId, items) {
                        items
                            .find { it.id == a.resumeId }
                            ?.let {
                                a.resumeId = null
                                n.show(it, queue = videos)
                            }
                    }
                }
            }
        }
    }
}

@Composable
fun Page(body: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding(), content = body)
}

val tabs = listOf("Inicio", "Videos", "Guardados", "Carpetas", "Reels")
val icons =
    listOf(
        Icons.Rounded.Home,
        Icons.Rounded.PlayCircle,
        Icons.Rounded.Bookmarks,
        Icons.Rounded.Folder,
        Icons.Rounded.VideoLibrary,
    )

@Composable
fun Root(
    videos: List<Item>,
    vault: List<Item>,
    allowed: Boolean,
    partial: Boolean,
    request: () -> Unit,
) {
    val a = host
    val vm = model
    val n = nav
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val states = rememberSaveableStateHolder()
    BackHandler { if (tab == 0) a.moveTaskToBack(true) else tab = 0 }
    Scaffold(
        containerColor = ink,
        bottomBar = {
            NavigationBar(containerColor = panel) {
                tabs.forEachIndexed { i, label ->
                    NavigationBarItem(
                        tab == i,
                        { tab = i },
                        { Icon(icons[i], label) },
                        label = { Text(label, fontSize = 10.sp, maxLines = 1) },
                        colors =
                            NavigationBarItemDefaults.colors(
                                indicatorColor = accent.copy(.13f),
                                selectedIconColor = accent,
                                selectedTextColor = accent,
                            ),
                    )
                }
            }
        },
        floatingActionButton = {
            if (tab == 2)
                FloatingActionButton(
                    { a.share = "" },
                    containerColor = accent,
                    contentColor = ink,
                ) {
                    Icon(Icons.Rounded.Add, "Guardar enlace")
                }
        },
    ) { pad ->
        Column(Modifier.padding(pad).padding(horizontal = 18.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 12.dp, bottom = 10.dp),
            ) {
                if (tab == 0)
                    Image(
                        androidx.compose.ui.res.painterResource(R.drawable.ic_launcher_foreground),
                        null,
                        Modifier.size(50.dp),
                    )
                Text(
                    if (tab == 0) "Cinta" else tabs[tab],
                    Modifier.weight(1f),
                    fontSize = 27.sp,
                    fontWeight = FontWeight.Bold,
                )
                if (tab == 1) Action(Icons.Rounded.Refresh, "Actualizar") { vm.scan() }
                Action(Icons.Rounded.Search, "Buscar") { n.navigate("search") }
                Action(Icons.Rounded.Settings, "Ajustes") { n.navigate("settings") }
            }
            val audio by SessionState.audio.collectAsStateWithLifecycle()
            if (audio)
                videos
                    .firstOrNull { it.id == SessionState.current }
                    ?.let { active ->
                        Tile(Modifier.fillMaxWidth(), { n.show(active, queue = videos) }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Headphones, "Solo audio", tint = accent)
                                Text(
                                    active.title,
                                    Modifier.weight(1f).padding(start = 8.dp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Action(Icons.Rounded.Stop, "Detener audio") {
                                    a.controller?.pause()
                                    SessionState.audio.value = false
                                }
                            }
                        }
                    }
            val scanning by vm.scanning.collectAsStateWithLifecycle()
            if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (partial && tab != 2)
                TextButton(request) {
                    Text(if (allowed) "Administrar acceso a videos" else "Permitir acceso a videos")
                }
            states.SaveableStateProvider(tab) {
                when (tab) {
                    0 -> Home(videos, vault) { a.share = "" }
                    1 -> LibraryList(videos, 1, sortVideos)
                    2 -> LibraryList(vault, 2, sortSaved)
                    3 -> Folders(videos)
                    4 -> SectionsScreen(allowed)
                }
            }
        }
    }
}

@Composable
fun Home(videos: List<Item>, vault: List<Item>, add: () -> Unit) {
    val all = (videos + vault).sortedByDescending { it.opened }
    val sections =
        listOf(
            "Continuar viendo" to all.filter { it.video && !it.done && it.position > 0 },
            "Retomar lectura" to all.filter { !it.video && it.opened > 0 && !it.done },
            "Favoritos" to all.filter { it.favorite },
            "Añadidos recientemente" to
                all.sortedByDescending { if (it.video) it.modified * 1000 else it.created },
        )
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        if (all.isEmpty())
            item {
                Column(
                    Modifier.fillMaxWidth()
                        .clip(round)
                        .background(Brush.linearGradient(listOf(high, panel)))
                        .border(stroke, round)
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(
                        Icons.Rounded.BookmarkBorder,
                        null,
                        tint = accent,
                        modifier = Modifier.size(40.dp),
                    )
                    Text("Tu biblioteca personal", fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    Meta(
                        "Reproduce tus videos o guarda una guía o un repositorio para leerlo sin conexión.",
                        4,
                    )
                    Button(add) { Text("Guardar un enlace") }
                }
            }
        sections.forEach { (title, list) ->
            if (list.isNotEmpty()) {
                item { Label(title) }
                val shown = list.take(if (title.startsWith("Continuar")) 1 else 5)
                items(shown) { CardItem(it, title.startsWith("Continuar"), shown) }
            }
        }
    }
}

@Composable
fun LibraryList(list: List<Item>, tab: Int, sortKey: Preferences.Key<Int>) {
    val vm = model
    val chips =
        if (tab == 1) listOf("Todos", "Por ver", "En progreso", "Vistos", "Favoritos")
        else listOf("Todos", "Artículos", "Repos", "Favoritos")
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val sortCode = prefs[sortKey]
    val sort = SortOrder.of(sortCode)
    val grid = tab == 1 && prefs[layout] != true
    Options { chips.forEachIndexed { i, s -> Choice(s, filter == i) { filter = i } } }
    val filtered =
        remember(list, filter, sort) {
            val rows =
                list.filter {
                    when (chips[filter]) {
                        "Por ver" -> it.state == "Pendiente"
                        "En progreso" -> it.state == "En progreso"
                        "Vistos" -> it.done
                        "Favoritos" -> it.favorite
                        "Artículos" -> !it.repo
                        "Repos" -> it.repo
                        else -> true
                    }
                }
            sortItems(rows, sort)
        }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Meta(
            if (tab == 1) "${filtered.size} videos · ${bytes(filtered.sumOf{it.size})}"
            else "${filtered.size} guardados"
        )
        Spacer(Modifier.weight(1f))
        SortButton(sortCode) { vm.pref(sortKey, it) }
        if (tab == 1)
            Action(if (grid) Icons.Rounded.ViewList else Icons.Rounded.GridView, "Cambiar vista") {
                vm.pref(layout, grid)
            }
    }
    if (filtered.isEmpty())
        Empty(
            icons[tab],
            "Nada por aquí",
            if (tab == 1) "Revisa los permisos y los filtros de duración."
            else "Usa + para guardar un artículo o repositorio.",
        )
    LazyVerticalGrid(
        if (grid) GridCells.Adaptive(148.dp) else GridCells.Fixed(1),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 90.dp),
    ) {
        items(filtered, key = { it.id }) { CardItem(it, grid, filtered) }
    }
}

@Composable
fun Folders(videos: List<Item>) {
    val vm = model
    val n = nav
    val excluded = prefs[hidden].orEmpty()
    val sortCode = prefs[sortFolders]
    val sort = SortOrder.of(sortCode)
    val groups = remember(videos, sort) { sortFolderGroups(videos.groupBy { it.folder }, sort) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Meta("${groups.size} carpetas")
                Spacer(Modifier.weight(1f))
                SortButton(sortCode) { vm.pref(sortFolders, it) }
            }
        }
        if (groups.isEmpty())
            item {
                Empty(
                    Icons.Rounded.Folder,
                    "Sin carpetas",
                    "Aquí aparecerán las carpetas con videos visibles.",
                )
            }
        groups.forEach { (folder, list) ->
            item {
                Tile(Modifier.fillMaxWidth(), { n.navigate("folder/" + Uri.encode(folder)) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Folder, null, tint = accent)
                        Text(
                            folder.substringAfterLast('/'),
                            Modifier.weight(1f).padding(start = 12.dp),
                            fontWeight = FontWeight.Bold,
                        )
                        Action(Icons.Rounded.VisibilityOff, "Ocultar") {
                            vm.pref(hidden, excluded + folder)
                        }
                    }
                    Meta(
                        "${list.count{it.done}} de ${list.size} vistos · ${bytes(list.sumOf{it.size})}"
                    )
                    LinearProgressIndicator(
                        {
                            list.map { if (it.done) 100 else it.progress }.average().toFloat() / 100
                        },
                        Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
fun Search() {
    val vm = model
    val n = nav
    var q by rememberSaveable { mutableStateOf("") }
    val all = LocalItems.current
    val notes = LocalNotes.current
    val found by
        remember(q) {
                if (query(q).isEmpty()) flowOf(emptyList<String>()) else vm.db.search(query(q))
            }
            .collectAsStateWithLifecycle(emptyList())
    Header("Búsqueda")
    Column(Modifier.padding(horizontal = 18.dp)) {
        OutlinedTextField(
            q,
            { q = it },
            Modifier.fillMaxWidth(),
            placeholder = { Text("Título, texto, etiqueta o nota") },
            singleLine = true,
        )
        Options {
            all.flatMap { it.tags.split(", ") }
                .distinct()
                .filter { it.isNotBlank() }
                .forEach { Choice(it, q == it) { q = it } }
        }
        val hits =
            all.filter {
                it.id in found ||
                    normalized("${it.title} ${it.tags} ${it.info} ${it.folder}")
                        .contains(normalized(q))
            }
        val matching =
            notes.filter {
                q.isNotBlank() &&
                    normalized(it.text).contains(normalized(q)) &&
                    all.any { i -> i.id == it.item }
            }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (hits.isEmpty() && matching.isEmpty())
                item {
                    Empty(Icons.Rounded.Search, "Sin coincidencias", "Prueba con otro término.")
                }
            items(matching) { note ->
                val item = all.first { it.id == note.item }
                val queue = if (hits.any { it.id == item.id }) hits else all
                Tile(
                    Modifier.fillMaxWidth(),
                    { n.show(item, if (item.video) note.time else -1, queue) },
                ) {
                    Meta(item.title + " · " + if (item.video) clock(note.time) else "Resaltado")
                    Text(note.text)
                }
            }
            items(hits) { CardItem(it, queue = hits) }
        }
    }
}
