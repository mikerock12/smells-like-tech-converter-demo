using System.Globalization;
using System.Runtime.InteropServices;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using SmellsLikeTech.Converter.Desktop.Controls;
using SmellsLikeTech.Converter.Desktop.Services;
using Windows.Media.Core;
using Windows.Media.Playback;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// A barra de controles e o palco da música. A barra serve ao tocador padrão, à reserva do FFmpeg e ao
/// áudio avançado: faixa de áudio, legendas, velocidade e tela cheia ficam ao lado da linha do tempo.
/// Na tela cheia ela fica sobre o vídeo e some quando o mouse para.
/// </summary>
public sealed partial class PlayerPage
{
    private const int HideAfterMs = 3000;
    private DispatcherQueueTimer? hideTimer;
    private DispatcherQueueTimer? tapTimer;
    private Windows.Foundation.Point lastPointer;
    private bool cursorHidden;
    private float? mutedVolume;
    private TimeSpan? queuedSeek;
    private PlayerSpectrumFollower? spectrum;
    private (string Path, int Track) spectrumSource;
    private bool? resumeAfterReopen;

    [DllImport("user32.dll")]
    private static extern int ShowCursor([MarshalAs(UnmanagedType.Bool)] bool show);

    private bool PlayingNow => advancedAudio?.IsPlaying ?? player?.PlaybackSession.PlaybackState == MediaPlaybackState.Playing;

    /// <summary>Música, ou vídeo que está só com o som: o palco mostra o espectro.</summary>
    private bool ShowsAudioVisual => player is not null && (advancedAudio is null ? !standardIsVideo : advancedAudio is PlayerAdvancedAudio);

    private void InitializeTransport()
    {
        TransportBar.Speeds = PlaybackRates;
        TransportBar.AudioMenu = BuildAudioMenu;
        TransportBar.SubtitlesMenu = BuildSubtitlesMenu;
        TransportBar.PlayRequested += () => _ = TogglePlaybackAsync();
        TransportBar.StopRequested += () => _ = StopPlaybackAsync();
        TransportBar.BackRequested += () => _ = SkipAsync(-skipSeconds);
        TransportBar.ForwardRequested += () => _ = SkipAsync(skipSeconds);
        TransportBar.PreviousRequested += () => MoveInQueue(-1);
        TransportBar.NextRequested += () => MoveInQueue(1);
        TransportBar.MuteRequested += ToggleMute;
        TransportBar.VolumeRequested += SetVolume;
        TransportBar.SeekRequested += position => _ = SeekPlaybackAsync(position);
        TransportBar.SpeedRequested += speed => _ = SetSpeedAsync(speed);
        TransportBar.MoreRequested += () => OnPlaybackOptions(TransportBar, new RoutedEventArgs());
        TransportBar.FullScreenRequested += () => SetFullScreen(!fullScreen);
        AudioVisual.Source = VisualFrame;
        files.CollectionChanged += (_, _) => TransportBar.SetQueue(files.Count);

        hideTimer = DispatcherQueue.CreateTimer();
        hideTimer.Interval = TimeSpan.FromMilliseconds(HideAfterMs);
        hideTimer.IsRepeating = false;
        hideTimer.Tick += (_, _) => Guard(HideControls);
        tapTimer = DispatcherQueue.CreateTimer();
        tapTimer.Interval = TimeSpan.FromMilliseconds(260);
        tapTimer.IsRepeating = false;
        tapTimer.Tick += (_, _) => _ = TogglePlaybackAsync();
        RootGrid.AddHandler(UIElement.PointerMovedEvent, new PointerEventHandler(OnPointerActivity), true);
        RootGrid.AddHandler(UIElement.PointerPressedEvent, new PointerEventHandler(OnPointerActivity), true);
        foreach (var stage in new FrameworkElement[] { VideoViewport, AudioVisual })
        {
            stage.Tapped += OnStageTapped;
            stage.DoubleTapped += OnStageDoubleTapped;
        }
    }

    // ---------------------------------------------------------------- reprodução

