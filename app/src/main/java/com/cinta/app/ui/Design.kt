package com.cinta.app.ui

import android.content.*
import android.net.Uri
import androidx.activity.compose.*
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.datastore.preferences.core.Preferences
import androidx.navigation.NavHostController
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import com.cinta.app.*
import com.cinta.app.data.*
import com.cinta.app.domain.*
import com.cinta.app.offline.*
import com.cinta.app.player.*
import kotlinx.coroutines.*

val ink = Color(0xFF0A0B0F)
val panel = Color(0xFF13161F)
val high = Color(0xFF1B1F2B)
val faint = Color(0xFFA4ADBF)
val stroke = BorderStroke(1.dp, Color.White.copy(alpha = .09f))
val round = RoundedCornerShape(18.dp)
val accents = listOf(Color(0xFF22D3EE), Color(0xFF34D399), Color(0xFFFBBF24), Color(0xFFA78BFA))
val secondary = listOf(Color(0xFF818CF8), Color(0xFF14B8A6), Color(0xFFFB923C), Color(0xFFC084FC))
val accent: Color
    @Composable get() = MaterialTheme.colorScheme.primary
val LocalHost = staticCompositionLocalOf<MainActivity> { error("Actividad") }
val LocalNav = staticCompositionLocalOf<NavHostController> { error("Navegación") }
val LocalPrefs = compositionLocalOf<Preferences> { error("Preferencias") }
val LocalItems = compositionLocalOf<List<Item>> { emptyList() }
val LocalNotes = compositionLocalOf<List<Note>> { emptyList() }
val host: MainActivity
    @Composable get() = LocalHost.current
val model: Model
    @Composable get() = host.model
val prefs: Preferences
    @Composable get() = LocalPrefs.current
val nav: NavHostController
    @Composable get() = LocalNav.current

@Composable
fun bytes(n: Long) = android.text.format.Formatter.formatFileSize(LocalContext.current, n)

/** Orden de la lista desde la que se abrió el reproductor, para cambiar de video. */
object PlayQueue {
    var ids: List<String> = emptyList()

    fun set(items: List<Item>) {
        ids = items.filter { it.video }.map { it.id }
    }

    fun clear() {
        ids = emptyList()
    }
}

fun NavHostController.show(item: Item, at: Long = -1, queue: List<Item>? = null) {
    if (queue != null) PlayQueue.set(queue) else PlayQueue.clear()
    navigate("item/${item.id}/$at")
}

@Composable
fun SortButton(value: Int?, change: (Int) -> Unit) {
    val current = SortOrder.of(value)
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }) {
            Text(current.label)
            Icon(Icons.Rounded.KeyboardArrowDown, null)
        }
        DropdownMenu(open, { open = false }) {
            SortOrder.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(if (option == current) "✓ ${option.label}" else option.label) },
                    onClick = {
                        open = false
                        change(option.value)
                    },
                )
            }
        }
    }
}

@Composable
fun Action(
    icon: ImageVector,
    label: String,
    tint: Color = LocalContentColor.current,
    click: () -> Unit,
) {
    IconButton(onClick = click) { Icon(icon, label, tint = tint) }
}

@Composable
fun Header(title: String, extra: @Composable RowScope.() -> Unit = {}) {
    val n = nav
    Row(
        Modifier.fillMaxWidth().padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Action(Icons.Rounded.ArrowBack, "Volver") { n.popBackStack() }
        Text(
            title,
            Modifier.weight(1f),
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        extra()
    }
}

@Composable
fun Label(text: String) {
    Text(
        text,
        fontSize = 19.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
    )
}

@Composable
fun Meta(text: String, lines: Int = 2) {
    Text(
        text,
        color = faint,
        fontSize = 13.sp,
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
        lineHeight = 19.sp,
    )
}

@Composable
fun Meter(item: Item) {
    val value = if (item.done) 1f else item.progress / 100f
    Box(Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(.12f))) {
        Box(
            Modifier.fillMaxWidth(value)
                .fillMaxHeight()
                .background(
                    Brush.horizontalGradient(listOf(MaterialTheme.colorScheme.secondary, accent))
                )
        )
    }
}

@Composable
fun Tile(
    modifier: Modifier = Modifier,
    click: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier
            .clip(round)
            .then(if (click != null) Modifier.clickable(onClick = click) else Modifier),
        shape = round,
        color = panel,
        border = stroke,
    ) {
        Column(
            Modifier.padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }
}

