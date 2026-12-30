package com.cinta.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.cinta.app.domain.clock
import com.cinta.app.vault.VaultCrypto
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Fuente de lectura aleatoria en memoria para MediaMetadataRetriever sobre videos
 * cifrados de la bóveda. Nunca escribe datos descifrados en disco.
 */
class VaultMediaDataSource(
    private val file: File,
    private val key: ByteArray,
) : MediaDataSource() {
    private val lock = Any()
    private var reader: VaultCrypto.BlockFileReader? = null
    private var opened = false

    private fun ensureReader(): VaultCrypto.BlockFileReader? {
        if (!opened) {
            opened = true
            reader = runCatching { VaultCrypto.BlockFileReader.openVideo(file, key) }.getOrNull()
        }
        return reader
    }

    override fun getSize(): Long =
        synchronized(lock) { ensureReader()?.plainSize ?: -1L }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0) return -1
        return synchronized(lock) {
            val r = ensureReader() ?: return@synchronized -1
            if (position >= r.plainSize) return@synchronized -1
            runCatching { r.read(position, buffer, offset, size) }.getOrDefault(-1)
        }
    }

    override fun close() {
        synchronized(lock) {
            runCatching { reader?.close() }
            reader = null
            opened = true
        }
    }
}

sealed interface ScrubSource {
    data class UriSource(val context: Context, val uri: Uri) : ScrubSource

    data class VaultSource(val file: File, val key: ByteArray) : ScrubSource
}

/**
 * Generador de miniaturas de fotogramas en segundo plano con caché exclusivamente
 * en memoria (nunca escribe en disco). Incluye respaldo para Android 8.0 (API 26).
 */
class ScrubThumbnailProvider(
    private val source: ScrubSource,
    private val targetWidth: Int = 320,
    private val targetHeight: Int = 180,
) {
    private val lock = Any()
    private var retriever: MediaMetadataRetriever? = null
    private var vaultDataSource: VaultMediaDataSource? = null
    private var initFailed = false
    private var released = false

    private val cache =
        object : LruCache<Long, Bitmap>(6 * 1024 * 1024) {
            override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
        }

    fun bucketFor(timeMs: Long, durationMs: Long): Long {
        val step =
            when {
                durationMs > 30 * 60_000L -> 5000L
                durationMs > 5 * 60_000L -> 2000L
                durationMs > 60_000L -> 1000L
                else -> 500L
            }
        val clamped = timeMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        return (clamped / step) * step
    }

    fun cached(bucketMs: Long): Bitmap? = cache.get(bucketMs)

    suspend fun frameAt(timeMs: Long, durationMs: Long): Bitmap? {
        val bucket = bucketFor(timeMs, durationMs)
        cache.get(bucket)?.let { return it }
        return withContext(Dispatchers.IO) {
            synchronized(lock) {
                if (released || initFailed) return@synchronized null
                cache.get(bucket)?.let { return@synchronized it }
                val r = ensureRetriever() ?: return@synchronized null
                val bitmap = extractFrame(r, bucket, targetWidth, targetHeight)
                if (bitmap != null && !released) {
                    cache.put(bucket, bitmap)
                }
                bitmap
            }
        }
    }

    private fun ensureRetriever(): MediaMetadataRetriever? {
        retriever?.let { return it }
        return try {
            val r = MediaMetadataRetriever()
            when (source) {
                is ScrubSource.UriSource -> r.setDataSource(source.context, source.uri)
                is ScrubSource.VaultSource -> {
                    val ds = VaultMediaDataSource(source.file, source.key)
                    vaultDataSource = ds
                    r.setDataSource(ds)
                }
            }
            retriever = r
            r
        } catch (t: Throwable) {
            initFailed = true
            runCatching { vaultDataSource?.close() }
            vaultDataSource = null
            null
        }
    }

    fun release() {
        synchronized(lock) {
            released = true
            cache.evictAll()
            runCatching { retriever?.release() }
            retriever = null
            runCatching { vaultDataSource?.close() }
            vaultDataSource = null
        }
    }

    companion object {
        internal fun extractFrame(
            retriever: MediaMetadataRetriever,
            timeMs: Long,
            maxWidth: Int,
            maxHeight: Int,
        ): Bitmap? {
            val timeUs = timeMs.coerceAtLeast(0L) * 1000L
            val raw =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    runCatching {
                        retriever.getScaledFrameAtTime(
                            timeUs,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            maxWidth,
                            maxHeight,
                        )
                    }.getOrNull()
                        ?: runCatching {
                            retriever.getFrameAtTime(
                                timeUs,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            )
                        }.getOrNull()
                } else {
                    // Respaldo para Android 8.0 (API 26): no existe getScaledFrameAtTime.
                    runCatching {
                        retriever.getFrameAtTime(
                            timeUs,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        )
                    }.getOrNull()
                }
            raw ?: return null
            val scaled = downscaleIfNeeded(raw, maxWidth, maxHeight)
            if (scaled !== raw) raw.recycle()
            return scaled
        }

        internal fun downscaleIfNeeded(bitmap: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0 || (w <= maxWidth && h <= maxHeight)) return bitmap
            val ratio = minOf(maxWidth.toFloat() / w.toFloat(), maxHeight.toFloat() / h.toFloat())
            val outW = (w * ratio).roundToInt().coerceAtLeast(1)
            val outH = (h * ratio).roundToInt().coerceAtLeast(1)
            return Bitmap.createScaledBitmap(bitmap, outW, outH, true)
        }
    }
}

