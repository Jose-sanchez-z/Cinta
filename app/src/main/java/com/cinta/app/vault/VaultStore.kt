package com.cinta.app.vault

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

data class VaultFolder(
    val id: String,
    val name: String,
    val createdAt: Long,
)

data class VaultVideo(
    val id: String,
    val blob: String,
    val name: String,
    val mime: String,
    val size: Long,
    val duration: Long,
    val width: Int,
    val height: Int,
    val folderId: String,
    val addedAt: Long,
    val sha256: String,
    val pendingSource: String = "",
)

data class VaultManifest(
    val folders: List<VaultFolder> = emptyList(),
    val videos: List<VaultVideo> = emptyList(),
)

data class PendingRecovery(val rolledBackIds: List<String>, val confirmedSources: List<String>)

data class StagedVideo(
    val file: File,
    val name: String,
    val mime: String,
    val size: Long,
    val duration: Long,
    val width: Int,
    val height: Int,
    val sha256: String,
)

object VaultManifestCodec {
    private const val VERSION = 1
    private const val MAX_STRING = 1 shl 20
    private val MAGIC = "CNTMAN01".toByteArray(Charsets.US_ASCII)

    fun encode(manifest: VaultManifest): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            out.writeInt(manifest.folders.size)
            for (f in manifest.folders) {
                out.string(f.id)
                out.string(f.name)
                out.writeLong(f.createdAt)
            }
            out.writeInt(manifest.videos.size)
            for (v in manifest.videos) {
                out.string(v.id)
                out.string(v.blob)
                out.string(v.name)
                out.string(v.mime)
                out.writeLong(v.size)
                out.writeLong(v.duration)
                out.writeInt(v.width)
                out.writeInt(v.height)
                out.string(v.folderId)
                out.writeLong(v.addedAt)
                out.string(v.sha256)
                out.string(v.pendingSource)
            }
        }
        return bytes.toByteArray()
    }

    fun decode(bytes: ByteArray): VaultManifest {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val version = input.readInt()
        if (version != VERSION) throw IOException("Versión de bóveda no compatible")
        val folderCount = input.readInt()
        if (folderCount !in 0..100_000) throw IOException("Índice inválido")
        val folders =
            List(folderCount) {
                VaultFolder(input.string(), input.string(), input.readLong())
            }
        val videoCount = input.readInt()
        if (videoCount !in 0..10_000_000) throw IOException("Índice inválido")
        val videos =
            List(videoCount) {
                VaultVideo(
                    id = input.string(),
                    blob = input.string(),
                    name = input.string(),
                    mime = input.string(),
                    size = input.readLong(),
                    duration = input.readLong(),
                    width = input.readInt(),
                    height = input.readInt(),
                    folderId = input.string(),
                    addedAt = input.readLong(),
                    sha256 = input.string(),
                    pendingSource = input.string(),
                )
            }
        if (input.read() != -1) throw IOException("Índice con datos extra")
        return VaultManifest(folders, videos)
    }

    fun seal(manifest: VaultManifest, key: ByteArray): ByteArray {
        val sealed = VaultCrypto.seal(encode(manifest), key, MAGIC)
        return MAGIC + sealed
    }

    fun open(bytes: ByteArray, key: ByteArray): VaultManifest {
        if (bytes.size < MAGIC.size + VaultCrypto.NONCE_SIZE + VaultCrypto.GCM_TAG) {
            throw IOException("Índice incompleto")
        }
        for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) throw IOException("Índice inválido")
        val plain = VaultCrypto.open(bytes.copyOfRange(MAGIC.size, bytes.size), key, MAGIC)
        return decode(plain)
    }

    private fun DataOutputStream.string(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_STRING) throw IOException("Texto demasiado largo")
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.string(): String {
        val size = readInt()
        if (size !in 0..MAX_STRING) throw IOException("Texto inválido")
        val bytes = ByteArray(size)
        readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }
}

class VaultStore(val root: File, val key: ByteArray) {
    val blobs = File(root, "blobs")
    val staging = File(root, "staging")
    val manifestFile = File(root, "manifest.enc")

    init {
        blobs.mkdirs()
        staging.mkdirs()
    }

    fun load(): VaultManifest {
        val manifest =
            if (manifestFile.exists()) {
                VaultManifestCodec.open(manifestFile.readBytes(), key)
            } else VaultManifest()
        val folders =
            if (manifest.folders.none { it.id == GENERAL }) {
                listOf(VaultFolder(GENERAL, "General", System.currentTimeMillis())) +
                    manifest.folders
            } else manifest.folders
        return manifest.copy(folders = folders)
    }

    fun save(manifest: VaultManifest) {
        val temp = File(root, "manifest.enc.tmp")
        val bytes = VaultManifestCodec.seal(manifest, key)
        FileOutputStream(temp).use {
            it.write(bytes)
            it.flush()
            it.fd.sync()
        }
        atomicReplace(temp, manifestFile)
    }

    fun videoFile(video: VaultVideo): File = File(blobs, File(video.blob).name)

    fun cleanupStaging() {
        staging.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
        root.listFiles()
            ?.filter { it.name == "manifest.enc.tmp" }
            ?.forEach { runCatching { it.delete() } }
    }

    fun removeOrphanBlobs(manifest: VaultManifest) {
        val keep = manifest.videos.map { File(it.blob).name }.toSet()
        blobs.listFiles()?.forEach {
            if (it.name !in keep) runCatching { it.delete() }
        }
    }

