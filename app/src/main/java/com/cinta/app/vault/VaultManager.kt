package com.cinta.app.vault

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.webkit.MimeTypeMap
import androidx.biometric.BiometricManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import coil.Coil
import coil.annotation.ExperimentalCoilApi
import com.cinta.app.Cinta
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface UnlockResult {
    data object Ok : UnlockResult
    data class Wrong(val waitMs: Long) : UnlockResult
    data class Blocked(val waitMs: Long) : UnlockResult
}

object VaultManager {
    const val IDLE_TIMEOUT_MS = 60_000L
    private const val PREFS = "boveda_auth"
    private const val ALIAS = "cinta_boveda_master_key"
    private val MASTER_AAD = "cinta-boveda-master-v1".toByteArray(Charsets.UTF_8)
    private val encoder = Base64.getEncoder()
    private val decoder = Base64.getDecoder()

    var unlocked by mutableStateOf(false)
        private set
    var configured by mutableStateOf(false)
        private set
    var biometricAvailable by mutableStateOf(false)
        private set
    var biometricHardware by mutableStateOf(false)
        private set
    var biometricNotice by mutableStateOf<String?>(null)
        private set

    @Volatile private var masterKey: ByteArray? = null
    @Volatile private var lastActivity = 0L
    @Volatile
    private var lockEpoch = 0L

    @Volatile
    var pendingSave = false

    @Volatile
    private var foreground = true

    @Volatile
    private var lockOnForeground = false

    private fun prefs(c: Context) =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun vaultRoot(c: Context): File = File(c.applicationContext.filesDir, "boveda")

    fun init(c: Context) {
        refresh(c)
    }

    fun refresh(c: Context) {
        val p = prefs(c)
        configured = p.contains("pw_wrap")
        biometricHardware = canAuthenticate(c)
        if (!configured || !p.contains("bio_ct") || !biometricHardware) {
            biometricAvailable = false
            return
        }
        biometricAvailable =
            runCatching { prepareBiometricDecrypt(c) != null }.getOrDefault(false)
    }

    private fun canAuthenticate(c: Context): Boolean =
        runCatching {
            BiometricManager.from(c.applicationContext)
                .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
                BiometricManager.BIOMETRIC_SUCCESS
        }
            .getOrDefault(false)

    fun blockedUntil(c: Context): Long = prefs(c).getLong("blocked_until", 0L)

    fun createVault(c: Context, password: CharArray) {
        require(password.size >= VaultCrypto.MIN_PASSWORD) {
            "La contraseña debe tener al menos ${VaultCrypto.MIN_PASSWORD} caracteres"
        }
        val startEpoch = lockEpoch
        val master = VaultCrypto.randomBytes(32)
        val salt = VaultCrypto.randomBytes(16)
        val derived = VaultCrypto.deriveKey(password, salt)
        try {
            val wrapped = VaultCrypto.seal(master, derived, MASTER_AAD)
            deleteKeystoreKey()
            prefs(c)
                .edit()
                .putString("pw_salt", encoder.encodeToString(salt))
                .putInt("pw_iter", VaultCrypto.KDF_ITERATIONS)
                .putString("pw_wrap", encoder.encodeToString(wrapped))
                .putInt("failed", 0)
                .putLong("blocked_until", 0L)
                .remove("bio_iv")
                .remove("bio_ct")
                .apply()
            configured = true
            biometricAvailable = false
            biometricNotice = null
            biometricHardware = canAuthenticate(c)
            if (startEpoch != lockEpoch) return
            masterKey?.fill(0)
            masterKey = master.copyOf()
            unlocked = true
            lastActivity = SystemClock.elapsedRealtime()
            withStore(c) { it.cleanupStaging() }
        } finally {
            derived.fill(0)
            master.fill(0)
        }
    }

