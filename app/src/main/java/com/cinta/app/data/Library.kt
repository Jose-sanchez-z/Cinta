package com.cinta.app.data

import android.content.Context
import androidx.room.*
import com.cinta.app.domain.*
import java.util.UUID
import kotlinx.coroutines.flow.Flow

@Entity(indices = [Index("source", unique = true), Index("folder"), Index("opened")])
data class Item(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val type: String,
    val source: String,
    val title: String,
    val folder: String = "",
    val size: Long = 0,
    val duration: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val modified: Long = 0,
    val available: Boolean = true,
    val position: Long = 0,
    val progress: Int = 0,
    val done: Boolean = false,
    val favorite: Boolean = false,
    val tags: String = "",
    val created: Long = System.currentTimeMillis(),
    val opened: Long = 0,
    val subtitle: String = "",
    val offset: Long = 0,
    val status: String = READY,
    val detail: String = "",
    val path: String = "",
    val info: String = "",
    val branch: String = "",
    val sha: String = "",
    val zip: String = "",
    val words: Int = 0,
) {
    val video
        get() = type == VIDEO

    val repo
        get() = type == REPO

    val state
        get() =
            if (done) "Completado"
            else if (progress > 0 || position > 0) "En progreso" else "Pendiente"
}

@Entity(
    indices = [Index("item")],
    foreignKeys =
        [
            ForeignKey(
                entity = Item::class,
                parentColumns = ["id"],
                childColumns = ["item"],
                onDelete = ForeignKey.CASCADE,
            )
        ],
)
data class Note(
    @PrimaryKey(autoGenerate = true) val key: Long = 0,
    val item: String,
    val time: Long,
    val text: String,
)

@Fts4 @Entity data class Document(val item: String, val body: String)

@Dao
abstract class Library {
    @Query("SELECT * FROM Item ORDER BY created DESC") abstract fun all(): Flow<List<Item>>

    @Query("SELECT * FROM Note ORDER BY time") abstract fun notes(): Flow<List<Note>>

    @Query("SELECT * FROM Item WHERE type='VIDEO'") abstract suspend fun videos(): List<Item>

    @Query("SELECT * FROM Item WHERE id=:id") abstract suspend fun get(id: String): Item?

    @Query("SELECT * FROM Item WHERE source=:url") abstract suspend fun find(url: String): Item?

    @Upsert abstract suspend fun put(item: Item)

    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun note(note: Note)

    @Delete abstract suspend fun remove(note: Note)

    @Query("DELETE FROM Item WHERE id=:id") abstract suspend fun delete(id: String)

    @Query("DELETE FROM Note WHERE item=:id") abstract suspend fun removeNotes(id: String)

    @Query("DELETE FROM Document WHERE item=:id") abstract suspend fun unindex(id: String)

    @Insert abstract suspend fun index(document: Document)

    @Query("SELECT item FROM Document WHERE body MATCH :q")
    abstract fun search(q: String): Flow<List<String>>

    @Query("UPDATE Item SET opened=:now WHERE id=:id")
    abstract suspend fun open(id: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE Item SET position=:pos,progress=:pct,done=done OR :finished WHERE id=:id")
    abstract suspend fun save(id: String, pos: Long, pct: Int, finished: Boolean = pct >= 95)

    @Query("UPDATE Item SET available=0 WHERE id=:id") abstract suspend fun missing(id: String)

    @Transaction
    open suspend fun change(id: String, edit: (Item) -> Item) {
        get(id)?.let { put(edit(it)) }
    }

    // SAF-only items can hold favorites, notes and playback position without being
    // treated as MediaStore entries by the library or the file mutation menu.
    @Transaction
    open suspend fun reelItem(clip: Item, toggle: Boolean): Item {
        val saved = find(clip.source) ?: clip.copy(available = false)
        val updated = if (toggle) saved.copy(favorite = !saved.favorite) else saved
        put(updated)
        return updated
    }

    @Transaction
    open suspend fun drop(id: String) {
        removeNotes(id)
        unindex(id)
        delete(id)
    }

    @Transaction
    open suspend fun publish(id: String, body: String, edit: (Item) -> Item) {
        val current = requireNotNull(get(id))
        put(edit(current))
        unindex(id)
        index(Document(id, normalized(body)))
    }

    @Transaction
    open suspend fun reconcile(rows: List<Item>) {
        val previous = videos().associateBy { it.source }.toMutableMap()
        for (row in rows) {
            val old = previous.remove(row.source)
            if (old == null) put(row)
            else {
                val new =
                    old.copy(
                        title = row.title,
                        folder = row.folder,
                        size = row.size,
                        duration = row.duration,
                        width = row.width,
                        height = row.height,
                        modified = row.modified,
                        available = true,
                    )
                if (new != old) put(new)
            }
        }
        previous.values.filter { it.available }.forEach { missing(it.id) }
    }
}

@Database(
    entities = [Item::class, Note::class, Document::class, ReelSectionEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class CintaDatabase : RoomDatabase() {
    abstract fun library(): Library

    abstract fun sections(): ReelSections

    companion object {
        fun create(ctx: Context) =
            Room.databaseBuilder(ctx, CintaDatabase::class.java, "cinta.db")
                .addMigrations(REELS_MIGRATION)
                .build()
    }
}
