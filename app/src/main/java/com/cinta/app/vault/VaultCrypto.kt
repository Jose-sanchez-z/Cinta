package com.cinta.app.vault

import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BlockHeader(
    val blockSize: Int,
    val plainSize: Long,
    val noncePrefix: ByteArray,
)

object VaultCrypto {
    const val BLOCK_SIZE = 512 * 1024
    const val GCM_TAG = 16
    const val NONCE_SIZE = 12
    const val KDF_ITERATIONS = 210_000
    const val MIN_PASSWORD = 6
    const val AES = "AES/GCM/NoPadding"
    const val PBKDF2 = "PBKDF2WithHmacSHA256"
    const val VIDEO_HEADER_SIZE = 28
    const val BACKUP_HEADER_SIZE = 48
    val VIDEO_MAGIC = "CNTVLT01".toByteArray(Charsets.US_ASCII)
    val BACKUP_MAGIC = "CNTBAK01".toByteArray(Charsets.US_ASCII)
    val random = SecureRandom()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int = KDF_ITERATIONS): ByteArray {
        require(password.isNotEmpty()) { "Contraseña vacía" }
        require(salt.size >= 16) { "Sal demasiado corta" }
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            return SecretKeyFactory.getInstance(PBKDF2).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** Devuelve nonce(12) + ciphertext + tag(16). */
    fun seal(plain: ByteArray, key: ByteArray, aad: ByteArray? = null): ByteArray {
        val nonce = randomBytes(NONCE_SIZE)
        val cipher = Cipher.getInstance(AES)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        if (aad != null) cipher.updateAAD(aad)
        return nonce + cipher.doFinal(plain)
    }

    fun open(sealed: ByteArray, key: ByteArray, aad: ByteArray? = null): ByteArray {
        if (sealed.size < NONCE_SIZE + GCM_TAG) throw IOException("Datos cifrados incompletos")
        val nonce = sealed.copyOfRange(0, NONCE_SIZE)
        val ct = sealed.copyOfRange(NONCE_SIZE, sealed.size)
        val cipher = Cipher.getInstance(AES)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        if (aad != null) cipher.updateAAD(aad)
        return cipher.doFinal(ct)
    }

    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun hex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xff
            chars[i * 2] = digits[v ushr 4]
            chars[i * 2 + 1] = digits[v and 15]
        }
        return String(chars)
    }

    fun videoHeader(blockSize: Int, plainSize: Long, noncePrefix: ByteArray): ByteArray {
        require(blockSize > 0 && plainSize >= 0 && noncePrefix.size == 8)
        val out = ByteArray(VIDEO_HEADER_SIZE)
        System.arraycopy(VIDEO_MAGIC, 0, out, 0, 8)
        writeIntBE(out, 8, blockSize)
        writeLongBE(out, 12, plainSize)
        System.arraycopy(noncePrefix, 0, out, 20, 8)
        return out
    }

    fun parseBlockHeader(
        bytes: ByteArray,
        offset: Int,
        magic: ByteArray,
        requireSize: Int,
    ): BlockHeader {
        if (bytes.size - offset < requireSize) throw IOException("Cabecera incompleta")
        for (i in 0 until 8) if (bytes[offset + i] != magic[i]) throw IOException("Formato no reconocido")
        val blockSize = getInt(bytes, offset + 8)
        val plainSize = getLong(bytes, offset + 12)
        if (blockSize !in 4096..(64 * 1024 * 1024) || plainSize < 0) {
            throw IOException("Cabecera inválida")
        }
        val nonce = bytes.copyOfRange(offset + 20, offset + 28)
        return BlockHeader(blockSize, plainSize, nonce)
    }

    data class BackupHeader(
        val salt: ByteArray,
        val iterations: Int,
        val header: BlockHeader,
    )

    fun backupHeader(
        salt: ByteArray,
        iterations: Int,
        blockSize: Int,
        plainSize: Long,
        noncePrefix: ByteArray,
    ): ByteArray {
        require(salt.size == 16 && noncePrefix.size == 8 && iterations > 0)
        require(blockSize > 0 && plainSize >= 0)
        val out = ByteArray(BACKUP_HEADER_SIZE)
        System.arraycopy(BACKUP_MAGIC, 0, out, 0, 8)
        System.arraycopy(salt, 0, out, 8, 16)
        writeIntBE(out, 24, iterations)
        writeIntBE(out, 28, blockSize)
        writeLongBE(out, 32, plainSize)
        System.arraycopy(noncePrefix, 0, out, 40, 8)
        return out
    }

    fun parseBackupHeader(bytes: ByteArray): BackupHeader {
        if (bytes.size < BACKUP_HEADER_SIZE) throw IOException("Cabecera incompleta")
        for (i in 0 until 8) if (bytes[i] != BACKUP_MAGIC[i]) throw IOException("Copia no reconocida")
        val salt = bytes.copyOfRange(8, 24)
        val iterations = getInt(bytes, 24)
        val blockSize = getInt(bytes, 28)
        val plainSize = getLong(bytes, 32)
        if (iterations !in 10_000..10_000_000 || blockSize !in 4096..(64 * 1024 * 1024) || plainSize < 0) {
            throw IOException("Cabecera de copia inválida")
        }
        val nonce = bytes.copyOfRange(40, 48)
        return BackupHeader(salt, iterations, BlockHeader(blockSize, plainSize, nonce))
    }

    private fun blockNonce(prefix: ByteArray, index: Int): ByteArray {
        val nonce = ByteArray(NONCE_SIZE)
        System.arraycopy(prefix, 0, nonce, 0, 8)
        writeIntBE(nonce, 8, index)
        return nonce
    }

    fun encryptBlock(
        plain: ByteArray,
        offset: Int,
        length: Int,
        key: ByteArray,
        prefix: ByteArray,
        index: Int,
        aad: ByteArray,
    ): ByteArray {
        val cipher = Cipher.getInstance(AES)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, blockNonce(prefix, index)),
        )
        cipher.updateAAD(aad)
        return cipher.doFinal(plain, offset, length)
    }

    fun decryptBlock(
        ciphertext: ByteArray,
        key: ByteArray,
        prefix: ByteArray,
        index: Int,
        aad: ByteArray,
        expectedPlainLength: Int,
    ): ByteArray {
        val cipher = Cipher.getInstance(AES)
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, blockNonce(prefix, index)),
        )
        cipher.updateAAD(aad)
        val plain = cipher.doFinal(ciphertext)
        if (plain.size != expectedPlainLength) throw IOException("Bloque inválido")
        return plain
    }

    /** Cifra un flujo conocido por bloques AES-GCM y escribe la cabecera al principio. */
    fun encryptVideo(
        input: InputStream,
        size: Long,
        target: File,
        key: ByteArray,
        onProgress: (Long) -> Unit = {},
    ): String {
        require(size >= 0) { "Tamaño desconocido" }
        target.parentFile?.mkdirs()
        val noncePrefix = randomBytes(8)
        val header = videoHeader(BLOCK_SIZE, size, noncePrefix)
        val digest = MessageDigest.getInstance("SHA-256")
        var ok = false
        val fos = FileOutputStream(target)
        try {
            val out =
                EncryptingOutputStream(
                    fos,
                    key,
                    header,
                    BlockHeader(BLOCK_SIZE, size, noncePrefix),
                    size,
                    onProgress,
                )
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (total + n > size) throw IOException("La entrada supera el tamaño esperado")
                if (n == 0) continue
                digest.update(buffer, 0, n)
                out.write(buffer, 0, n)
                total += n
            }
            if (total != size) throw EOFException("Copia incompleta")
            out.finish()
            fos.flush()
            fos.fd.sync()
            ok = true
            return hex(digest.digest())
        } finally {
            runCatching { fos.close() }
            if (!ok) target.delete()
        }
    }

    /** Verifica descifrando todos los bloques y comparando tamaño y SHA-256. */
    fun verifyVideo(file: File, key: ByteArray, expectedSize: Long, expectedSha: String): Boolean {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            file.inputStream().use { input ->
                val rawHeader = ByteArray(VIDEO_HEADER_SIZE)
                readFully(input, rawHeader, rawHeader.size)
                val header = parseBlockHeader(rawHeader, 0, VIDEO_MAGIC, VIDEO_HEADER_SIZE)
                if (header.plainSize != expectedSize) return false
                val stream = DecryptingInputStream(input, key, header, rawHeader)
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    total += n
                }
            }
            total == expectedSize && hex(digest.digest()) == expectedSha
        } catch (t: Throwable) {
            false
        }
    }

    /** Descifra un video a un OutputStream verificando cada bloque. */
    fun decryptVideo(
        file: File,
        key: ByteArray,
        output: OutputStream,
        onProgress: (Long) -> Unit = {},
    ): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        file.inputStream().use { input ->
            val rawHeader = ByteArray(VIDEO_HEADER_SIZE)
            readFully(input, rawHeader, rawHeader.size)
            val header = parseBlockHeader(rawHeader, 0, VIDEO_MAGIC, VIDEO_HEADER_SIZE)
            val stream = DecryptingInputStream(input, key, header, rawHeader)
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                output.write(buffer, 0, n)
                digest.update(buffer, 0, n)
                total += n
                onProgress(total)
            }
        }
        output.flush()
        return total to hex(digest.digest())
    }

    /** Lector aleatorio por bloques; mantiene descifrado solo el bloque actual en memoria. */
    class BlockFileReader private constructor(
        private val raf: RandomAccessFile,
        private val key: ByteArray,
        private val headerBytes: ByteArray,
        private val header: BlockHeader,
    ) : AutoCloseable {
        private var cachedIndex = -1
        private var cached: ByteArray? = null

        val plainSize: Long get() = header.plainSize
        val blockSize: Int get() = header.blockSize

        fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (position < 0 || position >= header.plainSize) return -1
            var pos = position
            var written = 0
            var remaining = minOf(length.toLong(), header.plainSize - position).toInt()
            while (remaining > 0) {
                val index = (pos / header.blockSize).toInt()
                val inside = (pos % header.blockSize).toInt()
                val block = blockAt(index)
                val take = minOf(remaining, block.size - inside)
                System.arraycopy(block, inside, buffer, offset + written, take)
                pos += take
                written += take
                remaining -= take
            }
            return written
        }

        fun readFully(position: Long, length: Int): ByteArray {
            if (length < 0 || position < 0 || position + length > header.plainSize) {
                throw EOFException("Lectura fuera de rango")
            }
            val out = ByteArray(length)
            var done = 0
            while (done < length) {
                val n = read(position + done, out, done, length - done)
                if (n <= 0) throw EOFException("Lectura incompleta")
                done += n
            }
            return out
        }

        private fun blockAt(index: Int): ByteArray {
            cached?.let { if (cachedIndex == index) return it }
            val blockPlainStart = index.toLong() * header.blockSize
            val plainLength = minOf(header.blockSize.toLong(), header.plainSize - blockPlainStart).toInt()
            val ctLength = plainLength + GCM_TAG
            val ct = ByteArray(ctLength)
            val filePos = headerBytes.size.toLong() + index.toLong() * (header.blockSize + GCM_TAG)
            raf.seek(filePos)
            raf.readFully(ct)
            val plain =
                decryptBlock(ct, key, header.noncePrefix, index, headerBytes, plainLength)
            cachedIndex = index
            cached = plain
            return plain
        }

        override fun close() {
            cached = null
            cachedIndex = -1
            raf.close()
        }

        companion object {
            fun openVideo(file: File, key: ByteArray): BlockFileReader {
                val raf = RandomAccessFile(file, "r")
                try {
                    val raw = ByteArray(VIDEO_HEADER_SIZE)
                    raf.readFully(raw)
                    val header = parseBlockHeader(raw, 0, VIDEO_MAGIC, VIDEO_HEADER_SIZE)
                    val expectedLen =
                        VIDEO_HEADER_SIZE.toLong() +
                            header.plainSize +
                            ((header.plainSize + header.blockSize - 1) / header.blockSize) * GCM_TAG
                    if (raf.length() != expectedLen) throw IOException("Archivo cifrado incompleto")
                    return BlockFileReader(raf, key, raw, header)
                } catch (t: Throwable) {
                    runCatching { raf.close() }
                    throw t
                }
            }

            fun openBackup(file: File, key: ByteArray): BlockFileReader {
                val raf = RandomAccessFile(file, "r")
                try {
                    val raw = ByteArray(BACKUP_HEADER_SIZE)
                    raf.readFully(raw)
                    val header = parseBackupHeader(raw).header
                    val expectedLen =
                        BACKUP_HEADER_SIZE.toLong() +
                            header.plainSize +
                            ((header.plainSize + header.blockSize - 1) / header.blockSize) * GCM_TAG
                    if (raf.length() != expectedLen) throw IOException("Copia incompleta")
                    return BlockFileReader(raf, key, raw, header)
                } catch (t: Throwable) {
                    runCatching { raf.close() }
                    throw t
                }
            }
        }
    }
}

