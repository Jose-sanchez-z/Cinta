package com.cinta.app.ui

import android.content.*
import android.text.TextUtils
import android.webkit.*
import androidx.activity.compose.*
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.cinta.app.*
import com.cinta.app.R
import com.cinta.app.data.*
import com.cinta.app.domain.*
import com.cinta.app.offline.*
import com.cinta.app.player.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONTokener

@Composable
fun ColumnScope.Detail(item: Item) {
    val vm = model
    var mode by rememberSaveable { mutableStateOf("reader") }
    var zipDialog by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var capture by remember { mutableStateOf(false) }
    val n = nav
    val downloading = item.status in listOf(WAIT, "Descargando", "Procesando", "Verificando")
    if (capture) {
        Capture(item) { capture = false }
        return
    }
    if (mode == "files" && item.zip.isNotEmpty()) {
        Explorer(item) { mode = "reader" }
        return
    }
    Header(item.title) {
        Action(
            if (item.favorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
            "Favorito",
            accent,
        ) {
            vm.change(item) { it.copy(favorite = !it.favorite) }
        }
        Box {
            Action(Icons.Rounded.MoreVert, "Opciones") { menu = true }
            if (menu) ItemMenu(item) { menu = false }
        }
    }
    Column(Modifier.padding(horizontal = 18.dp)) {
        if (item.info.isNotBlank()) Meta("${item.info} · ${item.words/210+1} min", 3)
        if (item.status != READY) Meta(item.status + "  " + item.detail)
        Options {
            if (item.repo) {
                Choice("README", true) {}
                if (item.zip.isNotEmpty()) Choice("Archivos", false) { mode = "files" }
                if (item.sha.isNotEmpty() && !downloading)
                    Choice(
                        if (item.zip.isEmpty()) "Guardar código completo (ZIP)"
                        else "Actualizar ZIP",
                        false,
                    ) {
                        zipDialog = true
                    }
            } else if (!downloading) Choice("Captura con JavaScript", false) { capture = true }
            if (downloading) TextButton({ vm.cancel(item) }) { Text("Cancelar") }
            else if (item.status != READY) TextButton({ vm.download(item) }) { Text("Reintentar") }
        }
    }
    if (item.path.isNotEmpty())
        key(item.path) {
            val dir = File(vm.app.directory(item), item.path)
            val html by
                produceState<String?>(null) {
                    this.value =
                        withContext(Dispatchers.IO) {
                            runCatching { File(dir, "index.html").readText() }
                                .getOrDefault("No se pudo abrir el archivo. Actualiza la captura.")
                        }
                }
            html?.let { Reader(it, dir, item) }
        }
    if (zipDialog)
        Confirm(
            "Guardar código completo",
            "Rama ${item.branch} · ${item.sha.take(8)}. El tamaño puede ser grande y se desconoce hasta iniciar. Máximo 512 MB. El ZIP anterior se sustituirá al terminar.",
            { zipDialog = false },
        ) {
            vm.download(item, "zip")
        }
}

private class Clipboard(private val activity: MainActivity) {
    @JavascriptInterface
    fun copy(value: String) {
        activity.runOnUiThread {
            if (value.length > 200000)
                activity.model.message("Fragmento demasiado grande para copiar")
            else
                activity
                    .getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Código", value))
        }
    }
}

private fun blocked() = WebResourceResponse("text/plain", "UTF-8", byteArrayOf().inputStream())

private open class LocalPages(val ctx: MainActivity, val dir: File?) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, r: WebResourceRequest): Boolean {
        if (r.hasGesture() && r.url.scheme == "https" && r.url.host != "cinta.invalid")
            ctx.share = r.url.toString()
        return true
    }

    // openRawResource accepts any file-backed resource, including a packaged font.
    @android.annotation.SuppressLint("ResourceType")
    override fun shouldInterceptRequest(view: WebView, r: WebResourceRequest): WebResourceResponse {
        val path = r.url.path.orEmpty()
        if (r.url.host != "cinta.invalid") return blocked()
        return runCatching {
                when (path) {
                    "/highlight.min.js",
                    "/reader.js" ->
                        WebResourceResponse(
                            "application/javascript",
                            "UTF-8",
                            ctx.assets.open(path.drop(1)),
                        )
                    "/dark.css",
                    "/reader.css" ->
                        WebResourceResponse("text/css", "UTF-8", ctx.assets.open(path.drop(1)))
                    "/jetbrainsmono.ttf",
                    "/inter.ttf" ->
                        WebResourceResponse(
                            "font/ttf",
                            null,
                            ctx.resources.openRawResource(
                                if (path.startsWith("/inter")) R.font.inter
                                else R.font.jetbrainsmono
                            ),
                        )
                    else -> {
                        require(dir != null && path.matches(Regex("/images/[a-f0-9-]{36}")))
                        val file = File(dir, path.drop(1))
                        val opts =
                            android.graphics.BitmapFactory.Options().apply {
                                inJustDecodeBounds = true
                            }
                        android.graphics.BitmapFactory.decodeFile(file.path, opts)
                        WebResourceResponse(opts.outMimeType, null, file.inputStream())
                    }
                }
            }
            .getOrElse { blocked() }
    }
}

