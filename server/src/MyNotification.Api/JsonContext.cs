using System.Text.Json.Serialization;
using Microsoft.AspNetCore.Mvc;
using MyNotification.Business;

namespace MyNotification.Api;

[JsonSourceGenerationOptions(System.Text.Json.JsonSerializerDefaults.Web)]
[JsonSerializable(typeof(SyncRequest))]
[JsonSerializable(typeof(SyncResponse))]
[JsonSerializable(typeof(AppVersion))]
[JsonSerializable(typeof(ProblemDetails))]
public partial class JsonContext : JsonSerializerContext;
