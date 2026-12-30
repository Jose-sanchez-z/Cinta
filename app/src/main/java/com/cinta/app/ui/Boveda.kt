package com.cinta.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.cinta.app.MainActivity
import com.cinta.app.data.Item
import com.cinta.app.data.SortOrder
import com.cinta.app.data.sortVault
import com.cinta.app.data.sortVaultVideos
import com.cinta.app.domain.clock
import com.cinta.app.vault.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun biometricPrompt(
    a: MainActivity,
    cipher: Cipher,
    onSuccess: (Cipher) -> Unit,
    onError: (String) -> Unit,
) {
    val executor = ContextCompat.getMainExecutor(a)
    val prompt =
        BiometricPrompt(
            a,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    val c = result.cryptoObject?.cipher
                    if (c != null) onSuccess(c)
                    else onError("No se pudo completar la autenticación")
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (
                        errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                            errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                            errorCode != BiometricPrompt.ERROR_CANCELED
                    ) {
                        onError("No se pudo usar la huella")
                    }
                }
            },
        )
    val info =
        BiometricPrompt.PromptInfo.Builder()
            .setTitle("Desbloquear bóveda")
            .setNegativeButtonText("Usar contraseña")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setConfirmationRequired(false)
            .build()
    prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
}

@Composable
fun VaultUnlockForm(onUnlocked: () -> Unit, modifier: Modifier = Modifier) {
    val a = host
    val configured = VaultManager.configured
    var pass by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var blockedUntil by remember { mutableLongStateOf(VaultManager.blockedUntil(a)) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        VaultManager.refresh(a)
        blockedUntil = VaultManager.blockedUntil(a)
    }
    LaunchedEffect(blockedUntil) {
        while (blockedUntil > System.currentTimeMillis()) {
            now = System.currentTimeMillis()
            delay(250)
        }
        now = System.currentTimeMillis()
    }
    val waitSec = ((blockedUntil - now + 999L) / 1000L).coerceAtLeast(0L)

    fun submit() {
        if (busy) return
        if (configured && waitSec > 0) return
        if (!configured) {
            if (pass.length < VaultCrypto.MIN_PASSWORD) {
                error = "Mínimo ${VaultCrypto.MIN_PASSWORD} caracteres"
                return
            }
            if (pass != confirm) {
                error = "Las contraseñas no coinciden"
                return
            }
            busy = true
            error = ""
            scope.launch {
                val chars = pass.toCharArray()
                val result =
                    runCatching {
                        withContext(Dispatchers.Default) { VaultManager.createVault(a, chars) }
                    }
                chars.fill('\u0000')
                busy = false
                if (result.isSuccess) {
                    pass = ""
                    confirm = ""
                    onUnlocked()
                } else {
                    error = result.exceptionOrNull()?.message ?: "No se pudo crear la bóveda"
                }
            }
        } else {
            busy = true
            error = ""
            scope.launch {
                val requestTime = System.currentTimeMillis()
                val chars = pass.toCharArray()
                val result =
                    withContext(Dispatchers.Default) {
                        VaultManager.unlockWithPassword(a, chars, requestTime)
                    }
                chars.fill('\u0000')
                busy = false
                when (result) {
                    UnlockResult.Ok -> {
                        pass = ""
                        error = ""
                        onUnlocked()
                    }
                    is UnlockResult.Wrong -> {
                        if (result.waitMs > 0) {
                            blockedUntil = System.currentTimeMillis() + result.waitMs
                            error =
                                "Contraseña incorrecta. Espera ${(result.waitMs + 999) / 1000} s"
                        } else {
                            blockedUntil = 0L
                            error = "Contraseña incorrecta"
                        }
                    }
                    is UnlockResult.Blocked -> {
                        blockedUntil = System.currentTimeMillis() + result.waitMs
                        error = "Espera ${(result.waitMs + 999) / 1000} s"
                    }
                }
            }
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            if (!configured) "Crea la contraseña de la bóveda" else "Bóveda bloqueada",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
        )
        if (!configured) {
            Meta(
                "Mínimo ${VaultCrypto.MIN_PASSWORD} caracteres. Si la olvidas, no podrás recuperar los videos."
            )
        }
        OutlinedTextField(
            pass,
            {
                pass = it
                error = ""
            },
            Modifier.fillMaxWidth(),
            label = { Text("Contraseña") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true,
            enabled = !busy,
        )
        if (!configured) {
            OutlinedTextField(
                confirm,
                {
                    confirm = it
                    error = ""
                },
                Modifier.fillMaxWidth(),
                label = { Text("Repetir contraseña") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true,
                enabled = !busy,
            )
        }
        if (configured && waitSec > 0) {
            Text("Espera $waitSec s antes de reintentar", color = MaterialTheme.colorScheme.error)
        }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        VaultManager.biometricNotice?.let { Meta(it) }
        Button(
            { submit() },
            Modifier.fillMaxWidth(),
            enabled =
                !busy &&
                    pass.isNotEmpty() &&
                    !(configured && waitSec > 0) &&
                    (configured || confirm.isNotEmpty()),
        ) {
            Text(
                if (busy) "Comprobando…"
                else if (configured) "Desbloquear"
                else "Crear bóveda"
            )
        }
        if (configured && VaultManager.biometricAvailable) {
            OutlinedButton(
                {
                    if (busy) return@OutlinedButton
                    val cipher = VaultManager.prepareBiometricDecrypt(a)
                    if (cipher == null) {
                        error = VaultManager.biometricNotice ?: "Huella no disponible"
                        VaultManager.refresh(a)
                        return@OutlinedButton
                    }
                    biometricPrompt(
                        a,
                        cipher,
                        onSuccess = { c ->
                            if (VaultManager.finishBiometricUnlock(a, c)) {
                                error = ""
                                pass = ""
                                onUnlocked()
                            } else {
                                error = "No se pudo desbloquear con huella"
                                VaultManager.refresh(a)
                            }
                        },
                        onError = { error = it },
                    )
                },
                Modifier.fillMaxWidth(),
                enabled = !busy,
            ) {
                Icon(Icons.Rounded.Fingerprint, null)
                Spacer(Modifier.width(8.dp))
                Text("Usar huella")
            }
        }
    }
}

@Composable
fun VaultAuthDialog(onDismiss: () -> Unit, onUnlocked: () -> Unit) {
    AlertDialog(
        onDismissRequest = {
            if (!VaultManager.pendingSave) VaultManager.lock()
            onDismiss()
        },
        title = {
            Text(if (VaultManager.configured) "Desbloquear bóveda" else "Configurar bóveda")
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                VaultUnlockForm(onUnlocked)
            }
        },
        confirmButton = {
            TextButton({
                if (!VaultManager.pendingSave) VaultManager.lock()
                onDismiss()
            }) {
                Text("Cancelar")
            }
        },
    )
}

@Composable
fun BovedaScreen() {
    val a = host
    DisposableEffect(Unit) {
        a.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        VaultManager.refresh(a)
        if (VaultManager.isUnlocked()) VaultManager.touch()
        onDispose {
            a.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            if (!VaultManager.pendingSave) VaultManager.lock()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (!VaultManager.pendingSave) VaultManager.lock()
    }
    LaunchedEffect(VaultManager.unlocked) {
        if (!VaultManager.unlocked) return@LaunchedEffect
        while (true) {
            delay(1000)
            if (VaultManager.idleExpired()) {
                VaultManager.lock()
                break
            }
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .safeDrawingPadding()
                .pointerInput(VaultManager.unlocked) {
                    if (VaultManager.unlocked) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Final)
                                VaultManager.touch()
                            }
                        }
                    }
                }
        ) {
            if (!VaultManager.unlocked) {
                Box(
                    Modifier.fillMaxSize().padding(20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    VaultUnlockForm(
                        onUnlocked = { VaultManager.touch() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                Files()
            }
        }
    }
}

@Composable
private fun BackupPasswordDialog(
    confirm: Boolean,
    onDismiss: () -> Unit,
    onAccept: (String) -> Unit,
) {
    var pass by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Contraseña de la copia") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    pass,
                    {
                        pass = it
                        err = ""
                    },
                    label = { Text("Contraseña") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                )
                if (confirm) {
                    OutlinedTextField(
                        repeat,
                        {
                            repeat = it
                            err = ""
                        },
                        label = { Text("Repetir contraseña") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                    )
                }
                if (err.isNotBlank()) Text(err, color = MaterialTheme.colorScheme.error)
                Meta(
                    "Mínimo ${VaultCrypto.MIN_PASSWORD} caracteres. Protege el archivo de copia exportado."
                )
            }
        },
        confirmButton = {
            TextButton(
                {
                    if (pass.length < VaultCrypto.MIN_PASSWORD) {
                        err = "Mínimo ${VaultCrypto.MIN_PASSWORD} caracteres"
                    } else if (confirm && pass != repeat) {
                        err = "Las contraseñas no coinciden"
                    } else {
                        onAccept(pass)
                    }
                }
            ) {
                Text("Aceptar")
            }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}

@Composable
private fun Files() {
    val a = host
    val vm = model
    val n = nav
    val scope = rememberCoroutineScope()
    var manifest by remember { mutableStateOf<VaultManifest?>(null) }
    var folderId by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf<VaultVideo?>(null) }
    var playList by remember { mutableStateOf<List<VaultVideo>>(emptyList()) }
    var menuFor by remember { mutableStateOf<VaultVideo?>(null) }
    var moveFor by remember { mutableStateOf<VaultVideo?>(null) }
    var deleteVideoFor by remember { mutableStateOf<VaultVideo?>(null) }
    var createFolder by remember { mutableStateOf(false) }
    var renameFolderFor by remember { mutableStateOf<VaultFolder?>(null) }
    var deleteFolderFor by remember { mutableStateOf<VaultFolder?>(null) }
    var exportUri by remember { mutableStateOf<Uri?>(null) }
    var importUri by remember { mutableStateOf<Uri?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    var pendingRestore by remember { mutableStateOf<VaultVideo?>(null) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { runCatching { VaultManager.afterUnlock(a) } }
        version++
    }
    LaunchedEffect(version) {
        manifest =
            withContext(Dispatchers.IO) {
                runCatching { VaultManager.withStore(a) { it.load() } }.getOrNull()
            }
    }

    fun ioAction(
        fallbackError: String = "No se pudo completar la operación",
        onDone: () -> Unit = {},
        block: (VaultStore) -> Unit,
    ) {
        if (actionBusy) return
        actionBusy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { VaultManager.withStore(a, block) } }
            actionBusy = false
            if (result.isFailure) {
                vm.message(
                    result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: fallbackError
                )
            }
            version++
            onDone()
        }
    }

    fun doRestore(video: VaultVideo) {
        if (actionBusy) return
        actionBusy = true
        scope.launch {
            val result =
                withContext(Dispatchers.IO) { runCatching { VaultManager.restoreVideo(a, video) } }
            actionBusy = false
            if (result.isSuccess) {
                vm.message("Video devuelto a la galería")
            } else {
                vm.message(
                    result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                        ?: "No se pudo devolver el video"
                )
            }
            version++
            vm.scan()
        }
    }

    val writePermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val video = pendingRestore
            pendingRestore = null
            if (granted && video != null) doRestore(video)
            else if (!granted) vm.message("Permiso de escritura necesario")
        }

    fun requestRestore(video: VaultVideo) {
        if (
            Build.VERSION.SDK_INT < 29 &&
                a.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                    PackageManager.PERMISSION_GRANTED
        ) {
            pendingRestore = video
            writePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            doRestore(video)
        }
    }

    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
            uri ->
            if (uri != null) exportUri = uri
        }
    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importUri = uri
        }

    val video = playing
    if (video != null) {
        VaultPlayer(video, playList, onBack = { playing = null })
        return
    }

    BackHandler(folderId != null) { folderId = null }
    val currentManifest = manifest
    val currentFolder =
        currentManifest?.folders?.firstOrNull { it.id == folderId }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Action(Icons.Rounded.ArrowBack, "Volver") {
                if (folderId != null) folderId = null else n.popBackStack()
            }
            Text(
                if (folderId == null) "Bóveda" else currentFolder?.name ?: "Carpeta",
                Modifier.weight(1f),
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (folderId != null && currentFolder != null) {
                Action(Icons.Rounded.Edit, "Renombrar carpeta") {
                    renameFolderFor = currentFolder
                }
                if (folderId != VaultStore.GENERAL) {
                    Action(Icons.Rounded.Delete, "Borrar carpeta") {
                        deleteFolderFor = currentFolder
                    }
                }
            }
            Action(Icons.Rounded.Lock, "Bloquear") { VaultManager.lock() }
        }
        if (actionBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (currentManifest == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (folderId == null) {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton({ createFolder = true }) { Text("Nueva carpeta") }
                    TextButton({
                        val stamp =
                            SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                        exportLauncher.launch("cinta-boveda-$stamp.cintabak")
                    }) { Text("Exportar copia") }
                    TextButton({ importLauncher.launch(arrayOf("*/*")) }) {
                        Text("Importar copia")
                    }
                }
                if (VaultManager.biometricHardware) {
                    if (VaultManager.biometricAvailable) {
                        TextButton({
                            VaultManager.disableBiometric(a)
                            VaultManager.refresh(a)
                        }) { Text("Desactivar huella") }
                    } else {
                        TextButton({
                            val cipher = VaultManager.prepareBiometricEncrypt(a)
                            if (cipher == null) {
                                vm.message("No se pudo preparar la huella")
                            } else {
                                biometricPrompt(
                                    a,
                                    cipher,
                                    onSuccess = { c ->
                                        if (VaultManager.finishBiometricEnable(a, c)) {
                                            vm.message("Desbloqueo con huella activado")
                                        } else {
                                            vm.message("No se pudo activar la huella")
                                        }
                                    },
                                    onError = { vm.message(it) },
                                )
                            }
                        }) { Text("Activar huella") }
                    }
                }
                currentManifest.folders.let { folders ->
                    if (folders.isEmpty()) {
                        // load() siempre añade General.
                    }
                }
                Label("Carpetas")
                LazyColumn(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    items(
                        currentManifest.folders.sortedBy {
                            if (it.id == VaultStore.GENERAL) "" else it.name.lowercase()
                        },
                        key = { it.id },
                    ) { folder ->
                        val count =
                            currentManifest.videos.count { it.folderId == folder.id }
                        Tile(Modifier.fillMaxWidth(), { folderId = folder.id }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Folder, null, tint = accent)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(folder.name, fontWeight = FontWeight.Bold)
                                    Meta("$count videos")
                                }
                                Icon(Icons.Rounded.ChevronRight, null, tint = faint)
                            }
                        }
                    }
                }
            }
        } else {
            val vaultSort = SortOrder.of(prefs[sortVault])
            val current =
                remember(currentManifest, folderId, vaultSort) {
                    sortVaultVideos(
                        currentManifest.videos.filter { it.folderId == folderId },
                        vaultSort,
                    )
                }
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Meta("${current.size} videos")
                Spacer(Modifier.weight(1f))
                SortButton(prefs[sortVault]) { vm.pref(sortVault, it) }
            }
            if (current.isEmpty()) {
                Empty(
                    Icons.Rounded.Movie,
                    "Carpeta vacía",
                    "Los videos que guardes con 4 dedos en el reproductor aparecerán aquí.",
                )
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                ) {
                    items(current, key = { it.id }) { item ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    playList = current
                                    playing = item
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Rounded.Movie,
                                null,
                                tint = accent,
                                modifier = Modifier.size(38.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    item.name,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Meta("${clock(item.duration)} · ${bytes(item.size)}")
                            }
                            Box {
                                Action(Icons.Rounded.MoreVert, "Opciones") { menuFor = item }
                                DropdownMenu(
                                    expanded = menuFor?.id == item.id,
                                    onDismissRequest = { menuFor = null },
                                ) {
                                    DropdownMenuItem(
                                        { Text("Mover a…") },
                                        {
                                            menuFor = null
                                            moveFor = item
                                        },
                                    )
                                    DropdownMenuItem(
                                        { Text("Devolver a la galería") },
                                        {
                                            menuFor = null
                                            requestRestore(item)
                                        },
                                    )
                                    DropdownMenuItem(
                                        {
                                            Text(
                                                "Eliminar de la bóveda",
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        },
                                        {
                                            menuFor = null
                                            deleteVideoFor = item
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (createFolder) {
        Input("Nueva carpeta", "", { createFolder = false }) { name ->
            ioAction { it.createFolder(name) }
        }
    }
    renameFolderFor?.let { folder ->
        Input("Renombrar carpeta", folder.name, { renameFolderFor = null }) { name ->
            val id = folder.id
            ioAction { it.renameFolder(id, name) }
        }
    }
    deleteFolderFor?.let { folder ->
        Confirm(
            "Borrar carpeta",
            "Los videos de «${folder.name}» se moverán a General.",
            { deleteFolderFor = null },
        ) {
            val id = folder.id
            ioAction(onDone = { if (folderId == id) folderId = null }) { it.deleteFolder(id) }
        }
    }
    moveFor?.let { item ->
        val destinations =
            currentManifest?.folders.orEmpty().filter { it.id != item.folderId }
        AlertDialog(
            onDismissRequest = { moveFor = null },
            title = { Text("Mover a…") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (destinations.isEmpty()) {
                        Text("No hay otras carpetas. Crea una primero.")
                    }
                    destinations.forEach { folder ->
                        TextButton({
                            val id = item.id
                            val target = folder.id
                            moveFor = null
                            ioAction { it.moveVideo(id, target) }
                        }) { Text(folder.name) }
                    }
                }
            },
            confirmButton = { TextButton({ moveFor = null }) { Text("Cerrar") } },
        )
    }
    deleteVideoFor?.let { item ->
        Confirm(
            "Eliminar de la bóveda",
            "Se borrará «${item.name}» de forma permanente.",
            { deleteVideoFor = null },
        ) {
            val id = item.id
            ioAction { it.deleteVideo(id) }
        }
    }
    exportUri?.let { uri ->
        BackupPasswordDialog(
            confirm = true,
            onDismiss = { exportUri = null },
        ) { password ->
            exportUri = null
            if (actionBusy) return@BackupPasswordDialog
            actionBusy = true
            scope.launch {
                val chars = password.toCharArray()
                val result =
                    withContext(Dispatchers.IO) {
                        runCatching { VaultManager.exportBackup(a, uri, chars) }
                    }
                actionBusy = false
                if (result.isSuccess) vm.message("Copia cifrada exportada")
                else vm.message("No se pudo exportar la copia")
            }
        }
    }
    importUri?.let { uri ->
        BackupPasswordDialog(
            confirm = false,
            onDismiss = { importUri = null },
        ) { password ->
            importUri = null
            if (actionBusy) return@BackupPasswordDialog
            actionBusy = true
            scope.launch {
                val chars = password.toCharArray()
                val result =
                    withContext(Dispatchers.IO) {
                        runCatching { VaultManager.importBackup(a, uri, chars) }
                    }
                actionBusy = false
                if (result.isSuccess) {
                    vm.message("Importados ${result.getOrNull()?.videos ?: 0} videos")
                    version++
                } else {
                    val e = result.exceptionOrNull()
                    vm.message(
                        if (e is AEADBadTagException || e?.cause is AEADBadTagException) {
                            "Contraseña incorrecta o copia dañada"
                        } else "No se pudo importar la copia"
                    )
                }
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VaultPlayer(
    initial: VaultVideo,
    playlist: List<VaultVideo>,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val videos =
        remember(initial.id, playlist) {
            val source = if (playlist.any { it.id == initial.id }) playlist else listOf(initial)
            source.distinctBy { it.id }
        }
    val startIndex = videos.indexOfFirst { it.id == initial.id }.coerceAtLeast(0)
    var index by rememberSaveable(initial.id) { mutableIntStateOf(startIndex) }
    val video = videos.getOrNull(index) ?: videos.firstOrNull() ?: initial
    val key = remember { VaultManager.keySnapshot() ?: ByteArray(0) }
    val exo = remember { ExoPlayer.Builder(ctx).build() }
    var pos by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(video.duration) }
    var playing by remember { mutableStateOf(false) }
    var controls by remember { mutableStateOf(true) }
    var seek by remember { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf("") }
    var showSplitPicker by remember { mutableStateOf(false) }
    var splitSecond by remember { mutableStateOf<VaultVideo?>(null) }
    var splitStartPos by remember { mutableLongStateOf(0L) }
    var pendingResumePos by remember { mutableStateOf<Long?>(null) }
    val scrubProvider =
        rememberScrubThumbnailProvider(video.id) {
            val file = File(File(VaultManager.vaultRoot(ctx), "blobs"), File(video.blob).name)
            ScrubThumbnailProvider(ScrubSource.VaultSource(file, key))
        }

    fun step(delta: Int) {
        val target = index + delta
        if (target !in videos.indices) {
            message = if (delta > 0) "Último video" else "Primer video"
            return
        }
        seek = null
        message = ""
        index = target
        controls = true
    }

    BackHandler {
        VaultManager.touch()
        onBack()
    }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { exo.release() }
            key.fill(0)
            VaultManager.touch()
        }
    }
    LaunchedEffect(video.id) {
        val file = File(File(VaultManager.vaultRoot(ctx), "blobs"), File(video.blob).name)
        val factory = VaultDataSourceFactory(file, key)
        val source =
            ProgressiveMediaSource.Factory(factory)
                .createMediaSource(
                    MediaItem.Builder()
                        .setUri("cinta-vault://${video.id}")
                        .setMimeType(video.mime)
                        .build()
                )
        val resumePosition = pendingResumePos ?: 0L
        pendingResumePos = null
        pos = resumePosition
        duration = video.duration
        seek = null
        exo.setMediaSource(source, resumePosition.coerceAtLeast(0L))
        exo.prepare()
        exo.playWhenReady = true
        controls = true
        VaultManager.touch()
    }
    LaunchedEffect(Unit) {
        while (true) {
            pos = exo.currentPosition.coerceAtLeast(0L)
            if (exo.duration > 0) duration = exo.duration
            playing = exo.isPlaying
            VaultManager.touch()
            delay(500)
        }
    }
    LaunchedEffect(controls, playing, seek) {
        if (controls && playing && seek == null) {
            delay(3000)
            controls = false
        }
    }
    LaunchedEffect(message) {
        if (message.isNotBlank()) {
            delay(1200)
            message = ""
        }
    }
    val secondVault = splitSecond
    if (secondVault != null) {
        SplitPlayerScreen(
            first = SplitEntry.Vault(video),
            second = SplitEntry.Vault(secondVault),
            firstStartPosition = splitStartPos,
            onExit = { remaining, remainingPos ->
                splitSecond = null
                VaultManager.touch()
                if (remaining is SplitEntry.Vault) {
                    val targetIdx = videos.indexOfFirst { it.id == remaining.video.id }
                    if (targetIdx >= 0 && targetIdx != index) {
                        pendingResumePos = remainingPos
                        index = targetIdx
                    } else {
                        exo.seekTo(remainingPos.coerceAtLeast(0L))
                        exo.play()
                    }
                }
            },
        )
        return
    }
    val stepGesture = rememberUpdatedState(newValue = { delta: Int -> step(delta) })
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { c ->
                PlayerView(c).apply {
                    player = exo
                    useController = false
                }
            },
            update = { it.player = exo },
            modifier = Modifier.fillMaxSize(),
            onRelease = { it.player = null },
        )
        Box(
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startX = down.position.x
                        val startY = down.position.y
                        var lastX = startX
                        var lastY = startY
                        var multi = false
                        var dragging = false
                        var finished = false
                        val slop = viewConfiguration.touchSlop
                        val threshold = maxOf(72.dp.toPx(), size.width * 0.16f)
                        while (!finished) {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } > 1) multi = true
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null) {
                                finished = true
                                break
                            }
                            lastX = change.position.x
                            lastY = change.position.y
                            if (change.pressed) {
                                val dx = lastX - startX
                                val dy = lastY - startY
                                if (!multi && !dragging && abs(dx) > slop && abs(dx) > abs(dy)) {
                                    dragging = true
                                }
                                if (dragging) change.consume()
                            } else {
                                change.consume()
                                finished = true
                            }
                        }
                        val dx = lastX - startX
                        val dy = lastY - startY
                        if (!multi) {
                            if (dragging || abs(dx) >= threshold) {
                                if (
                                    abs(dx) >= threshold && abs(dx) > abs(dy) * 1.5f
                                ) {
                                    stepGesture.value(if (dx < 0f) 1 else -1)
                                }
                            } else if (abs(dx) < slop && abs(dy) < slop) {
                                controls = !controls
                            }
                        }
                    }
                }
        )
        Row(
            Modifier.align(Alignment.TopStart)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.45f))
                .safeDrawingPadding()
                .padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Action(Icons.Rounded.ArrowBack, "Volver") {
                VaultManager.touch()
                onBack()
            }
            Text(
                video.name,
                Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(
                onClick = {
                    val others = videos.filter { it.id != video.id }
                    if (others.isEmpty()) {
                        message = "No hay otro video para dividir"
                    } else {
                        showSplitPicker = true
                    }
                }
            ) {
                Icon(Icons.Rounded.Splitscreen, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Dividir")
            }
        }
        if (controls) {
            Column(
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .safeDrawingPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledIconButton(
                        {
                            if (exo.isPlaying) exo.pause()
                            else {
                                if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(0)
                                exo.play()
                            }
                        },
                        Modifier.size(42.dp),
                    ) {
                        Icon(
                            if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            "Reproducir o pausar",
                        )
                    }
                    Text(clock(seek ?: pos), fontSize = 12.sp)
                    ScrubPreviewSlider(
                        position = pos,
                        duration = duration,
                        seekPosition = seek,
                        onSeekChange = { seek = it },
                        onSeekFinish = {
                            seek?.let { exo.seekTo(it) }
                            seek = null
                        },
                        provider = scrubProvider,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    Text(clock(duration), fontSize = 12.sp)
                }
            }
        }
        if (message.isNotBlank()) {
            Text(
                message,
                Modifier.align(Alignment.Center)
                    .background(high, round)
                    .padding(12.dp),
            )
        }
    }
    if (showSplitPicker) {
        val options =
            remember(videos, video.id) {
                videos.filter { it.id != video.id }.map { SplitEntry.Vault(it) }
            }
        SplitVideoPickerDialog(
            options = options,
            onPick = { picked ->
                showSplitPicker = false
                if (picked is SplitEntry.Vault) {
                    val last = exo.currentPosition.coerceAtLeast(0L)
                    exo.pause()
                    splitStartPos = last
                    splitSecond = picked.video
                }
            },
            onDismiss = { showSplitPicker = false },
        )
    }
}
