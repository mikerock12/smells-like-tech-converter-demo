using Windows.Media.Playback;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Input;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Desktop.Services;

namespace SmellsLikeTech.Converter.Desktop.Pages;

public sealed partial class PlayerPage
{
    private PlayerThemeConfig playerTheme = PlayerThemePresets.Default;
    private PlayerShortcutBindings playerShortcuts = new();


    private void InitializePlatformUx()
    {
        playerTheme = PlayerThemes.Load();
        playerShortcuts = PlayerShortcuts.Load();
        ThemePanel.BindState(playerTheme, playerShortcuts);
        ThemePanel.ThemeChanged += (_, next) =>
        {
            playerTheme = next;
            ApplyThemeToPlayer(next);
        };
        ThemePanel.ShortcutsChanged += (_, next) => playerShortcuts = next;
        ApplyThemeToPlayer(playerTheme);
    }

    /// <summary>
    /// Aplica o tema somente à superfície do Player, preservando o tema global do Converter.
    /// </summary>
    private void ApplyThemeToPlayer(PlayerThemeConfig config)
    {
        var palette = PlayerThemePresets.DerivePalette(config);
        RootGrid.RequestedTheme = PlayerThemes.ToElementTheme(palette);
        RootGrid.Background = PlayerThemes.ToBrush(palette.Background);
        RootGrid.Padding = new Thickness(palette.PanelPaddingPx);
        RootGrid.RowSpacing = palette.GapPx;
        RootGrid.ColumnSpacing = palette.GapPx;

        StageBorder.Background = PlayerThemes.ToBrush(palette.Stage);
        TransportBar.Background = PlayerThemes.ToBrush(palette.Surface);
        StageBorder.BorderBrush = PlayerThemes.ToBrush(palette.Border);
        StageBorder.BorderThickness = new Thickness(palette.HighContrast ? 2 : 1);
        StageBorder.CornerRadius = new CornerRadius(palette.RadiusPx);
        Queue.Background = PlayerThemes.ToBrush(palette.Surface, palette.Opacity);
        Queue.BorderBrush = PlayerThemes.ToBrush(palette.Border);
        Queue.BorderThickness = new Thickness(1);
        Queue.CornerRadius = new CornerRadius(palette.ControlRadiusPx);
    }

    private void OnPageKeyDown(object sender, KeyRoutedEventArgs e)
    {
        // Quem usa o teclado também traz a barra de volta na tela cheia.
        if (fullScreen) ShowControls();
        if (e.Key == Windows.System.VirtualKey.F11)
        {
            e.Handled = true;
            SetFullScreen(!fullScreen);
            return;
        }
        var formatted = PlayerShortcuts.FormatKey(e.Key);
        if (string.IsNullOrEmpty(formatted)) return;
        var typing = PlayerShortcuts.IsTypingElement(e.OriginalSource);
        var action = playerShortcuts.Match(formatted, typing, allowSaveInText: true, allowEscapeInText: true);
        if (action is null) return;

        switch (action.Value)
        {
            case PlayerShortcutAction.OpenFile:
                e.Handled = true;
                OnPick(this, new RoutedEventArgs());
                break;
            case PlayerShortcutAction.SaveText when textDocument is not null && SaveText.Visibility == Visibility.Visible:
                e.Handled = true;
                OnSaveText(this, new RoutedEventArgs());
                break;
            case PlayerShortcutAction.Escape:
                e.Handled = true;
                ThemePanel.CollapsePanel();
                if (fullScreen) SetFullScreen(false);
                break;
            case PlayerShortcutAction.PlayPause:
            case PlayerShortcutAction.TogglePause:
                if (player is not null)
                {
                    e.Handled = true;
                    _ = TogglePlaybackAsync();
                }
                break;
            // Com o foco na linha do tempo ou no volume, as setas são do próprio controle.
            case PlayerShortcutAction.SeekBack or PlayerShortcutAction.SeekForward when e.OriginalSource is Microsoft.UI.Xaml.Controls.Slider:
                break;
            case PlayerShortcutAction.SeekBack or PlayerShortcutAction.Rewind when player is not null:
                e.Handled = true;
                _ = SkipAsync(-skipSeconds);
                break;
            case PlayerShortcutAction.SeekForward or PlayerShortcutAction.FastForward when player is not null:
                e.Handled = true;
                _ = SkipAsync(skipSeconds);
                break;
            case PlayerShortcutAction.Mute:
                if (player is not null)
                {
                    e.Handled = true;
                    ToggleMute();
                }
                break;
            case PlayerShortcutAction.Fullscreen:
                if (player is not null)
                {
                    e.Handled = true;
                    SetFullScreen(!fullScreen);
                }
                break;
        }
    }
}
