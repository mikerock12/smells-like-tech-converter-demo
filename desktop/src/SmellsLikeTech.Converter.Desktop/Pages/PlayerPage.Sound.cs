using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Desktop.Services;

namespace SmellsLikeTech.Converter.Desktop.Pages;

public sealed partial class PlayerPage
{
    private PlayerSoundSettings soundSettings = new();
    private bool soundMeters = true;
    private bool showAudioVisual;
    private readonly Dictionary<string, float[]> waveforms = [];
    private readonly float[] transientWaveform = new float[Controls.PlayerAudioVisual.WaveBins];

    private void VisualizeAudio(object sender, RoutedEventArgs args)
    {
        showAudioVisual = sender is CheckBox { IsChecked: true };
        AudioVisual.Visibility = showAudioVisual ? Visibility.Visible : Visibility.Collapsed;
        if (advancedAudio is { } audio) audio.Analyze = showAudioVisual;
    }

    private void UpdateAudioVisual(IPlayerProcessedAudio audio, TimeSpan position)
    {
        if (!showAudioVisual) return;
        var waveform = transientWaveform;
        if (playbackKey is { } key)
        {
            if (!waveforms.TryGetValue(key, out var cached))
            {
                if (waveforms.Count >= 24) waveforms.Remove(waveforms.Keys.First());
                waveforms[key] = cached = new float[Controls.PlayerAudioVisual.WaveBins];
            }
            waveform = cached;
        }
        if (audio.IsPlaying && audio.Duration > TimeSpan.Zero)
        {
            var cursor = Math.Clamp((int)(position / audio.Duration * waveform.Length), 0, waveform.Length - 1);
            waveform[cursor] = Math.Max(waveform[cursor], audio.Peak);
        }
        AudioVisual.Update(audio.IsPlaying ? audio.Spectrum : null, waveform);
    }

