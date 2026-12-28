namespace MyNotification.Business;

public sealed class AttachmentOptions
{
    public string RootPath { get; set; } = "attachments";
    public long MaxBytes { get; set; } = 25 * 1024 * 1024;
}

public sealed class AttachmentService(IAttachmentRepository repository, Encryption encryption, AttachmentOptions options)
{
    public async Task SaveAsync(
        Guid id, Guid taskId, string fileName, string? contentType, long createdAt, Stream body, CancellationToken ct)
    {
        if (id == Guid.Empty || taskId == Guid.Empty) throw new ValidationException("Ek veya iş kimliği boş.");
        fileName = Path.GetFileName(fileName.Replace('\\', '/')).Trim();
        if (fileName.Length is 0 or > 260) throw new ValidationException("Dosya adı 1-260 karakter olmalı.");
        contentType = string.IsNullOrWhiteSpace(contentType) || contentType.Length > 100 ? "application/octet-stream" : contentType;
        if (createdAt is < TaskRules.MinTimestamp or > TaskRules.MaxTimestamp) throw new ValidationException("Tarih geçersiz.");

        // Already stored: the phone retried after losing our first response.
        if (await repository.FindAsync(id, ct) is not null) return;

        var path = PathFor(id);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        var temp = $"{path}.{Guid.NewGuid():N}.tmp";
        try
        {
            var size = await encryption.EncryptFileAsync(body, temp, id, options.MaxBytes, ct);
            if (size == 0) throw new ValidationException("Dosya boş.");
            File.Move(temp, path, overwrite: true);
            await repository.InsertAsync(new(id, taskId, fileName, contentType, size, createdAt, false), ct);
        }
        finally
        {
            File.Delete(temp);
        }
    }

    public async Task<(Stream Content, StoredAttachment Info)?> OpenAsync(Guid id, CancellationToken ct)
    {
        var info = await repository.FindAsync(id, ct);
        if (info is null) return null;
        try
        {
            return (await encryption.OpenFileAsync(PathFor(id), id, ct), info);
        }
        catch (Exception e) when (e is FileNotFoundException or DirectoryNotFoundException)
        {
            return null;
        }
    }

    public async Task DeleteAsync(IReadOnlyList<Guid> ids, CancellationToken ct)
    {
        await repository.MarkDeletedAsync(ids, ct);
        foreach (var path in ids.Select(PathFor).Where(File.Exists)) File.Delete(path);
    }

    // The path is built from the GUID only, so a client-supplied file name can never reach the file system.
    private string PathFor(Guid id)
    {
        var name = id.ToString("N");
        return Path.Combine(options.RootPath, name[..2], name);
    }
}
