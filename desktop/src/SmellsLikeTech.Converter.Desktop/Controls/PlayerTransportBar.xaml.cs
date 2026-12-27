using System.Globalization;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Data;

namespace SmellsLikeTech.Converter.Desktop.Controls;

/// <summary>O que a barra mostra a cada instante; quem toca é a página.</summary>
internal readonly record struct PlayerTransportState(TimeSpan Position, TimeSpan Duration, bool CanSeek, bool Playing,
    double Volume, bool Muted, double Speed, bool SubtitlesOn);

/// <summary>
/// Barra de controles do SLT Player, igual para o tocador padrão e para o áudio avançado: posição, volume,
/// faixa de áudio, legendas, velocidade e tela cheia numa linha só. Quando a janela estreita, a linha do
/// tempo sobe para cima dos botões, e nenhum deles some.
/// </summary>
public sealed partial class PlayerTransportBar : UserControl
{
    private const double WideForLabels = 1080;
    private const double WideForOneLine = 780;
    private const double WideForVolume = 560;
    private readonly DispatcherQueueTimer seekTimer;
    private bool updating;
    private TimeSpan? wanted;
    private int openMenus;

    public PlayerTransportBar()
    {
        InitializeComponent();
        PositionSlider.ThumbToolTipValueConverter = new ClockConverter();
        // Arrastar a barra pede várias posições seguidas; só a última vira busca.
        seekTimer = DispatcherQueue.CreateTimer();
        seekTimer.Interval = TimeSpan.FromMilliseconds(140);
        seekTimer.IsRepeating = false;
        seekTimer.Tick += (_, _) => CommitSeek();
        SetSkip(10);
        SetFullScreen(false);
        ShowVolume(1, false);
        ShowSpeed(1);
    }

    internal event Action? PlayRequested, StopRequested, BackRequested, ForwardRequested, PreviousRequested, NextRequested,
        MuteRequested, FullScreenRequested, MoreRequested;
    internal event Action<TimeSpan>? SeekRequested;
    internal event Action<double>? VolumeRequested;
    internal event Action<double>? SpeedRequested;

    /// <summary>Monta o menu na hora de abrir, com as faixas e legendas que o arquivo tem agora.</summary>
    internal Func<MenuFlyout>? AudioMenu { get; set; }
    internal Func<MenuFlyout>? SubtitlesMenu { get; set; }
    internal IReadOnlyList<double> Speeds { get; set; } = [1];

    /// <summary>Com um menu aberto, a tela cheia não esconde a barra.</summary>
    internal bool MenuOpen => openMenus > 0;
    internal Button More => MoreButton;

    internal void Track(FlyoutBase flyout)
    {
        flyout.Opened += (_, _) => openMenus++;
        flyout.Closed += (_, _) => openMenus = Math.Max(0, openMenus - 1);
    }

    internal void Update(in PlayerTransportState state)
    {
        updating = true;
        try
        {
            var total = Math.Max(0, state.Duration.TotalSeconds);
            PositionSlider.IsEnabled = state.CanSeek && total > 0;
            if (PositionSlider.Maximum != Math.Max(total, .1)) PositionSlider.Maximum = Math.Max(total, .1);
            var shown = wanted ?? state.Position;
            PositionSlider.Value = Math.Clamp(shown.TotalSeconds, 0, PositionSlider.Maximum);
            SetText(ElapsedText, Clock(shown, state.Duration));
            SetText(DurationText, Clock(state.Duration, state.Duration));
            var glyph = state.Playing ? "\uE769" : "\uE768";
            if (PlayGlyph.Glyph != glyph)
            {
                PlayGlyph.Glyph = glyph;
                Describe(PlayButton, Linguagem.T(state.Playing ? "Pausar" : "Reproduzir"));
            }
            ShowVolume(state.Volume, state.Muted);
            ShowSpeed(state.Speed);
            SubtitlesMark.Visibility = state.SubtitlesOn ? Visibility.Visible : Visibility.Collapsed;
        }
        finally { updating = false; }
    }

    /// <summary>Arquivo novo: nenhuma busca do anterior pode cair nele.</summary>
    internal void Reset()
    {
        seekTimer.Stop();
        wanted = null;
        Update(new(TimeSpan.Zero, TimeSpan.Zero, false, false, VolumeSlider.Value / 100, false, 1, false));
    }

    internal void SetKind(bool video) => SubtitlesButton.Visibility = video ? Visibility.Visible : Visibility.Collapsed;

    internal void SetQueue(int files)
    {
        var visible = files > 1 ? Visibility.Visible : Visibility.Collapsed;
        PreviousButton.Visibility = NextButton.Visibility = visible;
    }

    internal void SetSkip(int seconds)
    {
        Describe(BackButton, $"{Linguagem.T("Voltar")} {seconds} s");
        Describe(ForwardButton, $"{Linguagem.T("Avançar")} {seconds} s");
    }

    internal void SetFullScreen(bool value)
    {
        FullScreenGlyph.Glyph = value ? "\uE73F" : "\uE740";
        Describe(FullScreenButton, Linguagem.T(value ? "Sair da tela cheia" : "Tela cheia"));
    }