@Composable
fun Choice(label: String, checked: Boolean, click: () -> Unit) {
    FilterChip(
        checked,
        click,
        { Text(label) },
        shape = RoundedCornerShape(50),
        colors =
            FilterChipDefaults.filterChipColors(
                selectedContainerColor = accent.copy(.15f),
                selectedLabelColor = accent,
            ),
    )
}

@Composable
fun Options(block: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = block,
    )
}

@Composable
fun SwitchLine(text: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { change(!checked) }.padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f))
        Switch(checked, change)
    }
}

@Composable
fun Empty(icon: ImageVector, title: String, body: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            icon,
            null,
            Modifier.size(72.dp).background(accent.copy(.08f), round).padding(16.dp),
            tint = accent,
        )
        Text(title, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Meta(body, 6)
    }
}

@Composable
fun Confirm(title: String, body: String, close: () -> Unit, yes: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton({
                close()
                yes()
            }) {
                Text("Confirmar")
            }
        },
        dismissButton = { TextButton(close) { Text("Cancelar") } },
    )
}

@Composable
fun Input(title: String, initial: String = "", close: () -> Unit, accept: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { OutlinedTextField(value, { value = it }) },
        confirmButton = {
            TextButton({
                accept(value.trim())
                close()
            }) {
                Text("Guardar")
            }
        },
        dismissButton = { TextButton(close) { Text("Cancelar") } },
    )
}

@Composable
fun Thumbnail(item: Item, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    Box(modifier.aspectRatio(16f / 9).clip(round).background(high)) {
        Icon(Icons.Rounded.Movie, null, Modifier.align(Alignment.Center), tint = faint)
        AsyncImage(
            remember(item.source, item.modified) {
                ImageRequest.Builder(ctx)
                    .data(Uri.parse(item.source))
                    .videoFrameMillis(minOf(1000L, item.duration / 3))
                    .memoryCacheKey(item.source + item.modified)
                    .build()
            },
            null,
            Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
        Box(
            Modifier.fillMaxSize()
                .background(
                    Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.55f)))
                )
        )
        Icon(
            Icons.Rounded.PlayArrow,
            null,
            Modifier.align(Alignment.Center)
                .size(40.dp)
                .background(Color.Black.copy(.46f), RoundedCornerShape(50))
                .padding(6.dp),
            tint = Color.White,
        )
        if (item.done)
            Icon(Icons.Rounded.CheckCircle, "Visto", Modifier.padding(9.dp), tint = accent)
        Text(
            clock(item.duration),
            Modifier.align(Alignment.BottomEnd)
                .padding(9.dp)
                .background(Color.Black.copy(.8f), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
            fontSize = 12.sp,
        )
        Box(Modifier.align(Alignment.BottomCenter)) { Meter(item) }
    }
}

@Composable
fun CardItem(item: Item, large: Boolean = false, queue: List<Item>? = null) {
    val n = nav
    val vm = model
    var menu by remember { mutableStateOf(false) }
    val open = {
        if (item.video && !item.available) vm.message("Archivo no disponible")
        else n.show(item, queue = queue)
    }
    Column(
        Modifier.fillMaxWidth()
            .clip(round)
            .clickable { open() }
            .then(
                if (item.video && large) Modifier
                else
                    Modifier.background(panel)
                        .border(stroke, round)
                        .padding(start = 12.dp, top = 10.dp, bottom = 10.dp)
            )
    ) {
        if (item.video && large) Thumbnail(item, Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!large || !item.video) {
                if (item.video) Thumbnail(item, Modifier.width(100.dp))
                else
                    Icon(
                        if (item.repo) Icons.Rounded.Code else Icons.Rounded.Article,
                        null,
                        Modifier.size(42.dp)
                            .background(accent.copy(.1f), RoundedCornerShape(12.dp))
                            .padding(9.dp),
                        tint = accent,
                    )
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(
                    item.title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Meta(
                    if (item.video) "${item.height}p · ${bytes(item.size)}"
                    else item.info.substringBefore('\n'),
                    1,
                )
                if (!item.video) {
                    Meta(
                        listOf(
                                if (item.zip.isNotBlank()) "ZIP disponible" else item.status,
                                if (item.words > 0) "${1+item.words/210} min" else "",
                                item.detail,
                            )
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                    )
                    Spacer(Modifier.height(6.dp))
                    Meter(item)
                }
            }
            Box {
                Action(
                    if (item.favorite) Icons.Rounded.Star else Icons.Rounded.MoreVert,
                    "Opciones",
                    if (item.favorite) accent else faint,
                ) {
                    menu = true
                }
                if (menu) ItemMenu(item) { menu = false }
            }
        }
    }
}
