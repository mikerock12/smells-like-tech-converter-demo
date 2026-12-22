using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace SmellsLikeTech.Converter.Core.CloudSync;

public static class CloudSyncConstants
{
    public const int ProtocolVersion = 1;
    public const int MinSupportedProtocol = 1;
    public const string DriveNamespaceProd = "slt-converter-v1";
    public const string DriveNamespaceStaging = "slt-converter-staging-v1";
    public const string DriveObjectPrefix = "SLTC1";
    public const int TrashRetentionDays = 90;
    public const long TrashRetentionMs = 90L * 24 * 60 * 60 * 1000;
    public const int DefaultVersionHistoryDays = 30;
    public const int ResumableChunkGranularityBytes = 256 * 1024;
    public const int DefaultChunkSizeBytes = 16 * 1024 * 1024;

    public static readonly string[] LocalOnlySettingPrefixes =
    [
        "local.", "device.", "license.", "entitlement.", "store.",
        "auth.", "token.", "secret.", "cache.", "model.path.",
        "model.installed.", "hardware.", "audio.device.", "window.bounds.", "path.",
    ];

    public static readonly IReadOnlyDictionary<string, ModuleRegistration> RegisteredModules =
        new Dictionary<string, ModuleRegistration>(StringComparer.Ordinal)
        {
            ["music-studio"] = new("music-studio", 1, ".sltmusic",
                ["audio.multitrack.v1", "audio.stems.6track.v1", "audio.stems.8track.v1", "audio.stems.rock-precision.v1", "audio.timeline.region-edit.v1", "audio.creation.v1"]),
            ["image-editor"] = new("image-editor", 1, ".sltimg",
                ["image.layers.v1", "image.masks.v1", "image.curves.v1", "image.collage.v1", "image.jxl.v1", "image.ai-upscale.v1"]),
            ["video-studio"] = new("video-studio", 1, ".sltvideo",
                ["video.timeline.v1", "video.layers.v1", "video.subtitles.v1", "video.keyframes.v1", "video.openverse.v1"]),
            ["stickers"] = new("stickers", 1, ".sltsticker",
                ["stickers.pack.v1", "stickers.animated.v1", "stickers.audio.v1"]),
            ["audio-restorer"] = new("audio-restorer", 1, ".sltrestore",
                ["audio.restore.v1", "audio.denoise.v1", "audio.dereverb.v1"]),
            ["transcription"] = new("transcription", 1, ".slttranscript",
                ["speech.transcribe.v1", "subtitles.timed.v1"]),
            ["narration-tts"] = new("narration-tts", 1, ".slttts",
                ["speech.tts.kokoro.v1", "speech.tts.script.v1"]),
            ["subtitles"] = new("subtitles", 1, ".sltsubs",
                ["subtitles.srt-vtt.v1", "subtitles.sync.v1"]),
            ["pdf-ocr"] = new("pdf-ocr", 1, ".sltpdf",
                ["pdf.recipe.v1", "ocr.document.v1"]),
            ["converter-recipes"] = new("converter-recipes", 1, ".sltrecipe",
                ["converter.preset.v1", "converter.batch-recipe.v1"]),
        };

