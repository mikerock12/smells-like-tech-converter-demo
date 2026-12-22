using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>
/// Temas do SLT Player (§15 / P10.1), compartilhando os mesmos presets da web e do Android.
/// Aplicado apenas à superfície do Player, sem alterar o tema global do Converter.
/// </summary>
public sealed record PlayerThemeConfig
{
    public int Version { get; init; } = 1;
    public string Preset { get; init; } = PlayerThemePresets.SltClassic;
    public string Accent { get; init; } = "#ffad56";
    public string Background { get; init; } = "#18181f";
    public string BorderStyle { get; init; } = "rounded";
    public int Radius { get; init; } = 12;
    public string Density { get; init; } = "normal";
    public double Opacity { get; init; } = 0.96;
    public string ControlSize { get; init; } = "medium";
}

public sealed record PlayerThemePalette(
    string Background,
    string Surface,
    string Stage,
    string Foreground,
    string Muted,
    string Border,
    string Accent,
    string AccentForeground,
    int RadiusPx,
    int ControlRadiusPx,
    int PanelPaddingPx,
    int GapPx,
    int ControlMinHeightPx,
    double Opacity,
    bool IsLight,
    bool HighContrast);

public static partial class PlayerThemePresets
{
    public const string SltClassic = "slt-classic";
    public const string Obsidian = "obsidian";
    public const string Cinema = "cinema";
    public const string Light = "light";
    public const string HighContrast = "high-contrast";
    public const string Custom = "custom";

    public static readonly IReadOnlyList<(string Id, string Label)> All =
    [
        (SltClassic, "SLT Classic"),
        (Obsidian, "Obsidian"),
        (Cinema, "Cinema"),
        (Light, "Light"),
        (HighContrast, "High Contrast"),
        (Custom, "Custom"),
    ];

