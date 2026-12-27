package com.cinta.app.vault

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DataSource
import java.io.File
import java.io.IOException

@OptIn(UnstableApi::class)
class VaultDataSourceFactory(
    private val file: File,
    private val key: ByteArray,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = VaultDataSource(file, key)
}

@OptIn(UnstableApi::class)
class VaultDataSource(
    private val file: File,
    private val key: ByteArray,
) : BaseDataSource(false) {
    private var reader: VaultCrypto.BlockFileReader? = null
    private var position = 0L
    private var remaining = 0L
    private var uri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        closeReader()
        val opened = VaultCrypto.BlockFileReader.openVideo(file, key)
        reader = opened
        val start = dataSpec.position
        if (start < 0 || start > opened.plainSize) {
            throw IOException("Posición fuera de rango")
        }
        position = start
        remaining =
            if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                opened.plainSize - start
            } else {
                minOf(dataSpec.length, opened.plainSize - start)
            }
        uri = dataSpec.uri
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val opened = reader ?: return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), remaining).toInt()
        val n = opened.read(position, buffer, offset, want)
        if (n <= 0) return C.RESULT_END_OF_INPUT
        position += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    private fun closeReader() {
        runCatching { reader?.close() }
        reader = null
    }

    override fun close() {
        closeReader()
        uri = null
        transferEnded()
    }
}
