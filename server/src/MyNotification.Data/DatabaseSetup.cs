using System.Security.Cryptography;
using System.Text.RegularExpressions;
using Dapper;
using Microsoft.Data.SqlClient;
using MyNotification.Business;

namespace MyNotification.Data;

public sealed record SetupOptions(bool AutoSchema, string? ApiKeyHash);

/// <summary>Creates or updates the schema, registers the configured API key and checks the encryption key, once per process.</summary>
public sealed partial class DatabaseSetup(Db db, Encryption encryption, IApiKeyRepository keys, SetupOptions options)
{
    private const string KeyCheck = "encryption-key-check";
    private static readonly TimeSpan RetryDelay = TimeSpan.FromSeconds(5);
    private readonly SemaphoreSlim _lock = new(1, 1);
    private volatile bool _ready;
    private (DateTime At, SetupException Error)? _lastFailure;

    /// <exception cref="SetupException">Something is misconfigured; tried again after a few seconds.</exception>
    public async Task EnsureReadyAsync(CancellationToken ct)
    {
        if (_ready) return;
        await _lock.WaitAsync(ct);
        try
        {
            if (_ready) return;
            if (_lastFailure is { } failure && DateTime.UtcNow - failure.At < RetryDelay) throw failure.Error;
            try
            {
                await RunAsync();
                _ready = true;
            }
            catch (SetupException e)
            {
                _lastFailure = (DateTime.UtcNow, e);
                throw;
            }
        }
        finally
        {
            _lock.Release();
        }
    }

    // Not cancellable: a client that disconnects must not interrupt a schema change.
    private async Task RunAsync()
    {
        await using var connection = db.Create();
        try
        {
            await connection.OpenAsync();
        }
        catch (Exception e) when (e is SqlException or InvalidOperationException)
        {
            throw new SetupException("Veritabanına bağlanılamadı. Bağlantı bilgilerini kontrol et.", e);
        }

        try
        {
            if (options.AutoSchema)
            {
                // IIS can run the old and new process side by side during a restart.
                await connection.ExecuteAsync("EXEC sp_getapplock @Resource = N'MyNotification.Schema', @LockMode = 'Exclusive', @LockOwner = 'Session', @LockTimeout = 60000", commandTimeout: 90);
                try
                {
                    foreach (var batch in BatchSeparator().Split(ReadScript()).Where(b => !string.IsNullOrWhiteSpace(b)))
                        await connection.ExecuteAsync(batch, commandTimeout: 300);
                }
                finally
                {
                    // A pooled connection keeps session locks after Dispose, which would block the next process.
                    if (connection.State == System.Data.ConnectionState.Open)
                        await connection.ExecuteAsync("EXEC sp_releaseapplock @Resource = N'MyNotification.Schema', @LockOwner = 'Session'");
                }
            }
            await CheckEncryptionKeyAsync(connection);
        }
        catch (SqlException e)
        {
            throw new SetupException($"Veritabanı kurulumu başarısız (SQL hata {e.Number}). Kullanıcının tablo oluşturma yetkisi olmalı.", e);
        }

        if (!string.IsNullOrWhiteSpace(options.ApiKeyHash))
        {
            byte[] hash;
            try { hash = Convert.FromHexString(options.ApiKeyHash); }
            catch (FormatException) { hash = []; }
            if (hash.Length != 32) throw new SetupException("Security:ApiKeyHash ayarı hatalı.");
            await keys.AddAsync("ayar", hash, default);
        }
    }

    private async Task CheckEncryptionKeyAsync(SqlConnection connection)
    {
        var stored = await connection.QuerySingleOrDefaultAsync<byte[]>("SELECT Value FROM dbo.Setting WHERE Name = @KeyCheck", new { KeyCheck });
        if (stored is null)
        {
            await connection.ExecuteAsync(
                "INSERT dbo.Setting (Name, Value) SELECT @KeyCheck, @value WHERE NOT EXISTS (SELECT 1 FROM dbo.Setting WITH (UPDLOCK, SERIALIZABLE) WHERE Name = @KeyCheck)",
                new { KeyCheck, value = encryption.EncryptText("ok", Guid.Empty, KeyCheck) });
            return;
        }
        try
        {
            encryption.DecryptText(stored, Guid.Empty, KeyCheck);
        }
        catch (CryptographicException e)
        {
            throw new SetupException("Encryption:Key bu veritabanının anahtarı değil. İlk kurulumdaki anahtarı kullan.", e);
        }
    }

    private static string ReadScript()
    {
        using var stream = typeof(DatabaseSetup).Assembly.GetManifestResourceStream("schema.sql")!;
        using var reader = new StreamReader(stream);
        return reader.ReadToEnd();
    }

    [GeneratedRegex(@"^\s*GO\s*$", RegexOptions.Multiline | RegexOptions.IgnoreCase)]
    private static partial Regex BatchSeparator();
}
