package com.cinta.app.vault

import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

data class BackupImportResult(val videos: Int, val folders: Int)

object VaultBackup {
    private const val MAX_META = 16 * 1024 * 1024

    /**
     * Exporta una copia cifrada con la contraseña indicada. Nunca escribe texto
     * plano en disco: descifra cada video de la bóveda solo en memoria mientras
     * vuelve a cifrarlo con la clave derivada de la contraseña de copia.
     */
    fun export(
        store: VaultStore,
        manifest: VaultManifest,
        password: CharArray,
        output: OutputStream,
        onProgress: (Long) -> Unit = {},
    ) {
        require(password.size >= VaultCrypto.MIN_PASSWORD) { "Contraseña de copia demasiado corta" }
        val videos = manifest.videos.filter { it.pendingSource.isEmpty() }
        val meta = VaultManifestCodec.encode(manifest.copy(videos = videos))
        var total = 4L + meta.size
        for (v in videos) {
            if (v.size < 0 || total > Long.MAX_VALUE - v.size - 64) {
                throw IOException("Tamaño de copia no soportado")
            }
            total += v.size
        }
        val salt = VaultCrypto.randomBytes(16)
        val noncePrefix = VaultCrypto.randomBytes(8)
        val headerBytes =
            VaultCrypto.backupHeader(
                salt,
                VaultCrypto.KDF_ITERATIONS,
                VaultCrypto.BLOCK_SIZE,
                total,
                noncePrefix,
            )
        val key = VaultCrypto.deriveKey(password, salt, VaultCrypto.KDF_ITERATIONS)
        try {
            val out =
                EncryptingOutputStream(
                    output,
                    key,
                    headerBytes,
                    BlockHeader(VaultCrypto.BLOCK_SIZE, total, noncePrefix),
                    total,
                    onProgress,
                )
            out.write(meta.size.toBytesBE())
            out.write(meta)
            val buffer = ByteArray(64 * 1024)
            for (v in videos) {
                val file = store.videoFile(v)
                if (!file.isFile) throw IOException("Falta un archivo de la bóveda")
                val reader = VaultCrypto.BlockFileReader.openVideo(file, store.key)
                try {
                    if (reader.plainSize != v.size) throw IOException("Tamaño inconsistente")
                    var pos = 0L
                    while (pos < v.size) {
                        val want = minOf(buffer.size.toLong(), v.size - pos).toInt()
                        val n = reader.read(pos, buffer, 0, want)
                        if (n <= 0) throw IOException("Lectura incompleta")
                        out.write(buffer, 0, n)
                        pos += n
                    }
                } finally {
                    reader.close()
                }
            }
            out.finish()
            output.flush()
        } finally {
            key.fill(0)
        }
    }

