using System.Text.Json;
using System.Text.RegularExpressions;

namespace SmellsLikeTech.Converter.Core.Player;

public enum PlayerShortcutAction
{
    PlayPause,
    SeekBack,
    SeekForward,
    Fullscreen,
    Mute,
    Rewind,
    TogglePause,
    FastForward,
    OpenFile,
    SaveText,
    Escape,
}

/// <summary>
/// Mapa configurável de atalhos do SLT Player (P10.2).
/// Nunca intercepta teclas comuns enquanto um campo de texto está em foco.
/// </summary>
public sealed partial class PlayerShortcutBindings
{
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
    };

    [GeneratedRegex(@"^(?:(?:Ctrl|Alt|Shift)\+){0,3}(?:Space|Escape|Left|Right|Up|Down|Enter|Tab|[A-Z]|[0-9]|F(?:1[0-2]|[1-9]))$", RegexOptions.CultureInvariant)]
    private static partial Regex ValidBindingPattern();

    public static readonly IReadOnlyDictionary<PlayerShortcutAction, string> Defaults =
        new Dictionary<PlayerShortcutAction, string>
        {
            [PlayerShortcutAction.PlayPause] = "Space",
            [PlayerShortcutAction.SeekBack] = "Left",
            [PlayerShortcutAction.SeekForward] = "Right",
            [PlayerShortcutAction.Fullscreen] = "F",
            [PlayerShortcutAction.Mute] = "M",
            [PlayerShortcutAction.Rewind] = "J",
            [PlayerShortcutAction.TogglePause] = "K",
            [PlayerShortcutAction.FastForward] = "L",
            [PlayerShortcutAction.OpenFile] = "Ctrl+O",
            [PlayerShortcutAction.SaveText] = "Ctrl+S",
            [PlayerShortcutAction.Escape] = "Escape",
        };

    private readonly Dictionary<PlayerShortcutAction, string> bindings;

    public PlayerShortcutBindings(IDictionary<PlayerShortcutAction, string>? initial = null)
    {
        bindings = new Dictionary<PlayerShortcutAction, string>(Defaults);
        if (initial is null) return;
        foreach (var (action, raw) in initial)
        {
            if (Defaults.TryGetValue(action, out var fallback))
                bindings[action] = NormalizeBinding(raw, fallback);
        }
    }

    public IReadOnlyDictionary<PlayerShortcutAction, string> All => bindings;

    public string Get(PlayerShortcutAction action) => bindings[action];

    public PlayerShortcutBindings With(PlayerShortcutAction action, string binding)
    {
        var next = new Dictionary<PlayerShortcutAction, string>(bindings)
        {
            [action] = NormalizeBinding(binding, Defaults[action]),
        };
        return new PlayerShortcutBindings(next);
    }

    public static string NormalizeBinding(string? value, string fallback) =>
        !string.IsNullOrWhiteSpace(value) && ValidBindingPattern().IsMatch(value.Trim())
            ? value.Trim()
            : fallback;

    public static string FormatBinding(string keyName, bool ctrl, bool alt, bool shift)
    {
        var parts = new List<string>(4);
        if (ctrl) parts.Add("Ctrl");
        if (alt) parts.Add("Alt");
        if (shift && keyName is not ("Space" or "Left" or "Right" or "Up" or "Down")) parts.Add("Shift");
        parts.Add(keyName);
        var joined = string.Join("+", parts);
        return ValidBindingPattern().IsMatch(joined) ? joined : "";
    }

    public PlayerShortcutAction? Match(string formattedBinding, bool isTyping, bool allowSaveInText = true, bool allowEscapeInText = true)
    {
        if (string.IsNullOrEmpty(formattedBinding)) return null;
        foreach (var (action, binding) in bindings)
        {
            if (!string.Equals(binding, formattedBinding, StringComparison.Ordinal)) continue;
            if (isTyping)
            {
                if (action == PlayerShortcutAction.SaveText && allowSaveInText && binding.Contains("Ctrl+", StringComparison.Ordinal))
                    return action;
                if (action == PlayerShortcutAction.Escape && allowEscapeInText)
                    return action;
                return null;
            }
            return action;
        }
        return null;
    }

    public string Serialize()
    {
        var raw = bindings.ToDictionary(kv => kv.Key.ToString(), kv => kv.Value, StringComparer.Ordinal);
        return JsonSerializer.Serialize(raw, JsonOptions);
    }

    public static PlayerShortcutBindings Deserialize(string? json)
    {
        if (string.IsNullOrWhiteSpace(json) || json.Length > 4096) return new PlayerShortcutBindings();
        try
        {
            var map = JsonSerializer.Deserialize<Dictionary<string, string>>(json, JsonOptions);
            if (map is null) return new PlayerShortcutBindings();
            var parsed = new Dictionary<PlayerShortcutAction, string>();
            foreach (var (k, v) in map)
            {
                if (Enum.TryParse<PlayerShortcutAction>(k, ignoreCase: true, out var action))
                    parsed[action] = v;
            }
            return new PlayerShortcutBindings(parsed);
        }
        catch (JsonException)
        {
            return new PlayerShortcutBindings();
        }
    }

    public static PlayerShortcutBindings LoadFromFile(string path)
    {
        try
        {
            return File.Exists(path) ? Deserialize(File.ReadAllText(path)) : new PlayerShortcutBindings();
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return new PlayerShortcutBindings();
        }
    }

    public static void SaveToFile(string path, PlayerShortcutBindings value)
    {
        var dir = Path.GetDirectoryName(path);
        if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
        var temp = $"{path}.{Guid.NewGuid():N}.tmp";
        File.WriteAllText(temp, value.Serialize());
        File.Move(temp, path, overwrite: true);
    }

    public static PlayerShortcutBindings ResetFile(string path)
    {
        try
        {
            if (File.Exists(path)) File.Delete(path);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
        return new PlayerShortcutBindings();
    }
}
