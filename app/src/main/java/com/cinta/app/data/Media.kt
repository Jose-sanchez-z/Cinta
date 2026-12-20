package com.cinta.app.data

import android.app.*
import android.content.*
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build.VERSION.SDK_INT
import android.provider.MediaStore
import android.provider.MediaStore.Video.Media as V
import com.cinta.app.domain.VIDEO
import java.io.File

fun Context.scanVideos(): List<Item> {
    val columns =
        mutableListOf(V._ID, V.DISPLAY_NAME, V.SIZE, V.DURATION, V.WIDTH, V.HEIGHT, V.DATE_MODIFIED)
    columns += if (SDK_INT >= 29) V.RELATIVE_PATH else V.DATA
    val volumes =
        if (SDK_INT >= 29) MediaStore.getExternalVolumeNames(this).map { V.getContentUri(it) }
        else listOf(V.EXTERNAL_CONTENT_URI)
    return buildList {
        for (base in volumes) requireNotNull(
                contentResolver.query(base, columns.toTypedArray(), null, null, null)
            )
            .use {
                while (it.moveToNext()) {
                    val folder = it.getString(7).orEmpty()
                    val path =
                        if (SDK_INT >= 29) folder.trimEnd('/') else File(folder).parent.orEmpty()
                    add(
                        Item(
                            type = VIDEO,
                            source = ContentUris.withAppendedId(base, it.getLong(0)).toString(),
                            title = it.getString(1) ?: "Video",
                            size = it.getLong(2),
                            duration = it.getLong(3),
                            width = it.getInt(4),
                            height = it.getInt(5),
                            modified = it.getLong(6),
                            folder = "${base.pathSegments.first()}/$path",
                        )
                    )
                }
            }
    }
}

data class Mutation(val video: Item, val name: String? = null) {
    val uri: Uri
        get() = Uri.parse(video.source)

    fun request(ctx: Context): IntentSender? {
        if (SDK_INT < 30) return null
        return (if (name == null) MediaStore.createDeleteRequest(ctx.contentResolver, listOf(uri))
            else MediaStore.createWriteRequest(ctx.contentResolver, listOf(uri)))
            .intentSender
    }

    fun apply(ctx: Context) {
        val resolver = ctx.contentResolver
        if (name == null) {
            if (SDK_INT < 30) check(resolver.delete(uri, null, null) > 0)
        } else {
            require(
                name.isNotBlank() &&
                    name !in listOf(".", "..") &&
                    name.none { it == '/' || it == '\\' }
            )
            if (SDK_INT < 29) {
                val old =
                    resolver.query(uri, arrayOf(V.DATA), null, null, null)!!.use {
                        check(it.moveToFirst())
                        File(it.getString(0))
                    }
                val new = File(old.parentFile, name)
                check(!new.exists() && old.renameTo(new))
                try {
                    check(
                        resolver.update(
                            uri,
                            ContentValues().apply {
                                put(V.DATA, new.path)
                                put(V.DISPLAY_NAME, name)
                            },
                            null,
                            null,
                        ) > 0
                    )
                } catch (e: Exception) {
                    new.renameTo(old)
                    throw e
                }
                MediaScannerConnection.scanFile(ctx, arrayOf(new.path), null, null)
            } else
                check(
                    resolver.update(
                        uri,
                        ContentValues().apply { put(V.DISPLAY_NAME, name) },
                        null,
                        null,
                    ) > 0
                )
        }
    }
}