    fun commitStaged(
        staged: StagedVideo,
        folderId: String,
        pendingSource: String = "",
        id: String = UUID.randomUUID().toString(),
    ): VaultVideo {
        if (!staged.file.isFile) throw IOException("Copia temporal ausente")
        val blob = "$id.bin"
        val destination = File(blobs, blob)
        blobs.mkdirs()
        atomicReplace(staged.file, destination)
        try {
            val manifest = load()
            val targetFolder =
                if (manifest.folders.any { it.id == folderId }) folderId else GENERAL
            val video =
                VaultVideo(
                    id = id,
                    blob = blob,
                    name = staged.name,
                    mime = staged.mime,
                    size = staged.size,
                    duration = staged.duration,
                    width = staged.width,
                    height = staged.height,
                    folderId = targetFolder,
                    addedAt = System.currentTimeMillis(),
                    sha256 = staged.sha256,
                    pendingSource = pendingSource,
                )
            save(manifest.copy(videos = manifest.videos + video))
            return video
        } catch (t: Throwable) {
            runCatching { destination.delete() }
            throw t
        }
    }

    fun rollbackVideo(id: String) {
        val manifest = load()
        val video = manifest.videos.firstOrNull { it.id == id } ?: return
        val updated = manifest.copy(videos = manifest.videos.filterNot { it.id == id })
        save(updated)
        runCatching { videoFile(video).delete() }
    }

    fun deleteVideo(id: String) = rollbackVideo(id)

    fun createFolder(name: String): VaultFolder {
        val clean = cleanFolderName(name)
        val manifest = load()
        if (manifest.folders.any { it.name.equals(clean, ignoreCase = true) }) {
            throw IllegalArgumentException("Ya existe una carpeta con ese nombre")
        }
        val folder = VaultFolder(UUID.randomUUID().toString(), clean, System.currentTimeMillis())
        save(manifest.copy(folders = manifest.folders + folder))
        return folder
    }

    fun renameFolder(id: String, name: String) {
        val clean = cleanFolderName(name)
        val manifest = load()
        if (manifest.folders.none { it.id == id }) throw IOException("Carpeta no encontrada")
        if (manifest.folders.any { it.id != id && it.name.equals(clean, ignoreCase = true) }) {
            throw IllegalArgumentException("Ya existe una carpeta con ese nombre")
        }
        save(
            manifest.copy(
                folders = manifest.folders.map { if (it.id == id) it.copy(name = clean) else it }
            )
        )
    }

    fun deleteFolder(id: String) {
        if (id == GENERAL) throw IllegalArgumentException("La carpeta General no se puede borrar")
        val manifest = load()
        if (manifest.folders.none { it.id == id }) return
        val folders = manifest.folders.filterNot { it.id == id }
        val videos =
            manifest.videos.map { if (it.folderId == id) it.copy(folderId = GENERAL) else it }
        save(VaultManifest(folders, videos))
    }

    fun moveVideo(id: String, folderId: String) {
        val manifest = load()
        if (manifest.folders.none { it.id == folderId }) throw IOException("Carpeta no encontrada")
        if (manifest.videos.none { it.id == id }) throw IOException("Video no encontrado")
        save(
            manifest.copy(
                videos =
                    manifest.videos.map { if (it.id == id) it.copy(folderId = folderId) else it }
            )
        )
    }

    fun markPendingCleared(id: String) {
        val manifest = load()
        if (manifest.videos.none { it.id == id && it.pendingSource.isNotEmpty() }) return
        save(
            manifest.copy(
                videos =
                    manifest.videos.map {
                        if (it.id == id) it.copy(pendingSource = "") else it
                    }
            )
        )
    }

    /**
     * Si una copia quedó pendiente de confirmar el borrado del original:
     * - si el original sigue existiendo, se descarta la copia;
     * - si el original desapareció, se confirma la copia.
     */
    fun recoverPending(sourceExists: (String) -> Boolean): PendingRecovery {
        val manifest = load()
        val pending = manifest.videos.filter { it.pendingSource.isNotEmpty() }
        if (pending.isEmpty()) return PendingRecovery(emptyList(), emptyList())
        val rolledBack = mutableListOf<String>()
        val confirmedSources = mutableListOf<String>()
        val remaining = mutableListOf<VaultVideo>()
        for (v in manifest.videos) {
            if (v.pendingSource.isNotEmpty() && sourceExists(v.pendingSource)) {
                rolledBack += v.id
                runCatching { videoFile(v).delete() }
            } else if (v.pendingSource.isNotEmpty()) {
                confirmedSources += v.pendingSource
                remaining += v.copy(pendingSource = "")
            } else remaining += v
        }
        save(manifest.copy(videos = remaining))
        return PendingRecovery(rolledBack, confirmedSources)
    }

    fun purge() {
        root.deleteRecursively()
        blobs.mkdirs()
        staging.mkdirs()
    }

    companion object {
        const val GENERAL = "general"

        fun cleanFolderName(name: String): String {
            val clean = name.trim()
            require(clean.isNotEmpty() && clean.length <= 120) { "Nombre de carpeta inválido" }
            require(clean != "." && clean != ".." && clean.none { it == '/' || it == '\\' }) {
                "Nombre de carpeta inválido"
            }
            return clean
        }
    }
}
