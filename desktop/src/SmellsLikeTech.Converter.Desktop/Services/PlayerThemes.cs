using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Media;
using SmellsLikeTech.Converter.Core.Player;
using Windows.UI;

namespace SmellsLikeTech.Converter.Desktop.Services;

/// <summary>
/// Persistência e conversão WinUI dos temas do SLT Player (isolados da janela global do Converter).
/// </summary>
internal static class PlayerThemes
{
    private static string FilePath => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "SmellsLikeTech", "Converter", "player-theme.json");

    internal static PlayerThemeConfig Load() => PlayerThemePresets.LoadFromFile(FilePath);

    internal static PlayerThemeConfig Save(PlayerThemeConfig config) => PlayerThemePresets.SaveToFile(FilePath, config);

    internal static PlayerThemeConfig Reset() => PlayerThemePresets.ResetFile(FilePath);

    internal static Color ToColor(string hex, double opacity = 1.0)
    {
        var (r, g, b) = PlayerThemePresets.ParseHex(hex);
        var a = (byte)Math.Clamp((int)Math.Round(opacity * 255.0), 0, 255);
        return Color.FromArgb(a, r, g, b);
    }

    internal static SolidColorBrush ToBrush(string hex, double opacity = 1.0) => new(ToColor(hex, opacity));

    internal static ElementTheme ToElementTheme(PlayerThemePalette palette) =>
        palette.IsLight ? ElementTheme.Light : ElementTheme.Dark;
}