@Composable
fun rememberScrubThumbnailProvider(
    key: Any,
    create: () -> ScrubThumbnailProvider?,
): ScrubThumbnailProvider? {
    val provider = remember(key) { create() }
    DisposableEffect(provider) {
        onDispose {
            provider?.release()
        }
    }
    return provider
}

@Composable
fun ScrubPreviewSlider(
    position: Long,
    duration: Long,
    seekPosition: Long?,
    onSeekChange: (Long) -> Unit,
    onSeekFinish: () -> Unit,
    provider: ScrubThumbnailProvider?,
    modifier: Modifier = Modifier,
    previewWidth: Dp = 148.dp,
    previewHeight: Dp = 84.dp,
) {
    val safeDuration = duration.coerceAtLeast(1L)
    val activeSeek = seekPosition
    val bucket =
        if (activeSeek != null && provider != null) {
            provider.bucketFor(activeSeek, duration.coerceAtLeast(0L))
        } else null

    var frame by remember(provider) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(provider, bucket) {
        if (provider == null || bucket == null) {
            if (bucket == null) frame = null
            return@LaunchedEffect
        }
        provider.cached(bucket)?.let {
            frame = it
            return@LaunchedEffect
        }
        delay(35)
        try {
            val loaded = provider.frameAt(bucket, duration.coerceAtLeast(0L))
            if (loaded != null) frame = loaded
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Mantener el fotograma anterior si falla una lectura puntual.
        }
    }

    val density = LocalDensity.current
    val previewWidthPx = with(density) { previewWidth.roundToPx() }
    val previewHeightPx = with(density) { previewHeight.roundToPx() }
    val thumbInsetPx = with(density) { 10.dp.roundToPx() }
    val verticalGapPx = with(density) { 16.dp.roundToPx() }
    val labelHeightPx = with(density) { 26.dp.roundToPx() }

    BoxWithConstraints(modifier = modifier) {
        val trackWidthPx = constraints.maxWidth
        Slider(
            value = (activeSeek ?: position).toFloat().coerceIn(0f, safeDuration.toFloat()),
            onValueChange = { onSeekChange(it.toLong()) },
            modifier = Modifier.fillMaxWidth(),
            valueRange = 0f..safeDuration.toFloat(),
            onValueChangeFinished = onSeekFinish,
        )
        if (activeSeek != null) {
            val fraction = (activeSeek.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
            val usableWidth = (trackWidthPx - thumbInsetPx * 2).coerceAtLeast(0)
            val anchorX = thumbInsetPx + (fraction * usableWidth).roundToInt()
            val xPx =
                (anchorX - previewWidthPx / 2).coerceIn(
                    0,
                    (trackWidthPx - previewWidthPx).coerceAtLeast(0),
                )
            val yPx = -(previewHeightPx + labelHeightPx + verticalGapPx)
            Column(
                modifier =
                    Modifier.zIndex(10f)
                        .offset { IntOffset(xPx, yPx) }
                        .width(previewWidth),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier =
                        Modifier.width(previewWidth)
                            .height(previewHeight)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF10131C))
                            .border(
                                1.5.dp,
                                Color.White.copy(alpha = 0.72f),
                                RoundedCornerShape(10.dp),
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = frame
                    if (bmp != null && !bmp.isRecycled) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        Icon(
                            Icons.Rounded.Movie,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.45f),
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
                Text(
                    text = clock(activeSeek),
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier =
                        Modifier.background(
                                Color.Black.copy(alpha = 0.85f),
                                RoundedCornerShape(6.dp),
                            )
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}
