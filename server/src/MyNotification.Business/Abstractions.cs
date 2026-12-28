namespace MyNotification.Business;

public sealed record StoredAttachment(Guid Id, string FileName, long SizeBytes);

public interface ISyncRepository
{
    Task UpsertTasksAsync(IReadOnlyList<TaskDto> tasks, CancellationToken ct);
    Task<SyncResponse> PullAsync(long cursor, int pageSize, CancellationToken ct);
}

public interface IAttachmentRepository
{
    /// <exception cref="TaskNotFoundException">The owning task is not on the server yet.</exception>
    Task InsertAsync(AttachmentDto attachment, CancellationToken ct);
    Task<StoredAttachment?> FindAsync(Guid id, CancellationToken ct);
    Task MarkDeletedAsync(IReadOnlyList<Guid> ids, CancellationToken ct);
}

public sealed record ErrorLogEntry(
    DateTime AtUtc, int StatusCode, string Method, string Path, int DurationMs, string? RemoteIp, string? Message, string? Exception);

public interface IErrorLogRepository
{
    Task WriteAsync(IReadOnlyList<ErrorLogEntry> entries, CancellationToken ct);
}

public interface IApiKeyRepository
{
    Task<bool> IsActiveAsync(byte[] keyHash, CancellationToken ct);
    /// <summary>Does nothing if the key is already known, even if it was revoked.</summary>
    Task AddAsync(string name, byte[] keyHash, CancellationToken ct);
}
