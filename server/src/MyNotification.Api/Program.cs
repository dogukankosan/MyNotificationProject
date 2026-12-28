using System.Globalization;
using System.Threading.RateLimiting;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.HttpOverrides;
using Microsoft.AspNetCore.Http.Features;
using MyNotification.Api;
using MyNotification.Business;
using MyNotification.Data;

// Library messages in Turkish on a foreign server. Only the UI culture: the formatting culture would change how text is compared.
CultureInfo.DefaultThreadCurrentUICulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo("tr-TR");

var builder = WebApplication.CreateBuilder(new WebApplicationOptions
{
    Args = args,
    // A Windows service starts in System32; config and relative paths must resolve next to the exe.
    ContentRootPath = Microsoft.Extensions.Hosting.WindowsServices.WindowsServiceHelpers.IsWindowsService()
        ? AppContext.BaseDirectory : null,
});
builder.Host.UseWindowsService();
builder.WebHost.ConfigureKestrel(k =>
{
    k.AddServerHeader = false;
    k.Limits.MaxRequestBodySize = 4 * 1024 * 1024;
});

var services = builder.Services;
// Same limit when hosted in IIS, where the Kestrel settings above do not apply.
services.Configure<IISServerOptions>(o => o.MaxRequestBodySize = 4 * 1024 * 1024);
services.AddSingleton(TimeProvider.System);
services.AddSingleton(sp => new Db(sp.GetRequiredService<IConfiguration>().GetConnectionString("Default")
    is { Length: > 0 } text ? text : throw new SetupException("ConnectionStrings:Default ayarı yok. appsettings.Production.json dosyasını kontrol et.")));
services.AddSingleton(sp => new Encryption(sp.GetRequiredService<IConfiguration>()["Encryption:Key"]));
services.AddSingleton(sp => new SetupOptions(
    sp.GetRequiredService<IConfiguration>().GetValue("Database:AutoSchema", true), sp.GetRequiredService<IConfiguration>()["Security:ApiKeyHash"]));
services.AddSingleton<DatabaseSetup>();
services.AddSingleton(sp => new AppUpdateService(Path.Combine(sp.GetRequiredService<IHostEnvironment>().ContentRootPath, "app")));
services.AddSingleton<ISyncRepository, SyncRepository>();
services.AddSingleton<IAttachmentRepository, AttachmentRepository>();
services.AddSingleton<IApiKeyRepository, ApiKeyRepository>();
services.AddSingleton(sp =>
{
    var options = sp.GetRequiredService<IConfiguration>().GetSection("Attachments").Get<AttachmentOptions>() ?? new();
    options.RootPath = Path.GetFullPath(options.RootPath, sp.GetRequiredService<IHostEnvironment>().ContentRootPath);
    return options;
});
services.AddSingleton<IErrorLogRepository, ErrorLogRepository>();
services.AddSingleton<ErrorLog>();
services.AddHostedService(sp => sp.GetRequiredService<ErrorLog>());
services.AddSingleton<AttachmentService>();
services.AddSingleton<SyncService>();
services.AddSingleton<ApiKeyService>();

services.ConfigureHttpJsonOptions(o => o.SerializerOptions.TypeInfoResolverChain.Insert(0, JsonContext.Default));
services.AddProblemDetails();
services.AddExceptionHandler<ExceptionHandler>();
services.AddResponseCompression(o => o.EnableForHttps = true);
services.AddAuthentication(ApiKeyAuthenticationHandler.SchemeName)
    .AddScheme<AuthenticationSchemeOptions, ApiKeyAuthenticationHandler>(ApiKeyAuthenticationHandler.SchemeName, null);
services.AddAuthorizationBuilder()
    .SetFallbackPolicy(new Microsoft.AspNetCore.Authorization.AuthorizationPolicyBuilder().RequireAuthenticatedUser().Build());

// Real client IP from a reverse proxy or tunnel on this machine; headers from any other address are ignored.
services.Configure<ForwardedHeadersOptions>(o => o.ForwardedHeaders = ForwardedHeaders.XForwardedFor | ForwardedHeaders.XForwardedProto);
var requestsPerMinute = builder.Configuration.GetValue("Security:RequestsPerMinute", 300);
services.AddRateLimiter(o =>
{
    o.RejectionStatusCode = StatusCodes.Status429TooManyRequests;
    o.GlobalLimiter = PartitionedRateLimiter.Create<HttpContext, string>(c => RateLimitPartition.GetFixedWindowLimiter(
        c.Connection.RemoteIpAddress?.ToString() ?? "unknown",
        _ => new FixedWindowRateLimiterOptions { PermitLimit = requestsPerMinute, Window = TimeSpan.FromMinutes(1) }));
});

var app = builder.Build();

if (args is ["create-key", ..])
{
    await app.Services.GetRequiredService<DatabaseSetup>().EnsureReadyAsync(default);
    var key = await app.Services.GetRequiredService<ApiKeyService>().CreateAsync(args.ElementAtOrDefault(1) ?? "phone", default);
    Console.WriteLine(key);
    return;
}

app.UseForwardedHeaders();
var errorLog = app.Services.GetRequiredService<ErrorLog>();
app.Use(next => context => errorLog.InvokeAsync(context, next));
app.UseExceptionHandler();
if (!app.Environment.IsDevelopment()) app.UseHsts();
app.Use((context, next) =>
{
    context.Response.Headers.XContentTypeOptions = "nosniff";
    context.Response.Headers.CacheControl = "no-store";
    return next();
});
app.UseRateLimiter();
app.UseResponseCompression();
app.Use(async (context, next) =>
{
    // Resolved per request so that a bad setting becomes a readable 503 instead of a process that does not start.
    await context.RequestServices.GetRequiredService<DatabaseSetup>().EnsureReadyAsync(context.RequestAborted);
    await next();
});
app.UseAuthentication();
app.UseAuthorization();

app.MapGet("/health", () => Results.Text("Çalışıyor")).AllowAnonymous();
var api = app.MapGroup("/api");
api.MapGet("/ping", () => Results.NoContent());
api.MapPost("/sync", (SyncRequest request, SyncService sync, CancellationToken ct) => sync.SyncAsync(request, ct));

api.MapPut("/attachments/{id:guid}", async (
    Guid id, Guid taskId, string fileName, long createdAt, HttpRequest request,
    AttachmentService attachments, AttachmentOptions options, CancellationToken ct) =>
{
    // Raised per request and only after authentication, so anonymous callers cannot send large bodies.
    if (request.HttpContext.Features.Get<IHttpMaxRequestBodySizeFeature>() is { IsReadOnly: false } limit)
        limit.MaxRequestBodySize = options.MaxBytes;
    await attachments.SaveAsync(id, taskId, fileName, request.ContentType, createdAt, request.Body, ct);
    return Results.NoContent();
});

api.MapGet("/attachments/{id:guid}", async (Guid id, AttachmentService attachments, HttpResponse response, CancellationToken ct) =>
{
    if (await attachments.OpenAsync(id, ct) is not { } file) return Results.NotFound();
    response.ContentLength = file.Info.SizeBytes;
    return Results.Stream(file.Content, "application/octet-stream", file.Info.FileName);
});

api.MapGet("/app/latest", async (AppUpdateService updates, CancellationToken ct) =>
    await updates.LatestAsync(ct) is { } version ? Results.Ok(version) : Results.NoContent());
api.MapGet("/app/apk", (AppUpdateService updates) => File.Exists(updates.ApkPath)
    ? Results.File(updates.ApkPath, "application/vnd.android.package-archive")
    : Results.NotFound());

app.Run();

public partial class Program;