    /**
     * Importa una copia cifrada. Todo se escribe primero en staging y solo se
     * publica en el índice cuando todos los videos se han descifrado, cifrado y
     * verificado. Cualquier fallo deja la bóveda existente intacta.
     */
    fun import(
        store: VaultStore,
        password: CharArray,
        input: InputStream,
        onProgress: (Long) -> Unit = {},
    ): BackupImportResult {
        val rawHeader = ByteArray(VaultCrypto.BACKUP_HEADER_SIZE)
        readFully(input, rawHeader, rawHeader.size)
        val parsed = VaultCrypto.parseBackupHeader(rawHeader)
        val key = VaultCrypto.deriveKey(password, parsed.salt, parsed.iterations)
        val dec = DecryptingInputStream(input, key, parsed.header, rawHeader)
        val staged = mutableListOf<Pair<StagedVideo, VaultVideo>>()
        var importedBytes = 0L
        try {
            val metaLenBytes = ByteArray(4)
            readFully(dec, metaLenBytes, 4)
            val metaLen = metaLenBytes.toIntBE()
            if (metaLen !in 0..MAX_META) throw IOException("Índice de copia inválido")
            val metaBytes = ByteArray(metaLen)
            readFully(dec, metaBytes, metaLen)
            val manifest = VaultManifestCodec.decode(metaBytes)
            var total = 4L + metaLen
            for (v in manifest.videos) {
                if (v.size < 0 || total > Long.MAX_VALUE - v.size) {
                    throw IOException("Copia inválida")
                }
                total += v.size
            }
            if (total != parsed.header.plainSize) throw IOException("Copia inconsistente o truncada")
            if (manifest.folders.none { it.id == VaultStore.GENERAL }) {
                throw IOException("Copia sin carpeta General")
            }
            if (manifest.videos.any { it.pendingSource.isNotEmpty() }) {
                throw IOException("Copia con operación pendiente")
            }
            store.staging.mkdirs()
            for (v in manifest.videos) {
                val stagedFile = File(store.staging, "import-${UUID.randomUUID()}.part")
                val noncePrefix = VaultCrypto.randomBytes(8)
                val header =
                    VaultCrypto.videoHeader(VaultCrypto.BLOCK_SIZE, v.size, noncePrefix)
                val digest = MessageDigest.getInstance("SHA-256")
                var ok = false
                val fos = FileOutputStream(stagedFile)
                try {
                    val eos =
                        EncryptingOutputStream(
                            fos,
                            store.key,
                            header,
                            BlockHeader(VaultCrypto.BLOCK_SIZE, v.size, noncePrefix),
                            v.size,
                        )
                    val buffer = ByteArray(64 * 1024)
                    var remaining = v.size
                    while (remaining > 0) {
                        val want = minOf(buffer.size.toLong(), remaining).toInt()
                        val n = dec.read(buffer, 0, want)
                        if (n < 0) throw EOFException("Copia interrumpida")
                        digest.update(buffer, 0, n)
                        eos.write(buffer, 0, n)
                        remaining -= n
                        importedBytes += n
                        onProgress(importedBytes)
                    }
                    eos.finish()
                    fos.flush()
                    fos.fd.sync()
                    ok = true
                } finally {
                    runCatching { fos.close() }
                    if (!ok) stagedFile.delete()
                }
                val sha = VaultCrypto.hex(digest.digest())
                if (sha != v.sha256 || !VaultCrypto.verifyVideo(stagedFile, store.key, v.size, sha)) {
                    throw IOException("Video dañado en la copia")
                }
                staged +=
                    StagedVideo(
                        file = stagedFile,
                        name = v.name,
                        mime = v.mime,
                        size = v.size,
                        duration = v.duration,
                        width = v.width,
                        height = v.height,
                        sha256 = sha,
                    ) to v
            }
            if (dec.read() != -1) throw IOException("Datos extra en la copia")

            val current = store.load()
            val folders = current.folders.toMutableList()
            var addedFolders = 0
            val folderMap = mutableMapOf<String, String>()
            for (folder in manifest.folders) {
                if (folder.id == VaultStore.GENERAL) {
                    folderMap[folder.id] = VaultStore.GENERAL
                    continue
                }
                val clean = VaultStore.cleanFolderName(folder.name)
                val existing = folders.firstOrNull { it.name.equals(clean, ignoreCase = true) }
                if (existing != null) {
                    folderMap[folder.id] = existing.id
                } else {
                    val created =
                        VaultFolder(UUID.randomUUID().toString(), clean, folder.createdAt)
                    folders += created
                    folderMap[folder.id] = created.id
                    addedFolders++
                }
            }
            val moved = mutableListOf<File>()
            val newVideos = mutableListOf<VaultVideo>()
            try {
                for ((stagedVideo, old) in staged) {
                    val id = UUID.randomUUID().toString()
                    val blob = "$id.bin"
                    val destination = File(store.blobs, blob)
                    store.blobs.mkdirs()
                    atomicReplace(stagedVideo.file, destination)
                    moved += destination
                    newVideos +=
                        old.copy(
                            id = id,
                            blob = blob,
                            folderId = folderMap[old.folderId] ?: VaultStore.GENERAL,
                            pendingSource = "",
                        )
                }
                store.save(VaultManifest(folders.toList(), current.videos + newVideos))
            } catch (t: Throwable) {
                moved.forEach { runCatching { it.delete() } }
                throw t
            }
            return BackupImportResult(newVideos.size, addedFolders)
        } catch (t: Throwable) {
            for ((stagedVideo, _) in staged) runCatching { stagedVideo.file.delete() }
            throw t
        } finally {
            runCatching { dec.close() }
            key.fill(0)
        }
    }
}
