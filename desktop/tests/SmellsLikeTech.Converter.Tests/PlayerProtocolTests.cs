using System.Net;
using System.Text.Json;
using SmellsLikeTech.Converter.Core.Player;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class PlayerProtocolTests
{
    private static string Fixture()
    {
        for (var dir = new DirectoryInfo(AppContext.BaseDirectory); dir is not null; dir = dir.Parent)
        {
            var path = Path.Combine(dir.FullName, "packages", "player-contracts", "fixtures", "slt-player-v1.json");
            if (File.Exists(path)) return path;
        }
        throw new FileNotFoundException("packages/player-contracts/fixtures/slt-player-v1.json");
    }

    private static void Subset(JsonElement actual, JsonElement expected, string path = "resposta")
    {
        if (expected.ValueKind == JsonValueKind.Object)
        {
            Assert.Equal(JsonValueKind.Object, actual.ValueKind);
            foreach (var property in expected.EnumerateObject())
            {
                Assert.True(actual.TryGetProperty(property.Name, out var value), $"{path}.{property.Name} ausente");
                Subset(value, property.Value, $"{path}.{property.Name}");
            }
        }
        else Assert.True(JsonElement.DeepEquals(actual, expected), path);
    }

    [Fact]
    public void Native_Core_Runs_Shared_Contract()
    {
        using var json = JsonDocument.Parse(File.ReadAllText(Fixture()));
        using var protocol = new PlayerProtocol();
        foreach (var step in json.RootElement.GetProperty("steps").EnumerateArray())
        {
            var request = step.GetProperty("request");
            using var response = JsonDocument.Parse(protocol.Execute(request.GetRawText()));
            Assert.Equal("slt.player.v1", response.RootElement.GetProperty("schema").GetString());
            Assert.Equal(request.GetProperty("request_id").GetString(), response.RootElement.GetProperty("request_id").GetString());
            Subset(response.RootElement, step.GetProperty("expect"));
        }
        using var capabilities = JsonDocument.Parse(PlayerProtocol.Capabilities(2, 3));
        Assert.Equal("android", capabilities.RootElement.GetProperty("platform").GetString());
    }

    [Theory]
    [InlineData("https://example.com/midia.jxl", true)]
    [InlineData("http://8.8.8.8/midia", true)]
    [InlineData("file:///tmp/midia", false)]
    [InlineData("http://127.0.0.1/midia", false)]
    [InlineData("http://[::1]/midia", false)]
    [InlineData("http://[::ffff:192.168.0.1]/midia", false)]
    [InlineData("http://192.168.0.1/midia", false)]
    [InlineData("http://localhost/midia", false)]
    [InlineData("https://user:pass@example.com/midia", false)]
    public void Remote_Policy_Rejects_Private_And_Local_Sources(string url, bool accepted)
    {
        if (accepted) Assert.Equal(new Uri(url), PlayerRemoteSource.Validate(url));
        else Assert.Throws<PlayerRemoteException>(() => PlayerRemoteSource.Validate(url));
    }

    [Fact]
    public void Remote_Policy_Checks_Every_IP_Form()
    {
        Assert.True(PlayerRemoteSource.IsPublicIp(IPAddress.Parse("1.1.1.1")));
        Assert.False(PlayerRemoteSource.IsPublicIp(IPAddress.Parse("100.64.0.1")));
        Assert.False(PlayerRemoteSource.IsPublicIp(IPAddress.Parse("fc00::1")));
        Assert.False(PlayerRemoteSource.IsPublicIp(IPAddress.Parse("fe80::1")));
        Assert.False(PlayerRemoteSource.IsPublicIp(IPAddress.Parse("::ffff:127.0.0.1")));
    }

    [Fact]
    public void Diagnostics_Are_Local_And_Sanitized()
    {
        var metrics = new PlayerLocalMetrics();
        metrics.BeginOpen();
        metrics.FinishOpen();
        metrics.BeginSeek();
        metrics.FinishSeek();
        metrics.Update(3, 4096, 8192);
        var diagnostic = metrics.Diagnostic();
        Assert.Contains("slt.player.diagnostics.v1", diagnostic);
        Assert.Contains("dropped_frames", diagnostic);
        Assert.DoesNotContain("http", diagnostic);
        Assert.DoesNotContain(":\\", diagnostic);
    }
}
