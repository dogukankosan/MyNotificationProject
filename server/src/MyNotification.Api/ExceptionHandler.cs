using Microsoft.AspNetCore.Diagnostics;
using Microsoft.AspNetCore.Http.HttpResults;
using MyNotification.Business;

namespace MyNotification.Api;

/// <summary>Maps business errors to status codes. Anything else stays a generic 500 without details.</summary>
public sealed class ExceptionHandler(ILogger<ExceptionHandler> logger) : IExceptionHandler
{
    public async ValueTask<bool> TryHandleAsync(HttpContext context, Exception exception, CancellationToken ct)
    {
        int? status = exception switch
        {
            ValidationException => StatusCodes.Status400BadRequest,
            TaskNotFoundException => StatusCodes.Status409Conflict,
            FileTooLargeException => StatusCodes.Status413PayloadTooLarge,
            SetupException => StatusCodes.Status503ServiceUnavailable,
            BadHttpRequestException bad => bad.StatusCode,
            _ => null,
        };
        if (status is null) return false;
        if (exception is SetupException) logger.LogError(exception, "Server is not ready");
        ProblemHttpResult problem = TypedResults.Problem(exception.Message, statusCode: status);
        await problem.ExecuteAsync(context);
        return true;
    }
}
