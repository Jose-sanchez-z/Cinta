package com.cinta.app.data

import android.app.Application
import android.database.ContentObserver
import android.os.*
import androidx.datastore.preferences.core.*
import androidx.lifecycle.*
import androidx.work.WorkManager
import com.cinta.app.*
import com.cinta.app.domain.*
import com.cinta.app.offline.*
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

val hidden = stringSetPreferencesKey("hidden")
val minClip = intPreferencesKey("duration")
val theme = intPreferencesKey("theme")
val wifiOnly = booleanPreferencesKey("wifi")
val fontSize = intPreferencesKey("font")
val spacing = intPreferencesKey("spacing")
val captions = intPreferencesKey("captions")
val continuous = booleanPreferencesKey("next")
val autoPip = booleanPreferencesKey("pip")
val folio = stringPreferencesKey("folio")
val layout = booleanPreferencesKey("list")
val order = intPreferencesKey("order")
val sortVideos = intPreferencesKey("sort_videos")
val sortSaved = intPreferencesKey("sort_saved")
val sortFolders = intPreferencesKey("sort_folders")
val sortVault = intPreferencesKey("sort_vault")

@HiltViewModel
class Model @Inject constructor(application: Application) : AndroidViewModel(application) {
    val app = application as Cinta
    val db = app.library
    private val lifetime = SharingStarted.WhileSubscribed(5000)
    val prefs = app.settings.data.stateIn(viewModelScope, lifetime, emptyPreferences())
    val items = db.all().stateIn(viewModelScope, lifetime, emptyList())
    val notes = db.notes().stateIn(viewModelScope, lifetime, emptyList())
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val scanning = MutableStateFlow(false)
    private val scanLock = Mutex()
    private var pending: Job? = null
    private val observer =
        object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                pending?.cancel()
                pending =
                    viewModelScope.launch {
                        delay(900)
                        scan()
                    }
            }
        }

    init {
        runCatching {
            app.contentResolver.registerContentObserver(
                android.net.Uri.parse("content://media"),
                true,
                observer,
            )
        }
    }

    override fun onCleared() {
        app.contentResolver.unregisterContentObserver(observer)
    }

    fun message(s: String) {
        messages.tryEmit(s)
    }

    fun io(action: suspend () -> Unit) =
        viewModelScope.launch(Dispatchers.IO) {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(
                    "No se pudo realizar la operación. Comprueba el acceso y el espacio disponible."
                )
            }
        }

    fun scan() = io {
        scanLock.withLock {
            scanning.value = true
            try {
                db.reconcile(app.scanVideos())
            } finally {
                scanning.value = false
            }
        }
    }

    fun <T> pref(key: Preferences.Key<T>, value: T) = io { app.settings.edit { it[key] = value } }

    fun change(item: Item, edit: (Item) -> Item) = io { db.change(item.id, edit) }

    fun save(url: String, wifi: Boolean) = io {
        val link = runCatching { web(url) }.getOrNull()
        if (link == null) {
            message("Introduce una dirección web válida (HTTPS)")
            return@io
        }
        val repo = repository(link)
        val source = if (repo != null) "https://github.com/$repo" else link.toString()
        if (db.find(source) != null) {
            message("Ya está en Guardados")
            return@io
        }
        val item =
            Item(
                type = if (repo != null) REPO else ARTICLE,
                source = source,
                title = repo ?: link.host,
                status = WAIT,
            )
        db.put(item)
        app.queue(item, wifi)
        message("Enlace añadido a Guardados")
    }

    fun download(item: Item, mode: String = "fetch") = io {
        app.queue(item, prefs.value[wifiOnly] == true, mode)
    }

    fun cancel(item: Item) = io {
        WorkManager.getInstance(app).cancelUniqueWork(item.id).result.get()
        db.change(item.id) {
            it.copy(status = if (it.path.isEmpty()) "Cancelado" else READY, detail = "")
        }
    }

    fun discard(list: List<Item>, zipOnly: Boolean = false) = io {
        for (item in list.filterNot { it.video }) {
            WorkManager.getInstance(app).cancelUniqueWork(item.id).result.get()
            val current = db.get(item.id) ?: continue
            if (zipOnly) {
                if (current.zip.isNotEmpty()) {
                    check(app.archive(current).delete() || !app.archive(current).exists())
                    db.change(item.id) { it.copy(zip = "") }
                }
            } else {
                check(app.directory(current).deleteRecursively())
                db.drop(item.id)
            }
        }
    }
}