@Composable
fun ColumnScope.Reader(html: String, dir: File?, item: Item?) {
    val a = host
    val vm = model
    val p = prefs
    val size = p[fontSize] ?: 18
    val line = p[spacing] ?: 17
    val color = "#%06x".format(accent.toArgb() and 0xffffff)
    var controls by remember { mutableStateOf(false) }
    val marks = LocalNotes.current.filter { it.item == item?.id }
    var view by remember { mutableStateOf<WebView?>(null) }
    var ready by remember { mutableStateOf(false) }
    var pct by remember { mutableIntStateOf(item?.progress ?: 0) }
    val script =
        "document.body.style.cssText='font-size:${size}px;line-height:${line/10f};--accent:$color'"
    LaunchedEffect(ready, size, line, marks) {
        if (ready) view?.evaluateJavascript("$script;paint(${JSONArray(marks.map{it.text})})", null)
    }
    DisposableEffect(Unit) {
        onDispose {
            if (item != null && ready) {
                val saved = pct
                vm.app.io.launch { vm.db.save(item.id, 0, saved, false) }
            }
            view?.destroy()
        }
    }
    if (controls) {
        BackHandler { controls = false }
        Column(
            Modifier.padding(horizontal = 20.dp)
                .heightIn(max = 240.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Meta("Texto · $size px")
            Slider(size.toFloat(), { vm.pref(fontSize, it.toInt()) }, valueRange = 13f..30f)
            Meta("Interlineado · ${line/10f}")
            Slider(line.toFloat(), { vm.pref(spacing, it.toInt()) }, valueRange = 12f..24f)
            marks.forEach { mark ->
                TextButton({
                    vm.io { vm.db.remove(mark) }
                    view?.evaluateJavascript(
                        "document.querySelectorAll('mark').forEach(m=>m.replaceWith(m.textContent))",
                        null,
                    )
                }) {
                    Text("Quitar · ${mark.text}")
                }
            }
        }
    }
    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                view = this
                setBackgroundColor(ink.toArgb())
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.javaScriptEnabled = true
                addJavascriptInterface(Clipboard(a), "Cinta")
                webViewClient =
                    object : LocalPages(a, dir) {
                        override fun onPageFinished(v: WebView, url: String) {
                            v.evaluateJavascript("prepare();$script", null)
                            v.postDelayed(
                                {
                                    if (v.isAttachedToWindow) {
                                        v.evaluateJavascript(
                                            "scrollTo(0,(document.documentElement.scrollHeight-innerHeight)*$pct/100)",
                                            null,
                                        )
                                        ready = true
                                    }
                                },
                                150,
                            )
                        }
                    }
                setOnScrollChangeListener { _, _, y, _, _ ->
                    if (ready) {
                        val length =
                            (contentHeight * resources.displayMetrics.density - height).toLong()
                        if (length > 0) pct = percent(y.toLong(), length)
                    }
                }
                val page =
                    """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
              <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src 'self'; font-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'">
              <link rel="stylesheet" href="/dark.css"><link rel="stylesheet" href="/reader.css">
              <script src="/highlight.min.js"></script><script src="/reader.js"></script></head>
              <body style="font-size:${size}px;line-height:${line/10f};--accent:$color">$html</body></html>"""
                loadDataWithBaseURL("https://cinta.invalid/", page, "text/html", "UTF-8", null)
            }
        },
        modifier = Modifier.weight(1f).fillMaxWidth(),
    )
    LinearProgressIndicator({ pct / 100f }, Modifier.fillMaxWidth().height(2.dp))
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        TextButton({ controls = !controls }) { Text("Aa") }
        Meta("$pct %")
        if (item != null) {
            Action(Icons.Rounded.Highlight, "Resaltar selección") {
                view?.evaluateJavascript("window.getSelection().toString()") { json ->
                    val selected = (JSONTokener(json).nextValue() as? String)?.trim().orEmpty()
                    if (selected.length in 1..2000)
                        vm.io {
                            vm.db.note(
                                Note(
                                    item = item.id,
                                    time = System.currentTimeMillis(),
                                    text = selected,
                                )
                            )
                        }
                    else vm.message("Selecciona un fragmento breve para resaltarlo")
                }
            }
            TextButton({ vm.change(item) { it.copy(done = !it.done) } }) {
                Text(if (item.done) "Leído ✓" else "Marcar leído")
            }
        }
    }
}

