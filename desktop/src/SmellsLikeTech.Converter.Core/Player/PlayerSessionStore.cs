using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace SmellsLikeTech.Converter.Core.Player;

public sealed record PlayerSelectionRange(long StartUs, long EndUs)
{
    public bool IsValid => StartUs >= 0 && EndUs > StartUs;

    public (double StartSeconds, double EndSeconds)? ClampToDuration(double durationSeconds)
    {
        if (!IsValid || !double.IsFinite(durationSeconds) || durationSeconds <= 0) return null;
        var start = Math.Clamp(StartUs / 1_000_000.0, 0, durationSeconds);
        var end = Math.Clamp(EndUs / 1_000_000.0, 0, durationSeconds);
        return start < end ? (start, end) : null;
    }
}

public sealed record PlayerPreferences(
    double Volume = 1.0,
    double Tempo = 1.0,
    double PitchSemitones = 0.0,
    string PitchMode = "preserve",
    bool Repeat = false,
    bool Shuffle = false);

public sealed record PlayerQueueDescriptor(
    string Label,
    string MediaKind = "unknown",
    long? DurationUs = null);

public sealed record PlayerPlaylist(
    string Id,
    string Name,
    IReadOnlyList<PlayerQueueDescriptor> Items,
    long UpdatedAtMs);

public sealed record PlayerSessionSnapshot(
    IReadOnlyList<string> LocalQueuePaths,
    IReadOnlyList<PlayerQueueDescriptor> Queue,
    int ActiveIndex,
    long PositionUs,
    IReadOnlyDictionary<string, string> Tracks,
    PlayerSelectionRange? Selection,
    long UpdatedAtMs);

public sealed record PlayerStateFile(
    string Schema,
    bool CloudBackupEnabled,
    PlayerPreferences Preferences,
    IReadOnlyList<PlayerPlaylist> Playlists,
    PlayerSessionSnapshot Session)
{
    public static PlayerStateFile Default() => new(
        PlayerSessionStore.Schema,
        false,
        new PlayerPreferences(),
        [],
        new PlayerSessionSnapshot([], [], 0, 0, new Dictionary<string, string>(StringComparer.Ordinal), null, 0));
}

public sealed class PlayerSessionStore
{
    public const string Schema = "slt.player.session.v1";
    public const string CloudModuleId = "player";
    public const string KeyPreferences = "player.preferences";
    public const string KeyPlaylists = "player.playlists";
    public const string KeySession = "player.session";

