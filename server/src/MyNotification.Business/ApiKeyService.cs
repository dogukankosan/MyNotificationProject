using System.Buffers.Text;
using System.Collections.Concurrent;
using System.Security.Cryptography;
using System.Text;

namespace MyNotification.Business;

public sealed class ApiKeyService(IApiKeyRepository repository, TimeProvider clock)
{
    private const int KeyLength = 43; // 32 random bytes, base64url
    private static readonly TimeSpan CacheTime = TimeSpan.FromMinutes(1);
    private readonly ConcurrentDictionary<string, DateTimeOffset> _validUntil = new();

    /// <summary>Creates a key and returns it. Only its hash is stored, so it cannot be shown again.</summary>
    public async Task<string> CreateAsync(string name, CancellationToken ct)
    {
        var key = Base64Url.EncodeToString(RandomNumberGenerator.GetBytes(32));
        await repository.AddAsync(name, Hash(key), ct);
        return key;
    }

    public async Task<bool> IsValidAsync(string key, CancellationToken ct)
    {
        if (key.Length != KeyLength) return false;
        var hash = Hash(key);
        var cacheKey = Convert.ToHexString(hash);
        if (_validUntil.TryGetValue(cacheKey, out var until) && until > clock.GetUtcNow()) return true;

        // Only valid keys are cached, so guesses cannot grow the dictionary.
        if (await repository.IsActiveAsync(hash, ct))
        {
            _validUntil[cacheKey] = clock.GetUtcNow() + CacheTime;
            return true;
        }
        _validUntil.TryRemove(cacheKey, out _);
        return false;
    }

    private static byte[] Hash(string key) => SHA256.HashData(Encoding.UTF8.GetBytes(key));
}
