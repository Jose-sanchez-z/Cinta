package com.cinta.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import com.cinta.app.data.*
import kotlinx.coroutines.*

@Composable
internal fun ReelCover(clip: Item, modifier: Modifier, fill: Boolean = true) {
    val context = LocalContext.current
    val request =
        remember(context, clip.source, clip.modified) {
            ImageRequest.Builder(context)
                .data(Uri.parse(clip.source))
                .videoFrameMillis(0)
                .memoryCacheKey("reel:${clip.source}:${clip.modified}:${fill}")
                .build()
        }
    AsyncImage(
        request,
        null,
        modifier,
        contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
    )
}

@Composable
internal fun SectionsScreen(mediaAllowed: Boolean) {
    val vm = model
    val catalog: ReelCatalog = viewModel(viewModelStoreOwner = host)
    val sections by catalog.sections.collectAsStateWithLifecycle()
    val lists by catalog.lists.collectAsStateWithLifecycle()
    val n = nav
    var editor by remember { mutableStateOf<ReelSectionEntity?>(null) }
    var deleting by remember { mutableStateOf<ReelSectionEntity?>(null) }
    var chooseFolder by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (sections.isEmpty())
                item {
                    Empty(
                        Icons.Rounded.VideoLibrary,
                        "Tus videos en vertical",
                        "Pulsa «Nueva sección», elige una carpeta y desliza para ver sus videos. Puedes crear varias secciones con distintos órdenes.",
                    )
                }
            items(sections, key = { it.id }) { section ->
                val list = lists[section.id]
                val clips = list?.clips.orEmpty()
                var menu by remember { mutableStateOf(false) }
                Tile(
                    Modifier.fillMaxWidth(),
                    click = {
                        if (clips.isNotEmpty()) n.navigate("reels/${section.id}")
                        else list?.problem?.let(vm::message)
                    },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.width(76.dp)
                                .height(108.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .background(high),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (list == null)
                                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                            else {
                                Icon(Icons.Rounded.Movie, null, tint = faint)
                                clips.firstOrNull()?.let { ReelCover(it, Modifier.fillMaxSize()) }
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                section.name,
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Meta(section.displayPath)
                            Meta(
                                if (list == null) "Buscando videos…"
                                else if (clips.size == 1) "1 video" else "${clips.size} videos"
                            )
                            Text(
                                section.defaultResizeMode.label,
                                Modifier.background(accent.copy(.1f), RoundedCornerShape(50))
                                    .padding(horizontal = 10.dp, vertical = 3.dp),
                                color = accent,
                                fontSize = 12.sp,
                            )
                        }
                        Box(Modifier.align(Alignment.Top)) {
                            Action(Icons.Rounded.MoreVert, "Opciones de ${section.name}") {
                                menu = true
                            }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(
                                    { Text("Editar") },
                                    {
                                        menu = false
                                        chooseFolder = false
                                        editor = section
                                    },
                                )
                                DropdownMenuItem(
                                    { Text("Cambiar carpeta") },
                                    {
                                        menu = false
                                        chooseFolder = true
                                        editor = section
                                    },
                                )
                                DropdownMenuItem(
                                    { Text("Reescanear") },
                                    {
                                        menu = false
                                        catalog.scan(
                                            section,
                                            if (
                                                section.sourceType ==
                                                    ReelSource.MEDIASTORE_BUCKET && mediaAllowed
                                            )
                                                vm.scan()
                                            else null,
                                        )
                                    },
                                )
                                DropdownMenuItem(
                                    {
                                        Text(
                                            "Eliminar sección",
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    },
                                    {
                                        menu = false
                                        deleting = section
                                    },
                                )
                            }
                        }
                    }
                    list?.problem?.let {
                        Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        ExtendedFloatingActionButton(
            text = { Text("Nueva sección") },
            icon = { Icon(Icons.Rounded.Add, null) },
            onClick = {
                chooseFolder = false
                editor = ReelSectionEntity()
            },
            containerColor = accent,
            contentColor = ink,
            modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 16.dp),
        )
    }
    deleting?.let { section ->
        Confirm(
            "¿Eliminar «${section.name}»?",
            "Solo se borrará la sección de Cinta. Los videos del dispositivo se conservarán.",
            { deleting = null },
        ) {
            catalog.delete(section)
        }
    }
    editor?.let { draft ->
        SectionEditor(
            draft,
            sections.find { it.id == draft.id },
            chooseFolder,
            mediaAllowed,
            catalog,
        ) {
            editor = null
        }
    }
}

@Composable
private fun SectionEditor(
    initial: ReelSectionEntity,
    previous: ReelSectionEntity?,
    folderFirst: Boolean,
    allowed: Boolean,
    catalog: ReelCatalog,
    close: () -> Unit,
) {
    val vm = model
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var buckets by remember { mutableStateOf(false) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree != null)
                scope.launch {
                    busy = true
                    try {
                        val label =
                            withContext(Dispatchers.IO) { vm.app.contentResolver.treeLabel(tree) }
                        draft =
                            draft.copy(
                                sourceType = ReelSource.SAF_TREE,
                                folderUriOrBucketId = tree.toString(),
                                displayPath = label,
                            )
                        problem = null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        problem = "No se puede abrir esa carpeta. Elige otra."
                    } finally {
                        busy = false
                    }
                }
        }
    AlertDialog(
        onDismissRequest = close,
        containerColor = panel,
        title = {
            Text(
                if (previous == null) "Nueva sección"
                else if (folderFirst) "Cambiar carpeta" else "Editar sección"
            )
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    draft.name,
                    { draft = draft.copy(name = it) },
                    enabled = !busy,
                    label = { Text("Nombre de la sección") },
                    placeholder = { Text("Ej. Cursos cortos") },
                    singleLine = true,
                )
                OutlinedButton(
                    { picker.launch(null) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.FolderOpen, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Elegir carpeta")
                }
                TextButton({ buckets = true }, enabled = !busy) {
                    Text("O elegir carpeta detectada")
                }
                if (draft.displayPath.isNotBlank()) Text(draft.displayPath, color = accent)
                SwitchLine("Incluir subcarpetas", draft.includeSubfolders) {
                    draft = draft.copy(includeSubfolders = it)
                }
                Meta("Orden inicial")
                Options {
                    ReelSort.entries.forEach { sort ->
                        Choice(sort.label, draft.defaultSort == sort) {
                            draft = draft.copy(defaultSort = sort)
                        }
                    }
                }
                Meta("Vista por defecto")
                Options {
                    ReelResize.entries.forEach { mode ->
                        Choice(mode.label, draft.defaultResizeMode == mode) {
                            draft = draft.copy(defaultResizeMode = mode)
                        }
                    }
                }
                Meta(
                    if (draft.defaultResizeMode == ReelResize.FIT) "Se muestra el video completo."
                    else "Se recortan los bordes para llenar la pantalla."
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                {
                    scope.launch {
                        busy = true
                        val section = draft.copy(name = draft.name.trim())
                        if (section.sourceType == ReelSource.MEDIASTORE_BUCKET && allowed)
                            vm.scan().join()
                        problem = catalog.save(section, previous)
                        busy = false
                        if (problem == null) close()
                    }
                },
                enabled = !busy && draft.name.isNotBlank() && draft.folderUriOrBucketId.isNotBlank(),
            ) {
                Text("Guardar")
            }
        },
        dismissButton = { TextButton(close) { Text("Cancelar") } },
    )
    if (buckets) {
        val all by vm.items.collectAsStateWithLifecycle()
        val folders =
            remember(all, allowed) {
                if (allowed)
                    all.filter { it.video && it.available }.map { it.folder }.distinct().sorted()
                else emptyList()
            }
        AlertDialog(
            onDismissRequest = { buckets = false },
            title = { Text("Carpetas detectadas") },
            text = {
                LazyColumn(Modifier.heightIn(max = 370.dp)) {
                    if (folders.isEmpty())
                        item {
                            Meta(
                                "Sin carpetas detectadas. Permite el acceso a videos o utiliza el selector de Android.",
                                5,
                            )
                        }
                    items(folders) { path ->
                        Text(
                            path.bucketLabel(),
                            Modifier.fillMaxWidth()
                                .clickable {
                                    draft =
                                        draft.copy(
                                            sourceType = ReelSource.MEDIASTORE_BUCKET,
                                            folderUriOrBucketId = path,
                                            displayPath = path.bucketLabel(),
                                        )
                                    problem = null
                                    buckets = false
                                }
                                .padding(vertical = 15.dp),
                        )
                    }
                }
            },
            confirmButton = { TextButton({ buckets = false }) { Text("Volver") } },
        )
    }
}
