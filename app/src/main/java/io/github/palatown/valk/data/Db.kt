package io.github.palatown.valk.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Index of valk's library (GPX files in app storage, see [Library]). The files are the
 * master copy; this table is rebuilt from them, so it can be thrown away.
 */
@Entity(tableName = "item", indices = [Index("folder")])
data class Item(
    /** Path of the .gpx file relative to the library root, "/"-separated. */
    @PrimaryKey val path: String,
    /** Folder part of [path], "" for the root. */
    val folder: String,
    val fileName: String,
    val name: String,
    /** "track", "route" or "waypoint". */
    val type: String,
    /** Line color as 0xRRGGBB, or null for the default. */
    val color: Int?,
    val created: String?,
    val notes: String?,
    /**
     * Free-form metadata from the file, as a JSON object of strings, or null for none: whatever a
     * tool that wrote the file wanted to keep, such as the ID an item had where it was exported from.
     * valk shows it but doesn't act on it.
     */
    val extra: String?,
    val minLat: Double, val minLon: Double, val maxLat: Double, val maxLon: Double,
    /** Length along all segments, meters. */
    val distanceM: Double,
    /** Climb and descent in meters, ignoring changes under 3 m; null without elevation. */
    val ascentM: Double?,
    val descentM: Double?,
    val minEle: Double?,
    val maxEle: Double?,
    /** First and last point times (epoch ms); null without times. */
    val startTime: Long?,
    val endTime: Long?,
    /** Seconds spent moving (see [Stats]); null without times. */
    val movingS: Long?,
    val pointCount: Int,
    /** Simplified geometry for drawing; see [Geometry]. */
    val geometry: ByteArray,
    /** File's last-modified time and size, to skip unchanged files when re-indexing. */
    val lastModified: Long,
    val size: Long,
)

fun extraJson(extra: Map<String, String>): String? =
    if (extra.isEmpty()) null else org.json.JSONObject(extra as Map<*, *>).toString()

/** [Item.extra] as key/value pairs, in the file's order. */
val Item.extras: List<Pair<String, String>>
    get() = extra?.let { s ->
        val o = org.json.JSONObject(s)
        o.keys().asSequence().map { it to o.getString(it) }.toList()
    }.orEmpty()

/** What was last written to the outbound sync folder for each library file. */
@Entity(tableName = "synced")
data class Synced(@PrimaryKey val path: String, val lastModified: Long, val size: Long)

data class Stamp(val path: String, val lastModified: Long, val size: Long)

@Dao
interface ItemDao {
    @Query("SELECT * FROM item ORDER BY folder, fileName")
    fun all(): Flow<List<Item>>

    @Query("SELECT path, lastModified, size FROM item")
    suspend fun stamps(): List<Stamp>

    @Upsert
    suspend fun upsert(items: List<Item>)

    @Query("DELETE FROM item WHERE path IN (:paths)")
    suspend fun delete(paths: List<String>)
}

@Dao
interface SyncedDao {
    @Query("SELECT * FROM synced")
    suspend fun all(): List<Synced>

    @Upsert
    suspend fun upsert(s: Synced)

    @Query("DELETE FROM synced")
    suspend fun clear()

    @Query("DELETE FROM synced WHERE path = :path")
    suspend fun delete(path: String)
}

@Database(entities = [Item::class, Synced::class], version = 4, exportSchema = false)
abstract class ValkDb : RoomDatabase() {
    abstract fun items(): ItemDao
    abstract fun synced(): SyncedDao

    companion object {
        /**
         * v3 added track stats, v4 the extra metadata. The item table is only an index, so drop
         * it and let the indexer rebuild it from the files, but keep "synced" so the sync folder
         * is not rewritten in full.
         */
        private fun rebuildItems(from: Int) = object : androidx.room.migration.Migration(from, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `item`")
                db.execSQL("CREATE TABLE IF NOT EXISTS `item` (`path` TEXT NOT NULL, `folder` TEXT NOT NULL, `fileName` TEXT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, `color` INTEGER, `created` TEXT, `notes` TEXT, `extra` TEXT, `minLat` REAL NOT NULL, `minLon` REAL NOT NULL, `maxLat` REAL NOT NULL, `maxLon` REAL NOT NULL, `distanceM` REAL NOT NULL, `ascentM` REAL, `descentM` REAL, `minEle` REAL, `maxEle` REAL, `startTime` INTEGER, `endTime` INTEGER, `movingS` INTEGER, `pointCount` INTEGER NOT NULL, `geometry` BLOB NOT NULL, `lastModified` INTEGER NOT NULL, `size` INTEGER NOT NULL, PRIMARY KEY(`path`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_item_folder` ON `item` (`folder`)")
            }
        }

        @Volatile private var instance: ValkDb? = null
        fun get(context: Context): ValkDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, ValkDb::class.java, "valk.db")
                .addMigrations(rebuildItems(2), rebuildItems(3))
                // An index of the library files: rebuild rather than migrate.
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build().also { instance = it }
        }
    }
}
