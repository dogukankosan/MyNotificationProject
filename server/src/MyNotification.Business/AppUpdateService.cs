using System.Text.Json;

namespace MyNotification.Business;

public sealed record AppVersion(int VersionCode, string VersionName, string Sha256, long SizeBytes, string? Notes);

/// <summary>Offers the APK placed in the "app" folder (isler.apk + version.json) to the phone.</summary>
public sealed class AppUpdateService(string folder)
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);
    public string ApkPath => Path.Combine(folder, "isler.apk");

    public async Task<AppVersion?> LatestAsync(CancellationToken ct)
    {
        var info = Path.Combine(folder, "version.json");
        if (!File.Exists(info) || !File.Exists(ApkPath)) return null;
        await using var stream = File.OpenRead(info);
        return await JsonSerializer.DeserializeAsync<AppVersion>(stream, Json, ct);
    }
}
