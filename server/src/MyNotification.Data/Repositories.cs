using System.Data;
using System.Text.Json;
using Dapper;
using Microsoft.Data.SqlClient;
using MyNotification.Business;

namespace MyNotification.Data;

public sealed class Db(string connectionString)
{
    public SqlConnection Create() => new(connectionString);
}

internal static class Time
{
    public static DateTime ToUtc(long ms) => DateTimeOffset.FromUnixTimeMilliseconds(ms).UtcDateTime;
    public static long ToMs(DateTime utc) => new DateTimeOffset(DateTime.SpecifyKind(utc, DateTimeKind.Utc)).ToUnixTimeMilliseconds();
}

public sealed class SyncRepository(Db db, Encryption encryption) : ISyncRepository
{
    private sealed record TaskRow(
        Guid Id, byte[] Title, byte[]? Note, byte Status, bool IsImportant, DateTime? RemindAtUtc,
        DateTime CreatedAtUtc, DateTime UpdatedAtUtc, DateTime? CompletedAtUtc, bool IsDeleted);

    private sealed record AttachmentRow(
        Guid Id, Guid TaskId, byte[] FileName, string ContentType, long SizeBytes, DateTime CreatedAtUtc, bool IsDeleted);

    private sealed record PageRow(long Cursor, bool HasMore);

    public async Task UpsertTasksAsync(IReadOnlyList<TaskDto> tasks, CancellationToken ct)
    {
        var json = JsonSerializer.Serialize(tasks.Select(t => new TaskRow(
            t.Id, encryption.EncryptText(t.Title, t.Id, "Title"), t.Note is { } n ? encryption.EncryptText(n, t.Id, "Note") : null,
            t.Status, t.IsImportant, t.RemindAt is { } r ? Time.ToUtc(r) : null,
            Time.ToUtc(t.CreatedAt), Time.ToUtc(t.UpdatedAt), t.CompletedAt is { } c ? Time.ToUtc(c) : null, t.IsDeleted)));

        await using var connection = db.Create();
        await connection.ExecuteAsync(new CommandDefinition(
            "dbo.usp_Task_Upsert", new { Json = json }, commandType: CommandType.StoredProcedure, cancellationToken: ct));
    }

    public async Task<SyncResponse> PullAsync(long cursor, int pageSize, CancellationToken ct)
    {
        await using var connection = db.Create();
        await using var result = await connection.QueryMultipleAsync(new CommandDefinition(
            "dbo.usp_Sync_Pull", new { Since = cursor, PageSize = pageSize },
            commandType: CommandType.StoredProcedure, cancellationToken: ct));

        var page = await result.ReadSingleAsync<PageRow>();
        var tasks = (await result.ReadAsync<TaskRow>()).Select(t => new TaskDto(
            t.Id, encryption.DecryptText(t.Title, t.Id, "Title"), t.Note is { } n ? encryption.DecryptText(n, t.Id, "Note") : null,
            t.Status, t.IsImportant, t.RemindAtUtc is { } r ? Time.ToMs(r) : null,
            Time.ToMs(t.CreatedAtUtc), Time.ToMs(t.UpdatedAtUtc), t.CompletedAtUtc is { } c ? Time.ToMs(c) : null, t.IsDeleted)).ToList();
        var attachments = (await result.ReadAsync<AttachmentRow>()).Select(a => new AttachmentDto(
            a.Id, a.TaskId, encryption.DecryptText(a.FileName, a.Id, "FileName"), a.ContentType, a.SizeBytes, Time.ToMs(a.CreatedAtUtc), a.IsDeleted)).ToList();
        return new SyncResponse(page.Cursor, page.HasMore, tasks, attachments);
    }
}

public sealed class AttachmentRepository(Db db, Encryption encryption) : IAttachmentRepository
{
    private const int ForeignKeyViolation = 547;
    private sealed record FileRow(byte[] FileName, long SizeBytes);

    public async Task InsertAsync(AttachmentDto a, CancellationToken ct)
    {
        await using var connection = db.Create();
        try
        {
            await connection.ExecuteAsync(new CommandDefinition("dbo.usp_Attachment_Insert",
                new { a.Id, a.TaskId, FileName = encryption.EncryptText(a.FileName, a.Id, "FileName"), a.ContentType, a.SizeBytes, CreatedAtUtc = Time.ToUtc(a.CreatedAt) },
                commandType: CommandType.StoredProcedure, cancellationToken: ct));
        }
        catch (SqlException e) when (e.Number == ForeignKeyViolation)
        {
            throw new TaskNotFoundException();
        }
    }

    public async Task<StoredAttachment?> FindAsync(Guid id, CancellationToken ct)
    {
        await using var connection = db.Create();
        var row = await connection.QuerySingleOrDefaultAsync<FileRow>(new CommandDefinition(
            "SELECT FileName, SizeBytes FROM dbo.Attachment WHERE Id = @id AND IsDeleted = 0", new { id }, cancellationToken: ct));
        return row is null ? null : new StoredAttachment(id, encryption.DecryptText(row.FileName, id, "FileName"), row.SizeBytes);
    }

    public async Task MarkDeletedAsync(IReadOnlyList<Guid> ids, CancellationToken ct)
    {
        await using var connection = db.Create();
        await connection.ExecuteAsync(new CommandDefinition("dbo.usp_Attachment_Delete",
            new { Json = JsonSerializer.Serialize(ids) }, commandType: CommandType.StoredProcedure, cancellationToken: ct));
    }
}

public sealed class ApiKeyRepository(Db db) : IApiKeyRepository
{
    public async Task<bool> IsActiveAsync(byte[] keyHash, CancellationToken ct)
    {
        await using var connection = db.Create();
        return await connection.ExecuteScalarAsync<int>(new CommandDefinition(
            "SELECT COUNT(*) FROM dbo.ApiKey WHERE KeyHash = @keyHash AND RevokedAtUtc IS NULL", new { keyHash }, cancellationToken: ct)) > 0;
    }

    public async Task AddAsync(string name, byte[] keyHash, CancellationToken ct)
    {
        await using var connection = db.Create();
        await connection.ExecuteAsync(new CommandDefinition(
            "INSERT dbo.ApiKey (Name, KeyHash) SELECT @name, @keyHash WHERE NOT EXISTS (SELECT 1 FROM dbo.ApiKey WITH (UPDLOCK, SERIALIZABLE) WHERE KeyHash = @keyHash)", new { name, keyHash }, cancellationToken: ct));
    }
}

public sealed class ErrorLogRepository(Db db) : IErrorLogRepository
{
    public async Task WriteAsync(IReadOnlyList<ErrorLogEntry> entries, CancellationToken ct)
    {
        await using var connection = db.Create();
        await connection.ExecuteAsync(new CommandDefinition("dbo.usp_ErrorLog_Write",
            new { Json = JsonSerializer.Serialize(entries) }, commandType: CommandType.StoredProcedure, cancellationToken: ct));
    }
}