    private void OnSoundSettings(object sender, RoutedEventArgs args)
    {
        if (advancedAudio is not { } output || sender is not Button button) return;
        var list = new StackPanel { Spacing = 8, MaxWidth = 360 };
        var enabled = new CheckBox { Content = Linguagem.T("Aplicar efeitos de áudio"), IsChecked = soundSettings.Enabled };
        var meters = new CheckBox { Content = Linguagem.T("Medidores de áudio"), IsChecked = soundMeters };
        list.Children.Add(enabled);
        list.Children.Add(meters);
        var normalize = new CheckBox { Content = Linguagem.T("Normalizar volume por tags"), IsChecked = soundSettings.Normalize };
        list.Children.Add(normalize);
        var routes = new ComboBox { Header = Linguagem.T("Canais de saída"), ItemsSource =
            new[] { "Estéreo", "Mono", "Só esquerdo", "Só direito", "Trocar esquerda/direita" }.Select(label => Linguagem.T(label)).ToArray(),
            SelectedIndex = (int)soundSettings.Route };
        list.Children.Add(routes);
        var bands = soundSettings.Bands?.ToArray() ?? new float[10];
        var bandControls = new Slider[10];
        var presets = new (string Label, float[] Db)[]
        {
            ("Plano", new float[10]),
            ("Realce de voz", [-8, -5, -3, -1, 1, 2, 4, 3, 0, 0]),
            ("Graves", [5, 4, 3, 1, 0, 0, 0, 0, 0, 0]),
            ("Agudos", [0, 0, 0, 0, 0, 0, 0, 1, 3, 4]),
        };
        var preset = new ComboBox { Header = Linguagem.T("Predefinição do equalizador"),
            ItemsSource = presets.Select(item => Linguagem.T(item.Label)).ToArray() };
        list.Children.Add(preset);
        Slider Add(string label, double value, double low, double high, double step)
        {
            var slider = new Slider { Header = label, Value = value, Minimum = low, Maximum = high, StepFrequency = step };
            list.Children.Add(slider);
            return slider;
        }
        var gain = Add(Linguagem.T("Pré-amplificação"), soundSettings.Gain, -24, 12, 1);
        var balance = Add(Linguagem.T("Balanço"), soundSettings.Balance, -1, 1, .05);
        var width = Add(Linguagem.T("Largura estéreo"), soundSettings.Width, 0, 2, .05);
        var compression = Add(Linguagem.T("Compressor"), soundSettings.Compression, 0, 1, .05);
        var crossfeed = Add(Linguagem.T("Crossfeed para fones"), soundSettings.Crossfeed, 0, .5, .05);
        var fadeIn = Add(Linguagem.T("Fade in (s)"), soundSettings.FadeIn, 0, 8, .25);
        var fadeOut = Add(Linguagem.T("Fade out (s)"), soundSettings.FadeOut, 0, 8, .25);
        var center = output.SourceChannels is 3 or 5 or 6 or 8 ? Add(Linguagem.T("Canal central"), soundSettings.Center, 0, 2, .05) : null;
        var lfe = output.SourceChannels is 6 or 8 ? Add(Linguagem.T("Canal LFE"), soundSettings.Lfe, 0, 1, .05) : null;
        var frequencies = new[] {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
        for (var i = 0; i < frequencies.Length; i++)
        {
            var slot = i;
            bandControls[slot] = Add($"{frequencies[slot]} Hz", bands[slot], -12, 12, 1);
            bandControls[slot].ValueChanged += (_, args) => { bands[slot] = (float)args.NewValue; Update(); };
        }
        void Update()
        {
            soundMeters = meters.IsChecked == true;
            soundSettings = new((uint)Math.Max(0, routes.SelectedIndex), (float)width.Value, (float)compression.Value,
                (float)crossfeed.Value, (float)gain.Value, (float)balance.Value, enabled.IsChecked == true, bands.ToArray(),
                (float)(center?.Value ?? soundSettings.Center), (float)(lfe?.Value ?? soundSettings.Lfe),
                normalize.IsChecked == true, fadeIn.Value, fadeOut.Value);
            if (ReferenceEquals(advancedAudio, output)) output.Sound = soundSettings;
        }
        enabled.Checked += (_, _) => Update();
        enabled.Unchecked += (_, _) => Update();
        meters.Checked += (_, _) => Update();
        meters.Unchecked += (_, _) => Update();
        normalize.Checked += (_, _) => Update();
        normalize.Unchecked += (_, _) => Update();
        routes.SelectionChanged += (_, _) => Update();
        foreach (var control in new[] { gain, balance, width, compression, crossfeed, fadeIn, fadeOut })
            control.ValueChanged += (_, _) => Update();
        if (center is not null) center.ValueChanged += (_, _) => Update();
        if (lfe is not null) lfe.ValueChanged += (_, _) => Update();
        preset.SelectionChanged += (_, _) =>
        {
            if (preset.SelectedIndex < 0) return;
            var values = presets[preset.SelectedIndex].Db;
            for (var i = 0; i < values.Length; i++) bandControls[i].Value = values[i];
        };
        var popup = new Flyout { Content = new ScrollViewer { Content = list, MaxHeight = 540 } };
        popup.ShowAt(button);
    }

    private void ChangeTempoPreset(object sender, SelectionChangedEventArgs args)
    {
        if (sender is not ComboBox picker || picker.SelectedIndex < 0) return;
        var (speed, mode, pitch) = picker.SelectedIndex switch
        {
            0 => (.75, PlayerPitchMode.Preserve, 0),
            1 => (1.0, PlayerPitchMode.Independent, -2),
            2 => (.5, PlayerPitchMode.Preserve, 0),
            3 => (1.5, PlayerPitchMode.Preserve, 0),
            _ => (1.25, PlayerPitchMode.FollowTempo, 0)
        };
        AudioSpeed.Value = speed;
        AudioPitchMode.SelectedIndex = (int)mode;
        AudioPitch.Value = pitch;
        AudioCents.Value = 0;
        OnApplyAudioSettings(sender, args);
    }
}
