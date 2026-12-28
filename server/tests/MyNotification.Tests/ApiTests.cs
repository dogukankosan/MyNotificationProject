using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Data.SqlClient;
using Microsoft.Extensions.DependencyInjection;
using MyNotification.Business;

namespace MyNotification.Tests;

/// <summary>Runs the real API against a throwaway database that is dropped afterwards.</summary>
public sealed class ApiFixture : WebApplicationFactory<Program>, IAsyncLifetime
{
    private const string ConfiguredKey = "test-key-abcdefghijklmnopqrstuvwxyz-0123456";
    private const string SqlServer = @"Server=.\SQL2025;Integrated Security=true;TrustServerCertificate=true;";
    private readonly string _database = $"MyNotification_Test_{Guid.NewGuid():N}";
    private readonly string _files = Directory.CreateTempSubdirectory("mynotification-tests").FullName;
    private readonly string _encryptionKey = Convert.ToBase64String(RandomNumberGenerator.GetBytes(32));
    public string FilesPath => _files;
    public string ConnectionString => $"{SqlServer}Database={_database}";
    public HttpClient Client { get; private set; } = null!;

    protected override void ConfigureWebHost(IWebHostBuilder builder)
    {
        builder.UseSetting("ConnectionStrings:Default", $"{SqlServer}Database={_database}");
        builder.UseSetting("Attachments:RootPath", _files);
        builder.UseSetting("Attachments:MaxBytes", "200000");
        builder.UseSetting("Security:RequestsPerMinute", "100000");
        builder.UseSetting("Encryption:Key", _encryptionKey);
        builder.UseSetting("Security:ApiKeyHash", Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(ConfiguredKey))));
    }

    public async Task InitializeAsync()
    {
        await ExecuteAsync("master", $"CREATE DATABASE [{_database}] COLLATE {Environment.GetEnvironmentVariable("TEST_COLLATION") ?? "Turkish_100_CI_AS"}; ALTER DATABASE [{_database}] SET READ_COMMITTED_SNAPSHOT ON;");
        Client = CreateClient();
        Client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", ConfiguredKey);
    }

    async Task IAsyncLifetime.DisposeAsync()
    {
        SqlConnection.ClearAllPools();
        await ExecuteAsync("master", $"ALTER DATABASE [{_database}] SET SINGLE_USER WITH ROLLBACK IMMEDIATE; DROP DATABASE [{_database}];");
        Directory.Delete(_files, recursive: true);
    }

    public async Task<byte[]> ReadBytesAsync(string sql)
    {
        await using var connection = new SqlConnection($"{SqlServer}Database={_database}");
        await connection.OpenAsync();
        await using var command = new SqlCommand(sql, connection);
        return (byte[])(await command.ExecuteScalarAsync())!;
    }

    private static async Task ExecuteAsync(string database, string sql)
    {
        await using var connection = new SqlConnection($"{SqlServer}Database={database}");
        await connection.OpenAsync();
        await using var command = new SqlCommand(sql, connection);
        await command.ExecuteNonQueryAsync();
    }

    public static string FindUp(string relative)
    {
        for (var dir = new DirectoryInfo(AppContext.BaseDirectory); dir is not null; dir = dir.Parent)
            if (File.Exists(Path.Combine(dir.FullName, relative))) return Path.Combine(dir.FullName, relative);
        throw new FileNotFoundException(relative);
    }
}

public sealed class ApiTests(ApiFixture fixture) : IClassFixture<ApiFixture>
{
    private readonly HttpClient _client = fixture.Client;
    private static long Now => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

    private static TaskDto NewTask(string title = "Sunucu diskini değiştir") =>
        new(Guid.NewGuid(), title, null, 0, false, Now + 60_000, Now, Now, null, false);

    private async Task<SyncResponse> SyncAsync(long cursor, params TaskDto[] tasks)
    {
        var response = await _client.PostAsJsonAsync("/api/sync", new SyncRequest(cursor, [.. tasks], null));
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        return (await response.Content.ReadFromJsonAsync<SyncResponse>())!;
    }

    private async Task<List<TaskDto>> PullAllAsync()
    {
        var all = new List<TaskDto>();
        SyncResponse page;
        long cursor = 0;
        do { page = await SyncAsync(cursor); all.AddRange(page.Tasks); cursor = page.Cursor; } while (page.HasMore);
        return all;
    }