    private static readonly Dictionary<string, PlayerThemeConfig> Defaults = new(StringComparer.Ordinal)
    {
        [SltClassic] = new()
        {
            Preset = SltClassic, Accent = "#ffad56", Background = "#18181f",
            BorderStyle = "rounded", Radius = 12, Density = "normal", Opacity = 0.96, ControlSize = "medium",
        },
        [Obsidian] = new()
        {
            Preset = Obsidian, Accent = "#fb923c", Background = "#0c0c10",
            BorderStyle = "rounded", Radius = 10, Density = "normal", Opacity = 0.96, ControlSize = "medium",
        },
        [Cinema] = new()
        {
            Preset = Cinema, Accent = "#f59e0b", Background = "#050507",
            BorderStyle = "straight", Radius = 4, Density = "compact", Opacity = 0.86, ControlSize = "medium",
        },
        [Light] = new()
        {
            Preset = Light, Accent = "#b45309", Background = "#f6f6f8",
            BorderStyle = "rounded", Radius = 12, Density = "normal", Opacity = 1.0, ControlSize = "medium",
        },
        [HighContrast] = new()
        {
            Preset = HighContrast, Accent = "#ffff00", Background = "#000000",
            BorderStyle = "straight", Radius = 0, Density = "comfortable", Opacity = 1.0, ControlSize = "large",
        },
    };

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
    };

    [GeneratedRegex("^#[0-9a-fA-F]{6}$", RegexOptions.CultureInvariant)]
    private static partial Regex HexPattern();

    public static PlayerThemeConfig Default => Defaults[SltClassic];

    public static PlayerThemeConfig FromPreset(string preset, PlayerThemeConfig? current = null) =>
        preset == Custom
            ? (current is null ? Default : Normalize(current)) with { Preset = Custom }
            : Defaults.TryGetValue(preset, out var found) ? found : Default;

    public static string SanitizeHex(string? value, string fallback) =>
        !string.IsNullOrWhiteSpace(value) && HexPattern().IsMatch(value.Trim())
            ? value.Trim().ToLowerInvariant()
            : fallback;

    public static PlayerThemeConfig Normalize(PlayerThemeConfig? input)
    {
        if (input is null) return Default;
        var preset = input.Preset is SltClassic or Obsidian or Cinema or Light or HighContrast or Custom
            ? input.Preset
            : SltClassic;
        var basis = preset == Custom ? Default : Defaults[preset];
        var borderStyle = input.BorderStyle is "straight" or "rounded" or "soft" ? input.BorderStyle : basis.BorderStyle;
        var density = input.Density is "compact" or "normal" or "comfortable" ? input.Density : basis.Density;
        var controlSize = input.ControlSize is "small" or "medium" or "large" ? input.ControlSize : basis.ControlSize;
        var radius = Math.Clamp(input.Radius, 0, 24);
        var opacity = double.IsFinite(input.Opacity) ? Math.Round(Math.Clamp(input.Opacity, 0.5, 1.0), 2) : basis.Opacity;

        return new PlayerThemeConfig
        {
            Version = 1,
            Preset = preset,
            Accent = SanitizeHex(input.Accent, basis.Accent),
            Background = SanitizeHex(input.Background, basis.Background),
            BorderStyle = borderStyle,
            Radius = radius,
            Density = density,
            Opacity = opacity,
            ControlSize = controlSize,
        };
    }

    public static (byte R, byte G, byte B) ParseHex(string hex)
    {
        var safe = SanitizeHex(hex, "#18181f");
        return (
            byte.Parse(safe.AsSpan(1, 2), NumberStyles.HexNumber, CultureInfo.InvariantCulture),
            byte.Parse(safe.AsSpan(3, 2), NumberStyles.HexNumber, CultureInfo.InvariantCulture),
            byte.Parse(safe.AsSpan(5, 2), NumberStyles.HexNumber, CultureInfo.InvariantCulture));
    }

    public static double RelativeLuminance(string hex)
    {
        var (r, g, b) = ParseHex(hex);
        static double Channel(byte v)
        {
            var s = v / 255.0;
            return s <= 0.04045 ? s / 12.92 : Math.Pow((s + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * Channel(r) + 0.7152 * Channel(g) + 0.0722 * Channel(b);
    }

    public static double ContrastRatio(string colorA, string colorB)
    {
        var l1 = RelativeLuminance(colorA);
        var l2 = RelativeLuminance(colorB);
        var lighter = Math.Max(l1, l2);
        var darker = Math.Min(l1, l2);
        return (lighter + 0.05) / (darker + 0.05);
    }

    private static string Mix(string a, string b, double weightB)
    {
        var (ar, ag, ab) = ParseHex(a);
        var (br, bg, bb) = ParseHex(b);
        var w = Math.Clamp(weightB, 0, 1);
        var r = (byte)Math.Clamp((int)Math.Round(ar + (br - ar) * w), 0, 255);
        var g = (byte)Math.Clamp((int)Math.Round(ag + (bg - ag) * w), 0, 255);
        var bl = (byte)Math.Clamp((int)Math.Round(ab + (bb - ab) * w), 0, 255);
        return $"#{r:x2}{g:x2}{bl:x2}";
    }

    public static PlayerThemePalette DerivePalette(PlayerThemeConfig config)
    {
        var safe = Normalize(config);
        var highContrast = safe.Preset == HighContrast;
        var isLight = RelativeLuminance(safe.Background) > 0.42;

        var foreground = highContrast ? "#ffffff" : isLight ? "#18181f" : "#f8f7fb";
        var surface = highContrast ? "#000000" : isLight ? Mix(safe.Background, "#ffffff", 0.72) : Mix(safe.Background, "#ffffff", 0.08);
        var stage = highContrast ? "#000000" : isLight ? Mix(safe.Background, "#000000", 0.06) : Mix(safe.Background, "#000000", 0.35);
        var muted = highContrast ? "#f0f0f0" : isLight ? "#4a4a57" : "#b8b8c4";
        var border = highContrast ? "#ffffff" : isLight ? "#b5b5c2" : Mix(safe.Background, "#ffffff", 0.2);
        var accentFg = ContrastRatio("#120d06", safe.Accent) >= ContrastRatio("#ffffff", safe.Accent) ? "#120d06" : "#ffffff";

        var radiusPx = safe.BorderStyle switch
        {
            "straight" => 0,
            "soft" => Math.Min(24, Math.Max(safe.Radius, 16)),
            _ => safe.Radius,
        };
        var controlRadius = Math.Min(radiusPx, 16);
        var pad = safe.Density switch { "compact" => 10, "comfortable" => 20, _ => 14 };
        var gap = safe.Density switch { "compact" => 6, "comfortable" => 14, _ => 10 };
        var minH = safe.ControlSize switch { "small" => 36, "large" => 48, _ => 40 };

        return new PlayerThemePalette(
            safe.Background, surface, stage, foreground, muted, border, safe.Accent, accentFg,
            radiusPx, controlRadius, pad, gap, minH, safe.Opacity, isLight, highContrast);
    }

    public static string Serialize(PlayerThemeConfig config) =>
        JsonSerializer.Serialize(Normalize(config), JsonOptions);

    public static PlayerThemeConfig Deserialize(string? json)
    {
        if (string.IsNullOrWhiteSpace(json) || json.Length > 4096) return Default;
        try
        {
            return Normalize(JsonSerializer.Deserialize<PlayerThemeConfig>(json, JsonOptions));
        }
        catch (JsonException)
        {
            return Default;
        }
    }

    public static PlayerThemeConfig LoadFromFile(string path)
    {
        try
        {
            return File.Exists(path) ? Deserialize(File.ReadAllText(path)) : Default;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return Default;
        }
    }

    public static PlayerThemeConfig SaveToFile(string path, PlayerThemeConfig config)
    {
        var normalized = Normalize(config);
        var dir = Path.GetDirectoryName(path);
        if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
        var temp = $"{path}.{Guid.NewGuid():N}.tmp";
        File.WriteAllText(temp, Serialize(normalized));
        File.Move(temp, path, overwrite: true);
        return normalized;
    }

    public static PlayerThemeConfig ResetFile(string path)
    {
        try
        {
            if (File.Exists(path)) File.Delete(path);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
        return Default;
    }
}
