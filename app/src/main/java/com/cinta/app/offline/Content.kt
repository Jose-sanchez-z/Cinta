package com.cinta.app.offline

import java.io.*
import java.net.*
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.safety.Safelist

const val MB = 1024L * 1024

fun web(value: String): HttpUrl {
    val url =
        value.trim().replace(Regex("^http://", RegexOption.IGNORE_CASE), "https://").toHttpUrl()
    require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.port == 443)
    return url.newBuilder().fragment(null).build()
}

fun repository(url: HttpUrl): String? {
    val p = url.pathSegments
    if (
        url.host != "github.com" ||
            p.size < 2 ||
            p[0] in listOf("orgs", "topics", "settings", "users", "features", "marketplace")
    )
        return null
    val name = p[1].removeSuffix(".git")
    if (
        !p[0].matches(Regex("[a-zA-Z0-9-]+")) ||
            !name.matches(Regex("[a-zA-Z0-9_.-]+")) ||
            name in listOf(".", "..")
    )
        return null
    return "${p[0]}/$name"
}

fun publicAddress(ip: InetAddress): Boolean {
    val bytes = ip.address
    return !(ip.isAnyLocalAddress ||
        ip.isLoopbackAddress ||
        ip.isLinkLocalAddress ||
        ip.isSiteLocalAddress ||
        ip.isMulticastAddress ||
        (bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc) ||
        (bytes.size == 4 && bytes[0].toInt() == 100 && (bytes[1].toInt() and 0xc0) == 64))
}

class HttpFailure(val code: Int) : IOException("HTTP $code")

val client =
    OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .dns(
            object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val ips = Dns.SYSTEM.lookup(hostname)
                    if (!ips.all(::publicAddress)) throw UnknownHostException("Destino restringido")
                    return ips
                }
            }
        )
        .followSslRedirects(false)
        .addNetworkInterceptor {
            val req = it.request()
            if (
                req.url.port != 443 ||
                    !req.url.isHttps ||
                    it.connection()?.route()?.socketAddress?.address?.let(::publicAddress) != true
            )
                throw IOException("Destino restringido")
            it.proceed(req)
        }
        .build()

fun InputStream.transfer(out: OutputStream, limit: Long, checkProgress: (Long) -> Unit = {}) {
    val buffer = ByteArray(65536)
    var count = 0L
    while (true) {
        val n = read(buffer)
        if (n < 0) return
        count += n
        require(count <= limit) { "Se excedió el límite de tamaño" }
        checkProgress(count)
        out.write(buffer, 0, n)
    }
}

fun InputStream.bounded(limit: Long) =
    ByteArrayOutputStream().also { transfer(it, limit) }.toByteArray()

fun markdown(text: String): String {
    val ext = listOf(TablesExtension.create(), TaskListItemsExtension.create())
    val tree = Parser.builder().extensions(ext).build().parse(text)
    return HtmlRenderer.builder().extensions(ext).sanitizeUrls(true).build().render(tree)
}

data class Reading(val title: String, val html: String, val text: String)

fun clean(doc: Document, readme: Boolean, image: (String) -> String?): Reading {
    doc.select(
            "script,style,iframe,form,nav,footer,aside,noscript,svg,object,embed,.ads,.advertisement,.cookie-banner,[hidden]"
        )
        .remove()
    val main =
        if (readme) doc.body()
        else
            doc.select("article,main,[role=main],.post-content,.entry-content").maxByOrNull {
                it.text().length
            } ?: doc.body()
    val title = main.selectFirst("h1")?.text()?.ifBlank { null } ?: doc.title()
    val seen = mutableMapOf<String, String?>()
    for (img in main.select("img")) {
        val ref =
            img.attr("abs:data-src")
                .ifBlank { img.attr("abs:src") }
                .ifBlank {
                    doc.baseUri()
                        .toHttpUrl()
                        .resolve(img.attr("srcset").substringBefore(" "))
                        ?.toString()
                        .orEmpty()
                }
        img.removeAttr("src")
        if (ref.startsWith("https://") && (ref in seen || seen.size < 100)) {
            if (ref !in seen) seen[ref] = image(ref)
            seen[ref]?.let { img.attr("src", "https://cinta.invalid/$it") }
        }
    }
    for (a in main.select("a[href]")) a.attr("href", a.attr("abs:href"))
    main.select("code[class]").forEach {
        if (!it.className().matches(Regex("language-[a-zA-Z0-9_+-]+"))) it.removeAttr("class")
    }
    val safe =
        Safelist.relaxed()
            .addTags(
                "article",
                "section",
                "main",
                "figure",
                "figcaption",
                "details",
                "summary",
                "del",
                "kbd",
            )
            .addAttributes("code", "class")
            .removeAttributes("img", "width", "height")
    val body =
        Jsoup.clean(main.html(), doc.baseUri(), safe, Document.OutputSettings().prettyPrint(false))
    return Reading(title, body, Jsoup.parseBodyFragment(body).text())
}

fun validEntry(name: String) =
    name.isNotEmpty() &&
        name.length < 1024 &&
        !name.startsWith("/") &&
        '\\' !in name &&
        '\u0000' !in name &&
        name.split('/').none { it == ".." || it == "." } &&
        ':' !in name

fun tree(archive: File): List<String> =
    ZipFile(archive).use { zip ->
        require(zip.size() in 1..50000) { "ZIP demasiado grande o vacío" }
        var total = 0L
        zip.entries()
            .asSequence()
            .filter { !it.isDirectory }
            .map {
                require(
                    validEntry(it.name) &&
                        it.size in 0..512 * MB &&
                        it.size <= 200 * it.compressedSize.coerceAtLeast(1)
                )
                total += it.size
                require(total <= 2048 * MB) { "El ZIP supera el límite de seguridad" }
                it.name
            }
            .toList()
            .also { require(it.isNotEmpty() && it.size == it.distinct().size) }
    }

fun readEntry(file: File, name: String): String =
    ZipFile(file).use { zip ->
        require(validEntry(name))
        val bytes =
            zip.getInputStream(requireNotNull(zip.getEntry(name))).use { it.bounded(2 * MB) }
        require(0.toByte() !in bytes)
        bytes.decodeToString(throwOnInvalidSequence = true)
    }
