using System.Net;
using Xunit;
using GameDesk.Cyber.Manager.Presentation;
using GameDesk.Cyber.Manager.Services;

namespace GameDesk.Cyber.Server.Tests;

public sealed class ManagerConnectionStateTests
{
    [Theory]
    [InlineData(HttpStatusCode.BadRequest)]
    [InlineData(HttpStatusCode.Unauthorized)]
    [InlineData(HttpStatusCode.InternalServerError)]
    public void HttpResponseFailuresDoNotMarkServerAsDisconnected(HttpStatusCode statusCode)
    {
        var exception = new CyberApiException(statusCode, "server-error", "response detail", null);

        Assert.False(ArabicErrors.IsConnectionFailure(exception));
    }

    [Fact]
    public void TransportFailureMarksServerAsDisconnected()
    {
        Assert.True(ArabicErrors.IsConnectionFailure(new HttpRequestException("Connection refused.")));
    }

    [Fact]
    public void RequestTimeoutMarksServerAsDisconnected()
    {
        Assert.True(ArabicErrors.IsConnectionFailure(new TaskCanceledException("Request timed out.")));
    }
}
