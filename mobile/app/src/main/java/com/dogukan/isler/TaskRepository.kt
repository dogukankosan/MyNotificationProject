package com.dogukan.isler

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

const val MAX_ATTACHMENT_BYTES = 25L * 1024 * 1024

/** Every change to a task goes through here, so the alarm, widget and sync can never be forgotten. */
class TaskRepository(
    private val context: Context, private val dao: TaskDao, private val files: AttachmentFiles, private val reminders: Reminders,
) {
    suspend fun create(title: String, note: String?, remindAt: Long?, important: Boolean, attachments: List<Attachment>) {
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val (fitTitle, fitNote) = TaskRules.fit(title, note)
        dao.upsert(TaskRules.normalize(Task(id, fitTitle, fitNote, important = important, remindAt = remindAt, createdAt = now, updatedAt = now), now))
        attachments.forEach { dao.upsertAttachment(it.copy(taskId = id)) }
        changed()
    }

    suspend fun edit(id: String, title: String, note: String?, remindAt: Long?, important: Boolean, added: List<Attachment>, removed: List<String>) {
        val (fitTitle, fitNote) = TaskRules.fit(title, note)
        update(id) { it.copy(title = fitTitle, note = fitNote, remindAt = remindAt, important = important) }
        added.forEach { dao.upsertAttachment(it.copy(taskId = id)) }
        removed.forEach { removeAttachment(it) }
        changed()
    }

    suspend fun setDone(id: String, done: Boolean) {
        update(id) { it.copy(done = done, completedAt = null) }
        changed()
    }

    suspend fun remindAt(id: String, at: Long) {
        update(id) { it.copy(remindAt = at, done = false) }
        changed()
    }

    suspend fun delete(id: String) {
        dao.attachments(id).forEach { removeAttachment(it.id) }
        update(id) { it.copy(deleted = true) }
        changed()
    }

    private suspend fun removeAttachment(id: String) {
        val attachment = dao.findAttachment(id) ?: return
        files.file(id).delete()
        if (attachment.uploaded) dao.markAttachmentDeleted(id) else dao.removeAttachments(listOf(id))
    }

    private suspend fun update(id: String, change: (Task) -> Task) {
        val old = dao.find(id) ?: return
        val new = change(old)
        // Strictly increasing, so an edit always beats the version it was based on even if the clock moved back.
        val updatedAt = maxOf(System.currentTimeMillis(), old.updatedAt + 1)
        dao.upsert(TaskRules.normalize(new.copy(updatedAt = updatedAt, dirty = true), updatedAt))
        if (new.done || new.deleted || new.remindAt != old.remindAt) reminders.dismiss(id)
    }

    private suspend fun changed() {
        reminders.refresh()
        TaskWidget.refresh(context)
        SyncWorker.enqueue(context)
    }

}

class AttachmentFiles(private val context: Context) {
    private val root = File(context.filesDir, "attachments").apply { mkdirs() }

    fun file(id: String) = File(root, id)
    fun uri(attachment: Attachment): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.files", file(attachment.id), attachment.fileName)
    fun uri(id: String): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file(id))

    /** Copies a shared or picked file into the app. The returned row has no task yet. */
    suspend fun import(source: Uri): Attachment = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        // The sharing app may not have granted access; that throws SecurityException here or below.
        val name = runCatching {
            resolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: "Dosya"
        val id = UUID.randomUUID().toString()
        val target = file(id)
        try {
            (resolver.openInputStream(source) ?: throw FileRejected("$name açılamadı")).use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_ATTACHMENT_BYTES) throw FileRejected("$name 25 MB'tan büyük")
                        output.write(buffer, 0, read)
                    }
                    if (total == 0L) throw FileRejected("$name boş")
                }
            }
        } catch (e: Exception) {
            target.delete()
            // System errors come in English, so the user gets this text instead.
            throw if (e is FileRejected) e else FileRejected("$name eklenemedi. Dosyaya erişilemiyor ya da telefonda yer kalmadı.", e)
        }
        draft(id, name, resolver.getType(source))
    }

    fun draft(id: String, name: String, type: String?) =
        Attachment(id, "", name.takeLast(260), type ?: "application/octet-stream", file(id).length(), System.currentTimeMillis())

    /** Drafts abandoned by a killed editor; the age limit protects one that is still open. */
    fun removeOrphans(known: Set<String>) {
        val limit = System.currentTimeMillis() - 24 * 60 * 60 * 1000
        root.listFiles()?.filter { it.name !in known && it.lastModified() < limit }?.forEach { it.delete() }
    }
}

/** The message is shown to the user. */
class FileRejected(message: String, cause: Throwable? = null) : IOException(message, cause)
