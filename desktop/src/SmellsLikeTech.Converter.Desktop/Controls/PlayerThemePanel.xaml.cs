using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Desktop.Services;

namespace SmellsLikeTech.Converter.Desktop.Controls;

public sealed partial class PlayerThemePanel : UserControl
{
    private static readonly (PlayerShortcutAction Action, string Label)[] ShortcutItems =
    [
        (PlayerShortcutAction.PlayPause, "Reproduzir ou pausar"),
        (PlayerShortcutAction.SeekBack, "Voltar 10 segundos"),
        (PlayerShortcutAction.SeekForward, "Avançar 10 segundos"),
        (PlayerShortcutAction.Fullscreen, "Alternar tela cheia"),
        (PlayerShortcutAction.Mute, "Silenciar áudio"),
        (PlayerShortcutAction.Rewind, "Recuar (J)"),
        (PlayerShortcutAction.TogglePause, "Pausar/continuar (K)"),
        (PlayerShortcutAction.FastForward, "Avançar (L)"),
        (PlayerShortcutAction.OpenFile, "Abrir arquivo"),
        (PlayerShortcutAction.SaveText, "Salvar texto"),
        (PlayerShortcutAction.Escape, "Fechar painel ou sair da tela cheia"),
    ];

    private PlayerThemeConfig currentTheme = PlayerThemePresets.Default;
    private PlayerShortcutBindings currentShortcuts = new();
    private bool syncing = true;

    public event EventHandler<PlayerThemeConfig>? ThemeChanged;
    public event EventHandler<PlayerShortcutBindings>? ShortcutsChanged;

    public PlayerThemePanel()
    {
        InitializeComponent();
        foreach (var (id, label) in PlayerThemePresets.All)
        {
            PresetBox.Items.Add(new ComboBoxItem { Tag = id, Content = Linguagem.T(label) });
        }
        foreach (var (action, label) in ShortcutItems)
        {
            ShortcutActionBox.Items.Add(new ComboBoxItem { Tag = action, Content = Linguagem.T(label) });
        }
        ShortcutActionBox.SelectedIndex = 0;
        syncing = false;
    }

    public void BindState(PlayerThemeConfig theme, PlayerShortcutBindings shortcuts)
    {
        currentTheme = PlayerThemePresets.Normalize(theme);
        currentShortcuts = shortcuts;
        SyncThemeControls();
        SyncShortcutControl();
    }

    public void CollapsePanel() => PanelExpander.IsExpanded = false;

    private void SyncThemeControls()
    {
        syncing = true;
        try
        {
            SelectByTag(PresetBox, currentTheme.Preset);
            AccentBox.Text = currentTheme.Accent;
            BackgroundBox.Text = currentTheme.Background;
            SelectByTag(BorderStyleBox, currentTheme.BorderStyle);
            RadiusBox.Value = currentTheme.Radius;
            SelectByTag(DensityBox, currentTheme.Density);
            OpacityBox.Value = Math.Round(currentTheme.Opacity * 100);
            SelectByTag(ControlSizeBox, currentTheme.ControlSize);
        }
        finally { syncing = false; }
    }

    private void SyncShortcutControl()
    {
        if (ShortcutActionBox.SelectedItem is ComboBoxItem { Tag: PlayerShortcutAction action })
        {
            ShortcutBindingBox.Text = currentShortcuts.Get(action);
        }
    }

    private static void SelectByTag(ComboBox box, string tag)
    {
        for (var i = 0; i < box.Items.Count; i++)
        {
            if (box.Items[i] is ComboBoxItem item && string.Equals(item.Tag as string, tag, StringComparison.Ordinal))
            {
                box.SelectedIndex = i;
                return;
            }
        }
    }

    private void OnPresetChanged(object sender, SelectionChangedEventArgs e)
    {
        if (syncing || PresetBox.SelectedItem is not ComboBoxItem { Tag: string preset }) return;
        currentTheme = PlayerThemes.Save(PlayerThemePresets.FromPreset(preset, currentTheme));
        SyncThemeControls();
        ThemeChanged?.Invoke(this, currentTheme);
    }

    private void ApplyCustomFields()
    {
        if (syncing) return;
        var borderStyle = (BorderStyleBox.SelectedItem as ComboBoxItem)?.Tag as string ?? currentTheme.BorderStyle;
        var density = (DensityBox.SelectedItem as ComboBoxItem)?.Tag as string ?? currentTheme.Density;
        var controlSize = (ControlSizeBox.SelectedItem as ComboBoxItem)?.Tag as string ?? currentTheme.ControlSize;
        var radius = double.IsFinite(RadiusBox.Value) ? (int)Math.Round(RadiusBox.Value) : currentTheme.Radius;
        var opacity = double.IsFinite(OpacityBox.Value) ? OpacityBox.Value / 100.0 : currentTheme.Opacity;

        var next = currentTheme with
        {
            Preset = PlayerThemePresets.Custom,
            Accent = PlayerThemePresets.SanitizeHex(AccentBox.Text, currentTheme.Accent),
            Background = PlayerThemePresets.SanitizeHex(BackgroundBox.Text, currentTheme.Background),
            BorderStyle = borderStyle,
            Radius = Math.Clamp(radius, 0, 24),
            Density = density,
            Opacity = Math.Clamp(opacity, 0.5, 1.0),
            ControlSize = controlSize,
        };
        currentTheme = PlayerThemes.Save(next);
        SyncThemeControls();
        ThemeChanged?.Invoke(this, currentTheme);
    }

    private void OnCustomFieldChanged(object sender, RoutedEventArgs e) => ApplyCustomFields();
    private void OnCustomComboChanged(object sender, SelectionChangedEventArgs e) => ApplyCustomFields();
    private void OnCustomNumberChanged(NumberBox sender, NumberBoxValueChangedEventArgs e) => ApplyCustomFields();

    private void OnResetTheme(object sender, RoutedEventArgs e)
    {
        currentTheme = PlayerThemes.Reset();
        SyncThemeControls();
        ThemeChanged?.Invoke(this, currentTheme);
    }

    private void OnShortcutActionChanged(object sender, SelectionChangedEventArgs e) => SyncShortcutControl();

    private void OnCaptureShortcut(object sender, KeyRoutedEventArgs e)
    {
        if (ShortcutActionBox.SelectedItem is not ComboBoxItem { Tag: PlayerShortcutAction action }) return;
        var formatted = PlayerShortcuts.FormatKey(e.Key);
        if (string.IsNullOrEmpty(formatted)) return;
        e.Handled = true;
        currentShortcuts = currentShortcuts.With(action, formatted);
        PlayerShortcuts.Save(currentShortcuts);
        SyncShortcutControl();
        ShortcutsChanged?.Invoke(this, currentShortcuts);
    }

    private void OnResetShortcuts(object sender, RoutedEventArgs e)
    {
        currentShortcuts = PlayerShortcuts.Reset();
        SyncShortcutControl();
        ShortcutsChanged?.Invoke(this, currentShortcuts);
    }
}
