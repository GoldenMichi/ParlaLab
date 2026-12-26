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

@Database(entities = [MaterialEntity::class, SessionEntity::class, AttemptEntity::class, WordEntity::class], version = 1)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): PracticeDao

    companion object {
        fun open(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "parlalab.db").build()
    }
}