    fun unlockWithPassword(
        c: Context,
        password: CharArray,
        now: Long = System.currentTimeMillis(),
    ): UnlockResult {
        val p = prefs(c)
        if (!p.contains("pw_wrap")) return UnlockResult.Wrong(0)
        val blocked = VaultLockout.remaining(p.getLong("blocked_until", 0L), now)
        if (blocked > 0) return UnlockResult.Blocked(blocked)
        val startEpoch = lockEpoch
        val salt = runCatching { decoder.decode(p.getString("pw_salt", "").orEmpty()) }.getOrNull()
        val wrap = runCatching { decoder.decode(p.getString("pw_wrap", "").orEmpty()) }.getOrNull()
        if (salt == null || wrap == null) return UnlockResult.Wrong(0)
        val iterations = p.getInt("pw_iter", VaultCrypto.KDF_ITERATIONS)
        val derived = VaultCrypto.deriveKey(password, salt, iterations)
        return try {
            val master = VaultCrypto.open(wrap, derived, MASTER_AAD)
            if (master.size != 32) throw GeneralSecurityException("Clave inválida")
            if (startEpoch != lockEpoch) {
                master.fill(0)
                return UnlockResult.Wrong(0)
            }
            p.edit().putInt("failed", 0).putLong("blocked_until", 0L).apply()
            masterKey?.fill(0)
            masterKey = master
            unlocked = true
            lastActivity = SystemClock.elapsedRealtime()
            UnlockResult.Ok
        } catch (e: GeneralSecurityException) {
            val result = VaultLockout.recordFailure(p.getInt("failed", 0), now)
            p.edit()
                .putInt("failed", result.failures)
                .putLong("blocked_until", result.blockedUntil)
                .apply()
            UnlockResult.Wrong(VaultLockout.remaining(result.blockedUntil, now))
        } catch (e: Exception) {
            val result = VaultLockout.recordFailure(p.getInt("failed", 0), now)
            p.edit()
                .putInt("failed", result.failures)
                .putLong("blocked_until", result.blockedUntil)
                .apply()
            UnlockResult.Wrong(VaultLockout.remaining(result.blockedUntil, now))
        } finally {
            derived.fill(0)
        }
    }

    fun lock() {
        lockEpoch++
        masterKey?.fill(0)
        masterKey = null
        unlocked = false
    }

    fun touch() {
        lastActivity = SystemClock.elapsedRealtime()
    }

    fun idleExpired(nowElapsed: Long = SystemClock.elapsedRealtime()): Boolean =
        unlocked && !pendingSave && nowElapsed - lastActivity >= IDLE_TIMEOUT_MS

    fun onAppBackground() {
        foreground = false
        if (!pendingSave) lock() else lockOnForeground = true
    }

    fun onAppForeground() {
        foreground = true
        if (lockOnForeground && !pendingSave) {
            lockOnForeground = false
            lock()
        }
    }

    fun beginPendingSave() {
        pendingSave = true
        lockOnForeground = false
    }

    fun endPendingSave() {
        pendingSave = false
        if (!foreground || lockOnForeground) {
            lockOnForeground = false
            lock()
        }
    }

    /** El sistema muestra su diálogo de borrado: apagar pantalla bloquea de inmediato. */
    fun onScreenOff() {
        lock()
    }

    /** Evita que quede una operación pendiente colgada tras rotar o recrear la actividad. */
    fun resetForRecreation() {
        pendingSave = false
        lockOnForeground = false
        lock()
    }

    fun isUnlocked(): Boolean = unlocked && masterKey != null

    fun isForeground(): Boolean = foreground

    fun keySnapshot(): ByteArray? = masterKey?.copyOf()

    fun <T> withStore(c: Context, block: (VaultStore) -> T): T {
        val key = masterKey?.copyOf() ?: throw IllegalStateException("Bóveda bloqueada")
        try {
            return block(VaultStore(vaultRoot(c), key))
        } finally {
            key.fill(0)
        }
    }

    // ---------- Biometría / Android Keystore ----------

