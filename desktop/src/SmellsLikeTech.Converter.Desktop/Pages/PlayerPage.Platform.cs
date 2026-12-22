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
                if (Media.IsFullWindow) Media.IsFullWindow = false;
                if (fullScreen) SetFullScreen(false);
                break;
            case PlayerShortcutAction.PlayPause:
            case PlayerShortcutAction.TogglePause:
                if (player is not null)
                {
                    e.Handled = true;
                    if (player.PlaybackSession.PlaybackState == MediaPlaybackState.Playing) player.Pause();
                    else player.Play();
                }
                break;
            case PlayerShortcutAction.SeekBack:
            case PlayerShortcutAction.Rewind:
                if (player is not null)
                {
                    e.Handled = true;
                    var back = player.PlaybackSession.Position - TimeSpan.FromSeconds(10);
                    player.PlaybackSession.Position = back < TimeSpan.Zero ? TimeSpan.Zero : back;
                }
                break;
            case PlayerShortcutAction.SeekForward:
            case PlayerShortcutAction.FastForward:
                if (player is not null)
                {
                    e.Handled = true;
                    var next = player.PlaybackSession.Position + TimeSpan.FromSeconds(10);
                    var max = player.PlaybackSession.NaturalDuration;
                    player.PlaybackSession.Position = max > TimeSpan.Zero && next > max ? max : next;
                }
                break;
            case PlayerShortcutAction.Mute:
                if (player is not null)
                {
                    e.Handled = true;
                    player.IsMuted = !player.IsMuted;
                }
                break;
            case PlayerShortcutAction.Fullscreen:
                if (Media.Visibility == Visibility.Visible)
                {
                    e.Handled = true;
                    Media.IsFullWindow = !Media.IsFullWindow;
                }
                break;
        }
    }
}
