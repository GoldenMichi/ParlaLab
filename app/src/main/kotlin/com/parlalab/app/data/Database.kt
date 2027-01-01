package com.parlalab.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "material")
data class MaterialEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mode: String,
    val title: String,
    val text: String,
    val updatedAt: Long
)

@Entity(tableName = "session")
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mode: String,
    val title: String,
    val accent: String,
    val totalItems: Int,
    val startedAt: Long,
    val activeMs: Long,
    val completed: Boolean
)

@Entity(
    tableName = "attempt",
    foreignKeys = [ForeignKey(entity = SessionEntity::class, parentColumns = ["id"], childColumns = ["sessionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("sessionId")]
)
data class AttemptEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val itemIndex: Int,
    val prompt: String,
    val reference: String,
    val recognized: String,
    val accepted: Boolean,
    val attempt: Int,
    /** Coincidencia de texto (Roleplay) o similitud semántica (preguntas). */
    val contentScore: Int,
    /** -1 si la respuesta se escribió; también las tres notas siguientes. */
    val pronunciation: Int,
    val accuracy: Int,
    val fluency: Int,
    val completeness: Int,
    val prosody: Int?,
    val createdAt: Long
)

@Entity(
    tableName = "word",
    foreignKeys = [ForeignKey(entity = SessionEntity::class, parentColumns = ["id"], childColumns = ["sessionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("sessionId")]
)
data class WordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val word: String,
    val score: Int,
    /** Sonidos con problemas, separados por «|». */
    val sounds: String
)

@Entity(tableName = "chat")
data class ChatEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val topic: String,
    val updatedAt: Long,
    /** [com.parlalab.core.chat.TenseChoice.id]; null en las conversaciones anteriores a la versión 1.8. */
    val tense: String? = null
)

@Entity(
    tableName = "chat_message",
    foreignKeys = [ForeignKey(entity = ChatEntity::class, parentColumns = ["id"], childColumns = ["chatId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("chatId")]
)
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val chatId: Long,
    val fromAi: Boolean,
    val text: String,
    val createdAt: Long
)

@Dao
interface ChatDao {
    @Insert suspend fun insertChat(chat: ChatEntity): Long

    @Insert suspend fun insertMessage(message: ChatMessageEntity): Long

    @Query("UPDATE chat SET updatedAt = :time WHERE id = :id")
    suspend fun touch(id: Long, time: Long)

    @Query("SELECT * FROM chat WHERE id = :id")
    suspend fun chat(id: Long): ChatEntity?

    @Query("SELECT * FROM chat ORDER BY updatedAt DESC")
    fun chats(): Flow<List<ChatEntity>>

    @Query("SELECT * FROM chat_message WHERE chatId = :id ORDER BY id")
    suspend fun messages(id: Long): List<ChatMessageEntity>

    @Query("DELETE FROM chat WHERE id = :id")
    suspend fun deleteChat(id: Long)
}

@Dao
interface PracticeDao {
    @Insert suspend fun insertSession(session: SessionEntity): Long

    @Query("UPDATE session SET activeMs = :activeMs, completed = :completed WHERE id = :id")
    suspend fun finishSession(id: Long, activeMs: Long, completed: Boolean)

    @Insert suspend fun insertAttempt(attempt: AttemptEntity): Long

    @Insert suspend fun insertWords(words: List<WordEntity>)

    @Query("SELECT * FROM session ORDER BY startedAt DESC")
    fun sessions(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM attempt ORDER BY id")
    fun attempts(): Flow<List<AttemptEntity>>

    @Query("SELECT * FROM word")
    fun words(): Flow<List<WordEntity>>

    @Query("DELETE FROM session WHERE id = :id")
    suspend fun deleteSession(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMaterial(material: MaterialEntity): Long

    @Query("SELECT * FROM material WHERE mode = :mode ORDER BY updatedAt DESC")
    fun materials(mode: String): Flow<List<MaterialEntity>>

    @Query("DELETE FROM material WHERE id = :id")
    suspend fun deleteMaterial(id: Long)
}

@Database(entities = [MaterialEntity::class, SessionEntity::class, AttemptEntity::class, WordEntity::class, ChatEntity::class, ChatMessageEntity::class], version = 3)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): PracticeDao
    abstract fun chats(): ChatDao

    companion object {
        fun open(context: Context, name: String = "parlalab.db"): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, name).addMigrations(addChats, addTense).build()

        /** La versión 1.3 agrega las conversaciones; el progreso anterior se conserva. */
        private val addChats = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `chat` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `topic` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `chat_message` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `chatId` INTEGER NOT NULL, `fromAi` INTEGER NOT NULL, " +
                        "`text` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`chatId`) REFERENCES `chat`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_message_chatId` ON `chat_message` (`chatId`)")
            }
        }

        private val addTense = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("ALTER TABLE `chat` ADD COLUMN `tense` TEXT")
        }
    }
}
