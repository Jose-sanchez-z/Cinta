package com.cinta.app.ui

import android.content.*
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
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import com.cinta.app.*
import com.cinta.app.data.*
import com.cinta.app.domain.*
import com.cinta.app.offline.*
import com.cinta.app.player.*
import java.io.File
import kotlinx.coroutines.*

@Composable
fun Settings() {
    val vm = model
    val n = nav
    val p = prefs
    var edit by remember { mutableStateOf(false) }
    Header("Ajustes")
    Column(
        Modifier.padding(horizontal = 18.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Label("Apariencia")
        Tile(Modifier.fillMaxWidth()) {
            Meta(
                "Acento · " +
                    listOf("Cian eléctrico", "Esmeralda", "Ámbar", "Violeta")[p[theme] ?: 0]
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                accents.forEachIndexed { i, c ->
                    Box(
                        Modifier.size(56.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Brush.linearGradient(listOf(c, secondary[i])))
                            .clickable { vm.pref(theme, i) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (i == (p[theme] ?: 0))
                            Icon(Icons.Rounded.Check, "Seleccionado", tint = ink)
                    }
                }
            }
        }
        Label("Biblioteca")
        Tile(Modifier.fillMaxWidth()) {
            val min = p[minClip] ?: 30
            Text("Duración mínima · ${clock(min*1000L)}")
            Slider(min.toFloat(), { vm.pref(minClip, it.toInt()) }, valueRange = 0f..300f)
            Options {
                listOf(0, 15, 30, 60, 300).forEach {
                    Choice(if (it == 0) "Todos" else "$it s", it == min) { vm.pref(minClip, it) }
                }
            }
            val excluded = p[hidden].orEmpty()
            excluded.forEach { path ->
                TextButton({ vm.pref(hidden, excluded - path) }) { Text("Mostrar $path") }
            }
        }
        Label("Reproducción")
        Tile {
            SwitchLine("Siguiente video de la carpeta", p[continuous] == true) {
                vm.pref(continuous, it)
            }
            SwitchLine("PiP al minimizar", p[autoPip] == true) { vm.pref(autoPip, it) }
            Text("Subtítulos · ${p[captions]?:19} sp")
            Slider(
                (p[captions] ?: 19).toFloat(),
                { vm.pref(captions, it.toInt()) },
                valueRange = 12f..36f,
            )
        }
        Label("Guardados")
        Tile {
            SwitchLine("Solo con Wi-Fi", p[wifiOnly] == true) { vm.pref(wifiOnly, it) }
            TextButton({ edit = true }) {
                Text("Paquete de Folio · " + p[folio].orEmpty().ifBlank { "Selector del sistema" })
            }
            TextButton({ n.navigate("storage") }) { Text("Administrar almacenamiento") }
        }
        // Acceso secreto: 7 toques sobre la versión
        var taps by remember { mutableIntStateOf(0) }
        Box(Modifier.clickable {
            taps++
            if (taps >= 7) {
                taps = 0
                n.navigate("boveda")
            }
        }) {
            Meta("Cinta · ${BuildConfig.VERSION_NAME} · Sin publicidad")
        }
        Spacer(Modifier.height(24.dp))
    }
    if (edit) Input("Paquete de Folio", p[folio].orEmpty(), { edit = false }) { vm.pref(folio, it) }
}

@Composable
fun Storage() {
    val vm = model
    val all = LocalItems.current.filterNot { it.video }
    var clean by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var usage by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    LaunchedEffect(all, refresh) {
        usage =
            withContext(Dispatchers.IO) {
                val sizes = mutableMapOf<String, Long>()
                vm.app
                    .vault()
                    .walkTopDown()
                    .filter { it.isFile }
                    .forEach {
                        val kind =
                            when {
                                "/staging/" in it.path -> "Temporales"
                                it.parentFile?.name == "images" -> "Imágenes"
                                it.extension == "zip" -> "ZIP"
                                it.path.contains("/repositories/") -> "Documentación"
                                else -> "Artículos"
                            }
                        sizes[kind] = sizes.getOrDefault(kind, 0L) + it.length()
                    }
                sizes
            }
    }
    Header("Almacenamiento")
    LazyColumn(
        Modifier.padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Tile(Modifier.fillMaxWidth()) {
                Meta("Bóveda privada")
                Text(bytes(usage.values.sum()), fontSize = 32.sp, fontWeight = FontWeight.Bold)
                usage.forEach { (k, v) -> Text("$k · ${bytes(v)}  ($v B)") }
                TextButton({
                    vm.io {
                        val stale = System.currentTimeMillis() - 86400000L
                        File(vm.app.vault(), "staging")
                            .listFiles()
                            ?.filter { it.lastModified() < stale }
                            ?.forEach { it.deleteRecursively() }
                        File(vm.app.cacheDir, "shared")
                            .listFiles()
                            ?.filter { it.lastModified() < stale }
                            ?.forEach { it.deleteRecursively() }
                        withContext(Dispatchers.Main) { refresh++ }
                    }
                }) {
                    Text("Limpiar temporales de más de un día")
                }
                TextButton({ clean = true }, enabled = all.any { it.done }) {
                    Text("Eliminar completados")
                }
            }
        }
        items(all, key = { it.id }) { CardItem(it, queue = all) }
    }
    if (clean)
        Confirm(
            "Eliminar completados",
            "Se borrarán los artículos y repositorios leídos, incluidos sus ZIP y resaltados.",
            { clean = false },
        ) {
            vm.discard(all.filter { it.done })
        }
}
