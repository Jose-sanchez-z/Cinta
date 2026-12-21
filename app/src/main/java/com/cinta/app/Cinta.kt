package com.cinta.app

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import com.cinta.app.data.*
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.*

val Context.settings by preferencesDataStore("settings")

@HiltAndroidApp
class Cinta : Application(), ImageLoaderFactory {
    val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val database by lazy { CintaDatabase.create(this) }
    val library by lazy { database.library() }
    val sections by lazy { database.sections() }

    override fun newImageLoader() =
        ImageLoader.Builder(this).components { add(VideoFrameDecoder.Factory()) }.build()
}