    private async Task TogglePlaybackAsync()
    {
        if (player is not { } standard || audioOpen is not null) return;
        if (advancedAudio is { } audio)
        {
            if (audio.IsEnded) await OpenAdvancedAudioAsync(TimeSpan.Zero, true, audioSettings);
            else
            {
                try
                {
                    if (audio.IsPlaying) audio.Pause();
                    else audio.Play();
                }
                catch (Exception error) when (error is not OutOfMemoryException)
                {
                    RestoreStandardAudio(audio, false);
                    Status.Text = Linguagem.T("O processamento de áudio foi interrompido. A reprodução padrão está disponível.");
                    return;
                }
            }
            UpdateAudioClock();
        }
        else if (PlayingNow) standard.Pause();
        else
        {
            var session = standard.PlaybackSession;
            if (session.CanSeek && session.NaturalDuration > TimeSpan.Zero && session.Position >= session.NaturalDuration - TimeSpan.FromMilliseconds(80))
                session.Position = TimeSpan.Zero;
            standard.Play();
        }
        ShowControls();
        UpdateTransportBar();
    }

    private async Task StopPlaybackAsync()
    {
        if (advancedAudio is not null) await OpenAdvancedAudioAsync(TimeSpan.Zero, false, audioSettings);
        else if (player is { } standard)
        {
            standard.Pause();
            if (standard.PlaybackSession.CanSeek) standard.PlaybackSession.Position = TimeSpan.Zero;
        }
        UpdateTransportBar();
    }

    private Task SkipAsync(double seconds) => SeekPlaybackAsync(CurrentPlaybackPosition + TimeSpan.FromSeconds(seconds));

    private void MoveInQueue(int step)
    {
        if (files.Count < 2) return;
        Queue.SelectedIndex = (Queue.SelectedIndex + step + files.Count) % files.Count;
    }

    private void ToggleMute()
    {
        if (advancedAudio is { } audio)
        {
            if (mutedVolume is { } before) (audio.Volume, mutedVolume) = (before, null);
            else (mutedVolume, audio.Volume) = (audio.Volume > 0 ? audio.Volume : 1f, 0);
        }
        else if (player is { } standard)
        {
            if (!standard.IsMuted && standard.Volume <= 0) standard.Volume = 1;
            else standard.IsMuted = !standard.IsMuted;
        }
        UpdateTransportBar();
    }

    private void SetVolume(double volume)
    {
        volume = Math.Clamp(volume, 0, 1);
        mutedVolume = null;
        if (advancedAudio is { } audio) audio.Volume = (float)volume;
        else if (player is { } standard)
        {
            standard.Volume = volume;
            if (volume > 0) standard.IsMuted = false;
        }
    }

    private async Task SetSpeedAsync(double speed)
    {
        if (advancedAudio is { } audio) await OpenAdvancedAudioAsync(audio.Position, audio.IsPlaying, audioSettings with { Speed = speed });
        else if (player is { } standard)
        {
            try { standard.PlaybackSession.PlaybackRate = speed; }
            catch (Exception error) when (error is not OutOfMemoryException)
            {
                Status.Text = Linguagem.T("Este dispositivo recusou o ajuste de reprodução.");
            }
        }
        UpdateTransportBar();
    }

    private void UpdateTransportBar()
    {
        if (player is not { } standard) return;
        var session = standard.PlaybackSession;
        TransportBar.Update(new(CurrentPlaybackPosition, advancedAudio?.Duration ?? session.NaturalDuration,
            advancedAudio is not null || session.CanSeek, PlayingNow, advancedAudio?.Volume ?? standard.Volume,
            advancedAudio is null ? standard.IsMuted : mutedVolume is not null,
            advancedAudio is null ? session.PlaybackRate : audioSettings.Speed, SubtitlesOn));
        FollowSpectrum();
        UpdateStageNotice();
    }

    /// <summary>Mostra a barra e o palco certos para o que está aberto.</summary>
    private void RefreshStage()
    {
        var open = player is not null;
        TransportBar.Visibility = open ? Visibility.Visible : Visibility.Collapsed;
        TransportBar.SetQueue(files.Count);
        TransportBar.SetKind(standardIsVideo);
        var visual = ShowsAudioVisual;
        AudioVisual.Visibility = visual ? Visibility.Visible : Visibility.Collapsed;
        if (visual)
        {
            AudioVisual.Title = activeFile?.DisplayName ?? "";
            AudioVisual.Start();
        }
        else
        {
            AudioVisual.Stop();
            CloseSpectrum();
        }
        ApplyChrome();
    }

