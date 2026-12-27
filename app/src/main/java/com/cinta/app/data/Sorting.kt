package com.cinta.app.data

import com.cinta.app.domain.natural
import com.cinta.app.vault.VaultVideo

/** Orden compartido por bibliotecas, carpetas y bóveda. 0 es el valor por defecto. */
enum class SortOrder(val label: String, val value: Int) {
    RECENT("Recientes", 0),
    OLDEST("Antiguos", 1),
    NAME("Nombre", 2),
    SIZE("Tamaño", 3);

    companion object {
        fun of(value: Int?): SortOrder = entries.firstOrNull { it.value == (value ?: 0) } ?: RECENT
    }
}

private fun Item.videoDate(): Long = if (video) modified else created

fun sortItems(items: List<Item>, mode: SortOrder): List<Item> =
    when (mode) {
        SortOrder.RECENT -> items.sortedByDescending { it.videoDate() }
        SortOrder.OLDEST -> items.sortedBy { it.videoDate() }
        SortOrder.NAME -> items.sortedBy { natural(it.title) }
        SortOrder.SIZE -> items.sortedByDescending { it.size }
    }

/** Orden de los videos de una carpeta o de la bóveda (fecha en que se guardó). */
fun sortVaultVideos(videos: List<VaultVideo>, mode: SortOrder): List<VaultVideo> =
    when (mode) {
        SortOrder.RECENT -> videos.sortedByDescending { it.addedAt }
        SortOrder.OLDEST -> videos.sortedBy { it.addedAt }
        SortOrder.NAME -> videos.sortedBy { natural(it.name) }
        SortOrder.SIZE -> videos.sortedByDescending { it.size }
    }

/** Orden de la lista de carpetas según el contenido de cada una. */
fun sortFolderGroups(
    groups: Map<String, List<Item>>,
    mode: SortOrder,
): List<Pair<String, List<Item>>> {
    val rows = groups.entries.map { it.key to it.value }
    return when (mode) {
        SortOrder.RECENT ->
            rows.sortedByDescending { (_, list) -> list.maxOfOrNull { it.modified } ?: 0L }
        SortOrder.OLDEST ->
            rows.sortedBy { (_, list) -> list.minOfOrNull { it.modified } ?: Long.MAX_VALUE }
        SortOrder.NAME -> rows.sortedBy { (name, _) -> natural(name.substringAfterLast('/')) }
        SortOrder.SIZE -> rows.sortedByDescending { (_, list) -> list.sumOf { it.size } }
    }
}
