using System.Runtime.InteropServices;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace SmellsLikeTech.Converter.Core.Player;

public sealed class PlayerHandoffException(string code) : Exception(code)
{
    public string Code { get; } = code;
}

public static class PlayerHandoff
{
    public const string Schema = "slt.player.handoff.v1";
    public const int MaxBytes = 32 * 1024;
    public const long MaxTtlMs = 24 * 60 * 60 * 1000;
    private static readonly Regex Id = new("^[A-Za-z0-9_-]{8,96}$", RegexOptions.CultureInvariant);
    private static readonly string[] Fields = ["schema", "handoff_id", "asset_id", "source_kind", "media_kind", "target", "position_us", "selection", "tracks", "preview_settings", "apply_preview_settings", "subtitle_asset_ids", "return_session_id", "expires_at_ms"];
    private static readonly string[] Sources = ["local-token", "browser-file", "content-uri", "windows-file"];
    private static readonly string[] Media = ["audio", "video", "image", "document", "text"];
    private static readonly string[] Targets = ["player", "converter", "image-editor", "video-studio", "music-studio"];

    private static void Require(bool condition, string code = "InvalidHandoff")
    {
        if (!condition) throw new PlayerHandoffException(code);
    }
    private static bool Keys(JsonObject value, string[] allowed, bool selection = false) =>
        value.Select(pair => pair.Key).All(allowed.Contains) && allowed.Where(key => !selection || key != "selection").All(value.ContainsKey);
    private static string Text(JsonObject value, string key) =>
        value[key] is JsonValue item && item.TryGetValue<string>(out var text) ? text : "";
    private static ulong Integer(JsonObject value, string key)
    {
        if (value[key] is JsonValue item)
        {
            if (item.TryGetValue<ulong>(out var u64) && u64 <= 9007199254740991) return u64;
            if (item.TryGetValue<long>(out var i64) && i64 >= 0 && i64 <= 9007199254740991) return (ulong)i64;
            if (item.TryGetValue<int>(out var i32) && i32 >= 0) return (ulong)i32;
        }
        throw new PlayerHandoffException("InvalidHandoff");
    }
    private static double Number(JsonObject value, string key)
    {
        if (value[key] is JsonValue item)
        {
            if (item.TryGetValue<double>(out var f64) && double.IsFinite(f64)) return f64;
            if (item.TryGetValue<long>(out var i64)) return i64;
            if (item.TryGetValue<int>(out var i32)) return i32;
        }
        throw new PlayerHandoffException("InvalidHandoff");
    }

    public static JsonObject Validate(JsonObject value, long nowMs)
    {
        Require(Keys(value, Fields, true));
        Require(Text(value, "schema") == Schema && Id.IsMatch(Text(value, "handoff_id")) && Id.IsMatch(Text(value, "asset_id")) && Id.IsMatch(Text(value, "return_session_id")));
        Require(Sources.Contains(Text(value, "source_kind")) && Media.Contains(Text(value, "media_kind")) && Targets.Contains(Text(value, "target")));
        Integer(value, "position_us");
        Require(value["apply_preview_settings"] is JsonValue apply && apply.TryGetValue<bool>(out _));
        var tracks = value["tracks"] as JsonObject;
        Require(tracks is not null && tracks.Count <= 8 && tracks.All(pair => pair.Key is "audio" or "video" or "subtitle" && pair.Value is JsonValue id && id.TryGetValue<string>(out var text) && Id.IsMatch(text)));
        var subtitles = value["subtitle_asset_ids"] as JsonArray;
        Require(subtitles is not null && subtitles.Count <= 8 && subtitles.All(id => id is JsonValue item && item.TryGetValue<string>(out var text) && Id.IsMatch(text)));
        if (value["selection"] is JsonObject selection)
        {
            Require(Keys(selection, ["start_us", "end_us"]));
            Require(Integer(selection, "start_us") < Integer(selection, "end_us"));
        }
        else Require(value["selection"] is null);
        if (value["preview_settings"] is not JsonObject preview) throw new PlayerHandoffException("InvalidHandoff");
        Require(Keys(preview, ["tempo", "pitch_semitones", "pitch_mode"]));
        Require(Number(preview, "tempo") is >= 0.25 and <= 4 && Number(preview, "pitch_semitones") is >= -12 and <= 12);
        Require(Text(preview, "pitch_mode") is "preserve" or "follow" or "independent");
        var expires = Integer(value, "expires_at_ms");
        Require(nowMs >= 0 && expires > (ulong)nowMs && expires <= (ulong)nowMs + MaxTtlMs, "HandoffExpired");
        return (JsonObject)value.DeepClone();
    }