    private async Task<long> EndCursorAsync()
    {
        var page = await SyncAsync(0);
        while (page.HasMore) page = await SyncAsync(page.Cursor);
        return page.Cursor;
    }

    [Theory]
    [InlineData(null)]
    [InlineData("wrong")]
    [InlineData("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")]
    public async Task Rejects_missing_or_wrong_key(string? key)
    {
        using var client = fixture.CreateClient();
        if (key is not null) client.DefaultRequestHeaders.Authorization = new("Bearer", key);
        Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync("/api/ping")).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, (await client.PostAsJsonAsync("/api/sync", new SyncRequest(0, null, null))).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync($"/api/attachments/{Guid.NewGuid()}")).StatusCode);
    }

    [Fact]
    public async Task Task_round_trips_exactly()
    {
        var task = NewTask("Merve Hanım'ı ara ğüşıöçİ 📞") with { Note = "öğlen", IsImportant = true };
        await SyncAsync(0, task);
        Assert.Equal(task, (await PullAllAsync()).Single(t => t.Id == task.Id));
    }

    [Fact]
    public async Task Cursor_returns_only_later_changes()
    {
        await SyncAsync(0, NewTask());
        var cursor = await EndCursorAsync();
        Assert.Empty((await SyncAsync(cursor)).Tasks);
        var second = NewTask();
        Assert.Equal(second.Id, Assert.Single((await SyncAsync(cursor, second)).Tasks).Id);
    }

    [Fact]
    public async Task Newest_edit_wins_and_retry_is_harmless()
    {
        var task = NewTask();
        var newer = task with { Title = "Yeni", UpdatedAt = task.UpdatedAt + 10 };
        await SyncAsync(0, newer);
        var cursor = await EndCursorAsync();
        await SyncAsync(0, task with { Title = "Eski" });
        Assert.Empty((await SyncAsync(cursor, newer)).Tasks);
        Assert.Equal("Yeni", (await PullAllAsync()).Single(t => t.Id == task.Id).Title);
    }

    [Fact]
    public async Task Paging_delivers_every_task_once()
    {
        var sent = Enumerable.Range(0, 1200).Select(i => NewTask($"İş {i}")).ToArray();
        foreach (var chunk in sent.Chunk(500)) await SyncAsync(0, chunk);
        var ids = (await PullAllAsync()).Select(t => t.Id).ToList();
        Assert.Equal(ids.Count, ids.Distinct().Count());
        Assert.Empty(sent.Select(t => t.Id).Except(ids));
    }

    [Fact]
    public async Task Rejects_invalid_tasks()
    {
        TaskDto[] invalid =
        [
            NewTask("  "), NewTask(new string('x', 301)), NewTask() with { Status = 2 }, NewTask() with { CreatedAt = 5 },
            NewTask() with { UpdatedAt = Now + (long)TimeSpan.FromDays(3).TotalMilliseconds }, NewTask() with { Id = Guid.Empty },
        ];
        foreach (var task in invalid)
            Assert.Equal(HttpStatusCode.BadRequest, (await _client.PostAsJsonAsync("/api/sync", new SyncRequest(0, [task], null))).StatusCode);
    }

    private sealed class BrokenRepository : ISyncRepository
    {
        public Task UpsertTasksAsync(IReadOnlyList<TaskDto> tasks, CancellationToken ct) => throw new InvalidOperationException("broken-on-purpose");
        public Task<SyncResponse> PullAsync(long cursor, int pageSize, CancellationToken ct) => throw new InvalidOperationException("broken-on-purpose");
    }

    /// <summary>All log rows as text; waits because they are written in the background.</summary>
    private async Task<string> LogAsync(string expected)
    {
        for (var i = 0; ; i++)
        {
            var bytes = await fixture.ReadBytesAsync("SELECT CONVERT(varbinary(max), ISNULL((SELECT * FROM dbo.ErrorLog FOR JSON PATH), N''))");
            var text = Encoding.Unicode.GetString(bytes);
            if (text.Contains(expected) || i == 50) return text;
            await Task.Delay(100);
        }
    }

    [Fact]
    public async Task Server_errors_are_logged_with_details_the_client_does_not_get()
    {
        using var other = fixture.WithWebHostBuilder(b => b.ConfigureTestServices(s => s.AddSingleton<ISyncRepository, BrokenRepository>()));
        using var client = other.CreateClient();
        client.DefaultRequestHeaders.Authorization = _client.DefaultRequestHeaders.Authorization;
        var response = await client.PostAsJsonAsync("/api/sync", new SyncRequest(0, [NewTask("cok-gizli-baslik")], null));
        Assert.Equal(HttpStatusCode.InternalServerError, response.StatusCode);
        Assert.DoesNotContain("broken-on-purpose", await response.Content.ReadAsStringAsync());

        var log = await LogAsync("broken-on-purpose");
        Assert.Contains("BrokenRepository", log);
        Assert.Contains("\"StatusCode\":500", log);
        using var rows = JsonDocument.Parse(log);
        var row = rows.RootElement.EnumerateArray().First(r => r.GetProperty("StatusCode").GetInt32() == 500);
        var turkey = row.GetProperty("AtUtc").GetDateTime().AddHours(3);
        var shown = DateTime.ParseExact(row.GetProperty("TurkeyTime").GetString()!, "dd.MM.yyyy HH:mm:ss", System.Globalization.CultureInfo.InvariantCulture);
        Assert.InRange((shown - turkey).TotalSeconds, -1, 1);
        Assert.DoesNotContain("cok-gizli-baslik", log);
    }

    [Fact]
    public async Task Refused_requests_are_logged_without_private_data()
    {
        var id = Guid.NewGuid();
        var upload = await _client.PutAsync($"/api/attachments/{id}?taskId={Guid.NewGuid()}&fileName=gizli-dosya.pdf&createdAt={Now}", new ByteArrayContent([1, 2, 3]));
        Assert.Equal(HttpStatusCode.Conflict, upload.StatusCode);
        using var stranger = fixture.CreateClient();
        await stranger.GetAsync("/api/no-key-here");
        stranger.DefaultRequestHeaders.Authorization = new("Bearer", "wrong-key-value");
        await stranger.GetAsync("/api/wrong-key-here");

        var log = await LogAsync("wrong-key-here");
        Assert.Contains(id.ToString(), log);
        foreach (var hidden in new[] { "gizli-dosya", "wrong-key-value", "no-key-here" }) Assert.DoesNotContain(hidden, log);
    }

    [Fact]
    public async Task Unreachable_database_gives_a_readable_503()
    {
        using var other = fixture.WithWebHostBuilder(b => b.UseSetting("ConnectionStrings:Default", fixture.ConnectionString + "_missing;Connect Timeout=2"));
        using var client = other.CreateClient();
        for (var i = 0; i < 2; i++)
        {
            var response = await client.GetAsync("/health");
            Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
            Assert.Contains("Veritaban", await response.Content.ReadAsStringAsync());
        }
    }

    [Fact]
    public async Task Startup_releases_the_schema_lock()
    {
        // Its own connection pool, like a second process during an IIS restart.
        using var other = fixture.WithWebHostBuilder(b => b.UseSetting("ConnectionStrings:Default", fixture.ConnectionString + ";Application Name=second"));
        using var client = other.CreateClient();
        Assert.Equal(HttpStatusCode.OK, (await client.GetAsync("/health")).StatusCode);
        var free = await fixture.ReadBytesAsync("SELECT CONVERT(binary(1), APPLOCK_TEST('public', 'MyNotification.Schema', 'Exclusive', 'Session'))");
        Assert.Equal(1, free[0]);
    }

    [Fact]
    public async Task Too_many_requests_are_refused()
    {
        using var other = fixture.WithWebHostBuilder(b => b.UseSetting("Security:RequestsPerMinute", "3"));
        using var client = other.CreateClient();
        for (var i = 0; i < 3; i++) Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync("/api/ping")).StatusCode);
        Assert.Equal(HttpStatusCode.TooManyRequests, (await client.GetAsync("/api/ping")).StatusCode);
    }

    [Fact]
    public async Task Reader_misses_nothing_while_others_write()
    {
        var sent = Enumerable.Range(0, 60).Select(w => Enumerable.Range(0, 20).Select(i => NewTask($"{w}-{i}")).ToArray()).ToArray();
        var seen = new HashSet<Guid>();
        var writers = Task.WhenAll(sent.Select(batch => Task.Run(() => SyncAsync(long.MaxValue / 2, batch))));
        long cursor = 0;
        while (true)
        {
            var finished = writers.IsCompleted;
            var page = await SyncAsync(cursor);
            seen.UnionWith(page.Tasks.Select(t => t.Id));
            cursor = page.Cursor;
            if (finished && !page.HasMore) break;
        }
        await writers;
        Assert.Empty(sent.SelectMany(b => b).Select(t => t.Id).Except(seen));
    }

    [Theory]
    [InlineData("{")]
    [InlineData("{\"cursor\":0,\"tasks\":[null]}")]
    [InlineData("{\"cursor\":0,\"tasks\":[{\"id\":\"x\"}]}")]
    [InlineData("{\"cursor\":-1}")]
    public async Task Broken_request_is_a_400_not_a_500(string json)
    {
        var response = await _client.PostAsync("/api/sync", new StringContent(json, Encoding.UTF8, "application/json"));
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
    }

    private Task<HttpResponseMessage> UploadAsync(Guid id, Guid taskId, byte[] bytes, string name) =>
        _client.PutAsync($"/api/attachments/{id}?taskId={taskId}&fileName={Uri.EscapeDataString(name)}&createdAt={Now}",
            new ByteArrayContent(bytes) { Headers = { ContentType = new("image/jpeg") } });

    [Theory]
    [InlineData(4)]
    [InlineData(65_536)]
    [InlineData(131_073)]
    public async Task Attachment_uploads_downloads_and_deletes(int size)
    {
        var task = NewTask();
        var id = Guid.NewGuid();
        var bytes = RandomNumberGenerator.GetBytes(size);

        Assert.Equal(HttpStatusCode.Conflict, (await UploadAsync(id, task.Id, bytes, "a.jpg")).StatusCode);
        await SyncAsync(0, task);
        Assert.Equal(HttpStatusCode.NoContent, (await UploadAsync(id, task.Id, bytes, "../../fotoğraf.jpg")).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await UploadAsync(id, task.Id, bytes, "fotoğraf.jpg")).StatusCode);

        var download = await _client.GetAsync($"/api/attachments/{id}");
        Assert.Equal(bytes, await download.Content.ReadAsByteArrayAsync());
        Assert.Equal("fotoğraf.jpg", download.Content.Headers.ContentDisposition!.FileNameStar);

        await _client.PostAsJsonAsync("/api/sync", new SyncRequest(0, null, [id]));
        Assert.Equal(HttpStatusCode.NotFound, (await _client.GetAsync($"/api/attachments/{id}")).StatusCode);
    }

    [Fact]
    public async Task Attachment_over_limit_is_rejected()
    {
        var task = NewTask();
        await SyncAsync(0, task);
        Assert.Equal(HttpStatusCode.RequestEntityTooLarge, (await UploadAsync(Guid.NewGuid(), task.Id, new byte[200_001], "b.bin")).StatusCode);
    }

    [Fact]
    public async Task Database_and_disk_hold_no_readable_text()
    {
        var task = NewTask("Gizli başlık") with { Note = "Gizli not" };
        var file = Guid.NewGuid();
        await SyncAsync(0, task);
        await UploadAsync(file, task.Id, Encoding.UTF8.GetBytes("Gizli dosya içeriği"), "Gizli ad.txt");

        byte[][] stored =
        [
            await fixture.ReadBytesAsync($"SELECT Title FROM dbo.Task WHERE Id = '{task.Id}'"),
            await fixture.ReadBytesAsync($"SELECT Note FROM dbo.Task WHERE Id = '{task.Id}'"),
            await fixture.ReadBytesAsync($"SELECT FileName FROM dbo.Attachment WHERE Id = '{file}'"),
            await File.ReadAllBytesAsync(Path.Combine(fixture.FilesPath, file.ToString("N")[..2], file.ToString("N"))),
        ];
        foreach (var bytes in stored)
        {
            Assert.Equal(-1, bytes.AsSpan().IndexOf("Gizli"u8));
            Assert.Equal(-1, bytes.AsSpan().IndexOf(Encoding.Unicode.GetBytes("Gizli")));
        }
    }

    [Fact]
    public async Task Another_encryption_key_is_refused()
    {
        await _client.GetAsync("/health");
        using var other = fixture.WithWebHostBuilder(b => b.UseSetting("Encryption:Key", Convert.ToBase64String(new byte[32])));
        var response = await other.CreateClient().GetAsync("/health");
        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
        Assert.Contains("Encryption:Key", await response.Content.ReadAsStringAsync());
    }

    [Theory]
    [InlineData("Encryption:Key", "")]
    [InlineData("ConnectionStrings:Default", "")]
    public async Task Missing_setting_gives_readable_503(string name, string value)
    {
        using var other = fixture.WithWebHostBuilder(b => b.UseSetting(name, value));
        var response = await other.CreateClient().GetAsync("/health");
        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
        Assert.Contains(name, await response.Content.ReadAsStringAsync());
    }

    [Fact]
    public async Task App_update_is_offered_only_when_present()
    {
        Assert.Equal(HttpStatusCode.NoContent, (await _client.GetAsync("/api/app/latest")).StatusCode);
        var root = Directory.CreateTempSubdirectory("mynotification-app").FullName;
        Directory.CreateDirectory(Path.Combine(root, "app"));
        await File.WriteAllBytesAsync(Path.Combine(root, "app", "isler.apk"), [1, 2, 3]);
        await File.WriteAllTextAsync(Path.Combine(root, "app", "version.json"), """{"versionCode":7,"versionName":"1.7","sha256":"ab","sizeBytes":3}""");
        using var other = fixture.WithWebHostBuilder(b => b.UseContentRoot(root));
        using var client = other.CreateClient();
        Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync("/api/app/apk")).StatusCode);
        client.DefaultRequestHeaders.Authorization = _client.DefaultRequestHeaders.Authorization;
        Assert.Equal(7, (await client.GetFromJsonAsync<AppVersion>("/api/app/latest"))!.VersionCode);
        Assert.Equal([1, 2, 3], await client.GetByteArrayAsync("/api/app/apk"));
        other.Dispose();
        Directory.Delete(root, recursive: true);
    }
}