    internal static string Clock(TimeSpan time, TimeSpan total) => total.TotalHours >= 1
        ? $"{(int)time.TotalHours}:{time.Minutes:00}:{time.Seconds:00}"
        : $"{(int)time.TotalMinutes}:{time.Seconds:00}";

    private void ShowVolume(double volume, bool muted)
    {
        var percent = muted ? 0 : Math.Round(volume * 100);
        var before = updating;
        updating = true;
        VolumeSlider.Value = percent;
        updating = before;
        VolumeGlyph.Glyph = percent <= 0 ? "\uE74F" : percent < 34 ? "\uE993" : percent < 67 ? "\uE994" : "\uE767";
        Describe(MuteButton, Linguagem.T(percent <= 0 ? "Ativar som" : "Silenciar"));
    }

    private void ShowSpeed(double speed)
    {
        var text = speed.ToString("0.##", CultureInfo.CurrentCulture) + "×";
        if (SpeedText.Text == text && AutomationProperties.GetName(SpeedButton).Length > 0) return;
        SpeedText.Text = text;
        AutomationProperties.SetName(SpeedButton, $"{Linguagem.T("Velocidade")} {text}");
    }

    private static void SetText(TextBlock block, string text)
    {
        if (block.Text != text) block.Text = text;
    }

    private static void Describe(Button button, string name)
    {
        if (AutomationProperties.GetName(button) == name) return;
        AutomationProperties.SetName(button, name);
        ToolTipService.SetToolTip(button, name);
    }

    private void OnSizeChanged(object sender, SizeChangedEventArgs args)
    {
        var width = args.NewSize.Width;
        var single = width >= WideForOneLine;
        Grid.SetRow(Timeline, single ? 1 : 0);
        Grid.SetColumn(Timeline, single ? 1 : 0);
        Grid.SetColumnSpan(Timeline, single ? 1 : 3);
        AudioLabel.Visibility = SubtitlesLabel.Visibility = width >= WideForLabels ? Visibility.Visible : Visibility.Collapsed;
        VolumeSlider.Visibility = width >= WideForVolume ? Visibility.Visible : Visibility.Collapsed;
        StopButton.Visibility = width >= WideForVolume ? Visibility.Visible : Visibility.Collapsed;
    }

    private void OnPositionChanged(object sender, RangeBaseValueChangedEventArgs args)
    {
        if (updating) return;
        wanted = TimeSpan.FromSeconds(args.NewValue);
        ElapsedText.Text = Clock(wanted.Value, TimeSpan.FromSeconds(PositionSlider.Maximum));
        seekTimer.Stop();
        seekTimer.Start();
    }

    private void CommitSeek()
    {
        if (wanted is not { } position) return;
        wanted = null;
        SeekRequested?.Invoke(position);
    }

    private void OnVolumeChanged(object sender, RangeBaseValueChangedEventArgs args)
    {
        if (!updating) VolumeRequested?.Invoke(args.NewValue / 100);
    }

    private void OnSpeed(object sender, RoutedEventArgs args)
    {
        var menu = new MenuFlyout();
        foreach (var speed in Speeds)
        {
            var text = speed.ToString("0.##", CultureInfo.CurrentCulture) + "×";
            var item = new RadioMenuFlyoutItem { Text = text, GroupName = "velocidade", IsChecked = text == SpeedText.Text };
            item.Click += (_, _) => SpeedRequested?.Invoke(speed);
            menu.Items.Add(item);
        }
        Show(menu, SpeedButton);
    }

    private void Show(MenuFlyout menu, Button button)
    {
        Track(menu);
        menu.ShowAt(button, new FlyoutShowOptions { Placement = FlyoutPlacementMode.TopEdgeAlignedRight });
    }

    private void OnAudio(object sender, RoutedEventArgs args) { if (AudioMenu?.Invoke() is { } menu) Show(menu, AudioButton); }
    private void OnSubtitles(object sender, RoutedEventArgs args) { if (SubtitlesMenu?.Invoke() is { } menu) Show(menu, SubtitlesButton); }
    private void OnPlay(object sender, RoutedEventArgs args) => PlayRequested?.Invoke();
    private void OnStop(object sender, RoutedEventArgs args) => StopRequested?.Invoke();
    private void OnBack(object sender, RoutedEventArgs args) => BackRequested?.Invoke();
    private void OnForward(object sender, RoutedEventArgs args) => ForwardRequested?.Invoke();
    private void OnPrevious(object sender, RoutedEventArgs args) => PreviousRequested?.Invoke();
    private void OnNext(object sender, RoutedEventArgs args) => NextRequested?.Invoke();
    private void OnMute(object sender, RoutedEventArgs args) => MuteRequested?.Invoke();
    private void OnMore(object sender, RoutedEventArgs args) => MoreRequested?.Invoke();
    private void OnFullScreen(object sender, RoutedEventArgs args) => FullScreenRequested?.Invoke();

    private sealed partial class ClockConverter : IValueConverter
    {
        public object Convert(object value, Type targetType, object parameter, string language)
        {
            var time = TimeSpan.FromSeconds(value is double seconds ? seconds : 0);
            return Clock(time, time);
        }

        public object ConvertBack(object value, Type targetType, object parameter, string language) => throw new NotSupportedException();
    }
}
