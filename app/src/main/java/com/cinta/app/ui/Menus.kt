package com.cinta.app.ui

import android.app.RecoverableSecurityException
import android.content.*
import android.os.Build.VERSION.SDK_INT
import androidx.activity.compose.*
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import com.cinta.app.*
import com.cinta.app.data.*
import com.cinta.app.domain.*
import com.cinta.app.offline.*
import com.cinta.app.player.*
import kotlinx.coroutines.*

@Composable
fun ItemMenu(item: Item, close: () -> Unit) {
    val vm = model
    val a = host
    var dialog by remember { mutableStateOf("") }
    var op by remember { mutableStateOf<Mutation?>(null) }
    val result =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            val mutation = op
            if (it.resultCode == android.app.Activity.RESULT_OK && mutation != null)
                vm.io {
                    mutation.apply(a)
                    vm.scan()
                }
            close()
        }
    fun request(sender: IntentSender) {
        result.launch(IntentSenderRequest.Builder(sender).build())
    }
    fun run(op: Mutation) {
        vm.io {
            try {
                val sender = op.request(a)
                if (sender != null) withContext(Dispatchers.Main) { request(sender) }
                else {
                    op.apply(a)
                    vm.scan()
                    withContext(Dispatchers.Main) { close() }
                }
            } catch (e: Exception) {
                if (SDK_INT == 29 && e is RecoverableSecurityException)
                    withContext(Dispatchers.Main) {
                        request(e.userAction.actionIntent.intentSender)
                    }
                else {
                    withContext(Dispatchers.Main) { close() }
                    throw e
                }
            }
        }
    }
    val legacy =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) op?.let { run(it) } else close()
        }
    fun mutate(value: Mutation) {
        op = value
        dialog = "waiting"
        if (SDK_INT < 29) legacy.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        else run(value)
    }
    DropdownMenu(dialog == "", close) {
        DropdownMenuItem(
            { Text(if (item.favorite) "Quitar favorito" else "Añadir a favoritos") },
            {
                vm.change(item) { it.copy(favorite = !it.favorite) }
                close()
            },
        )
        DropdownMenuItem(
            {
                Text(
                    if (item.done) "Marcar pendiente"
                    else if (item.video) "Marcar visto" else "Marcar leído"
                )
            },
            {
                vm.change(item) {
                    it.copy(
                        done = !it.done,
                        position = if (it.done) 0 else it.position,
                        progress = if (it.done) 0 else it.progress,
                    )
                }
                close()
            },
        )
        DropdownMenuItem({ Text("Etiquetas") }, { dialog = "tags" })
        if (item.video) DropdownMenuItem({ Text("Renombrar") }, { dialog = "rename" })
        else {
            if (item.status in listOf(WAIT, "Descargando", "Procesando", "Verificando"))
                DropdownMenuItem(
                    { Text("Cancelar descarga") },
                    {
                        vm.cancel(item)
                        close()
                    },
                )
            else
                DropdownMenuItem(
                    { Text("Actualizar") },
                    {
                        vm.download(item)
                        close()
                    },
                )
            if (item.zip.isNotEmpty())
                DropdownMenuItem({ Text("Eliminar solo ZIP") }, { dialog = "zip" })
        }
        DropdownMenuItem(
            {
                Text(
                    if (item.video) "Eliminar del dispositivo" else "Eliminar de Guardados",
                    color = MaterialTheme.colorScheme.error,
                )
            },
            { dialog = "delete" },
        )
    }
    when (dialog) {
        "tags" ->
            Input("Etiquetas separadas por comas", item.tags, close) { s ->
                vm.change(item) {
                    it.copy(
                        tags =
                            s.split(',')
                                .map(String::trim)
                                .filter(String::isNotEmpty)
                                .distinct()
                                .joinToString(", ")
                    )
                }
            }
        "rename" -> {
            var name by remember { mutableStateOf(item.title) }
            AlertDialog(
                close,
                title = { Text("Renombrar") },
                text = { OutlinedTextField(name, { name = it }, singleLine = true) },
                confirmButton = {
                    TextButton(
                        { mutate(Mutation(item, name.trim())) },
                        enabled = name.isNotBlank(),
                    ) {
                        Text("Guardar")
                    }
                },
            )
        }
        "delete",
        "zip" ->
            AlertDialog(
                close,
                title = { Text(if (dialog == "zip") "Eliminar solo ZIP" else "Eliminar") },
                text = {
                    Text(
                        if (item.video)
                            "Se eliminará el video original «${item.title}» del dispositivo."
                        else item.title
                    )
                },
                confirmButton = {
                    TextButton({
                        if (item.video) mutate(Mutation(item))
                        else {
                            vm.discard(listOf(item), dialog == "zip")
                            close()
                        }
                    }) {
                        Text("Eliminar")
                    }
                },
                dismissButton = { TextButton(close) { Text("Cancelar") } },
            )
    }
}

@Composable
fun ShareDialog(initial: String, close: () -> Unit) {
    val vm = model
    var value by remember(initial) { mutableStateOf(initial) }
    val initialWifi = prefs[wifiOnly] == true
    var wifi by remember { mutableStateOf(initialWifi) }
    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    AlertDialog(
        close,
        title = { Text("Guardar sin conexión") },
        text = {
            Column {
                OutlinedTextField(
                    value,
                    { value = it },
                    label = { Text("Enlace") },
                    trailingIcon = {
                        Action(Icons.Rounded.ContentPaste, "Pegar") {
                            value = clip.getText()?.text.orEmpty()
                        }
                    },
                )
                SwitchLine("Solo con Wi-Fi", wifi) { wifi = it }
            }
        },
        confirmButton = {
            TextButton(
                {
                    vm.save(value, wifi)
                    close()
                },
                enabled = value.isNotBlank(),
            ) {
                Text("Guardar")
            }
        },
        dismissButton = { TextButton(close) { Text("Cancelar") } },
    )
}
