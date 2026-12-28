namespace MyNotification.Business;

// Wire format: every timestamp is Unix time in milliseconds (UTC).
public sealed record TaskDto(
    Guid Id, string Title, string? Note, byte Status, bool IsImportant, long? RemindAt,
    long CreatedAt, long UpdatedAt, long? CompletedAt, bool IsDeleted);

public sealed record AttachmentDto(
    Guid Id, Guid TaskId, string FileName, string ContentType, long SizeBytes, long CreatedAt, bool IsDeleted);

public sealed record SyncRequest(long Cursor, List<TaskDto>? Tasks, List<Guid>? DeletedAttachments);

public sealed record SyncResponse(
    long Cursor, bool HasMore, IReadOnlyList<TaskDto> Tasks, IReadOnlyList<AttachmentDto> Attachments);

public sealed class ValidationException(string message) : Exception(message);
public sealed class TaskNotFoundException() : Exception("İş sunucuda yok. Önce işler senkronize edilmeli.");
public sealed class FileTooLargeException() : Exception("Dosya çok büyük.");
