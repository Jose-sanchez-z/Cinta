package com.cinta.app.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document as Doc
import com.cinta.app.domain.VIDEO
import kotlinx.coroutines.*

fun String.bucketLabel() =
    replaceFirst("external_primary/", "Almacenamiento interno / ")
        .replaceFirst("external//", "/")
        .trimEnd('/')

fun ContentResolver.treeLabel(uri: Uri): String {
    val id = Docs.getTreeDocumentId(uri)
    if (uri.authority == "com.android.externalstorage.documents") {
        return id.replaceFirst("primary:", "Almacenamiento interno / ").replace(':', '/')
    }
    val doc = Docs.buildDocumentUriUsingTree(uri, id)
    return query(doc, arrayOf(Doc.COLUMN_DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: throw IllegalStateException("Carpeta no disponible")
}

suspend fun ContentResolver.readTree(section: ReelSectionEntity): List<Item> =
    withContext(Dispatchers.IO) {
        val root = Uri.parse(section.folderUriOrBucketId)
        val pending = ArrayDeque<String>()
        pending.add(Docs.getTreeDocumentId(root))
        val visited = mutableSetOf<String>()
        val clips = mutableListOf<Item>()
        val columns =
            arrayOf(
                Doc.COLUMN_DOCUMENT_ID,
                Doc.COLUMN_DISPLAY_NAME,
                Doc.COLUMN_MIME_TYPE,
                Doc.COLUMN_LAST_MODIFIED,
            )
        while (pending.isNotEmpty()) {
            ensureActive()
            val parent = pending.removeFirst()
            if (!visited.add(parent)) continue
            val children = Docs.buildChildDocumentsUriUsingTree(root, parent)
            checkNotNull(query(children, columns, null, null, null)).use { cursor ->
                while (cursor.moveToNext()) {
                    ensureActive()
                    val id = cursor.getString(0) ?: continue
                    val mime = cursor.getString(2) ?: continue
                    if (mime == Doc.MIME_TYPE_DIR && section.includeSubfolders) pending.add(id)
                    if (mime.startsWith("video/")) {
                        clips.add(
                            Item(
                                type = VIDEO,
                                source = Docs.buildDocumentUriUsingTree(root, id).toString(),
                                title = cursor.getString(1) ?: "Video",
                                modified = cursor.getLong(3) / 1000,
                                folder = section.displayPath,
                                available = false,
                            )
                        )
                    }
                }
            }
        }
        clips
    }