    public static JsonObject Parse(ReadOnlySpan<byte> utf8, long nowMs)
    {
        Require(!utf8.IsEmpty && utf8.Length <= MaxBytes, "ResourceLimit");
        try { return Validate(JsonNode.Parse(utf8) as JsonObject ?? throw new PlayerHandoffException("InvalidHandoff"), nowMs); }
        catch (PlayerHandoffException) { throw; }
        catch (Exception error) when (error is JsonException or InvalidOperationException or FormatException) { throw new PlayerHandoffException("InvalidHandoff"); }
    }

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern nint slt_player_handoff_validate(byte[] input, nuint length, ulong nowMs);

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern nint slt_player_proto_response_bytes(nint response);

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern nuint slt_player_proto_response_length(nint response);

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern void slt_player_proto_response_drop(nint response);

    public static JsonObject ValidateNative(byte[] utf8, ulong nowMs)
    {
        if (utf8.Length == 0 || utf8.Length > MaxBytes)
            return new JsonObject { ["error"] = new JsonObject { ["code"] = "ResourceLimit" } };
        var response = slt_player_handoff_validate(utf8, (nuint)utf8.Length, nowMs);
        if (response == 0)
            return new JsonObject { ["error"] = new JsonObject { ["code"] = "ResourceLimit" } };
        try
        {
            var length = checked((int)slt_player_proto_response_length(response));
            var pointer = slt_player_proto_response_bytes(response);
            var copy = new byte[length];
            Marshal.Copy(pointer, copy, 0, length);
            return JsonNode.Parse(copy)!.AsObject();
        }
        finally
        {
            slt_player_proto_response_drop(response);
        }
    }
}

public sealed class PlayerHandoffRegistry
{
    private sealed class Lease
    {
        public required JsonObject Handoff { get; init; }
        public required JsonObject Original { get; init; }
        public string State { get; set; } = "active";
        public string? ConsumedBy { get; set; }
    }
    private readonly Dictionary<string, Lease> leases = new(StringComparer.Ordinal);
    private static JsonObject Error(string code) => new() { ["error"] = new JsonObject { ["code"] = code } };
    private static JsonObject Response(Lease lease) => new() { ["handoff"] = lease.Handoff.DeepClone(), ["state"] = lease.State };
    private static void CheckState(Lease lease, long nowMs)
    {
        if (lease.State == "revoked") throw new PlayerHandoffException("HandoffRevoked");
        if (lease.Handoff["expires_at_ms"]!.GetValue<ulong>() <= (ulong)nowMs) throw new PlayerHandoffException("HandoffExpired");
    }

    public JsonObject Offer(JsonObject input, long nowMs)
    {
        JsonObject handoff;
        try { handoff = PlayerHandoff.Validate(input, nowMs); }
        catch (PlayerHandoffException error) { return Error(error.Code); }
        var id = handoff["handoff_id"]!.GetValue<string>();
        if (leases.TryGetValue(id, out var existing))
        {
            if (!JsonNode.DeepEquals(existing.Original, handoff)) return Error("IdempotencyConflict");
            try { CheckState(existing, nowMs); return Response(existing); }
            catch (PlayerHandoffException error) { return Error(error.Code); }
        }
        if (leases.Count >= 128)
        {
            foreach (var key in leases.Where(pair => pair.Value.State == "revoked" || pair.Value.Handoff["expires_at_ms"]!.GetValue<ulong>() <= (ulong)nowMs).Select(pair => pair.Key).ToArray()) leases.Remove(key);
        }
        if (leases.Count >= 128) return Error("ResourceLimit");
        var lease = new Lease { Handoff = handoff, Original = (JsonObject)handoff.DeepClone() };
        leases.Add(id, lease);
        return Response(lease);
    }

    public JsonObject Take(string id, string target, long nowMs)
    {
        if (!leases.TryGetValue(id, out var lease)) return Error("InvalidHandoff");
        try { CheckState(lease, nowMs); } catch (PlayerHandoffException error) { return Error(error.Code); }
        if (lease.State == "consumed" && lease.ConsumedBy != target) return Error("PermissionDenied");
        if (lease.State == "active" && lease.Handoff["target"]!.GetValue<string>() != target) return Error("PermissionDenied");
        lease.State = "consumed";
        lease.ConsumedBy = target;
        return Response(lease);
    }

    public JsonObject Revoke(string id, long nowMs)
    {
        if (!leases.TryGetValue(id, out var lease)) return Error("InvalidHandoff");
        if (lease.Handoff["expires_at_ms"]!.GetValue<ulong>() <= (ulong)nowMs) return Error("HandoffExpired");
        lease.State = "revoked";
        return Response(lease);
    }
}
