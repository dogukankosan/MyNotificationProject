namespace MyNotification.Business;

public sealed class SyncService(ISyncRepository repository, AttachmentService attachments, TimeProvider clock)
{
    public const int MaxTasksPerRequest = 500;
    public const int PageSize = 500;

    public async Task<SyncResponse> SyncAsync(SyncRequest request, CancellationToken ct)
    {
        if (request.Cursor < 0) throw new ValidationException("Geçersiz senkron imleci.");

        if (request.Tasks is { Count: > 0 } tasks)
        {
            if (tasks.Count > MaxTasksPerRequest)
                throw new ValidationException($"Tek istekte en fazla {MaxTasksPerRequest} iş gönderilebilir.");
            if (tasks.Contains(null!)) throw new ValidationException("Boş iş kaydı gönderildi.");
            var normalized = tasks.Select(t => TaskRules.Normalize(t, clock.GetUtcNow().ToUnixTimeMilliseconds())).ToList();
            if (normalized.DistinctBy(t => t.Id).Count() != normalized.Count)
                throw new ValidationException("Aynı iş istekte iki kez var.");
            await repository.UpsertTasksAsync(normalized, ct);
        }

        if (request.DeletedAttachments is { Count: > 0 } deleted)
        {
            if (deleted.Count > MaxTasksPerRequest)
                throw new ValidationException($"Tek istekte en fazla {MaxTasksPerRequest} ek silinebilir.");
            await attachments.DeleteAsync(deleted, ct);
        }

        return await repository.PullAsync(request.Cursor, PageSize, ct);
    }
}