/** Escribe cabecera + bloques AES-GCM. Requiere conocer el tamaño total de antemano. */
class EncryptingOutputStream(
    private val output: OutputStream,
    private val key: ByteArray,
    private val headerBytes: ByteArray,
    private val header: BlockHeader,
    private val expectedSize: Long,
    private val onProgress: (Long) -> Unit = {},
) : OutputStream() {
    private val buffer = ByteArray(header.blockSize)
    private var buffered = 0
    private var written = 0L
    private var index = 0
    private var started = false
    private var finished = false

    private fun start() {
        if (!started) {
            output.write(headerBytes)
            started = true
        }
    }

    override fun write(b: Int) {
        write(byteArrayOf(b.toByte()), 0, 1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (finished) throw IOException("Flujo ya finalizado")
        if (len == 0) return
        if (written + len > expectedSize) throw IOException("Tamaño mayor al esperado")
        start()
        var offset = off
        var left = len
        while (left > 0) {
            val take = minOf(left, buffer.size - buffered)
            System.arraycopy(b, offset, buffer, buffered, take)
            buffered += take
            offset += take
            left -= take
            if (buffered == buffer.size) flushBlock()
        }
    }

    private fun flushBlock() {
        if (buffered == 0) return
        val ct =
            VaultCrypto.encryptBlock(
                buffer,
                0,
                buffered,
                key,
                header.noncePrefix,
                index,
                headerBytes,
            )
        output.write(ct)
        written += buffered
        index++
        buffered = 0
        onProgress(written)
    }

    fun finish() {
        if (finished) return
        start()
        if (buffered > 0) flushBlock()
        if (written != expectedSize) throw IOException("Tamaño distinto al esperado")
        output.flush()
        finished = true
    }

    override fun flush() {
        // Los bloques solo se completan en finish(); no vaciamos bloques parciales.
        if (started) output.flush()
    }

    override fun close() {
        if (!finished) finish()
    }
}

/** Descifra secuencialmente un flujo con cabecera de bloques AES-GCM. */
class DecryptingInputStream(
    private val input: InputStream,
    private val key: ByteArray,
    private val header: BlockHeader,
    private val headerBytes: ByteArray,
) : InputStream() {
    private var index = 0
    private var remaining = header.plainSize
    private var current = ByteArray(0)
    private var pos = 0
    private var closed = false
    private var eof = false

    private fun fill(): Boolean {
        if (pos < current.size) return true
        if (remaining <= 0) {
            if (!eof) {
                if (header.plainSize >= 0) {
                    // Comprobamos de forma perezosa que no queda basura tras el último bloque.
                    if (input.read() != -1) throw IOException("Datos sobrantes en el archivo")
                }
                eof = true
            }
            return false
        }
        val plainLen = minOf(header.blockSize.toLong(), remaining).toInt()
        val ct = ByteArray(plainLen + VaultCrypto.GCM_TAG)
        readFully(input, ct, ct.size)
        current =
            VaultCrypto.decryptBlock(
                ct,
                key,
                header.noncePrefix,
                index,
                headerBytes,
                plainLen,
            )
        remaining -= plainLen
        index++
        pos = 0
        return true
    }

    override fun read(): Int {
        if (!fill()) return -1
        return current[pos++].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!fill()) return -1
        val take = minOf(len, current.size - pos)
        System.arraycopy(current, pos, b, off, take)
        pos += take
        return take
    }

    override fun close() {
        if (!closed) {
            closed = true
            input.close()
        }
    }
}