@Composable
fun ColumnScope.Capture(item: Item, close: () -> Unit) {
    val vm = model
    val wifi = prefs[wifiOnly] == true
    var browser by remember { mutableStateOf<WebView?>(null) }
    BackHandler(onBack = close)
    DisposableEffect(Unit) {
        onDispose {
            browser?.stopLoading()
            browser?.destroy()
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Action(Icons.Rounded.ArrowBack, "Volver", click = close)
        TextButton({
            browser?.evaluateJavascript("document.documentElement.outerHTML.slice(0,4000000)") {
                result ->
                val dom = runCatching { JSONTokener(result).nextValue() as? String }.getOrNull()
                if (!dom.isNullOrBlank()) {
                    vm.io {
                        val dir = vm.app.directory(item).apply { mkdirs() }
                        File(dir, "capture.html").writeText(dom)
                        vm.app.queue(item, wifi, "dom")
                    }
                    close()
                }
            }
        }) {
            Text("Guardar página visible")
        }
    }
    Meta(
        "Captura en línea con JavaScript. Espera a que se vea el artículo. No introduzcas datos personales.",
        4,
    )
    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                browser = this
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.domStorageEnabled = false
                webViewClient =
                    object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) =
                            true

                        override fun shouldInterceptRequest(
                            v: WebView,
                            r: WebResourceRequest,
                        ): WebResourceResponse {
                            if (r.method != "GET") return blocked()
                            if (wifi) {
                                val cm =
                                    ctx.getSystemService(
                                        android.net.ConnectivityManager::class.java
                                    )
                                if (
                                    cm.getNetworkCapabilities(cm.activeNetwork)
                                        ?.hasTransport(
                                            android.net.NetworkCapabilities.TRANSPORT_WIFI
                                        ) != true
                                )
                                    return blocked()
                            }
                            return runCatching {
                                    client
                                        .newCall(
                                            Request.Builder().url(web(r.url.toString())).build()
                                        )
                                        .execute()
                                        .use {
                                            val b = requireNotNull(it.body)
                                            WebResourceResponse(
                                                it.header("Content-Type")?.substringBefore(';')
                                                    ?: "text/plain",
                                                "UTF-8",
                                                b.byteStream().bounded(6 * MB).inputStream(),
                                            )
                                        }
                                }
                                .getOrElse { blocked() }
                        }
                    }
                loadUrl(item.source)
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
    // The top action reads only the DOM. The untrusted page never gets a native bridge.

}

