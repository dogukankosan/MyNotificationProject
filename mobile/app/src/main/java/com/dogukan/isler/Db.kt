package com.dogukan.isler

import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "task", indices = [Index("done", "deleted", "remindAt"), Index("dirty")])
data class Task(
    @PrimaryKey val id: String,
    val title: String,
    val note: String? = null,
    val done: Boolean = false,
    val important: Boolean = false,
    val remindAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val completedAt: Long? = null,
    val deleted: Boolean = false,
    /** Changed on the phone and not yet accepted by the server. */
    val dirty: Boolean = true,
    /** The remindAt value the user was already notified for; local only. */
    val notifiedFor: Long? = null,
)

/** The file itself lives in filesDir/attachments/{id}. */
@Entity(tableName = "attachment", indices = [Index("taskId"), Index("uploaded")])
data class Attachment(
    @PrimaryKey val id: String,
    val taskId: String,
    val fileName: String,
    val contentType: String,
    val sizeBytes: Long,
    val createdAt: Long,
    val deleted: Boolean = false,
    val uploaded: Boolean = false,
)

/** SQLite's LIKE only ignores case for a-z, so "işler" would not find "İŞLER"; this also matches text typed without accents. */
fun List<Task>.search(text: String): List<Task> {
    val wanted = TimeParser.fold(text.trim())
    return if (wanted.isEmpty()) this else filter { wanted in TimeParser.fold(it.title) || it.note != null && wanted in TimeParser.fold(it.note) }
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM task WHERE done = 0 AND deleted = 0 ORDER BY remindAt IS NULL, remindAt, createdAt DESC")
    fun pending(): Flow<List<Task>>

    @Query("SELECT * FROM task WHERE done = 1 AND deleted = 0 ORDER BY completedAt DESC LIMIT 5000")
    fun completed(): Flow<List<Task>>

    @Query("SELECT * FROM task WHERE done = 0 AND deleted = 0 ORDER BY remindAt IS NULL, remindAt, createdAt DESC LIMIT 25")
    suspend fun forWidget(): List<Task>

    @Query("SELECT * FROM task WHERE id = :id")
    suspend fun find(id: String): Task?

    @Upsert suspend fun upsert(task: Task)

    // Reminders
    @Query("SELECT * FROM task WHERE done = 0 AND deleted = 0 AND remindAt <= :now AND (notifiedFor IS NULL OR notifiedFor <> remindAt)")
    suspend fun due(now: Long): List<Task>

    @Query("SELECT MIN(remindAt) FROM task WHERE done = 0 AND deleted = 0 AND remindAt > :now")
    suspend fun nextReminder(now: Long): Long?

    @Query("UPDATE task SET notifiedFor = :remindAt WHERE id = :id")
    suspend fun markNotified(id: String, remindAt: Long)

    // Sync
    @Query("SELECT * FROM task WHERE dirty = 1 ORDER BY updatedAt LIMIT 200")
    suspend fun dirty(): List<Task>

    @Query("SELECT COUNT(*) FROM task WHERE dirty = 1")
    fun dirtyCount(): Flow<Int>

    /** Only clears the flag if the task was not edited again while the request was in flight. */
    @Query("UPDATE task SET dirty = 0 WHERE id = :id AND updatedAt = :updatedAt")
    suspend fun markClean(id: String, updatedAt: Long)

    @Query("DELETE FROM task WHERE deleted = 1 AND dirty = 0")
    suspend fun purgeDeleted()

    @Query("UPDATE task SET dirty = 1")
    suspend fun markAllDirty()

    @Transaction
    suspend fun applyFromServer(incoming: List<Task>, now: Long) {
        for (task in incoming) {
            val local = find(task.id)
            if (local != null && local.dirty && local.updatedAt >= task.updatedAt) continue
            if (local == null && task.deleted) continue
            // Reminders that expired before this phone ever saw them must not all ring after a reinstall.
            val notifiedFor = if (local == null && task.remindAt != null && task.remindAt <= now) task.remindAt else local?.notifiedFor
            upsert(task.copy(notifiedFor = notifiedFor))
        }
    }

    @Query("SELECT * FROM attachment WHERE taskId = :taskId AND deleted = 0 ORDER BY createdAt")
    suspend fun attachments(taskId: String): List<Attachment>

    @Query("SELECT taskId FROM attachment WHERE deleted = 0 GROUP BY taskId")
    fun tasksWithAttachments(): Flow<List<String>>

    @Query("SELECT * FROM attachment WHERE id = :id")
    suspend fun findAttachment(id: String): Attachment?

    @Upsert suspend fun upsertAttachment(attachment: Attachment)

    @Query("SELECT id FROM attachment")
    suspend fun attachmentIds(): List<String>

    @Query("SELECT * FROM attachment WHERE uploaded = 0 AND deleted = 0")
    suspend fun toUpload(): List<Attachment>

    @Query("SELECT id FROM attachment WHERE deleted = 1 LIMIT 200")
    suspend fun deletedAttachments(): List<String>

    @Query("UPDATE attachment SET uploaded = 1 WHERE id = :id")
    suspend fun markUploaded(id: String)

    @Query("UPDATE attachment SET deleted = 1 WHERE id = :id")
    suspend fun markAttachmentDeleted(id: String)

    @Query("DELETE FROM attachment WHERE id IN (:ids)")
    suspend fun removeAttachments(ids: List<String>)

    @Query("UPDATE attachment SET uploaded = 0")
    suspend fun markAllNotUploaded()
}

/** The app PIN. Only a salted hash is stored, inside the encrypted database. */
@Entity(tableName = "pin")
class Pin(
    @PrimaryKey val id: Int = 1,
    val salt: ByteArray,
    val hash: ByteArray,
    val isDefault: Boolean,
    /** Wrong attempts since the last correct one. */
    val failures: Int = 0,
)

@Dao
interface PinDao {
    @Query("SELECT * FROM pin WHERE id = 1")
    suspend fun find(): Pin?

    @Upsert suspend fun save(pin: Pin)

    @Query("UPDATE pin SET failures = :failures WHERE id = 1")
    suspend fun setFailures(failures: Int)
}

@Database(
    entities = [Task::class, Attachment::class, Pin::class], version = 2, exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun tasks(): TaskDao
    abstract fun pins(): PinDao
}
