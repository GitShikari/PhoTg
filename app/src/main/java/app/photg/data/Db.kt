package app.photg.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/** Cached SHA-256 of a local MediaStore item; invalidated when size/mtime change. */
@Entity(tableName = "local_hash")
data class LocalHash(
    @PrimaryKey val mediaId: Long,
    val size: Long,
    val modified: Long,
    val sha256: String,
)

/** A file that exists in the Telegram group (one document message). */
@Entity(
    tableName = "remote_item",
    primaryKeys = ["chatId", "messageId"],
    indices = [Index("sha256"), Index("folder")],
)
data class RemoteItem(
    val chatId: Long,
    val messageId: Long,
    val topicId: Int,
    val folder: String,
    val name: String,
    val sha256: String,
    val takenMs: Long,
    val size: Long,
    val mime: String,
    val docFileId: Int,
    val thumbFileId: Int,
    val thumbPath: String?,
)

@Entity(tableName = "topic", primaryKeys = ["chatId", "name"])
data class Topic(val chatId: Long, val name: String, val topicId: Int)

@Dao
interface PhoTgDao {
    @Query("SELECT * FROM local_hash")
    suspend fun allHashes(): List<LocalHash>

    @Query("SELECT * FROM local_hash")
    fun hashesFlow(): Flow<List<LocalHash>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putHash(h: LocalHash)

    @Query("SELECT * FROM remote_item WHERE chatId = :chatId ORDER BY takenMs DESC")
    fun remoteFlow(chatId: Long): Flow<List<RemoteItem>>

    @Query("SELECT sha256 FROM remote_item WHERE chatId = :chatId")
    suspend fun remoteShas(chatId: Long): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRemote(items: List<RemoteItem>)

    @Query("DELETE FROM remote_item WHERE chatId = :chatId")
    suspend fun clearRemote(chatId: Long)

    @Query("UPDATE remote_item SET thumbPath = :path WHERE chatId = :chatId AND messageId = :messageId")
    suspend fun setThumbPath(chatId: Long, messageId: Long, path: String)

    @Query("SELECT * FROM topic WHERE chatId = :chatId")
    suspend fun topics(chatId: Long): List<Topic>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putTopic(t: Topic)

    @Query("DELETE FROM topic WHERE chatId = :chatId")
    suspend fun clearTopics(chatId: Long)
}

@Database(entities = [LocalHash::class, RemoteItem::class, Topic::class], version = 1, exportSchema = false)
abstract class PhoTgDb : RoomDatabase() {
    abstract fun dao(): PhoTgDao

    companion object {
        @Volatile private var db: PhoTgDb? = null
        fun get(ctx: Context): PhoTgDb = db ?: synchronized(this) {
            db ?: Room.databaseBuilder(ctx.applicationContext, PhoTgDb::class.java, "photg.db")
                .fallbackToDestructiveMigration()
                .build().also { db = it }
        }
    }
}
