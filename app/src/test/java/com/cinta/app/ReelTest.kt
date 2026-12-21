package com.cinta.app

import com.cinta.app.data.*
import com.cinta.app.domain.VIDEO
import org.junit.Assert.*
import org.junit.Test

class ReelTest {
    private val section =
        ReelSectionEntity(
            sourceType = ReelSource.MEDIASTORE_BUCKET,
            folderUriOrBucketId = "external_primary/Download",
        )

    private fun clip(n: Int) =
        Item(
            source = "content://media/$n",
            type = VIDEO,
            title = "Clase $n.mp4",
            modified = n.toLong(),
            duration = 1500L,
        )

    @Test
    fun bucketBoundaryAndSubfolders() {
        assertTrue(section.accepts("external_primary/Download/"))
        assertFalse(section.accepts("external_primary/Download/Curso"))
        val subtree = section.copy(includeSubfolders = true)
        assertTrue(subtree.accepts("external_primary/Download/Curso/Semana 1"))
        assertFalse(subtree.accepts("external_primary/Downloads"))
        assertFalse(subtree.accepts("sdcard/Download"))
    }

    @Test
    fun orderIgnoresDuplicateUrisAndKeepsShortClips() {
        val clips = listOf(clip(2), clip(10), clip(2), clip(1))
        val names = orderedReels(clips, ReelSort.NAME, 4)
        assertEquals(listOf("Clase 1.mp4", "Clase 2.mp4", "Clase 10.mp4"), names.map { it.title })
        assertEquals(names.reversed(), orderedReels(clips, ReelSort.RECENT, 4))
    }

    @Test
    fun randomOrderCanBeRecoveredAfterNavigation() {
        val clips = (0..40).map(::clip)
        val shuffled = orderedReels(clips, ReelSort.RANDOM, 99)
        assertEquals(clips.toSet(), shuffled.toSet())
        assertEquals(shuffled, orderedReels(clips, ReelSort.RANDOM, 99))
        assertNotEquals(shuffled, orderedReels(clips, ReelSort.RANDOM, 23))
    }

    @Test
    fun emptyOrSingleClip() {
        for (sort in ReelSort.entries) {
            assertTrue(orderedReels(emptyList(), sort, 1).isEmpty())
            val clip = clip(1)
            assertEquals(listOf(clip), orderedReels(listOf(clip), sort, 2))
        }
    }
}