    private fun ensureKeystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val builder =
            KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        builder.setInvalidatedByBiometricEnrollment(true)
        gen.init(builder.build())
        return gen.generateKey()
    }

    private fun deleteKeystoreKey() {
        runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
        }
    }

    private fun invalidateBiometric(c: Context, message: String) {
        prefs(c).edit().remove("bio_iv").remove("bio_ct").apply()
        deleteKeystoreKey()
        biometricAvailable = false
        biometricNotice = message
    }

    /** Cifra lista para BiometricPrompt.CryptoObject en modo descifrado. */
    fun prepareBiometricDecrypt(c: Context): Cipher? {
        val p = prefs(c)
        val iv = runCatching { decoder.decode(p.getString("bio_iv", "").orEmpty()) }.getOrNull()
        if (iv == null || iv.size != 12 || !p.contains("bio_ct")) return null
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = ks.getKey(ALIAS, null) as? SecretKey
            if (key == null) {
                invalidateBiometric(c, "La huella del dispositivo cambió. Introduce la contraseña.")
                return null
            }
            val cipher = Cipher.getInstance(VaultCrypto.AES)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(MASTER_AAD)
            cipher
        } catch (e: KeyPermanentlyInvalidatedException) {
            invalidateBiometric(c, "La huella del dispositivo cambió. Introduce la contraseña.")
            null
        } catch (e: Exception) {
            invalidateBiometric(c, "No se pudo usar la huella. Introduce la contraseña.")
            null
        }
    }

    fun finishBiometricUnlock(c: Context, cipher: Cipher): Boolean {
        val p = prefs(c)
        val ct = runCatching { decoder.decode(p.getString("bio_ct", "").orEmpty()) }.getOrNull()
            ?: return false
        val startEpoch = lockEpoch
        return try {
            val master = cipher.doFinal(ct)
            if (master.size != 32) {
                master.fill(0)
                return false
            }
            if (startEpoch != lockEpoch) {
                master.fill(0)
                return false
            }
            p.edit().putInt("failed", 0).putLong("blocked_until", 0L).apply()
            masterKey?.fill(0)
            masterKey = master
            unlocked = true
            lastActivity = SystemClock.elapsedRealtime()
            true
        } catch (e: KeyPermanentlyInvalidatedException) {
            invalidateBiometric(c, "La huella del dispositivo cambió. Introduce la contraseña.")
            false
        } catch (e: Exception) {
            false
        }
    }

    /** Cifra preparada para vincular la clave maestra a una huella nueva. */
    fun prepareBiometricEncrypt(c: Context): Cipher? {
        if (masterKey == null) return null
        return try {
            val cipher = Cipher.getInstance(VaultCrypto.AES)
            cipher.init(Cipher.ENCRYPT_MODE, ensureKeystoreKey())
            cipher.updateAAD(MASTER_AAD)
            cipher
        } catch (e: KeyPermanentlyInvalidatedException) {
            try {
                deleteKeystoreKey()
                val cipher = Cipher.getInstance(VaultCrypto.AES)
                cipher.init(Cipher.ENCRYPT_MODE, ensureKeystoreKey())
                cipher.updateAAD(MASTER_AAD)
                cipher
            } catch (t: Exception) {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    fun finishBiometricEnable(c: Context, cipher: Cipher): Boolean {
        val master = masterKey ?: return false
        return try {
            val ct = cipher.doFinal(master)
            val iv = cipher.iv
            if (iv == null || iv.size != 12) return false
            prefs(c)
                .edit()
                .putString("bio_iv", encoder.encodeToString(iv))
                .putString("bio_ct", encoder.encodeToString(ct))
                .apply()
            biometricAvailable = true
            biometricNotice = null
            true
        } catch (e: Exception) {
            deleteKeystoreKey()
            false
        }
    }

    fun disableBiometric(c: Context) {
        prefs(c).edit().remove("bio_iv").remove("bio_ct").apply()
        deleteKeystoreKey()
        biometricAvailable = false
        biometricNotice = null
    }

    // ---------- Datos de video y Cinta ----------

    private data class SourceMeta(val name: String, val mime: String, val size: Long)

    fun sanitizeFileName(
        name: String,
        fallback: String = "video",
        mimeHint: String? = null,
    ): String {
        var clean = name.substringAfterLast('/').substringAfterLast('\\').trim()
        clean = clean.filter { it >= ' ' && it != '\u007f' }
        clean = clean.replace(Regex("""[<>:"|?*]"""), "_")
        if (clean.isEmpty() || clean == "." || clean == "..") clean = fallback
        if (clean.length > 200) {
            val dot = clean.lastIndexOf('.')
            clean =
                if (dot > 0 && clean.length - dot <= 12) {
                    clean.substring(0, 190) + clean.substring(dot)
                } else clean.take(190)
        }
        if (!clean.contains('.')) {
            clean += extensionForMime(mimeHint ?: guessMime(clean))
        }
        return clean
    }

    private fun extensionForMime(mime: String): String {
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        return if (ext.isNullOrBlank()) ".mp4" else ".$ext"
    }

    private fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let {
                if (it.startsWith("video/")) return it
            }
        }
        return "video/mp4"
    }

    private fun sourceMeta(c: Context, uri: Uri, fallbackTitle: String): SourceMeta {
        val resolver = c.contentResolver
        var name = fallbackTitle
        var size = -1L
        runCatching {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val ni = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (ni >= 0 && !cursor.isNull(ni)) {
                        cursor.getString(ni)?.takeIf { it.isNotBlank() }?.let { name = it }
                    }
                    val si = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (si >= 0 && !cursor.isNull(si)) size = cursor.getLong(si)
                }
            }
        }
        if (size < 0) {
            runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    if (afd.length >= 0) size = afd.length
                }
            }
        }
        if (size < 0) {
            resolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                }
                size = total
            } ?: throw IOException("No se pudo abrir el video")
        }
        var mime = resolver.getType(uri)
        if (mime.isNullOrBlank() || !mime.startsWith("video/")) mime = guessMime(name)
        val cleanName =
            sanitizeFileName(name, fallbackTitle.ifBlank { "video" }, mime)
        return SourceMeta(cleanName, mime, size)
    }

    /**
     * Cifra, verifica y confirma la copia en la bóveda. El video original no se
     * toca aquí; si algo falla la copia temporal se borra y el original sigue igual.
     */
    suspend fun stageAndCommit(
        app: Cinta,
        uri: Uri,
        title: String,
        duration: Long,
        width: Int,
        height: Int,
        onProgress: (Long) -> Unit = {},
    ): VaultVideo = withContext(Dispatchers.IO) {
        val key = masterKey?.copyOf() ?: throw IllegalStateException("Bóveda bloqueada")
        var stagedFile: File? = null
        try {
            val meta = sourceMeta(app, uri, title)
            val store = VaultStore(vaultRoot(app), key)
            store.cleanupStaging()
            val file = File(store.staging, "save-${UUID.randomUUID()}.part")
            stagedFile = file
            val input = app.contentResolver.openInputStream(uri)
                ?: throw IOException("No se pudo abrir el video")
            val sha = input.use { VaultCrypto.encryptVideo(it, meta.size, file, key, onProgress) }
            if (!VaultCrypto.verifyVideo(file, key, meta.size, sha)) {
                throw IOException("No se pudo verificar la copia")
            }
            if (!isUnlocked()) throw IOException("Bóveda bloqueada")
            val staged =
                StagedVideo(file, meta.name, meta.mime, meta.size, duration, width, height, sha)
            stagedFile = null
            store.commitStaged(staged, VaultStore.GENERAL, pendingSource = uri.toString())
        } catch (t: Throwable) {
            runCatching { stagedFile?.delete() }
            throw t
        } finally {
            key.fill(0)
        }
    }

    fun sourceExists(c: Context, source: String): Boolean {
        val uri = runCatching { Uri.parse(source) }.getOrNull() ?: return false
        return try {
            c.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns._ID),
                null,
                null,
                null,
            )?.use { it.moveToFirst() } ?: false
        } catch (e: SecurityException) {
            // Sin permiso no se puede confirmar que el original desaparezca: se conserva.
            true
        } catch (e: Exception) {
            // Ante un error del proveedor se conserva el original por seguridad.
            true
        }
    }

    suspend fun afterUnlock(c: Context) {
        val app = c.applicationContext as? Cinta ?: return
        val recovery =
            withContext(Dispatchers.IO) {
                withStore(app) { store ->
                    store.cleanupStaging()
                    store.recoverPending { source -> sourceExists(app, source) }
                }
            }
        for (source in recovery.confirmedSources) {
            val item = runCatching { app.library.find(source) }.getOrNull()
            if (item != null) purgeCintaEntry(app, item.id, item.source)
        }
    }

    @OptIn(ExperimentalCoilApi::class)
    suspend fun purgeCintaEntry(app: Cinta, itemId: String, source: String) {
        withContext(Dispatchers.IO) {
            File(app.filesDir, "subtitles").listFiles()?.forEach { f ->
                if (f.name == itemId || f.name.startsWith("$itemId.")) {
                    runCatching { f.delete() }
                }
            }
            app.library.drop(itemId)
        }
        withContext(Dispatchers.Main) {
            runCatching {
                val loader = Coil.imageLoader(app)
                loader.memoryCache?.clear()
                loader.diskCache?.clear()
            }
        }
    }

    private fun uniqueFile(dir: File, name: String): File {
        val clean = sanitizeFileName(name)
        var candidate = File(dir, clean)
        if (!candidate.exists()) return candidate
        val dot = clean.lastIndexOf('.')
        val base = if (dot > 0) clean.substring(0, dot) else clean
        val ext = if (dot > 0) clean.substring(dot) else ""
        var index = 1
        while (true) {
            candidate = File(dir, "$base ($index)$ext")
            if (!candidate.exists()) return candidate
            index++
        }
    }

    /**
     * Devuelve el video a la galería con su nombre y MIME originales. Solo borra
     * la entrada de la bóveda después de escribir, verificar y escanear el archivo.
     */
    suspend fun restoreVideo(
        ctx: Context,
        video: VaultVideo,
        onProgress: (Long) -> Unit = {},
    ): String = withContext(Dispatchers.IO) {
        val key = masterKey?.copyOf() ?: throw IllegalStateException("Bóveda bloqueada")
        try {
            val store = VaultStore(vaultRoot(ctx), key)
            val file = store.videoFile(video)
            if (!file.isFile) throw IOException("Archivo no encontrado")
            val mime = if (video.mime.startsWith("video/")) video.mime else guessMime(video.name)
            val result =
                if (Build.VERSION.SDK_INT >= 29) {
                    val values =
                        ContentValues().apply {
                            put(MediaStore.Video.Media.DISPLAY_NAME, video.name)
                            put(MediaStore.Video.Media.MIME_TYPE, mime)
                            put(
                                MediaStore.Video.Media.RELATIVE_PATH,
                                Environment.DIRECTORY_MOVIES + "/Cinta",
                            )
                            put(MediaStore.Video.Media.IS_PENDING, 1)
                        }
                    val collection =
                        MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    val uri =
                        ctx.contentResolver.insert(collection, values)
                            ?: throw IOException("No se pudo crear el video en la galería")
                    var ok = false
                    try {
                        ctx.contentResolver.openOutputStream(uri, "w")?.use { out ->
                            val (size, sha) =
                                VaultCrypto.decryptVideo(file, key, out, onProgress)
                            if (size != video.size || sha != video.sha256) {
                                throw IOException("El video de la bóveda está dañado")
                            }
                        } ?: throw IOException("No se pudo escribir en la galería")
                        ctx.contentResolver.update(
                            uri,
                            ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) },
                            null,
                            null,
                        )
                        ok = true
                    } finally {
                        if (!ok) runCatching { ctx.contentResolver.delete(uri, null, null) }
                    }
                    uri.toString()
                } else {
                    if (
                        ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                            PackageManager.PERMISSION_GRANTED
                    ) {
                        throw SecurityException("Permiso de escritura necesario")
                    }
                    @Suppress("DEPRECATION")
                    val dir =
                        File(
                            Environment.getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_MOVIES
                            ),
                            "Cinta",
                        )
                    if (!dir.exists() && !dir.mkdirs()) {
                        throw IOException("No se pudo crear la carpeta de destino")
                    }
                    dir.listFiles()
                        ?.filter { it.name.startsWith(".cinta_restore_") }
                        ?.forEach { runCatching { it.delete() } }
                    val temp = File(dir, ".cinta_restore_${UUID.randomUUID()}.tmp")
                    var ok = false
                    try {
                        temp.outputStream().use { out ->
                            val (size, sha) =
                                VaultCrypto.decryptVideo(file, key, out, onProgress)
                            if (size != video.size || sha != video.sha256) {
                                throw IOException("El video de la bóveda está dañado")
                            }
                            out.flush()
                        }
                        val target = uniqueFile(dir, video.name)
                        if (!temp.renameTo(target)) throw IOException("No se pudo guardar el video")
                        ok = true
                        MediaScannerConnection.scanFile(
                            ctx,
                            arrayOf(target.absolutePath),
                            arrayOf(mime),
                            null,
                        )
                        target.absolutePath
                    } finally {
                        if (!ok) runCatching { temp.delete() }
                    }
                }
            runCatching { store.deleteVideo(video.id) }
            result
        } finally {
            key.fill(0)
        }
    }

    // ---------- Copia de seguridad ----------

    suspend fun exportBackup(
        ctx: Context,
        uri: Uri,
        password: CharArray,
        onProgress: (Long) -> Unit = {},
    ): Unit = withContext(Dispatchers.IO) {
        var ok = false
        try {
            val out = ctx.contentResolver.openOutputStream(uri, "w")
                ?: throw IOException("No se pudo crear la copia")
            out.use { stream ->
                withStore(ctx) { store ->
                    VaultBackup.export(store, store.load(), password, stream, onProgress)
                }
            }
            ok = true
        } finally {
            password.fill('\u0000')
            if (!ok) runCatching { ctx.contentResolver.delete(uri, null, null) }
        }
    }

    suspend fun importBackup(
        ctx: Context,
        uri: Uri,
        password: CharArray,
        onProgress: (Long) -> Unit = {},
    ): BackupImportResult = withContext(Dispatchers.IO) {
        try {
            val input = ctx.contentResolver.openInputStream(uri)
                ?: throw IOException("No se pudo abrir la copia")
            input.use { stream ->
                withStore(ctx) { store -> VaultBackup.import(store, password, stream, onProgress) }
            }
        } finally {
            password.fill('\u0000')
        }
    }
}
