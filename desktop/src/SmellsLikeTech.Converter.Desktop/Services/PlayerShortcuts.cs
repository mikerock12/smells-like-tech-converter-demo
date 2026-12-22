using Microsoft.UI.Input;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using SmellsLikeTech.Converter.Core.Player;
using Windows.System;
using Windows.UI.Core;

namespace SmellsLikeTech.Converter.Desktop.Services;

/// <summary>
/// Persistência e mapeamento WinUI dos atalhos configuráveis do SLT Player.
/// </summary>
internal static class PlayerShortcuts
{
    private static string FilePath => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "SmellsLikeTech", "Converter", "player-shortcuts.json");

    internal static PlayerShortcutBindings Load() => PlayerShortcutBindings.LoadFromFile(FilePath);

    internal static void Save(PlayerShortcutBindings bindings) => PlayerShortcutBindings.SaveToFile(FilePath, bindings);

    internal static PlayerShortcutBindings Reset() => PlayerShortcutBindings.ResetFile(FilePath);

    internal static bool IsTypingElement(object? source)
    {
        var current = source as DependencyObject;
        while (current is not null)
        {
            if (current is TextBox or PasswordBox or RichEditBox or NumberBox or AutoSuggestBox) return true;
            current = VisualTreeHelper.GetParent(current);
        }
        return false;
    }

    internal static string FormatKey(VirtualKey key)
    {
        var keyName = key switch
        {
            VirtualKey.Space => "Space",
            VirtualKey.Escape => "Escape",
            VirtualKey.Left => "Left",
            VirtualKey.Right => "Right",
            VirtualKey.Up => "Up",
            VirtualKey.Down => "Down",
            VirtualKey.Enter => "Enter",
            VirtualKey.Tab => "Tab",
            >= VirtualKey.A and <= VirtualKey.Z => ((char)('A' + (key - VirtualKey.A))).ToString(),
            >= VirtualKey.Number0 and <= VirtualKey.Number9 => ((char)('0' + (key - VirtualKey.Number0))).ToString(),
            >= VirtualKey.F1 and <= VirtualKey.F12 => $"F{(int)(key - VirtualKey.F1) + 1}",
            _ => "",
        };
        if (string.IsNullOrEmpty(keyName)) return "";

        var ctrl = InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Control).HasFlag(CoreVirtualKeyStates.Down);
        var alt = InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Menu).HasFlag(CoreVirtualKeyStates.Down);
        var shift = InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Shift).HasFlag(CoreVirtualKeyStates.Down);
        return PlayerShortcutBindings.FormatBinding(keyName, ctrl, alt, shift);
    }
}
