package com.cinta.app.domain

import java.text.Normalizer
import java.util.Locale

const val VIDEO = "VIDEO"
const val REPO = "REPO"
const val ARTICLE = "ARTICLE"
const val READY = "Guardado"
const val WAIT = "En cola"
const val FAILED = "Error"
const val PARTIAL = "Parcial"
const val CAPTURE = "Captura necesaria"

fun clock(ms: Long): String {
    val t = ms.coerceAtLeast(0) / 1000
    return if (t >= 3600) "%02d:%02d:%02d".format(Locale.ROOT, t / 3600, t / 60 % 60, t % 60)
    else "%02d:%02d".format(Locale.ROOT, t / 60, t % 60)
}

fun normalized(s: String) =
    Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

fun query(s: String) =
    Regex("[\\p{L}\\p{N}]+").findAll(normalized(s)).take(12).joinToString(" ") { it.value + "*" }

fun natural(s: String) = Regex("[0-9]+").replace(normalized(s)) { it.value.padStart(18, '0') }

fun percent(position: Long, duration: Long) =
    if (duration <= 0) 0 else (position * 100 / duration).toInt().coerceIn(0, 100)

fun shiftSubtitles(text: String, offset: Long): String {
    val time = Regex("""(?:(\d{2,}):)?(\d{2}):(\d{2})([.,])(\d{3})""")
    return text.lineSequence().joinToString("\n") { line ->
        if ("-->" !in line) line
        else
            time.replace(line) {
                val (h, m, s, sep, ms) = it.destructured
                val t =
                    (((h.toLongOrNull() ?: 0) * 3600 + m.toLong() * 60 + s.toLong()) * 1000 +
                            ms.toLong() +
                            offset)
                        .coerceAtLeast(0)
                "%02d:%02d:%02d%s%03d"
                    .format(Locale.ROOT, t / 3600000, t / 60000 % 60, t / 1000 % 60, sep, t % 1000)
            }
    }
}
