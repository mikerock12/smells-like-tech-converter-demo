using System.Collections.Concurrent;
using SmellsLikeTech.Converter.Core.Player;

namespace SmellsLikeTech.Converter.Bridge.Hosting;

/// <summary>Sessões limitadas do protocolo do Player na ponte pareada.</summary>
public sealed class PlayerBridgeSessions : IDisposable
{
    private sealed record Entry(PlayerProtocol Protocol, DateTime LastUse);
    private readonly ConcurrentDictionary<string, Entry> sessions = new();

    public string Execute(string request)
    {
        using var json = System.Text.Json.JsonDocument.Parse(request);
        var id = json.RootElement.GetProperty("session_id").GetString();
        if (string.IsNullOrWhiteSpace(id) || id.Length > 128) throw new InvalidDataException("Sessão inválida.");
        var now = DateTime.UtcNow;
        foreach (var stale in sessions.Where(item => now - item.Value.LastUse > TimeSpan.FromMinutes(30)).Select(item => item.Key).ToArray())
            if (sessions.TryRemove(stale, out var removed)) removed.Protocol.Dispose();
        var entry = sessions.GetOrAdd(id, key =>
        {
            if (sessions.Count >= 32) throw new InvalidDataException("Há sessões demais na ponte.");
            return new Entry(new PlayerProtocol(), now);
        });
        lock (entry.Protocol)
        {
            var response = entry.Protocol.Execute(request);
            sessions[id] = entry with { LastUse = now };
            return response;
        }
    }

    public void Dispose()
    {
        foreach (var entry in sessions.Values) entry.Protocol.Dispose();
        sessions.Clear();
    }
}