fun readFully(input: InputStream, buffer: ByteArray, length: Int) {
    var done = 0
    while (done < length) {
        val n = input.read(buffer, done, length - done)
        if (n < 0) throw EOFException("Fin de archivo inesperado")
        if (n == 0) continue
        done += n
    }
}

fun writeIntBE(buffer: ByteArray, offset: Int, value: Int) {
    buffer[offset] = (value ushr 24).toByte()
    buffer[offset + 1] = (value ushr 16).toByte()
    buffer[offset + 2] = (value ushr 8).toByte()
    buffer[offset + 3] = value.toByte()
}

fun writeLongBE(buffer: ByteArray, offset: Int, value: Long) {
    buffer[offset] = (value ushr 56).toByte()
    buffer[offset + 1] = (value ushr 48).toByte()
    buffer[offset + 2] = (value ushr 40).toByte()
    buffer[offset + 3] = (value ushr 32).toByte()
    buffer[offset + 4] = (value ushr 24).toByte()
    buffer[offset + 5] = (value ushr 16).toByte()
    buffer[offset + 6] = (value ushr 8).toByte()
    buffer[offset + 7] = value.toByte()
}

fun getInt(bytes: ByteArray, offset: Int): Int =
    ((bytes[offset].toInt() and 0xff) shl 24) or
        ((bytes[offset + 1].toInt() and 0xff) shl 16) or
        ((bytes[offset + 2].toInt() and 0xff) shl 8) or
        (bytes[offset + 3].toInt() and 0xff)

fun getLong(bytes: ByteArray, offset: Int): Long {
    var v = 0L
    for (i in 0 until 8) v = (v shl 8) or (bytes[offset + i].toLong() and 0xff)
    return v
}

fun ByteArray.toIntBE(): Int = getInt(this, 0)

fun Int.toBytesBE(): ByteArray = ByteArray(4).also { writeIntBE(it, 0, this) }

fun Long.toBytesBE(): ByteArray = ByteArray(8).also { writeLongBE(it, 0, this) }

fun atomicReplace(source: File, target: File) {
    target.parentFile?.mkdirs()
    try {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
    } catch (t: Throwable) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