    // ---------------------------------------------------------------- espectro

    private PlayerVisualFrame VisualFrame()
    {
        var playing = PlayingNow;
        spectrum?.Follow(CurrentPlaybackPosition, playing);
        return new(playing, spectrum?.Bands, WaveformOf(playing));
    }

    private void FollowSpectrum()
    {
        if (!ShowsAudioVisual || activeFile is not { Path.Length: > 0 } file) return;
        var source = (file.Path, SelectedAudioTrack);
        if (spectrum is not null && spectrumSource == source) return;
        spectrum?.Dispose();
        spectrumSource = source;
        spectrum = new PlayerSpectrumFollower(source.Path, source.SelectedAudioTrack);
    }

    private void CloseSpectrum()
    {
        spectrum?.Dispose();
        spectrum = null;
    }

    // ---------------------------------------------------------------- faixas de áudio

    private int SelectedAudioTrack => advancedAudio is not null ? audioSettings.AudioTrack
        : ffmpegMedia is { } reserve ? reserve.AudioTrack
        : Math.Max(0, activePlaybackItem?.AudioTracks.SelectedIndex ?? 0);

    private List<string> AudioTrackLabels()
    {
        if (ffmpegMedia is { } reserve)
            return [.. reserve.Info.Tracks.Select((track, index) => TrackLabel(index, track.Title, track.Language, track.Channels))];
        var labels = new List<string>();
        if (activePlaybackItem is not { } item) return labels;
        for (var index = 0; index < item.AudioTracks.Count; index++)
        {
            var track = item.AudioTracks[index];
            var channels = 0;
            try { channels = (int)track.GetEncodingProperties().ChannelCount; }
            catch (Exception error) when (error is COMException or ArgumentException) { }
            labels.Add(TrackLabel(index, track.Name, track.Language, channels));
        }
        return labels;
    }

    /// <summary>"Português · Comentários · 5.1", ou "Faixa 2" quando o arquivo não diz nada.</summary>
    internal static string TrackLabel(int index, string? title, string? language, int channels)
    {
        var parts = new List<string>();
        if (LanguageName(language) is { } spoken) parts.Add(spoken);
        if (!string.IsNullOrWhiteSpace(title) && !parts.Contains(title.Trim(), StringComparer.CurrentCultureIgnoreCase)) parts.Add(title.Trim());
        if (parts.Count == 0) parts.Add(Linguagem.T("Faixa {0}", index + 1));
        if (channels > 0) parts.Add(channels switch { 1 => Linguagem.T("Mono"), 2 => Linguagem.T("Estéreo"), 6 => "5.1", 8 => "7.1", _ => $"{channels}.0" });
        return string.Join(" · ", parts);
    }

    private static readonly Lazy<Dictionary<string, string>> TwoLetter = new(() =>
    {
        var codes = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (var culture in CultureInfo.GetCultures(CultureTypes.NeutralCultures))
            if (culture.TwoLetterISOLanguageName.Length == 2) codes.TryAdd(culture.ThreeLetterISOLanguageName, culture.TwoLetterISOLanguageName);
        foreach (var (old, code) in new[] { ("alb", "sq"), ("arm", "hy"), ("baq", "eu"), ("bur", "my"), ("chi", "zh"), ("cze", "cs"), ("dut", "nl"), ("fre", "fr"), ("geo", "ka"),
            ("ger", "de"), ("gre", "el"), ("ice", "is"), ("mac", "mk"), ("may", "ms"), ("per", "fa"), ("rum", "ro"), ("slo", "sk"), ("tib", "bo"), ("wel", "cy") }) codes[old] = code;
        return codes;
    });

    private static string? LanguageName(string? code)
    {
        if (string.IsNullOrWhiteSpace(code) || code.Equals("und", StringComparison.OrdinalIgnoreCase)) return null;
        // Os contêineres trazem o idioma em três letras ("por", "ger"); o Windows só dá nome às de duas.
        if (code.Length == 3 && TwoLetter.Value.TryGetValue(code, out var two)) code = two;
        try
        {
            var name = new Windows.Globalization.Language(code).DisplayName;
            return name.Length == 0 ? code : char.ToUpper(name[0], CultureInfo.CurrentCulture) + name[1..];
        }
        catch (Exception error) when (error is ArgumentException or COMException) { return code; }
    }

