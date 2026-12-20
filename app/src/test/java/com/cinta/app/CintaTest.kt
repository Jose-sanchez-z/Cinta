package com.cinta.app

import com.cinta.app.domain.*
import com.cinta.app.offline.*
import java.io.File
import java.net.InetAddress
import java.util.zip.*
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class CintaTest {
    @Test
    fun timestamps() {
        assertEquals("01:01:09", clock(3669000))
        assertEquals("00:00", clock(-1))
        assertEquals(95, percent(9500, 10000))
        assertEquals(0, percent(456, 0))
        assertEquals(100, percent(500, 100))
    }

    @Test
    fun subtitles() {
        assertEquals(
            "00:00:00,000 --> 00:01:00,050\nHola",
            shiftSubtitles("00:00:00,100 --> 00:01:00,300\nHola", -250),
        )
        assertEquals(
            "01:00:00.050 --> 01:00:00.300",
            shiftSubtitles("59:59.800 --> 01:00:00.050", 250),
        )
    }

    @Test
    fun search() {
        assertEquals("camara* leccion* 10*", query("Cámara \"lección\" -10"))
        assertTrue(natural("Clase 2") < natural("Clase 10"))
    }

    @Test
    fun githubRouting() {
        assertEquals(
            "android/compose",
            repository(web("https://github.com/android/compose.git#readme")),
        )
        assertNull(repository(web("https://github.com.example.org/owner/repo")))
        assertNull(repository(web("https://github.com/name")))
        assertNull(repository(web("https://github.com/topics/android")))
        assertThrows(IllegalArgumentException::class.java) { web("file:///storage/demo") }
    }

    @Test
    fun addressPolicy() {
        listOf("127.0.0.1", "192.168.0.1", "169.254.169.254", "100.64.0.2", "::1", "fc00::1")
            .forEach { assertFalse(publicAddress(InetAddress.getByName(it))) }
        assertTrue(publicAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test
    fun sanitize() {
        val html =
            """<nav>ruido</nav><article><h1>Guía</h1><script>alert(1)</script>
          <img src="/logo.png" onerror="alert(1)"><a href="javascript:bad()">clic</a>
          <table><tr><td>dato</td></tr></table><pre><code>2 &lt; 3</code></pre></article>"""
        val r =
            clean(Jsoup.parse(html, "https://example.org/guide"), false) {
                assertEquals("https://example.org/logo.png", it)
                "images/test"
            }
        assertEquals("Guía", r.title)
        assertTrue(r.html.contains("https://cinta.invalid/images/test"))
        assertTrue(r.html.contains("<table>"))
        assertTrue(r.text.contains("2 < 3"))
        assertFalse(Regex("alert|onerror|javascript|ruido").containsMatchIn(r.html))
    }

    @Test
    fun readme() {
        val r = markdown("# Prueba\n\n|A|B|\n|---|---|\n|1|2|\n\n~~~kotlin\nval a = 1\n~~~")
        assertTrue(r.contains("<table>"))
        assertTrue(r.contains("language-kotlin"))
    }

    @Test
    fun zip() {
        val zip = File.createTempFile("cinta", ".zip")
        try {
            fun create(name: String) =
                ZipOutputStream(zip.outputStream()).use {
                    it.putNextEntry(ZipEntry(name))
                    it.write("Hola".toByteArray())
                    it.closeEntry()
                }
            create("main/app.kt")
            assertEquals(listOf("main/app.kt"), tree(zip))
            assertEquals("Hola", readEntry(zip, "main/app.kt"))
            create("main/../../secret")
            assertThrows(IllegalArgumentException::class.java) { tree(zip) }
        } finally {
            zip.delete()
        }
    }

    @Test
    fun sizes() {
        assertThrows(IllegalArgumentException::class.java) {
            ByteArray(1000).inputStream().bounded(600)
        }
    }
}