    private static readonly Regex ValidId = new("^[A-Za-z0-9_-]{1,96}$", RegexOptions.CultureInvariant);
    private static readonly Regex ForbiddenUriOrPath = new(
        @"(?:[a-z][a-z0-9+.-]*://|^[a-zA-Z]:[\\/]|^\\\\|^/(?:Users|home|storage|data|sdcard|mnt|var|tmp|etc)/|^data:)",
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static readonly Regex ForbiddenModelExt = new(
        @"\.(?:gguf|onnx|safetensors|bin|ckpt|pt|pth)$",
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static readonly Regex ForbiddenCloudPayload = new(
        @"(?:file://|content://|https?://|blob:|data:|[a-zA-Z]:\\\\|[a-zA-Z]:\\|/Users/|/storage/emulated/|\.gguf\b|\.onnx\b)",
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static readonly HashSet<string> ValidKinds = ["audio", "video", "image", "document", "text", "unknown"];

    private readonly string filePath;

    public PlayerSessionStore(string rootDirectory)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(rootDirectory);
        filePath = Path.Combine(rootDirectory, "session.json");
    }

    public static bool IsSafePath(string? path)
    {
        if (string.IsNullOrWhiteSpace(path) || path.Length > 32767) return false;
        if (path.StartsWith(@"\\.\", StringComparison.Ordinal)) return false;
        if (!Path.IsPathFullyQualified(path)) return false;
        var driveColon = path.StartsWith(@"\\?\", StringComparison.Ordinal) ? 5 : 1;
        var colon = path.IndexOf(':');
        if (colon >= 0 && (colon != driveColon || path.IndexOf(':', colon + 1) >= 0)) return false;
        return true;
    }

    public static string SanitizeLabel(string? raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return "item";
        var trimmed = raw.Trim();
        var withoutScheme = Regex.Replace(trimmed, @"^[a-z][a-z0-9+.-]*://[^/]*/?", "", RegexOptions.IgnoreCase);
        var parts = withoutScheme.Split(['/', '\\'], StringSplitOptions.RemoveEmptyEntries);
        var baseName = parts.Length > 0 ? parts[^1] : "item";
        var clean = new string(baseName.Where(c => !char.IsControl(c)).Take(120).ToArray()).Trim();
        if (clean.Length == 0 || ForbiddenUriOrPath.IsMatch(clean) || ForbiddenModelExt.IsMatch(clean))
            return "item";
        return clean;
    }

    public static string InferMediaKind(string? name)
    {
        var ext = Path.GetExtension(name ?? "").TrimStart('.').ToLowerInvariant();
        return ext switch
        {
            "mp3" or "wav" or "flac" or "ogg" or "opus" or "m4a" or "aac" or "aiff" => "audio",
            "mp4" or "webm" or "mkv" or "mov" or "avi" or "m4v" => "video",
            "png" or "jpg" or "jpeg" or "webp" or "gif" or "avif" or "heic" or "heif" or "jxl" or "tif" or "tiff" or "psd" or "dng" or "svg" => "image",
            "pdf" or "docx" or "odt" or "xlsx" or "ods" or "pptx" or "odp" or "epub" or "rtf" => "document",
            "txt" or "md" or "json" or "csv" or "tsv" or "srt" or "vtt" or "ass" or "ssa" or "ttml" or "xml" or "yaml" or "yml" or "toml" or "ini" or "log" => "text",
            _ => "unknown",
        };
    }

    public static PlayerPreferences SanitizePreferences(PlayerPreferences? raw)
    {
        if (raw is null) return new PlayerPreferences();
        var mode = raw.PitchMode is "preserve" or "follow" or "independent" ? raw.PitchMode : "preserve";
        return new PlayerPreferences(
            double.IsFinite(raw.Volume) ? Math.Clamp(raw.Volume, 0, 1) : 1.0,
            double.IsFinite(raw.Tempo) ? Math.Clamp(raw.Tempo, 0.25, 4.0) : 1.0,
            double.IsFinite(raw.PitchSemitones) ? Math.Clamp(raw.PitchSemitones, -12, 12) : 0.0,
            mode,
            raw.Repeat,
            raw.Shuffle);
    }

    public static Dictionary<string, string> SanitizeTracks(IReadOnlyDictionary<string, string>? raw)
    {
        var result = new Dictionary<string, string>(StringComparer.Ordinal);
        if (raw is null) return result;
        foreach (var (key, value) in raw)
        {
            if (key is "audio" or "video" or "subtitle" && !string.IsNullOrWhiteSpace(value) && ValidId.IsMatch(value) && !ForbiddenUriOrPath.IsMatch(value))
                result[key] = value;
        }
        return result;
    }

    public static PlayerStateFile Sanitize(PlayerStateFile? state)
    {
        if (state is null) return PlayerStateFile.Default();
        var prefs = SanitizePreferences(state.Preferences);
        var playlists = (state.Playlists ?? [])
            .Take(32)
            .Select((pl, idx) => new PlayerPlaylist(
                !string.IsNullOrWhiteSpace(pl.Id) && ValidId.IsMatch(pl.Id) ? pl.Id : $"pl-{idx + 1}",
                SanitizeLabel(pl.Name),
                (pl.Items ?? []).Take(200).Select(item => new PlayerQueueDescriptor(
                    SanitizeLabel(item.Label),
                    ValidKinds.Contains(item.MediaKind) ? item.MediaKind : "unknown",
                    item.DurationUs is >= 0 ? item.DurationUs : null)).ToList(),
                Math.Max(0, pl.UpdatedAtMs)))
            .ToList();
        var localPaths = (state.Session?.LocalQueuePaths ?? [])
            .Where(IsSafePath)
            .Take(200)
            .ToList();
        var queue = (state.Session?.Queue is { Count: > 0 } q
            ? q.Take(200).Select(item => new PlayerQueueDescriptor(
                SanitizeLabel(item.Label),
                ValidKinds.Contains(item.MediaKind) ? item.MediaKind : InferMediaKind(item.Label),
                item.DurationUs is >= 0 ? item.DurationUs : null)).ToList()
            : localPaths.Select(p => new PlayerQueueDescriptor(SanitizeLabel(p), InferMediaKind(p))).ToList());
        var maxIdx = Math.Max(0, Math.Max(localPaths.Count, queue.Count) - 1);
        var activeIndex = Math.Clamp(state.Session?.ActiveIndex ?? 0, 0, maxIdx);
        var pos = Math.Clamp(state.Session?.PositionUs ?? 0, 0, TimeSpan.MaxValue.Ticks / 10);
        var sel = state.Session?.Selection is { IsValid: true } validSel ? validSel : null;
        return new PlayerStateFile(
            Schema,
            state.CloudBackupEnabled,
            prefs,
            playlists,
            new PlayerSessionSnapshot(
                localPaths,
                queue,
                activeIndex,
                pos,
                SanitizeTracks(state.Session?.Tracks),
                sel,
                Math.Max(0, state.Session?.UpdatedAtMs ?? 0)));
    }

    public PlayerStateFile Load()
    {
        if (!File.Exists(filePath)) return PlayerStateFile.Default();
        try
        {
            if (new FileInfo(filePath).Length > 4 * 1024 * 1024) return PlayerStateFile.Default();
            var raw = File.ReadAllText(filePath);
            var parsed = JsonSerializer.Deserialize<PlayerStateFile>(raw);
            return Sanitize(parsed);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or JsonException)
        {
            return PlayerStateFile.Default();
        }
    }

    public PlayerStateFile Save(PlayerStateFile state)
    {
        var clean = Sanitize(state);
        var dir = Path.GetDirectoryName(filePath)!;
        Directory.CreateDirectory(dir);
        var temp = Path.Combine(dir, $".session-{Guid.NewGuid():N}.tmp");
        try
        {
            File.WriteAllText(temp, JsonSerializer.Serialize(clean));
            File.Move(temp, filePath, overwrite: true);
        }
        finally
        {
            if (File.Exists(temp)) try { File.Delete(temp); } catch (IOException) { }
        }
        return clean;
    }

    /// <summary>Constrói payloads seguros para o SLT Cloud (sem caminhos, URIs, mídia ou modelos).</summary>
    public static (JsonObject Preferences, JsonArray Playlists, JsonObject Session) BuildCloudPayload(PlayerStateFile state)
    {
        var clean = Sanitize(state);
        var prefObj = new JsonObject
        {
            ["volume"] = clean.Preferences.Volume,
            ["tempo"] = clean.Preferences.Tempo,
            ["pitchSemitones"] = clean.Preferences.PitchSemitones,
            ["pitchMode"] = clean.Preferences.PitchMode,
            ["repeat"] = clean.Preferences.Repeat,
            ["shuffle"] = clean.Preferences.Shuffle,
        };
        var playlistsArr = new JsonArray();
        foreach (var pl in clean.Playlists)
        {
            var itemsArr = new JsonArray();
            foreach (var item in pl.Items)
            {
                var itemObj = new JsonObject { ["label"] = item.Label, ["mediaKind"] = item.MediaKind };
                if (item.DurationUs is long dur) itemObj["durationUs"] = dur;
                itemsArr.Add(itemObj);
            }
            playlistsArr.Add(new JsonObject
            {
                ["id"] = pl.Id,
                ["name"] = pl.Name,
                ["items"] = itemsArr,
                ["updatedAtMs"] = pl.UpdatedAtMs,
            });
        }
        var tracksObj = new JsonObject();
        foreach (var (k, v) in clean.Session.Tracks) tracksObj[k] = v;
        var queueArr = new JsonArray();
        foreach (var item in clean.Session.Queue)
        {
            var itemObj = new JsonObject { ["label"] = item.Label, ["mediaKind"] = item.MediaKind };
            if (item.DurationUs is long dur) itemObj["durationUs"] = dur;
            queueArr.Add(itemObj);
        }
        var sessObj = new JsonObject
        {
            ["activeIndex"] = clean.Session.ActiveIndex,
            ["positionUs"] = clean.Session.PositionUs,
            ["tracks"] = tracksObj,
            ["selection"] = clean.Session.Selection is { IsValid: true } s
                ? new JsonObject { ["startUs"] = s.StartUs, ["endUs"] = s.EndUs }
                : null,
            ["queue"] = queueArr,
            ["updatedAtMs"] = clean.Session.UpdatedAtMs,
        };
        var probe = new JsonObject
        {
            ["preferences"] = prefObj.DeepClone(),
            ["playlists"] = playlistsArr.DeepClone(),
            ["session"] = sessObj.DeepClone(),
        };
        AssertCloudPayloadSafe(probe);
        return (prefObj, playlistsArr, sessObj);
    }

    public static void AssertCloudPayloadSafe(JsonNode payload)
    {
        var json = payload.ToJsonString();
        if (json.Length > 64 * 1024) throw new PlayerHandoffException("ResourceLimit");
        if (ForbiddenCloudPayload.IsMatch(json)) throw new PlayerHandoffException("PermissionDenied");
    }

    public static PlayerStateFile ApplyCloudPayload(PlayerStateFile current, JsonNode? prefNode, JsonNode? playlistsNode, JsonNode? sessionNode)
    {
        var prefs = current.Preferences;
        if (prefNode is JsonObject p)
        {
            prefs = SanitizePreferences(new PlayerPreferences(
                p["volume"]?.GetValue<double>() ?? prefs.Volume,
                p["tempo"]?.GetValue<double>() ?? prefs.Tempo,
                p["pitchSemitones"]?.GetValue<double>() ?? prefs.PitchSemitones,
                p["pitchMode"]?.GetValue<string>() ?? prefs.PitchMode,
                p["repeat"]?.GetValue<bool>() ?? prefs.Repeat,
                p["shuffle"]?.GetValue<bool>() ?? prefs.Shuffle));
        }
        var playlists = current.Playlists;
        if (playlistsNode is JsonArray arr)
        {
            var list = new List<PlayerPlaylist>();
            foreach (var entry in arr.OfType<JsonObject>().Take(32))
            {
                var items = (entry["items"] as JsonArray)?.OfType<JsonObject>().Take(200)
                    .Select(it => new PlayerQueueDescriptor(
                        SanitizeLabel(it["label"]?.GetValue<string>()),
                        it["mediaKind"]?.GetValue<string>() ?? "unknown",
                        it["durationUs"] is JsonValue dv && dv.TryGetValue<long>(out var d) ? d : null))
                    .ToList() ?? [];
                list.Add(new PlayerPlaylist(
                    entry["id"]?.GetValue<string>() ?? $"pl-{list.Count + 1}",
                    SanitizeLabel(entry["name"]?.GetValue<string>()),
                    items,
                    entry["updatedAtMs"] is JsonValue uv && uv.TryGetValue<long>(out var u) ? u : 0));
            }
            playlists = list;
        }
        var session = current.Session;
        if (sessionNode is JsonObject s)
        {
            var tracks = new Dictionary<string, string>(StringComparer.Ordinal);
            if (s["tracks"] is JsonObject tr)
            {
                foreach (var pair in tr)
                    if (pair.Value is JsonValue tv && tv.TryGetValue<string>(out var val)) tracks[pair.Key] = val;
            }
            PlayerSelectionRange? sel = null;
            if (s["selection"] is JsonObject so &&
                so["startUs"] is JsonValue sv && sv.TryGetValue<long>(out var su) &&
                so["endUs"] is JsonValue ev && ev.TryGetValue<long>(out var eu) &&
                eu > su)
            {
                sel = new PlayerSelectionRange(su, eu);
            }
            var queue = (s["queue"] as JsonArray)?.OfType<JsonObject>().Take(200)
                .Select(it => new PlayerQueueDescriptor(
                    SanitizeLabel(it["label"]?.GetValue<string>()),
                    it["mediaKind"]?.GetValue<string>() ?? "unknown",
                    it["durationUs"] is JsonValue dv && dv.TryGetValue<long>(out var d) ? d : null))
                .ToList() ?? current.Session.Queue.ToList();
            session = new PlayerSessionSnapshot(
                current.Session.LocalQueuePaths,
                queue,
                s["activeIndex"] is JsonValue av && av.TryGetValue<int>(out var ai) ? ai : current.Session.ActiveIndex,
                s["positionUs"] is JsonValue pv && pv.TryGetValue<long>(out var pu) ? pu : current.Session.PositionUs,
                SanitizeTracks(tracks),
                sel,
                s["updatedAtMs"] is JsonValue uv && uv.TryGetValue<long>(out var u) ? u : current.Session.UpdatedAtMs);
        }
        return Sanitize(new PlayerStateFile(Schema, current.CloudBackupEnabled, prefs, playlists, session));
    }
}
