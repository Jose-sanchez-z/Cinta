package com.cinta.app

import com.cinta.app.vault.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID
import javax.crypto.AEADBadTagException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VaultCoreTest {
    private val tempDirs = mutableListOf<File>()

    private fun tempDir(): File {
        val dir = Files.createTempDirectory("cinta-vault-test").toFile()
        tempDirs += dir
        return dir
    }

    @After
    fun cleanup() {
        tempDirs.forEach { runCatching { it.deleteRecursively() } }
    }

    private fun key() = VaultCrypto.randomBytes(32)

    private fun pattern(size: Int): ByteArray {
        val out = ByteArray(size)
        for (i in out.indices) out[i] = ((i * 31 + 7) and 0xff).toByte()
        return out
    }

    private fun addVideo(
        store: VaultStore,
        name: String,
        bytes: ByteArray,
        folder: String = VaultStore.GENERAL,
        pending: String = "",
    ): VaultVideo {
        val stagedFile = File(store.staging, "test-${UUID.randomUUID()}.part")
        val sha =
            VaultCrypto.encryptVideo(ByteArrayInputStream(bytes), bytes.size.toLong(), stagedFile, store.key)
        val staged =
            StagedVideo(
                file = stagedFile,
                name = name,
                mime = "video/mp4",
                size = bytes.size.toLong(),
                duration = 5_000,
                width = 640,
                height = 360,
                sha256 = sha,
            )
        return store.commitStaged(staged, folder, pending)
    }

    private fun readVideo(store: VaultStore, video: VaultVideo): ByteArray {
        val out = ByteArray(video.size.toInt())
        val reader = VaultCrypto.BlockFileReader.openVideo(store.videoFile(video), store.key)
        try {
            var done = 0
            while (done < out.size) {
                val n = reader.read(done.toLong(), out, done, out.size - done)
                if (n <= 0) fail("Lectura incompleta")
                done += n
            }
        } finally {
            reader.close()
        }
        return out
    }

    @Test
    fun videoRoundTripSeekAndTamperDetection() {
        val dir = tempDir()
        val k = key()
        val plain = pattern(1_250_000)
        val file = File(dir, "video.bin")
        val sha =
            VaultCrypto.encryptVideo(ByteArrayInputStream(plain), plain.size.toLong(), file, k)
        assertTrue(file.length() < plain.size + 4096)
        assertTrue(VaultCrypto.verifyVideo(file, k, plain.size.toLong(), sha))
        // El archivo cifrado no contiene la cabecera en claro del contenido.
        val raw = file.readBytes()
        assertFalse(raw.copyOfRange(0, 512).contentEquals(plain.copyOfRange(0, 512)))

        // Lecturas aleatorias que cruzan límites de bloque.
        val reader = VaultCrypto.BlockFileReader.openVideo(file, k)
        try {
            assertEquals(plain.size.toLong(), reader.plainSize)
            for (pos in listOf(0, 512 * 1024 - 10, 512 * 1024, 1_000_000)) {
                val len = minOf(30_000, plain.size - pos)
                val got = reader.readFully(pos.toLong(), len)
                assertTrue(got.contentEquals(plain.copyOfRange(pos, pos + len)))
            }
            val buffer = ByteArray(17)
            val n = reader.read((plain.size - 13).toLong(), buffer, 0, buffer.size)
            assertEquals(13, n)
            assertTrue(buffer.copyOfRange(0, 13).contentEquals(plain.copyOfRange(plain.size - 13, plain.size)))
        } finally {
            reader.close()
        }

        val decrypted = ByteArrayOutputStream()
        val (size, decSha) = VaultCrypto.decryptVideo(file, k, decrypted)
        assertEquals(plain.size.toLong(), size)
        assertEquals(sha, decSha)
        assertTrue(decrypted.toByteArray().contentEquals(plain))

        // Manipular un byte del cifrado invalida la verificación (GCM).
        val tampered = File(dir, "tampered.bin")
        val bytes = raw.copyOf()
        bytes[bytes.size - 5] = (bytes[bytes.size - 5].toInt() xor 0x5a).toByte()
        tampered.writeBytes(bytes)
        assertFalse(VaultCrypto.verifyVideo(tampered, k, plain.size.toLong(), sha))

        // Clave incorrecta: no se puede leer ni verificar.
        assertFalse(VaultCrypto.verifyVideo(file, key(), plain.size.toLong(), sha))
        val badReader = VaultCrypto.BlockFileReader.openVideo(file, key())
        try {
            try {
                badReader.read(0, ByteArray(10), 0, 10)
                fail("Debió fallar con clave incorrecta")
            } catch (e: AEADBadTagException) {
                // esperado
            }
        } finally {
            badReader.close()
        }
    }

    @Test
    fun emptyVideoAndWrongKeySeal() {
        val dir = tempDir()
        val k = key()
        val file = File(dir, "empty.bin")
        val sha = VaultCrypto.encryptVideo(ByteArrayInputStream(ByteArray(0)), 0, file, k)
        assertTrue(VaultCrypto.verifyVideo(file, k, 0, sha))
        val out = ByteArrayOutputStream()
        val (size, decSha) = VaultCrypto.decryptVideo(file, k, out)
        assertEquals(0L, size)
        assertEquals(sha, decSha)
        assertEquals(0, out.size())

        val sealed = VaultCrypto.seal("secreto".toByteArray(), k, "aad".toByteArray())
        assertTrue(VaultCrypto.open(sealed, k, "aad".toByteArray()).contentEquals("secreto".toByteArray()))
        try {
            VaultCrypto.open(sealed, key(), "aad".toByteArray())
            fail("Debió fallar con clave incorrecta")
        } catch (e: AEADBadTagException) {
            // esperado
        }
        try {
            VaultCrypto.open(sealed, k, "otro".toByteArray())
            fail("Debió fallar con AAD incorrecto")
        } catch (e: AEADBadTagException) {
            // esperado
        }
    }

    @Test
    fun passwordDerivationRejectsWrongPassword() {
        val salt = VaultCrypto.randomBytes(16)
        val master = key()
        val derived = VaultCrypto.deriveKey("contraseña-correcta".toCharArray(), salt, 20_000)
        val wrapped = VaultCrypto.seal(master, derived, "master".toByteArray())
        derived.fill(0)

        val wrong = VaultCrypto.deriveKey("contraseña-incorrecta".toCharArray(), salt, 20_000)
        try {
            VaultCrypto.open(wrapped, wrong, "master".toByteArray())
            fail("Debió fallar con contraseña incorrecta")
        } catch (e: AEADBadTagException) {
            // esperado
        } finally {
            wrong.fill(0)
        }
        val good = VaultCrypto.deriveKey("contraseña-correcta".toCharArray(), salt, 20_000)
        try {
            assertTrue(VaultCrypto.open(wrapped, good, "master".toByteArray()).contentEquals(master))
        } finally {
            good.fill(0)
        }
    }

    @Test
    fun interruptedCopyRemovesPartialFile() {
        val dir = tempDir()
        val k = key()
        val target = File(dir, "partial.bin")
        val failing =
            object : InputStream() {
                private var sent = 0
                private val chunk = pattern(100_000)

                override fun read(): Int = throw UnsupportedOperationException()

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (sent >= 300_000) throw IOException("Copia interrumpida")
                    val take = minOf(len, chunk.size, 300_000 - sent)
                    System.arraycopy(chunk, 0, b, off, take)
                    sent += take
                    return take
                }
            }
        try {
            VaultCrypto.encryptVideo(failing, 1_000_000, target, k)
            fail("Debió fallar la copia")
        } catch (e: IOException) {
            assertEquals("Copia interrumpida", e.message)
        }
        assertFalse("El archivo parcial debe borrarse", target.exists())
    }

    @Test
    fun pendingRecoveryRollsBackWhenOriginalStillExistsAndConfirmsWhenGone() {
        val dir = tempDir()
        val store = VaultStore(File(dir, "vault"), key())
        val bytes = pattern(120_000)

        val pendingSource = "content://media/external/video/media/1"
        val v1 = addVideo(store, "uno.mp4", bytes, pending = pendingSource)
        // Si el original sigue existiendo, se descarta la copia pendiente.
        var recovery = store.recoverPending { it == pendingSource }
        assertEquals(listOf(v1.id), recovery.rolledBackIds)
        assertTrue(recovery.confirmedSources.isEmpty())
        assertTrue(store.load().videos.isEmpty())
        assertFalse(store.videoFile(v1).exists())

        val goneSource = "content://media/external/video/media/2"
        val v2 = addVideo(store, "dos.mp4", bytes, pending = goneSource)
        // Si el original desapareció, la copia queda confirmada y sin marca pendiente.
        recovery = store.recoverPending { false }
        assertTrue(recovery.rolledBackIds.isEmpty())
        assertEquals(listOf(goneSource), recovery.confirmedSources)
        val kept = store.load().videos.single()
        assertEquals(v2.id, kept.id)
        assertEquals("", kept.pendingSource)
        assertTrue(store.videoFile(kept).isFile)
    }

    @Test
    fun commitFailureKeepsManifestIntact() {
        val dir = tempDir()
        val store = VaultStore(File(dir, "vault"), key())
        val before = store.load()
        try {
            store.commitStaged(
                StagedVideo(
                    file = File(dir, "missing.part"),
                    name = "x.mp4",
                    mime = "video/mp4",
                    size = 10,
                    duration = 0,
                    width = 0,
                    height = 0,
                    sha256 = "00",
                ),
                VaultStore.GENERAL,
            )
            fail("Debió fallar")
        } catch (e: IOException) {
            // esperado
        }
        val after = store.load()
        assertEquals(before.videos, after.videos)
        assertEquals(before.folders.map { it.id to it.name }, after.folders.map { it.id to it.name })
        assertTrue(store.blobs.listFiles().isNullOrEmpty())
    }

    @Test
    fun foldersAndEncryptedManifest() {
        val dir = tempDir()
        val root = File(dir, "vault")
        val k = key()
        val store = VaultStore(root, k)
        assertTrue(store.load().folders.any { it.id == VaultStore.GENERAL })
        val folder = store.createFolder("Secretos")
        assertEquals("Secretos", folder.name)
        try {
            store.createFolder("secretos")
            fail("No debe permitir duplicados")
        } catch (e: IllegalArgumentException) {
            // esperado
        }
        try {
            store.renameFolder(folder.id, "a/b")
            fail("Nombre inválido")
        } catch (e: IllegalArgumentException) {
            // esperado
        }
        try {
            store.deleteFolder(VaultStore.GENERAL)
            fail("General no se puede borrar")
        } catch (e: IllegalArgumentException) {
            // esperado
        }
        val video = addVideo(store, "privado.mp4", pattern(70_000), folder = folder.id)
        val other = store.createFolder("Viajes")
        store.renameFolder(other.id, "Viajes 2026")
        store.moveVideo(video.id, other.id)
        assertEquals(other.id, store.load().videos.single().folderId)

        // El índice en disco no filtra nombres ni rutas.
        val raw = store.manifestFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(raw.contains("privado.mp4"))
        assertFalse(raw.contains("Viajes 2026"))
        assertFalse(raw.contains(folder.id))
        // Clave incorrecta no abre el índice.
        try {
            VaultStore(root, key()).load()
            fail("El índice debe estar cifrado")
        } catch (e: Exception) {
            // esperado
        }
        // Borrar la carpeta devuelve sus videos a General.
        store.deleteFolder(other.id)
        val after = store.load()
        assertTrue(after.folders.none { it.id == other.id })
        assertEquals(VaultStore.GENERAL, after.videos.single().folderId)
        // El blob sigue siendo legible tras las operaciones de índice.
        assertTrue(readVideo(store, after.videos.single()).contentEquals(pattern(70_000)))
    }

    @Test
    fun encryptedBackupRoundTripAndWrongPassword() {
        val dir = tempDir()
        val keyA = key()
        val storeA = VaultStore(File(dir, "a"), keyA)
        val folder = storeA.createFolder("Familia")
        val bytes1 = pattern(600_000)
        val bytes2 = pattern(33_333)
        addVideo(storeA, "clip uno.mp4", bytes1, folder = folder.id)
        addVideo(storeA, "clip dos.mkv", bytes2)
        addVideo(
            storeA,
            "pendiente.mp4",
            pattern(50_000),
            pending = "content://media/external/video/media/99",
        )

        val exportPassword = "copia-segura-123".toCharArray()
        val exported = ByteArrayOutputStream()
        VaultBackup.export(storeA, storeA.load(), exportPassword, exported)
        val backupBytes = exported.toByteArray()
        assertTrue(backupBytes.size > 48)
        val textual = backupBytes.toString(Charsets.ISO_8859_1)
        assertFalse(textual.contains("clip uno.mp4"))
        assertFalse(textual.contains("Familia"))

        // Contraseña incorrecta: falla y no altera la bóveda destino.
        val storeB = VaultStore(File(dir, "b"), key())
        val existing = addVideo(storeB, "existente.mp4", pattern(12_345))
        val before = storeB.load()
        val blobsBefore = storeB.blobs.listFiles()!!.map { it.name }.toSet()
        try {
            VaultBackup.import(
                storeB,
                "copia-incorrecta".toCharArray(),
                ByteArrayInputStream(backupBytes),
            )
            fail("Debió fallar con contraseña incorrecta")
        } catch (e: AEADBadTagException) {
            // esperado
        }
        assertEquals(before, storeB.load())
        assertEquals(blobsBefore, storeB.blobs.listFiles()!!.map { it.name }.toSet())

        // Backups truncados o con el último bloque dañado no dejan restos.
        val truncated = backupBytes.copyOf(backupBytes.size - 20)
        try {
            VaultBackup.import(storeB, exportPassword.copyOf(), ByteArrayInputStream(truncated))
            fail("Debió fallar con copia truncada")
        } catch (e: Exception) {
            // esperado
        }
        assertEquals(before, storeB.load())
        assertEquals(blobsBefore, storeB.blobs.listFiles()!!.map { it.name }.toSet())
        assertTrue(storeB.staging.listFiles().isNullOrEmpty())

        val corrupted = backupBytes.copyOf()
        corrupted[corrupted.size - 5] = (corrupted[corrupted.size - 5].toInt() xor 0x33).toByte()
        try {
            VaultBackup.import(storeB, exportPassword.copyOf(), ByteArrayInputStream(corrupted))
            fail("Debió fallar con copia dañada")
        } catch (e: Exception) {
            // esperado
        }
        assertEquals(before, storeB.load())
        assertEquals(blobsBefore, storeB.blobs.listFiles()!!.map { it.name }.toSet())
        assertTrue(storeB.staging.listFiles().isNullOrEmpty())

        // Importación correcta: solo videos confirmados, descifrables con la nueva clave maestra.
        val result =
            VaultBackup.import(
                storeB,
                exportPassword.copyOf(),
                ByteArrayInputStream(backupBytes),
            )
        assertEquals(2, result.videos)
        assertEquals(1, result.folders)
        val manifestB = storeB.load()
        assertEquals(3, manifestB.videos.size)
        val imported = manifestB.videos.filter { it.id != existing.id }
        assertEquals(setOf("clip uno.mp4", "clip dos.mkv"), imported.map { it.name }.toSet())
        val family = manifestB.folders.single { it.name == "Familia" }
        val first = manifestB.videos.single { it.name == "clip uno.mp4" }
        assertEquals(family.id, first.folderId)
        assertTrue(readVideo(storeB, first).contentEquals(bytes1))
        val second = manifestB.videos.single { it.name == "clip dos.mkv" }
        assertEquals(VaultStore.GENERAL, second.folderId)
        assertTrue(readVideo(storeB, second).contentEquals(bytes2))
        assertFalse(storeB.load().videos.any { it.pendingSource.isNotEmpty() })
        assertTrue(readVideo(storeB, manifestB.videos.single { it.id == existing.id }).contentEquals(pattern(12_345)))
        assertNotEquals(keyA.toList(), storeB.key.toList())
    }

    @Test
    fun interruptedImportStreamLeavesExistingVaultIntact() {
        val dir = tempDir()
        val storeA = VaultStore(File(dir, "a"), key())
        addVideo(storeA, "grande.mp4", pattern(700_000))
        val password = "interrumpida-1".toCharArray()
        val out = ByteArrayOutputStream()
        VaultBackup.export(storeA, storeA.load(), password, out)
        val backup = out.toByteArray()

        val storeB = VaultStore(File(dir, "b"), key())
        addVideo(storeB, "existente.mp4", pattern(20_000))
        val before = storeB.load()
        val blobsBefore = storeB.blobs.listFiles()!!.map { it.name }.toSet()

        val failingInput =
            object : InputStream() {
                private var sent = 0

                override fun read(): Int = throw UnsupportedOperationException()

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (sent >= 60_000) throw IOException("Copia interrumpida")
                    val take = minOf(len, 60_000 - sent, backup.size - sent)
                    if (take <= 0) return -1
                    System.arraycopy(backup, sent, b, off, take)
                    sent += take
                    return take
                }
            }
        try {
            VaultBackup.import(storeB, password.copyOf(), failingInput)
            fail("Debió fallar la importación interrumpida")
        } catch (e: IOException) {
            assertEquals("Copia interrumpida", e.message)
        }
        assertEquals(before, storeB.load())
        assertEquals(blobsBefore, storeB.blobs.listFiles()!!.map { it.name }.toSet())
        assertTrue(storeB.staging.listFiles().isNullOrEmpty())
        assertTrue(readVideo(storeB, before.videos.single()).contentEquals(pattern(20_000)))
    }

    @Test
    fun backupOfEmptyVaultRoundTrips() {
        val dir = tempDir()
        val storeA = VaultStore(File(dir, "a"), key())
        val out = ByteArrayOutputStream()
        val password = "vacia-123".toCharArray()
        VaultBackup.export(storeA, storeA.load(), password, out)
        val storeB = VaultStore(File(dir, "b"), key())
        val result = VaultBackup.import(storeB, "vacia-123".toCharArray(), ByteArrayInputStream(out.toByteArray()))
        assertEquals(0, result.videos)
        assertEquals(0, result.folders)
        assertTrue(storeB.load().videos.isEmpty())
    }

    @Test
    fun lockoutDelayIncreasesAndCaps() {
        assertEquals(0L, VaultLockout.delayFor(0))
        assertEquals(0L, VaultLockout.delayFor(2))
        assertEquals(30_000L, VaultLockout.delayFor(3))
        assertEquals(60_000L, VaultLockout.delayFor(4))
        assertEquals(120_000L, VaultLockout.delayFor(5))
        assertEquals(15 * 60_000L, VaultLockout.delayFor(20))
        var failures = 0
        var now = 1_000_000L
        var lastBlocked = 0L
        repeat(3) {
            val r = VaultLockout.recordFailure(failures, now)
            failures = r.failures
            lastBlocked = r.blockedUntil
            if (it < 2) assertEquals(0L, lastBlocked)
        }
        assertEquals(3, failures)
        assertEquals(now + 30_000L, lastBlocked)
        assertEquals(30_000L, VaultLockout.remaining(lastBlocked, now))
        assertEquals(0L, VaultLockout.remaining(lastBlocked, now + 30_000L))
        val fourth = VaultLockout.recordFailure(failures, now)
        assertEquals(4, fourth.failures)
        assertEquals(now + 60_000L, fourth.blockedUntil)
    }
}
