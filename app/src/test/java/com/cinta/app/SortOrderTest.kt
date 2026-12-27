package com.cinta.app

import com.cinta.app.data.Item
import com.cinta.app.data.SortOrder
import com.cinta.app.data.sortFolderGroups
import com.cinta.app.data.sortItems
import com.cinta.app.data.sortVaultVideos
import com.cinta.app.domain.VIDEO
import com.cinta.app.vault.VaultVideo
import org.junit.Assert.assertEquals
import org.junit.Test

class SortOrderTest {
    private fun video(id: String, title: String, modified: Long, size: Long) =
        Item(
            id = id,
            type = VIDEO,
            source = "content://media/$id",
            title = title,
            modified = modified,
            size = size,
        )

    private fun vault(id: String, name: String, addedAt: Long, size: Long) =
        VaultVideo(
            id = id,
            blob = "$id.bin",
            name = name,
            mime = "video/mp4",
            size = size,
            duration = 1000,
            width = 1280,
            height = 720,
            folderId = "general",
            addedAt = addedAt,
            sha256 = "",
        )

    @Test
    fun videoSortOrdersUseVideoDateNameAndSize() {
        val a = video("a", "Video 10", modified = 100, size = 50)
        val b = video("b", "Video 2", modified = 300, size = 10)
        val c = video("c", "Álbum", modified = 200, size = 90)
        val list = listOf(a, b, c)

        assertEquals(listOf("b", "c", "a"), sortItems(list, SortOrder.RECENT).map { it.id })
        assertEquals(listOf("a", "c", "b"), sortItems(list, SortOrder.OLDEST).map { it.id })
        assertEquals(listOf("c", "b", "a"), sortItems(list, SortOrder.NAME).map { it.id })
        assertEquals(listOf("c", "a", "b"), sortItems(list, SortOrder.SIZE).map { it.id })
        assertEquals(SortOrder.RECENT, SortOrder.of(null))
        assertEquals(SortOrder.RECENT, SortOrder.of(99))
        assertEquals(SortOrder.SIZE, SortOrder.of(SortOrder.SIZE.value))
    }

    @Test
    fun savedItemsRecentUsesCreatedDateWhenNotVideo() {
        val older = Item(type = "ARTICLE", source = "https://a", title = "B", created = 10)
        val newer = Item(type = "ARTICLE", source = "https://b", title = "A", created = 20)
        val list = listOf(older, newer)
        assertEquals(listOf("A", "B"), sortItems(list, SortOrder.RECENT).map { it.title })
        assertEquals(listOf("B", "A"), sortItems(list, SortOrder.OLDEST).map { it.title })
        assertEquals(listOf("A", "B"), sortItems(list, SortOrder.NAME).map { it.title })
    }

    @Test
    fun vaultSortRecentUsesSavedDateInsteadOfName() {
        val first = vault("a", "Zeta", addedAt = 100, size = 300)
        val third = vault("b", "Alfa", addedAt = 300, size = 100)
        val second = vault("c", "Beta", addedAt = 200, size = 200)
        val list = listOf(first, second, third)

        assertEquals(
            listOf("b", "c", "a"),
            sortVaultVideos(list, SortOrder.RECENT).map { it.id },
        )
        assertEquals(
            listOf("a", "c", "b"),
            sortVaultVideos(list, SortOrder.OLDEST).map { it.id },
        )
        assertEquals(
            listOf("b", "c", "a"),
            sortVaultVideos(list, SortOrder.NAME).map { it.id },
        )
        assertEquals(
            listOf("a", "c", "b"),
            sortVaultVideos(list, SortOrder.SIZE).map { it.id },
        )
    }

    @Test
    fun folderGroupsSortByLatestVideoNameAndSize() {
        val groups =
            mapOf(
                "z/Zeta" to listOf(video("a", "x", modified = 100, size = 10)),
                "a/Alfa" to
                    listOf(
                        video("b", "x", modified = 50, size = 100),
                        video("c", "x", modified = 300, size = 20),
                    ),
                "m/Beta" to listOf(video("d", "x", modified = 200, size = 40)),
            )
        assertEquals(
            listOf("a/Alfa", "m/Beta", "z/Zeta"),
            sortFolderGroups(groups, SortOrder.RECENT).map { it.first },
        )
        assertEquals(
            listOf("a/Alfa", "z/Zeta", "m/Beta"),
            sortFolderGroups(groups, SortOrder.OLDEST).map { it.first },
        )
        assertEquals(
            listOf("a/Alfa", "m/Beta", "z/Zeta"),
            sortFolderGroups(groups, SortOrder.NAME).map { it.first },
        )
        assertEquals(
            listOf("a/Alfa", "m/Beta", "z/Zeta"),
            sortFolderGroups(groups, SortOrder.SIZE).map { it.first },
        )
    }
}
