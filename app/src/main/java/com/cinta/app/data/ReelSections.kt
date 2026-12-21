package com.cinta.app.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.cinta.app.domain.natural
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.flow.Flow

enum class ReelSource {
    SAF_TREE,
    MEDIASTORE_BUCKET,
}

enum class ReelSort(val label: String) {
    RECENT("Recientes"),
    NAME("Nombre"),
    RANDOM("Aleatorio"),
}

enum class ReelResize(val label: String) {
    FIT("Ajustar"),
    ZOOM("Llenar"),
}

@Entity
data class ReelSectionEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val sourceType: ReelSource = ReelSource.SAF_TREE,
    val folderUriOrBucketId: String = "",
    val displayPath: String = "",
    val includeSubfolders: Boolean = false,
    val defaultSort: ReelSort = ReelSort.RECENT,
    val defaultResizeMode: ReelResize = ReelResize.FIT,
    val createdAt: Long = System.currentTimeMillis(),
)

val REELS_MIGRATION =
    object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE IF NOT EXISTS `ReelSectionEntity` (
            `id` TEXT NOT NULL PRIMARY KEY,
            `name` TEXT NOT NULL,
            `sourceType` TEXT NOT NULL,
            `folderUriOrBucketId` TEXT NOT NULL,
            `displayPath` TEXT NOT NULL,
            `includeSubfolders` INTEGER NOT NULL,
            `defaultSort` TEXT NOT NULL,
            `defaultResizeMode` TEXT NOT NULL,
            `createdAt` INTEGER NOT NULL
        )"""
            )
        }
    }

@Dao
interface ReelSections {
    @Query("SELECT * FROM ReelSectionEntity ORDER BY createdAt DESC")
    fun all(): Flow<List<ReelSectionEntity>>

    @Upsert suspend fun save(section: ReelSectionEntity)

    @Delete suspend fun delete(section: ReelSectionEntity)

    @Query("SELECT COUNT(*) FROM ReelSectionEntity WHERE folderUriOrBucketId=:uri")
    suspend fun referencesTo(uri: String): Int
}

// A volume-qualified folder is the bucket key already used in Cinta's MediaStore index.
fun ReelSectionEntity.accepts(folder: String): Boolean {
    val root = folderUriOrBucketId.trimEnd('/')
    return folder.trimEnd('/') == root || (includeSubfolders && folder.startsWith("$root/"))
}

fun orderedReels(items: List<Item>, sort: ReelSort, seed: Int): List<Item> {
    val unique = items.distinctBy { it.source }
    return when (sort) {
        ReelSort.RECENT ->
            unique.sortedWith(compareByDescending<Item> { it.modified }.thenBy { it.source })
        ReelSort.NAME -> unique.sortedBy { natural(it.title) }
        ReelSort.RANDOM -> unique.shuffled(Random(seed))
    }
}
