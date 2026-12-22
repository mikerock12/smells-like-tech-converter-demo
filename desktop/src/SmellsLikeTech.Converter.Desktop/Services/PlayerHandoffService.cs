using System.Text.Json.Nodes;
using SmellsLikeTech.Converter.Core.Player;

namespace SmellsLikeTech.Converter.Desktop.Services;

public sealed record PlayerHandoffEnvelope(
    string HandoffId,
    string FilePath,
    string Target,
    string MediaKind,
    long PositionUs,
    PlayerSelectionRange? Selection,
    IReadOnlyDictionary<string, string> Tracks,
    JsonObject Contract);

public sealed record PlayerPausedSession(
    IReadOnlyList<string> QueuePaths,
    string? ActivePath,
    long PositionUs,
    IReadOnlyDictionary<string, string> Tracks,
    PlayerSelectionRange? Selection,
    DateTimeOffset ExpiresAt);

/// <summary>
/// Coordena os leases versionados `slt.player.handoff.v1` entre o SLT Player e os destinos
/// (Estúdio de Vídeo, Criação Musical, Editor de Imagem, Converter e retorno à fila do Player),
/// além de persistir fila/posição/trilhas localmente.
/// </summary>
public static class PlayerHandoffService
{
    private static readonly object Gate = new();
    private static readonly PlayerHandoffRegistry Registry = new();
    private static (string Id, string Target, PlayerHandoffEnvelope Envelope)? pending;
    private static PlayerPausedSession? paused;

    public static string Offer(
        string target,
        string filePath,
        string mediaKind,
        long positionUs = 0,
        PlayerSelectionRange? selection = null,
        IReadOnlyDictionary<string, string>? tracks = null,
        string? returnSessionId = null,
        double tempo = 1.0,
        double pitchSemitones = 0.0,
        string pitchMode = "preserve")
    {
        if (string.IsNullOrWhiteSpace(filePath))
            throw new PlayerHandoffException("InvalidHandoff");

        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var handoffId = $"handoff-{Guid.NewGuid():N}";
        var assetId = $"asset-{Guid.NewGuid():N}";
        var sessionId = !string.IsNullOrWhiteSpace(returnSessionId) ? returnSessionId : $"session-{Guid.NewGuid():N}";
        var safeTracks = PlayerSessionStore.SanitizeTracks(tracks);
        var tracksJson = new JsonObject();
        foreach (var (k, v) in safeTracks) tracksJson[k] = v;

        var validRange = selection is { IsValid: true } r ? r : null;
        var contract = new JsonObject
        {
            ["schema"] = PlayerHandoff.Schema,
            ["handoff_id"] = handoffId,
            ["asset_id"] = assetId,
            ["source_kind"] = "windows-file",
            ["media_kind"] = mediaKind is "audio" or "video" or "image" or "document" or "text" ? mediaKind : "document",
            ["target"] = target,
            ["position_us"] = Math.Max(0, positionUs),
            ["selection"] = validRange is null ? null : new JsonObject
            {
                ["start_us"] = validRange.StartUs,
                ["end_us"] = validRange.EndUs,
            },
            ["tracks"] = tracksJson,
            ["preview_settings"] = new JsonObject
            {
                ["tempo"] = Math.Clamp(tempo, 0.25, 4.0),
                ["pitch_semitones"] = Math.Clamp(pitchSemitones, -12.0, 12.0),
                ["pitch_mode"] = pitchMode is "preserve" or "follow" or "independent" ? pitchMode : "preserve",
            },
            ["apply_preview_settings"] = false,
            ["subtitle_asset_ids"] = new JsonArray(),
            ["return_session_id"] = sessionId,
            ["expires_at_ms"] = nowMs + 60_000,
        };

        lock (Gate)
        {
            var response = Registry.Offer(contract, nowMs);
            if (response["error"] is JsonObject err)
                throw new PlayerHandoffException(err["code"]?.GetValue<string>() ?? "InvalidHandoff");

            var envelope = new PlayerHandoffEnvelope(
                handoffId,
                filePath,
                target,
                contract["media_kind"]!.GetValue<string>(),
                Math.Max(0, positionUs),
                validRange,
                safeTracks,
                (JsonObject)response["handoff"]!.DeepClone());
            pending = (handoffId, target, envelope);
            return handoffId;
        }
    }

    public static string OfferReturnToPlayer(string outputPath, string? mediaKind = null)
    {
        var kind = mediaKind ?? PlayerSessionStore.InferMediaKind(outputPath);
        if (kind == "unknown") kind = "document";
        return Offer("player", outputPath, kind);
    }

    public static PlayerHandoffEnvelope? Take(string target)
    {
        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        lock (Gate)
        {
            if (pending is not { } current || !string.Equals(current.Target, target, StringComparison.Ordinal))
                return null;

            var response = Registry.Take(current.Id, target, nowMs);
            if (response["error"] is JsonObject err)
            {
                var code = err["code"]?.GetValue<string>();
                if (code != "PermissionDenied") pending = null;
                return null;
            }

            pending = null;
            return current.Envelope;
        }
    }

    public static bool RevokePending()
    {
        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        lock (Gate)
        {
            if (pending is not { } current) return false;
            var response = Registry.Revoke(current.Id, nowMs);
            pending = null;
            return response["error"] is null;
        }
    }

    public static void RememberSession(
        IReadOnlyList<string> queuePaths,
        string? activePath,
        long positionUs,
        IReadOnlyDictionary<string, string>? tracks,
        PlayerSelectionRange? selection)
    {
        var list = queuePaths.Where(p => !string.IsNullOrWhiteSpace(p)).Distinct(StringComparer.OrdinalIgnoreCase).Take(200).ToList();
        if (!string.IsNullOrWhiteSpace(activePath) && !list.Contains(activePath, StringComparer.OrdinalIgnoreCase))
            list.Add(activePath);
        lock (Gate)
        {
            paused = new PlayerPausedSession(
                list,
                activePath,
                Math.Max(0, positionUs),
                PlayerSessionStore.SanitizeTracks(tracks),
                selection is { IsValid: true } r ? r : null,
                DateTimeOffset.UtcNow.AddMinutes(30));
        }
    }

    public static PlayerPausedSession? ResumeSession()
    {
        lock (Gate)
        {
            var current = paused;
            paused = null;
            return current is not null && current.ExpiresAt > DateTimeOffset.UtcNow ? current : null;
        }
    }
}