public sealed class EncryptionTests
{
    private readonly Encryption _encryption = new(Convert.ToBase64String(RandomNumberGenerator.GetBytes(32)));

    [Fact]
    public void Text_is_bound_to_its_row_and_column()
    {
        var id = Guid.NewGuid();
        var data = _encryption.EncryptText("öğle", id, "Title");
        Assert.Equal("öğle", _encryption.DecryptText(data, id, "Title"));
        Assert.ThrowsAny<CryptographicException>(() => _encryption.DecryptText(data, Guid.NewGuid(), "Title"));
        Assert.ThrowsAny<CryptographicException>(() => _encryption.DecryptText(data, id, "Note"));
    }

    [Fact]
    public async Task Truncated_file_is_detected()
    {
        var path = Path.Combine(Path.GetTempPath(), Path.GetRandomFileName());
        var id = Guid.NewGuid();
        await _encryption.EncryptFileAsync(new MemoryStream(new byte[65_536 * 2]), path, id, long.MaxValue, default);
        await using (var file = File.OpenWrite(path)) file.SetLength(20 + 65_536 + 16); // exactly the first chunk
        await using (var stream = await _encryption.OpenFileAsync(path, id, default))
            await Assert.ThrowsAnyAsync<CryptographicException>(() => stream.CopyToAsync(Stream.Null));
        File.Delete(path);
    }
}

