package com.cinta.app.data

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cinta.app.Cinta
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class ReelList(
    val section: ReelSectionEntity,
    val clips: List<Item> = emptyList(),
    val problem: String? = null,
)

class ReelCatalog(application: Application) : AndroidViewModel(application) {
    private val app = application as Cinta
    private val resolver = app.contentResolver
    val sections = app.sections.all().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val listings = MutableStateFlow<Map<String, ReelList>>(emptyMap())
    val lists = listings.asStateFlow()
    private val jobs = mutableMapOf<String, Job>()
    private val capacity = Semaphore(2)
    private val seed = Random.nextInt()

    init {
        viewModelScope.launch {
            sections.collect { rows ->
                val ids = rows.map { it.id }.toSet()
                (jobs.keys - ids).forEach { jobs.remove(it)?.cancel() }
                listings.update { it.filterKeys(ids::contains) }
                rows.forEach { if (listings.value[it.id]?.section != it) scan(it) }
            }
        }
    }

    private suspend fun load(section: ReelSectionEntity): ReelList =
        withContext(Dispatchers.IO) {
            try {
                val clips =
                    when (section.sourceType) {
                        ReelSource.SAF_TREE -> resolver.readTree(section)
                        ReelSource.MEDIASTORE_BUCKET -> {
                            val allowed =
                                if (Build.VERSION.SDK_INT >= 33)
                                    Manifest.permission.READ_MEDIA_VIDEO
                                else Manifest.permission.READ_EXTERNAL_STORAGE
                            if (
                                app.checkSelfPermission(allowed) !=
                                    PackageManager.PERMISSION_GRANTED &&
                                    !(Build.VERSION.SDK_INT >= 34 &&
                                        app.checkSelfPermission(
                                            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
                                        ) == PackageManager.PERMISSION_GRANTED)
                            )
                                throw SecurityException()
                            app.library.videos().filter {
                                it.available && section.accepts(it.folder)
                            }
                        }
                    }
                if (clips.isEmpty())
                    ReelList(
                        section,
                        problem =
                            "Carpeta vacía o eliminada. Comprueba el acceso o incluye subcarpetas.",
                    )
                else ReelList(section, orderedReels(clips, section.defaultSort, seed))
            } catch (e: CancellationException) {
                throw e
            } catch (_: SecurityException) {
                ReelList(
                    section,
                    problem =
                        "Sin permiso de lectura. Vuelve a elegir la carpeta o permite el acceso a videos.",
                )
            } catch (_: Exception) {
                ReelList(
                    section,
                    problem =
                        "No se encontró la carpeta. Comprueba el almacenamiento o cambia la carpeta.",
                )
            }
        }

    fun scan(section: ReelSectionEntity, refresh: Job? = null) {
        jobs.remove(section.id)?.cancel()
        listings.update { it - section.id }
        jobs[section.id] =
            viewModelScope.launch {
                refresh?.join()
                val list = capacity.withPermit { load(section) }
                ensureActive()
                listings.update { it + (section.id to list) }
            }
    }

    private suspend fun releaseUnused(section: ReelSectionEntity) {
        val key = section.folderUriOrBucketId
        if (section.sourceType == ReelSource.SAF_TREE && app.sections.referencesTo(key) == 0) {
            runCatching {
                resolver.releasePersistableUriPermission(
                    Uri.parse(key),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
    }

    suspend fun save(section: ReelSectionEntity, previous: ReelSectionEntity?): String? {
        val list = load(section)
        if (list.problem != null) return list.problem
        try {
            withContext(Dispatchers.IO) {
                if (section.sourceType == ReelSource.SAF_TREE)
                    resolver.takePersistableUriPermission(
                        Uri.parse(section.folderUriOrBucketId),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                app.sections.save(section)
                if (previous != null) releaseUnused(previous)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return "No se pudo guardar el acceso. Vuelve a elegir la carpeta."
        }
        jobs.remove(section.id)?.cancel()
        listings.update { it + (section.id to list) }
        return null
    }

    fun delete(section: ReelSectionEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            app.sections.delete(section)
            releaseUnused(section)
        }
    }
}
