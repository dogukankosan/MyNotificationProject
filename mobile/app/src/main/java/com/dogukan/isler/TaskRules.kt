package com.dogukan.isler

/**
 * The rules every task must satisfy. The API applies the same ones (TaskRules.cs);
 * shared/task-rules.json is run by the tests of both sides and keeps them identical.
 */
object TaskRules {
    const val MAX_TITLE = 300
    const val MAX_NOTE = 4000
    private const val MIN_TIMESTAMP = 946_684_800_000L // 2000-01-01
    private const val MAX_TIMESTAMP = 4_102_444_800_000L // 2100-01-01
    private const val MAX_CLOCK_SKEW = 24 * 60 * 60 * 1000L

    class Invalid(message: String) : Exception(message)

    /** A title and note that fit the limits. Long shared text (a WhatsApp message) moves to the note instead of being lost. */
    fun fit(title: String, note: String?): Pair<String, String?> {
        val text = title.trim()
        if (text.length <= MAX_TITLE) return text to note
        return text.take(MAX_TITLE - 1).trimEnd() + "…" to listOfNotNull(text, note?.trim()?.ifEmpty { null }).joinToString("\n\n").take(MAX_NOTE)
    }

    fun normalize(task: Task, now: Long): Task {
        val title = task.title.trim()
        val note = task.note?.trim()
        if (title.isEmpty() || title.length > MAX_TITLE) throw Invalid("Başlık 1-$MAX_TITLE karakter olmalı.")
        if (note != null && note.length > MAX_NOTE) throw Invalid("Not en fazla $MAX_NOTE karakter olabilir.")
        if (listOfNotNull(task.createdAt, task.updatedAt, task.remindAt, task.completedAt).any { it !in MIN_TIMESTAMP..MAX_TIMESTAMP })
            throw Invalid("Tarih geçersiz.")
        if (task.updatedAt > now + MAX_CLOCK_SKEW) throw Invalid("Kayıt gelecekte görünüyor. Telefonun saatini kontrol et.")
        return task.copy(
            title = title,
            note = note?.ifEmpty { null },
            completedAt = if (task.done) task.completedAt ?: task.updatedAt else null,
        )
    }
}
