namespace MyNotification.Business;

/// <summary>
/// The rules every task must satisfy. The phone applies the same ones (TaskRules.kt) so it can work offline;
/// shared/task-rules.json is run by the tests of both sides and keeps them identical.
/// </summary>
public static class TaskRules
{
    public const int MaxTitle = 300;
    public const int MaxNote = 4000;
    public const long MinTimestamp = 946_684_800_000;   // 2000-01-01
    public const long MaxTimestamp = 4_102_444_800_000; // 2100-01-01
    public const long MaxClockSkewMs = 24 * 60 * 60 * 1000;

    public static TaskDto Normalize(TaskDto task, long now)
    {
        var title = task.Title?.Trim();
        var note = task.Note?.Trim();
        if (task.Id == Guid.Empty) throw new ValidationException("İş kimliği boş.");
        if (string.IsNullOrEmpty(title) || title.Length > MaxTitle) throw new ValidationException($"Başlık 1-{MaxTitle} karakter olmalı.");
        if (note?.Length > MaxNote) throw new ValidationException($"Not en fazla {MaxNote} karakter olabilir.");
        if (task.Status > 1) throw new ValidationException("Bilinmeyen iş durumu.");
        foreach (var time in (long?[])[task.CreatedAt, task.UpdatedAt, task.RemindAt, task.CompletedAt])
            if (time is < MinTimestamp or > MaxTimestamp) throw new ValidationException("Tarih geçersiz.");
        // A far-future UpdatedAt would win every later conflict and freeze the task.
        if (task.UpdatedAt > now + MaxClockSkewMs) throw new ValidationException("Kayıt gelecekte görünüyor. Telefonun saatini kontrol et.");

        return task with
        {
            Title = title,
            Note = string.IsNullOrEmpty(note) ? null : note,
            CompletedAt = task.Status == 1 ? task.CompletedAt ?? task.UpdatedAt : null,
        };
    }
}
