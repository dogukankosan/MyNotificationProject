using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;

namespace MyNotification.Business;

/// <summary>AES-256-GCM for everything readable that is stored: text columns and attachment files.</summary>
public sealed class Encryption
{
    private const byte Version = 1;
    private const int NonceSize = 12, TagSize = 16, HeaderSize = 1 + NonceSize + TagSize;
    private readonly byte[] _textKey;
    private readonly byte[] _fileKey;

    public Encryption(string? base64Key)
    {
        var master = new byte[32];
        if (string.IsNullOrWhiteSpace(base64Key) || !Convert.TryFromBase64String(base64Key, master, out var length) || length != 32)
            throw new SetupException("Encryption:Key ayarı eksik veya hatalı (32 bayt base64 olmalı).");
        _textKey = HKDF.DeriveKey(HashAlgorithmName.SHA256, master, 32, info: "text"u8.ToArray());
        _fileKey = HKDF.DeriveKey(HashAlgorithmName.SHA256, master, 32, info: "file"u8.ToArray());
    }

    /// <summary>The owner id and column are authenticated, so a value copied to another row or column does not decrypt.</summary>
    public byte[] EncryptText(string text, Guid owner, string column)
    {
        var plain = Encoding.UTF8.GetBytes(text);
        var result = new byte[HeaderSize + plain.Length];
        result[0] = Version;
        var nonce = result.AsSpan(1, NonceSize);
        RandomNumberGenerator.Fill(nonce);
        using var aes = new AesGcm(_textKey, TagSize);
        aes.Encrypt(nonce, plain, result.AsSpan(HeaderSize), result.AsSpan(1 + NonceSize, TagSize), Context(owner, column));
        return result;
    }

    public string DecryptText(byte[] data, Guid owner, string column)
    {
        if (data.Length < HeaderSize || data[0] != Version) throw new CryptographicException("Unknown ciphertext format.");
        var plain = new byte[data.Length - HeaderSize];
        using var aes = new AesGcm(_textKey, TagSize);
        aes.Decrypt(data.AsSpan(1, NonceSize), data.AsSpan(HeaderSize), data.AsSpan(1 + NonceSize, TagSize), plain, Context(owner, column));
        return Encoding.UTF8.GetString(plain);
    }

    private static byte[] Context(Guid owner, string column) => [.. owner.ToByteArray(), .. Encoding.UTF8.GetBytes(column)];

    // File format: magic, salt, then chunks of ciphertext + tag. Each file has its own key, so a counter is a safe nonce.
    // The last chunk is marked in its nonce; a truncated file therefore fails to decrypt.
    private const int ChunkSize = 64 * 1024, SaltSize = 16;
    private static ReadOnlySpan<byte> Magic => "MNF1"u8;

    /// <returns>The plain size.</returns>
    public async Task<long> EncryptFileAsync(Stream source, string path, Guid id, long maxBytes, CancellationToken ct)
    {
        var salt = RandomNumberGenerator.GetBytes(SaltSize);
        using var aes = new AesGcm(FileKey(id, salt), TagSize);
        await using var file = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None, 1, FileOptions.Asynchronous);
        await file.WriteAsync((byte[])[.. Magic, .. salt], ct);

        byte[] current = new byte[ChunkSize], next = new byte[ChunkSize], output = new byte[ChunkSize + TagSize];
        long total = 0;
        var length = await source.ReadAtLeastAsync(current, ChunkSize, throwOnEndOfStream: false, ct);
        for (long index = 0; ; index++)
        {
            total += length;
            if (total > maxBytes) throw new FileTooLargeException();
            var nextLength = length < ChunkSize ? 0 : await source.ReadAtLeastAsync(next, ChunkSize, throwOnEndOfStream: false, ct);
            aes.Encrypt(Nonce(index, nextLength == 0), current.AsSpan(0, length), output.AsSpan(0, length), output.AsSpan(length, TagSize));
            await file.WriteAsync(output.AsMemory(0, length + TagSize), ct);
            if (nextLength == 0) return total;
            (current, next, length) = (next, current, nextLength);
        }
    }

    public async Task<Stream> OpenFileAsync(string path, Guid id, CancellationToken ct)
    {
        var file = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read | FileShare.Delete, 1,
            FileOptions.Asynchronous | FileOptions.SequentialScan);
        try
        {
            var header = new byte[Magic.Length + SaltSize];
            await file.ReadExactlyAsync(header, ct);
            if (!header.AsSpan(0, Magic.Length).SequenceEqual(Magic)) throw new CryptographicException("Unknown file format.");
            return new DecryptingStream(file, new AesGcm(FileKey(id, header[Magic.Length..]), TagSize));
        }
        catch
        {
            await file.DisposeAsync();
            throw;
        }
    }

    private byte[] FileKey(Guid id, byte[] salt) => HKDF.DeriveKey(HashAlgorithmName.SHA256, _fileKey, 32, salt, id.ToByteArray());

    private static byte[] Nonce(long index, bool last)
    {
        var nonce = new byte[NonceSize];
        BinaryPrimitives.WriteInt64LittleEndian(nonce, index);
        nonce[^1] = last ? (byte)1 : (byte)0;
        return nonce;
    }

    private sealed class DecryptingStream(FileStream file, AesGcm aes) : Stream
    {
        private readonly byte[] _input = new byte[ChunkSize + TagSize];
        private readonly byte[] _plain = new byte[ChunkSize];
        private int _position, _length;
        private long _index;

        public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken ct = default)
        {
            if (_position == _length)
            {
                if (file.Position == file.Length) return 0;
                var read = await file.ReadAtLeastAsync(_input, _input.Length, throwOnEndOfStream: false, ct);
                if (read < TagSize) throw new CryptographicException("File is truncated.");
                _length = read - TagSize;
                _position = 0;
                aes.Decrypt(Nonce(_index++, file.Position == file.Length), _input.AsSpan(0, _length), _input.AsSpan(_length, TagSize), _plain.AsSpan(0, _length));
            }
            var count = Math.Min(buffer.Length, _length - _position);
            _plain.AsMemory(_position, count).CopyTo(buffer);
            _position += count;
            return count;
        }

        public override Task<int> ReadAsync(byte[] buffer, int offset, int count, CancellationToken ct) => ReadAsync(buffer.AsMemory(offset, count), ct).AsTask();
        public override int Read(byte[] buffer, int offset, int count) => ReadAsync(buffer.AsMemory(offset, count)).AsTask().GetAwaiter().GetResult();

        protected override void Dispose(bool disposing)
        {
            if (disposing) { aes.Dispose(); file.Dispose(); }
            base.Dispose(disposing);
        }

        public override bool CanRead => true;
        public override bool CanSeek => false;
        public override bool CanWrite => false;
        public override long Length => throw new NotSupportedException();
        public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }
        public override void Flush() { }
        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
        public override void SetLength(long value) => throw new NotSupportedException();
        public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
    }
}

/// <summary>The server is not configured correctly. The message is safe to show and tells the owner what to fix.</summary>
public sealed class SetupException(string message, Exception? inner = null) : Exception(message, inner);