    private static readonly Regex ValidKeyRegex = new("^[a-z0-9][a-z0-9._-]{0,127}$", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex SensitiveKeyRegex = new("(password|secret|token|apikey|api_key|privatekey|licensekey|cookie|credential)", RegexOptions.IgnoreCase | RegexOptions.Compiled);

    public static bool IsSettingSyncable(string? key)
    {
        if (string.IsNullOrWhiteSpace(key) || key.Length > 128) return false;
        var lower = key.ToLowerInvariant();
        foreach (var prefix in LocalOnlySettingPrefixes)
            if (lower.StartsWith(prefix, StringComparison.Ordinal)) return false;
        if (SensitiveKeyRegex.IsMatch(lower)) return false;
        return ValidKeyRegex.IsMatch(key);
    }

    public static long ComputeTrashPurgeAfter(long deletedAtServerMs) => checked(deletedAtServerMs + TrashRetentionMs);
    public static bool IsTrashExpired(long purgeAfterMs, long serverNowMs) => serverNowMs >= purgeAfterMs;
}

public sealed record ModuleRegistration(string ModuleId, int SchemaVersion, string NativeExtension, string[] Capabilities);

public sealed record HlcTimestamp(
    [property: JsonPropertyName("wallMs")] long WallMs,
    [property: JsonPropertyName("counter")] int Counter,
    [property: JsonPropertyName("deviceId")] string DeviceId) : IComparable<HlcTimestamp>
{
    public int CompareTo(HlcTimestamp? other)
    {
        if (other is null) return 1;
        var c = WallMs.CompareTo(other.WallMs);
        if (c != 0) return c;
        c = Counter.CompareTo(other.Counter);
        if (c != 0) return c;
        return string.CompareOrdinal(DeviceId, other.DeviceId);
    }

    public static HlcTimestamp Tick(HlcTimestamp? local, long nowMs, string deviceId)
    {
        var prevMs = local?.WallMs ?? 0;
        var prevCounter = local?.Counter ?? 0;
        return nowMs > prevMs ? new(nowMs, 0, deviceId) : new(prevMs, prevCounter + 1, deviceId);
    }
}

public sealed class StateObjectRef
{
    [JsonPropertyName("sha256")] public string Sha256 { get; set; } = "";
    [JsonPropertyName("bytes")] public long Bytes { get; set; }
}

public sealed class AssetChunkRef
{
    [JsonPropertyName("sha256")] public string Sha256 { get; set; } = "";
    [JsonPropertyName("offset")] public long Offset { get; set; }
    [JsonPropertyName("bytes")] public long Bytes { get; set; }
}

public sealed class ProjectAssetRef
{
    [JsonPropertyName("assetId")] public string AssetId { get; set; } = "";
    [JsonPropertyName("sha256")] public string Sha256 { get; set; } = "";
    [JsonPropertyName("bytes")] public long Bytes { get; set; }
    [JsonPropertyName("mime")] public string Mime { get; set; } = "application/octet-stream";
    [JsonPropertyName("role")] public string Role { get; set; } = "";
    [JsonPropertyName("required")] public bool Required { get; set; } = true;
    [JsonPropertyName("originalName"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? OriginalName { get; set; }
    [JsonPropertyName("chunks"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public List<AssetChunkRef>? Chunks { get; set; }
}

public sealed class ProjectManifest
{
    [JsonPropertyName("format")] public string Format { get; set; } = "slt.project";
    [JsonPropertyName("schemaVersion")] public int SchemaVersion { get; set; } = 1;
    [JsonPropertyName("projectId")] public string ProjectId { get; set; } = "";
    [JsonPropertyName("moduleId")] public string ModuleId { get; set; } = "";
    [JsonPropertyName("moduleSchemaVersion")] public int ModuleSchemaVersion { get; set; } = 1;
    [JsonPropertyName("title")] public string Title { get; set; } = "";
    [JsonPropertyName("createdAt")] public string CreatedAt { get; set; } = "";
    [JsonPropertyName("revisionId")] public string RevisionId { get; set; } = "";
    [JsonPropertyName("parents")] public List<string> Parents { get; set; } = [];
    [JsonPropertyName("authorDeviceId")] public string AuthorDeviceId { get; set; } = "";
    [JsonPropertyName("stateObject")] public StateObjectRef StateObject { get; set; } = new();
    [JsonPropertyName("assets")] public List<ProjectAssetRef> Assets { get; set; } = [];
    [JsonPropertyName("requiredCapabilities")] public List<string> RequiredCapabilities { get; set; } = [];
    [JsonPropertyName("optionalCapabilities")] public List<string> OptionalCapabilities { get; set; } = [];
    [JsonPropertyName("extensions")] public JsonObject Extensions { get; set; } = [];
}

public sealed class SettingRecord
{
    [JsonPropertyName("key")] public string Key { get; set; } = "";
    [JsonPropertyName("scope")] public string Scope { get; set; } = "global";
    [JsonPropertyName("moduleId")] public string? ModuleId { get; set; }
    [JsonPropertyName("projectId")] public string? ProjectId { get; set; }
    [JsonPropertyName("value")] public JsonNode? Value { get; set; }
    [JsonPropertyName("schemaVersion")] public int SchemaVersion { get; set; } = 1;
    [JsonPropertyName("hlc")] public HlcTimestamp Hlc { get; set; } = new(0, 0, "");
    [JsonPropertyName("tombstone")] public bool Tombstone { get; set; }
}

public sealed class TrashEntry
{
    [JsonPropertyName("projectId")] public string ProjectId { get; set; } = "";
    [JsonPropertyName("moduleId")] public string ModuleId { get; set; } = "";
    [JsonPropertyName("title")] public string Title { get; set; } = "";
    [JsonPropertyName("lastRevisionId")] public string LastRevisionId { get; set; } = "";
    [JsonPropertyName("deletedAt")] public string DeletedAt { get; set; } = "";
    [JsonPropertyName("deletedAtMs")] public long DeletedAtMs { get; set; }
    [JsonPropertyName("purgeAfter")] public string PurgeAfter { get; set; } = "";
    [JsonPropertyName("purgeAfterMs")] public long PurgeAfterMs { get; set; }
    [JsonPropertyName("lifecycle")] public string Lifecycle { get; set; } = "TRASHED";
    [JsonPropertyName("generation")] public int Generation { get; set; } = 1;
    [JsonPropertyName("estimatedBytes")] public long EstimatedBytes { get; set; }
}

public sealed class TombstoneRecord
{
    [JsonPropertyName("entityId")] public string EntityId { get; set; } = "";
    [JsonPropertyName("entityKind")] public string EntityKind { get; set; } = "project";
    [JsonPropertyName("generation")] public int Generation { get; set; } = 1;
    [JsonPropertyName("sequence")] public long Sequence { get; set; }
    [JsonPropertyName("purgedAt")] public string PurgedAt { get; set; } = "";
}

/// <summary>
/// Canonicalização JSON RFC 8785 (JCS) bit-a-bit compatível com packages/cloud-sync-contracts/canonical.mjs e Kotlin.
/// </summary>
public static class CanonicalJson
{
    public static string Sha256Hex(ReadOnlySpan<byte> data) => Convert.ToHexStringLower(SHA256.HashData(data));
    public static string Sha256Hex(string utf8) => Sha256Hex(Encoding.UTF8.GetBytes(utf8));

    public static string Serialize(JsonNode? node)
    {
        var sb = new StringBuilder();
        WriteNode(sb, node);
        return sb.ToString();
    }

    public static string SerializeObject<T>(T value)
    {
        var node = JsonSerializer.SerializeToNode(value);
        return Serialize(node);
    }

    private static void WriteNode(StringBuilder sb, JsonNode? node)
    {
        if (node is null)
        {
            sb.Append("null");
            return;
        }
        if (node is JsonObject obj)
        {
            sb.Append('{');
            var keys = obj.Select(kv => kv.Key).OrderBy(k => k, StringComparer.Ordinal).ToList();
            for (var i = 0; i < keys.Count; i++)
            {
                if (i > 0) sb.Append(',');
                WriteString(sb, keys[i]);
                sb.Append(':');
                WriteNode(sb, obj[keys[i]]);
            }
            sb.Append('}');
            return;
        }
        if (node is JsonArray arr)
        {
            sb.Append('[');
            for (var i = 0; i < arr.Count; i++)
            {
                if (i > 0) sb.Append(',');
                WriteNode(sb, arr[i]);
            }
            sb.Append(']');
            return;
        }
        if (node is JsonValue val)
        {
            if (val.TryGetValue<bool>(out var b))
            {
                sb.Append(b ? "true" : "false");
                return;
            }
            if (val.TryGetValue<string>(out var s))
            {
                WriteString(sb, s);
                return;
            }
            if (val.TryGetValue<long>(out var l))
            {
                sb.Append(l.ToString(CultureInfo.InvariantCulture));
                return;
            }
            if (val.TryGetValue<double>(out var d))
            {
                if (!double.IsFinite(d)) throw new ArgumentException("Número não finito não permitido em JSON canônico.");
                if (d == 0.0) { sb.Append('0'); return; }
                sb.Append(d.ToString("G17", CultureInfo.InvariantCulture));
                return;
            }
            sb.Append(val.ToJsonString());
        }
    }

    private static void WriteString(StringBuilder sb, string value)
    {
        sb.Append('"');
        foreach (var ch in value)
        {
            switch (ch)
            {
                case '"': sb.Append("\\\""); break;
                case '\\': sb.Append("\\\\"); break;
                case '\b': sb.Append("\\b"); break;
                case '\f': sb.Append("\\f"); break;
                case '\n': sb.Append("\\n"); break;
                case '\r': sb.Append("\\r"); break;
                case '\t': sb.Append("\\t"); break;
                default:
                    if (ch < 0x20) sb.Append($"\\u{(int)ch:x4}");
                    else sb.Append(ch);
                    break;
            }
        }
        sb.Append('"');
    }
}