public sealed class SharedRuleTests
{
    [Fact]
    public void Match_the_phone()
    {
        using var file = JsonDocument.Parse(File.ReadAllText(ApiFixture.FindUp("shared/task-rules.json")));
        var now = file.RootElement.GetProperty("now").GetInt64();
        foreach (var c in file.RootElement.GetProperty("cases").EnumerateArray())
        {
            long? Number(string key) => c.TryGetProperty(key, out var v) ? v.GetInt64() : null;
            string? Text(string key) => c.TryGetProperty(key, out var v)
                ? string.Concat(Enumerable.Repeat(v.GetString()!, (int)(Number(key + "Repeat") ?? 1))) : null;
            var name = c.GetProperty("name").GetString();
            var task = new TaskDto(Guid.NewGuid(), Text("title")!, Text("note"), (byte)(Number("status") ?? 0), false,
                Number("remindAt"), now, Number("updatedAt") ?? now, Number("completedAt"), false);
            var expect = c.GetProperty("expect");
            if (expect.ValueKind == JsonValueKind.Null)
            {
                Assert.True(Record.Exception(() => TaskRules.Normalize(task, now)) is ValidationException, name);
                continue;
            }
            var actual = TaskRules.Normalize(task, now);
            if (expect.TryGetProperty("title", out var title)) Assert.Equal(title.GetString(), actual.Title);
            else Assert.Equal(expect.GetProperty("titleLength").GetInt32(), actual.Title.Length);
            Assert.Equal(expect.GetProperty("note").GetString(), actual.Note);
            Assert.True(actual.CompletedAt == (expect.GetProperty("completedAt") is { ValueKind: JsonValueKind.Number } t ? t.GetInt64() : null), name);
        }
    }
}