private fun openFile(a: MainActivity, name: String, text: String, target: String) {
    val vm = a.model
    vm.io {
        val out = File(a.cacheDir, "shared/${UUID.randomUUID()}").apply { mkdirs() }
        val file = File(out, name.substringAfterLast('/')).apply { writeText(text) }
        val uri = FileProvider.getUriForFile(a, a.packageName + ".share", file)
        val mime =
            when (file.extension.lowercase()) {
                "md" -> "text/markdown"
                "html" -> "text/html"
                "csv" -> "text/csv"
                "json" -> "application/json"
                "xml" -> "text/xml"
                else -> "text/plain"
            }
        withContext(Dispatchers.Main) {
            val intent =
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (target.isNotBlank())
                try {
                    a.startActivity(Intent(intent).setPackage(target))
                    return@withContext
                } catch (_: ActivityNotFoundException) {
                    vm.message("Folio no está disponible para este formato")
                }
            a.startActivity(Intent.createChooser(intent, "Abrir en Folio"))
        }
    }
}

@Composable
fun ColumnScope.Explorer(item: Item, close: () -> Unit) {
    val a = host
    val archive = a.archive(item)
    var names by remember(item.zip) { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(item.zip) {
        names =
            withContext(Dispatchers.IO) { runCatching { tree(archive) }.getOrDefault(emptyList()) }
    }
    var dir by rememberSaveable { mutableStateOf("") }
    var file by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf("") }
    val target = prefs[folio].orEmpty()
    fun back() {
        when {
            file.isNotEmpty() -> file = ""
            search.isNotEmpty() -> search = ""
            dir.isNotEmpty() ->
                dir =
                    dir.dropLast(1).substringBeforeLast('/', "").let {
                        if (it.isEmpty()) "" else "$it/"
                    }
            else -> close()
        }
    }
    BackHandler { back() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Action(Icons.Rounded.ArrowBack, "Volver") { back() }
        Text(
            file.ifEmpty { dir.ifEmpty { item.title } },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (file.isNotEmpty()) {
        var code by remember(file) { mutableStateOf<String?>(null) }
        LaunchedEffect(file) {
            code =
                withContext(Dispatchers.IO) { runCatching { readEntry(archive, file) }.getOrNull() }
            if (code == null) a.model.message("Archivo binario, no compatible o mayor de 2 MB")
        }
        code?.let { raw ->
            TextButton({ openFile(a, file, raw, target) }) { Text("Abrir en Folio") }
            val lang =
                when (file.substringAfterLast('.')) {
                    "kt",
                    "kts" -> "kotlin"
                    "py" -> "python"
                    "md" -> "markdown"
                    "js" -> "javascript"
                    "ts" -> "typescript"
                    else -> file.substringAfterLast('.').filter { it.isLetterOrDigit() }.take(12)
                }
            val html =
                remember(raw) {
                    val numbered =
                        raw.lineSequence()
                            .mapIndexed { i, s -> (i + 1).toString().padStart(4) + "  " + s }
                            .joinToString("\n")
                    "<pre><code class=\"language-$lang\">" +
                        TextUtils.htmlEncode(numbered) +
                        "</code></pre>"
                }
            Reader(html, null, null)
        }
        return
    }
    if (names == null) {
        CircularProgressIndicator()
        return
    }
    if (names.isNullOrEmpty()) {
        Meta("No se pudo leer el ZIP")
        return
    }
    OutlinedTextField(
        search,
        { search = it },
        Modifier.padding(horizontal = 14.dp).fillMaxWidth(),
        placeholder = { Text("Buscar archivo") },
    )
    val children =
        remember(names, dir, search) {
            if (search.isNotBlank())
                names.orEmpty().filter { it.substringAfterLast('/').contains(search, true) }
            else
                names
                    .orEmpty()
                    .filter { it.startsWith(dir) }
                    .map {
                        val part = it.removePrefix(dir)
                        if ('/' in part) dir + part.substringBefore('/') + "/" else it
                    }
                    .distinct()
                    .sortedWith(compareBy({ !it.endsWith('/') }, { it.lowercase() }))
        }
    LazyColumn(state = key(dir, search) { rememberLazyListState() }) {
        items(children) { name ->
            val folder = name.endsWith('/')
            Row(
                Modifier.fillMaxWidth()
                    .clickable { if (folder) dir = name else file = name }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (folder) Icons.Rounded.Folder else Icons.Rounded.Code, null, tint = accent)
                Text(
                    if (search.isBlank()) name.removePrefix(dir) else name,
                    Modifier.padding(start = 12.dp),
                )
            }
        }
    }
}