    private MenuFlyout BuildAudioMenu()
    {
        var menu = new MenuFlyout();
        var labels = AudioTrackLabels();
        if (labels.Count == 0) menu.Items.Add(new MenuFlyoutItem { Text = Linguagem.T("Sem faixas de áudio"), IsEnabled = false });
        var chosen = SelectedAudioTrack;
        for (var index = 0; index < labels.Count; index++)
        {
            var track = index;
            var item = new RadioMenuFlyoutItem { Text = labels[index], GroupName = "faixa", IsChecked = index == chosen };
            item.Click += (_, _) => _ = SelectAudioTrackAsync(track);
            menu.Items.Add(item);
        }
        if (AudioMode.Visibility == Visibility.Visible && AudioMode.IsEnabled)
        {
            menu.Items.Add(new MenuFlyoutSeparator());
            menu.Items.Add(MenuAction(Linguagem.T(advancedAudio is null ? "Usar áudio avançado" : "Voltar à reprodução padrão"),
                () => OnAudioMode(TransportBar, new RoutedEventArgs())));
        }
        return menu;
    }

    private static MenuFlyoutItem MenuAction(string text, Action action, bool enabled = true)
    {
        var item = new MenuFlyoutItem { Text = text, IsEnabled = enabled };
        item.Click += (_, _) => action();
        return item;
    }

    private async Task SelectAudioTrackAsync(int index)
    {
        if (audioOpen is not null || index == SelectedAudioTrack || activeFile is not { } file) return;
        try
        {
            if (advancedAudio is { } processed)
            {
                await OpenAdvancedAudioAsync(processed.Position, processed.IsPlaying, audioSettings with { AudioTrack = index });
                if (audioSettings.AudioTrack == index && ffmpegMedia is null) SetStandardTrack(index);
            }
            else if (ffmpegMedia is not null) await ReopenReserveAsync(index);
            else if (activePlaybackItem is { } item && index < item.AudioTracks.Count)
            {
                // Um codec que o Windows não decodifica ficaria mudo: o FFmpeg assume o arquivo nessa faixa.
                if (item.AudioTracks[index].SupportInfo.DecoderStatus is MediaDecoderStatus.UnsupportedSubtype or MediaDecoderStatus.UnsupportedEncoderProperties
                    && file.Path.Length != 0 && PlayerFfmpegMedia.Tools() is not null)
                {
                    pendingRestorePositionUs = CurrentMediaPositionUs();
                    await OpenWithFfmpegAsync(file, generation, PlayingNow, index);
                }
                else SetStandardTrack(index);
            }
            HandoffBar.SelectAudio(index);
            SavePlayerSession();
        }
        catch (Exception error) when (error is COMException or ArgumentException)
        {
            Status.Text = Linguagem.T("Este dispositivo recusou a seleção da trilha.");
        }
        UpdateTransportBar();
    }

    private void SetStandardTrack(int index)
    {
        if (activePlaybackItem is { } item && index < item.AudioTracks.Count) item.AudioTracks.SelectedIndex = index;
    }

    /// <summary>A reserva do FFmpeg entrega uma faixa por vez: trocar reabre a leitura no mesmo ponto, no mesmo tocador.</summary>
    private async Task ReopenReserveAsync(int track)
    {
        if (player is not { } standard || ffmpegMedia is not { } previous || activeFile is not { } file || activePlaybackItem is not { } before) return;
        var selected = generation;
        Status.Text = Linguagem.T("Trocando a faixa de áudio…");
        PlayerFfmpegMedia? next = null;
        try { next = await PlayerFfmpegMedia.OpenAsync(file.Path, track, CancellationToken.None); }
        catch (Exception error) when (error is not OutOfMemoryException) { App.Services.Log.Error("player_ffmpeg", file.Name, error); }
        if (selected != generation || !ReferenceEquals(ffmpegMedia, previous))
        {
            next?.Dispose();
            return;
        }
        Status.Text = file.Name;
        if (next is null)
        {
            Status.Text = Linguagem.T("Este dispositivo recusou a seleção da trilha.");
            return;
        }
        SavePlayerSession();
        resumeAfterReopen = PlayingNow;
        pendingRestorePositionUs = CurrentMediaPositionUs();
        standard.Pause();
        var oldSource = mediaSource;
        ffmpegMedia = next;
        mediaSource = MediaSource.CreateFromMediaStreamSource(next.Source);
        var item = new MediaPlaybackItem(mediaSource);
        item.ApplyDisplayProperties(before.GetDisplayProperties());
        activePlaybackItem = item;
        standard.Source = item;
        oldSource?.Dispose();
        previous.Dispose();
    }

