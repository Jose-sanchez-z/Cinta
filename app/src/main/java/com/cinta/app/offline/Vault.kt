package com.cinta.app.offline

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.*
import android.os.Build
import androidx.core.app.*
import androidx.work.*
import com.cinta.app.*
import com.cinta.app.data.Item
import com.cinta.app.domain.*
import java.io.*
import java.util.UUID
import kotlinx.coroutines.*
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup

fun Context.vault() = File(filesDir, "vault")

fun Context.directory(item: Item) =
    File(vault(), (if (item.repo) "repositories/" else "articles/") + item.id)

fun Context.archive(item: Item) = File(directory(item), item.zip)

suspend fun Cinta.queue(item: Item, wifi: Boolean, mode: String = "fetch") {
    val work =
        OneTimeWorkRequestBuilder<VaultWorker>()
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .setInputData(workDataOf("key" to item.id, "wifi" to wifi, "mode" to mode))
            .build()
    library.change(item.id) { it.copy(status = WAIT, detail = if (wifi) "Solo Wi-Fi" else "") }
    WorkManager.getInstance(this).enqueueUniqueWork(item.id, ExistingWorkPolicy.REPLACE, work)
}

class VaultWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    private val app = applicationContext as Cinta
    private val db = app.library
    private val key = requireNotNull(inputData.getString("key"))
    private val wifi = inputData.getBoolean("wifi", false)
    private val mode = inputData.getString("mode")
    private var lastCheck = 0L

    private fun checkNetwork() {
        if (isStopped) throw CancellationException()
        if (wifi && System.currentTimeMillis() - lastCheck > 500) {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            if (
                cm.getNetworkCapabilities(cm.activeNetwork)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true
            )
                throw NeedWifi()
            lastCheck = System.currentTimeMillis()
        }
    }

    private class NeedWifi : IOException()

    private fun fetch(
        url: String,
        out: OutputStream,
        limit: Long,
        headers: Boolean = false,
        progress: (Long, Long) -> Unit = { _, _ -> },
    ): String {
        checkNetwork()
        val req = Request.Builder().url(web(url)).header("User-Agent", "Cinta/1.0")
        if (headers) req.header("Accept", "application/vnd.github.raw+json")
        client.newCall(req.build()).execute().use {
            if (!it.isSuccessful) throw HttpFailure(it.code)
            val body = requireNotNull(it.body)
            val size = body.contentLength()
            require(size <= limit)
            body.byteStream().transfer(out, limit) { bytes ->
                checkNetwork()
                progress(bytes, size)
            }
            return it.request.url.toString()
        }
    }

    private fun text(url: String, raw: Boolean = false) =
        ByteArrayOutputStream().also { fetch(url, it, 5 * MB, raw) }.toString("UTF-8")

    private suspend fun state(s: String, msg: String = "") {
        currentCoroutineContext().ensureActive()
        db.change(key) { it.copy(status = s, detail = msg) }
    }

    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val item = db.get(key) ?: return@withContext Result.success()
            val dest = app.directory(item)
            val tmp = File(app.vault(), "staging/$id-${UUID.randomUUID()}")
            try {
                checkNetwork()
                state("Descargando")
                check(tmp.mkdirs())
                check(tmp.usableSpace > 32 * MB)
                dest.mkdirs()
                if (mode == "zip") downloadZip(item, tmp, dest) else article(item, tmp, dest)
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: NeedWifi) {
                state(WAIT, "Esperando Wi-Fi")
                Result.retry()
            } catch (e: Exception) {
                val retry =
                    e is IOException &&
                        (e !is HttpFailure || e.code >= 500 || e.code == 429) &&
                        runAttemptCount < 3
                val reason =
                    when {
                        e is HttpFailure && e.code == 403 -> "Acceso restringido o límite de GitHub"
                        e is HttpFailure -> "Respuesta HTTP ${e.code}"
                        e is IllegalArgumentException -> "Formato o tamaño no admitido"
                        e is IllegalStateException -> "Comprueba el espacio libre"
                        else -> "No se pudo descargar"
                    }
                state(if (retry) WAIT else FAILED, reason)
                if (retry) Result.retry() else Result.failure()
            } finally {
                tmp.deleteRecursively()
            }
        }

    private suspend fun article(item: Item, tmp: File, dest: File) {
        var info = web(item.source).host
        var sha = ""
        var branch = ""
        var title = item.title
        val doc =
            if (item.repo) {
                val repo = requireNotNull(repository(web(item.source)))
                val api = "https://api.github.com/repos/$repo"
                val meta = JSONObject(text(api))
                title = meta.getString("full_name")
                branch = meta.getString("default_branch")
                info =
                    "${meta.optString("language","Código")}  ·  ★ ${meta.optInt("stargazers_count")}  ·  ${meta.optInt("forks_count")} bifurcaciones\n${meta.optString("description","")}"
                val ref = Uri.encode(branch)
                sha = JSONObject(text("$api/commits/$ref")).getString("sha")
                require(sha.matches(Regex("[a-f0-9]{40}")))
                val md =
                    try {
                        text("$api/readme?ref=$sha", true)
                    } catch (e: HttpFailure) {
                        if (e.code == 404) "Este repositorio no tiene README." else throw e
                    }
                File(tmp, "README.md").writeText(md)
                Jsoup.parse(markdown(md), "https://raw.githubusercontent.com/$repo/$sha/")
            } else if (mode == "dom") Jsoup.parse(File(dest, "capture.html"), "UTF-8", item.source)
            else {
                val out = ByteArrayOutputStream()
                val base = fetch(item.source, out, 6 * MB)
                Jsoup.parse(out.toByteArray().inputStream(), null, base)
            }
        state("Procesando")
        val images = File(tmp, "images").apply { mkdirs() }
        var length = 0L
        var missing = 0
        val reading =
            clean(doc, item.repo) { url ->
                val file = File(images, UUID.randomUUID().toString())
                try {
                    require(length < 64 * MB && tmp.usableSpace > 20 * MB)
                    file.outputStream().use { fetch(url, it, 8 * MB) }
                    val opts =
                        android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(file.path, opts)
                    require(
                        opts.outWidth > 0 &&
                            opts.outHeight > 0 &&
                            opts.outWidth.toLong() * opts.outHeight < 32_000_000
                    )
                    length += file.length()
                    "images/${file.name}"
                } catch (e: Exception) {
                    if (e is CancellationException || e is NeedWifi) throw e
                    file.delete()
                    missing++
                    null
                }
            }
        if (!item.repo && reading.text.length < 60 && length == 0L) {
            state(CAPTURE, "Prueba la captura con JavaScript")
            return
        }
        if (!item.repo) title = reading.title.ifBlank { info }
        File(tmp, "index.html").writeText(reading.html)
        val revision = UUID.randomUUID().toString()
        val output = File(dest, revision)
        currentCoroutineContext().ensureActive()
        check(tmp.renameTo(output))
        try {
            db.publish(key, reading.text) {
                it.copy(
                    title = title,
                    info = info,
                    path = revision,
                    sha = sha,
                    branch = branch,
                    words = reading.text.split(Regex("\\s+")).size,
                    status = if (missing > 0) PARTIAL else READY,
                    detail = if (missing > 0) "$missing imágenes sin guardar" else "",
                )
            }
        } catch (e: Exception) {
            if (e !is CancellationException) output.deleteRecursively()
            throw e
        }
        if (item.path.isNotBlank()) File(dest, item.path).deleteRecursively()
        File(dest, "capture.html").delete()
    }

    private suspend fun downloadZip(item: Item, tmp: File, dest: File) {
        require(item.sha.isNotBlank())
        val repo = repository(web(item.source))!!
        val file = File(tmp, "${item.sha}.zip")
        val channel = "zip"
        val manager = NotificationManagerCompat.from(app)
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(channel, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("Descargas")
                .build()
        )
        val note =
            NotificationCompat.Builder(app, channel)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(item.title)
                .setContentText("Guardando código…")
                .setOngoing(true)
                .build()
        setForeground(
            ForegroundInfo(
                id.hashCode().coerceAtLeast(1),
                note,
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                else 0,
            )
        )
        var next = 0L
        file.outputStream().use {
            fetch(
                "https://codeload.github.com/$repo/zip/${item.sha}",
                it,
                minOf(512 * MB, tmp.usableSpace - 24 * MB),
            ) { n, total ->
                if (n >= next) {
                    next = n + MB
                    runBlocking {
                        state(
                            "Descargando",
                            if (total > 0) "${percent(n,total)} %" else "${n/MB} MB",
                        )
                    }
                }
            }
        }
        state("Verificando")
        tree(file)
        currentCoroutineContext().ensureActive()
        check(file.renameTo(File(dest, file.name)))
        db.change(key) { it.copy(zip = file.name, status = READY, detail = "") }
        if (item.zip.isNotBlank() && item.zip != file.name) app.archive(item).delete()
    }
}
