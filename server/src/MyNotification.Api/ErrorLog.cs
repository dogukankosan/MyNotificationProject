using System.Diagnostics;
using System.Threading.Channels;
using Microsoft.AspNetCore.Diagnostics;
using MyNotification.Business;
using MyNotification.Data;

namespace MyNotification.Api;

/// <summary>
/// Writes failed requests to dbo.ErrorLog in the background, so logging never slows down or breaks a request.
/// Entries wait in memory while the database is unreachable.
/// </summary>
public sealed class ErrorLog(IServiceProvider services, TimeProvider time, ILogger<ErrorLog> logger) : BackgroundService
{
    private const int BatchSize = 50, MaxText = 8000;
    private const int MaxClientErrorsPerMinute = 30, MaxServerErrorsPerMinute = 60;
    private static readonly TimeSpan RetryDelay = TimeSpan.FromSeconds(15);

    private readonly Channel<ErrorLogEntry> _queue = Channel.CreateBounded<ErrorLogEntry>(
        new BoundedChannelOptions(500) { FullMode = BoundedChannelFullMode.DropWrite, SingleReader = true });
    private readonly Lock _lock = new();
    private long _minute;
    private int _clientErrors, _serverErrors;

    public async Task InvokeAsync(HttpContext context, RequestDelegate next)
    {
        var started = Stopwatch.GetTimestamp();
        await next(context);

        var status = context.Response.StatusCode;
        if (status < 400 || context.RequestAborted.IsCancellationRequested) return;
        // Scanners hit every public address without a key; only a wrong key is worth a row.
        if (status == StatusCodes.Status401Unauthorized && context.Request.Headers.Authorization.Count == 0) return;
        if (!HasRoom(status)) return;

        var error = context.Features.Get<IExceptionHandlerFeature>()?.Error;
        var message = error?.Message ?? status switch
        {
            StatusCodes.Status400BadRequest => "İstek okunamadı, veri bozuk",
            StatusCodes.Status404NotFound => "Bulunamadı",
            StatusCodes.Status401Unauthorized => "API anahtarı yanlış",
            StatusCodes.Status429TooManyRequests => "İstek sınırı aşıldı",
            _ => null,
        };
        // Path only: the query string holds the attachment's file name.
        _queue.Writer.TryWrite(new ErrorLogEntry(
            time.GetUtcNow().UtcDateTime, status, Cut(context.Request.Method, 10)!, Cut(context.Request.Path.Value, 200) ?? "",
            (int)Stopwatch.GetElapsedTime(started).TotalMilliseconds, context.Connection.RemoteIpAddress?.ToString(),
            Cut(message, 1000), status >= 500 ? Cut(error?.ToString(), MaxText) : null));
    }

    /// <summary>Bounded per minute, so an attack cannot fill the database. Server errors have their own share.</summary>
    private bool HasRoom(int status)
    {
        lock (_lock)
        {
            var minute = time.GetUtcNow().ToUnixTimeSeconds() / 60;
            if (minute != _minute) (_minute, _clientErrors, _serverErrors) = (minute, 0, 0);
            return status >= 500 ? _serverErrors++ < MaxServerErrorsPerMinute : _clientErrors++ < MaxClientErrorsPerMinute;
        }
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        var batch = new List<ErrorLogEntry>();
        try
        {
            while (true)
            {
                if (batch.Count == 0) await _queue.Reader.WaitToReadAsync(stoppingToken);
                if (!await TryWriteAsync(batch, stoppingToken)) await Task.Delay(RetryDelay, stoppingToken);
            }
        }
        catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
        {
            // Hosting restarts the site often; what is still waiting gets one last chance.
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(3));
            while ((batch.Count > 0 || _queue.Reader.Count > 0) && await TryWriteAsync(batch, timeout.Token)) { }
        }
    }

    private async Task<bool> TryWriteAsync(List<ErrorLogEntry> batch, CancellationToken ct)
    {
        while (batch.Count < BatchSize && _queue.Reader.TryRead(out var entry)) batch.Add(entry);
        try
        {
            // Resolved here because a missing setting throws, which must not stop the site from starting.
            await services.GetRequiredService<DatabaseSetup>().EnsureReadyAsync(ct);
            await services.GetRequiredService<IErrorLogRepository>().WriteAsync(batch, ct);
            batch.Clear();
            return true;
        }
        catch (Exception e)
        {
            logger.LogWarning(e, "Error log could not be written, {Count} entries waiting", batch.Count);
            return false;
        }
    }

    private static string? Cut(string? text, int length) => text?.Length > length ? text[..length] : text;
}