    // ---------------------------------------------------------------- legendas

    private readonly List<SubtitleState> subtitleLibrary = [];
    private bool subtitlesShown = true;
    private string lastNotice = "";
    private long noticeUntil;

    private bool SubtitlesOn => subtitlesShown && subtitles.Any(state => state is not null);

    /// <summary>Toda legenda que já esteve numa trilha deste vídeo continua no menu, com a edição feita nela.</summary>
    private void RememberSubtitles()
    {
        foreach (var state in subtitles)
        {
            if (state is null || subtitleLibrary.Contains(state)) continue;
            subtitleLibrary.RemoveAll(old => old.Name == state.Name && old.Translated == state.Translated && old.Embedded == state.Embedded
                && !subtitles.Contains(old));
            subtitleLibrary.Add(state);
        }
    }

    private MenuFlyout BuildSubtitlesMenu()
    {
        RememberSubtitles();
        var menu = new MenuFlyout();
        AddSubtitleChoices(menu.Items, 0, "legenda");
        var second = new MenuFlyoutSubItem { Text = Linguagem.T("Segunda legenda") };
        AddSubtitleChoices(second.Items, 1, "legenda-2");
        menu.Items.Add(second);
        menu.Items.Add(new MenuFlyoutSeparator());
        menu.Items.Add(MenuAction(Linguagem.T("Abrir legenda…"), () =>
        {
            SubtitleSlot.SelectedIndex = 0;
            OnOpenSubtitle(TransportBar, new RoutedEventArgs());
        }));
        if (asrWork is not null) menu.Items.Add(MenuAction(Linguagem.T("Cancelar a legenda automática"), () => asrWork?.Cancel()));
        else if (activeFile is { Path.Length: > 0 }) menu.Items.Add(MenuAction(Linguagem.T("Gerar legenda automática"), GenerateFromMenu));
        menu.Items.Add(MenuAction(Linguagem.T("Mais opções de legenda"), OpenSubtitleSettings));
        return menu;
    }

    private void AddSubtitleChoices(IList<MenuFlyoutItemBase> items, int slot, string group)
    {
        var current = subtitles[slot];
        var shown = subtitlesShown && current is not null;
        void Choice(string text, bool selected, Action action, bool enabled = true)
        {
            var item = new RadioMenuFlyoutItem { Text = text, GroupName = group, IsChecked = selected, IsEnabled = enabled };
            item.Click += (_, _) => action();
            items.Add(item);
        }
        Choice(Linguagem.T("Desativada"), !shown, () =>
        {
            // A principal só se esconde, com a edição guardada; a segunda sai da tela.
            if (slot == 0) subtitlesShown = false;
            else UseSubtitle(1, null);
            UpdateSubtitleOverlay();
            UpdateTransportBar();
        });
        foreach (var state in subtitleLibrary.Where(state => state.Embedded is null))
            Choice(state.Translated ? $"{state.Name} · {Linguagem.T("Traduzida")}" : state.Name, shown && ReferenceEquals(current, state), () => UseSubtitle(slot, state));
        foreach (var track in embedded)
        {
            var known = subtitleLibrary.FirstOrDefault(state => state.Embedded == track.Order);
            var label = EmbeddedLabel(track);
            Choice(track.Text ? label : $"{label} · {Linguagem.T("imagem, sem OCR")}", shown && known is not null && ReferenceEquals(current, known), () =>
            {
                if (known is not null) UseSubtitle(slot, known);
                else _ = ExtractEmbeddedAsync(track, slot);
            }, track.Text);
        }
    }

    private static string EmbeddedLabel(Engine.FFmpeg.EmbeddedSubtitle track)
    {
        var spoken = LanguageName(track.Language);
        var title = string.IsNullOrWhiteSpace(track.Title) || string.Equals(track.Title.Trim(), spoken, StringComparison.CurrentCultureIgnoreCase) ? null : track.Title.Trim();
        var parts = new[] { spoken, title }.Where(part => part is not null).ToList();
        return parts.Count == 0 ? Linguagem.T("Legenda {0}", track.Order + 1) : string.Join(" · ", parts);
    }

    private void UseSubtitle(int slot, SubtitleState? state)
    {
        RememberSubtitles();
        subtitles[slot] = state;
        if (state is not null) subtitlesShown = true;
        SubtitleSlot.SelectedIndex = slot;
        RefreshSubtitleEditor();
        UpdateSubtitleOverlay();
        UpdateTransportBar();
    }

    private void GenerateFromMenu()
    {
        if (!GenerateSubtitles.IsEnabled)
        {
            OpenSubtitleSettings();
            SubtitleStatus.Text = Linguagem.T("Baixe um modelo do Whisper em Configurações → Motores para gerar a legenda.");
            return;
        }
        SubtitleSlot.SelectedIndex = 0;
        OnGenerateSubtitles(TransportBar, new RoutedEventArgs());
    }

    private void OpenSubtitleSettings()
    {
        if (fullScreen) SetFullScreen(false);
        ShowSettings.IsChecked = true;
        ApplyChrome();
        DispatcherQueue.TryEnqueue(DispatcherQueuePriority.Low, () => Guard(() =>
        {
            SubtitlePanel.StartBringIntoView();
            SubtitleSlot.Focus(FocusState.Programmatic);
        }));
    }

    /// <summary>Com o painel de legendas fora da tela, o andamento da extração e da transcrição aparece sobre o vídeo.</summary>
    private void UpdateStageNotice()
    {
        var text = SubtitleStatus.Text;
        var now = Environment.TickCount64;
        if (text != lastNotice)
        {
            lastNotice = text;
            noticeUntil = now + 4000;
        }
        var hidden = fullScreen || ShowSettings.IsChecked != true;
        var show = standardIsVideo && hidden && text.Length > 0 && (asrWork is not null || now < noticeUntil);
        if (show && StageNoticeText.Text != text) StageNoticeText.Text = text;
        StageNotice.Visibility = show ? Visibility.Visible : Visibility.Collapsed;
    }

    // ---------------------------------------------------------------- tela cheia

    private void OnPointerActivity(object sender, PointerRoutedEventArgs args)
    {
        if (!fullScreen) return;
        // O Windows repete o evento quando a tela muda debaixo de um mouse parado.
        var position = args.GetCurrentPoint(RootGrid).Position;
        if (Math.Abs(position.X - lastPointer.X) < 2 && Math.Abs(position.Y - lastPointer.Y) < 2) return;
        lastPointer = position;
        ShowControls();
    }

    private void ShowControls()
    {
        if (cursorHidden)
        {
            cursorHidden = false;
            ShowCursor(true);
        }
        if (player is not null && TransportBar.Visibility != Visibility.Visible) TransportBar.Visibility = Visibility.Visible;
        if (fullScreen) ExitFullScreen.Visibility = Visibility.Visible;
        hideTimer?.Stop();
        if (fullScreen && player is not null) hideTimer?.Start();
    }

    private void HideControls()
    {
        if (!fullScreen || player is null) return;
        if (!PlayingNow || TransportBar.MenuOpen)
        {
            hideTimer?.Start();
            return;
        }
        TransportBar.Visibility = ExitFullScreen.Visibility = Visibility.Collapsed;
        if (cursorHidden) return;
        cursorHidden = true;
        ShowCursor(false);
    }

    private void OnStageTapped(object sender, TappedRoutedEventArgs args)
    {
        if (player is null) return;
        args.Handled = true;
        // No toque, o primeiro só traz os controles de volta; com o mouse, reproduz ou pausa.
        if (args.PointerDeviceType != Microsoft.UI.Input.PointerDeviceType.Mouse)
        {
            ShowControls();
            return;
        }
        tapTimer?.Stop();
        tapTimer?.Start();
    }

    private void OnStageDoubleTapped(object sender, DoubleTappedRoutedEventArgs args)
    {
        if (player is null) return;
        args.Handled = true;
        tapTimer?.Stop();
        SetFullScreen(!fullScreen);
    }
}
