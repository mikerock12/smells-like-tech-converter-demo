using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using SmellsLikeTech.Converter.Desktop.Services;
using Windows.Media.Playback;
using PlaybackEvent = SmellsLikeTech.Converter.Desktop.Services.PlayerTransport.Operation;

namespace SmellsLikeTech.Converter.Desktop.Pages;

public sealed partial class PlayerPage
{
    private readonly DispatcherQueueTimer audioTicker;
    private IPlayerProcessedAudio? advancedAudio;
    private CancellationTokenSource? audioOpen;
    private static readonly int[] AudioRates = [0, 44100, 48000, 96000, 192000];
    private PlayerTempoSettings audioSettings = new(1.0, PlayerPitchMode.Preserve, 0.0);

    private TimeSpan CurrentPlaybackPosition => advancedAudio?.Position ?? player?.PlaybackSession.Position ?? TimeSpan.Zero;

    private async Task SeekPlaybackAsync(TimeSpan destination)
    {
        if (audioOpen is not null) return;
        if (advancedAudio is { } audio)
        {
            var position = TimeSpan.FromTicks(Math.Clamp(destination.Ticks, 0, audio.Duration.Ticks));
            await OpenAdvancedAudioAsync(position, audio.IsPlaying, audioSettings);
        }
        else if (player?.PlaybackSession is { CanSeek: true } playback)
        {
            playbackEnded = false;
            playback.Position = TimeSpan.FromTicks(Math.Clamp(destination.Ticks, 0, playback.NaturalDuration.Ticks));
        }
    }

    private async void OnAudioMode(object sender, RoutedEventArgs args)
    {
        if (advancedAudio is { } current)
        {
            RestoreStandardAudio(current, current.IsPlaying);
            return;
        }
        if (player is not { } standard) return;
        await OpenAdvancedAudioAsync(standard.PlaybackSession.Position,
            standard.PlaybackSession.PlaybackState == MediaPlaybackState.Playing, SettingsFor(standard), standardIsVideo);
    }

    private async void OnOnlyAudioMode(object sender, RoutedEventArgs args)
    {
        if (advancedAudio is { } current)
        {
            await OpenAdvancedAudioAsync(current.Position, current.IsPlaying, audioSettings, current is not PlayerProcessedVideo);
        }
        else if (player is { } standard)
        {
            await OpenAdvancedAudioAsync(standard.PlaybackSession.Position,
                standard.PlaybackSession.PlaybackState == MediaPlaybackState.Playing, SettingsFor(standard), false);
        }
    }

    private PlayerTempoSettings SettingsFor(MediaPlayer standard)
    {
        var playback = standard.PlaybackSession;
        var settings = audioSettings with { Speed = Math.Clamp(playback.PlaybackRate, .25, 4) };
        return standard.Source is MediaPlaybackItem item ? settings with
        {
            AudioTrack = Math.Max(0, item.AudioTracks.SelectedIndex),
            VideoTrack = Math.Max(0, item.VideoTracks.SelectedIndex),
        } : settings;
    }

    private async void OnAudioPlay(object sender, RoutedEventArgs args)
    {
        if (advancedAudio is not { } audio || audioOpen is not null) return;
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

    private async void OnAudioStop(object sender, RoutedEventArgs args)
    {
        if (advancedAudio is not null) await OpenAdvancedAudioAsync(TimeSpan.Zero, false, audioSettings);
    }

    private async void OnAudioSeek(object sender, RoutedEventArgs args)
    {
        if (advancedAudio is not { } audio || !double.IsFinite(AudioPosition.Value)) return;
        var position = TimeSpan.FromSeconds(Math.Clamp(AudioPosition.Value, 0.0, audio.Duration.TotalSeconds));
        await OpenAdvancedAudioAsync(position, audio.IsPlaying, audioSettings);
    }

    private async void OnApplyAudioSettings(object sender, RoutedEventArgs args)
    {
        if (advancedAudio is not { } audio || !double.IsFinite(AudioSpeed.Value) || !double.IsFinite(AudioPitch.Value)
            || AudioPitchMode.SelectedIndex is < 0 or > 2) return;
        var settings = audioSettings with
        {
            Speed = Math.Clamp(AudioSpeed.Value, 0.25, 4.0),
            Mode = (PlayerPitchMode)AudioPitchMode.SelectedIndex,
            Semitones = Math.Clamp(AudioPitch.Value, -12.0, 12.0) +
                (double.IsFinite(AudioCents.Value) ? Math.Clamp(AudioCents.Value, -50.0, 50.0) / 100 : 0),
            OutputRate = AudioRates[Math.Max(0, AudioOutputRate.SelectedIndex)],
        };
        if (settings != audioSettings) await OpenAdvancedAudioAsync(audio.Position, audio.IsPlaying, settings);
    }

    private void OnAudioPitchModeChanged(object sender, SelectionChangedEventArgs args)
    {
        if (AudioPitch is { } pitch) pitch.IsEnabled = AudioPitchMode.SelectedIndex == (int)PlayerPitchMode.Independent;
    }

    private void OnAudioVolumeChanged(object sender, RangeBaseValueChangedEventArgs args)
    {
        if (advancedAudio is { } audio) audio.Volume = (float)args.NewValue;
    }

    private async Task OpenAdvancedAudioAsync(TimeSpan position, bool play, PlayerTempoSettings settings, bool? showVideo = null)
    {
        if (activeFile is not { Path.Length: > 0 } file || audioOpen is not null || player is not { } standard) return;
        using var cancellation = new CancellationTokenSource();
        audioOpen = cancellation;
        AudioMode.IsEnabled = OnlyAudioMode.IsEnabled = false;
        AdvancedAudioPanel.IsEnabled = false;
        var previous = advancedAudio;
        var selected = generation;
        audioTicker.Stop();
        IPlayerProcessedAudio? opened = null;
        try
        {
            if (previous is not null) previous.Pause();
            else standard.Pause();
            opened = (showVideo ?? previous is PlayerProcessedVideo)
                ? await PlayerProcessedVideo.OpenAsync(file.Path, position, settings, soundSettings, cancellation.Token)
                : await PlayerAdvancedAudio.OpenAsync(file.Path, position, settings, soundSettings, cancellation.Token);
            if (generation != selected || cancellation.IsCancellationRequested) return;
            var volume = previous?.Volume ?? (standard.IsMuted ? 0f : (float)standard.Volume);
            opened.Volume = volume;
            if (play) opened.Play();
            var video = opened as PlayerProcessedVideo;
            DetachVideoFilters();
            Media.AreTransportControlsEnabled = false;
            Media.SetMediaPlayer(video?.Player ?? standard);
            previous?.Dispose();
            advancedAudio = opened;
            opened = null;
            audioSettings = settings;
            AudioSpeed.Value = settings.Speed;
            playbackEnded = false;
            advancedAudio.Analyze = showAudioVisual;
            AudioVolume.Value = volume;
            AudioRateInfo.Text = advancedAudio is PlayerAdvancedAudio wasapi
                ? $"PCM {wasapi.ProcessRate:N0} Hz · WASAPI {wasapi.WasapiRate:N0} Hz"
                : $"PCM {advancedAudio.ProcessRate:N0} Hz · WinRT";
            SoundOptions.IsEnabled = advancedAudio.StereoEffectsAvailable;
            AudioPosition.Maximum = advancedAudio.Duration.TotalSeconds;
            AudioPosition.Value = advancedAudio.Start.TotalSeconds;
            AudioMode.Content = Linguagem.T("Voltar à reprodução padrão");
            AdvancedAudioPanel.Visibility = Visibility.Visible;
            Grid.SetRow(AdvancedAudioPanel, video is null ? 0 : 1);
            if (video is null) AdvancedAudioPanel.ClearValue(MaxHeightProperty);
            else AdvancedAudioPanel.MaxHeight = 240;
            OnlyAudioMode.Content = Linguagem.T(video is null ? "Mostrar vídeo" : "Ouvir só o áudio");
            Media.Visibility = video is null ? Visibility.Collapsed : Visibility.Visible;
            ApplyVideoOptions();
            Status.Text = file.Name;
            UpdateAudioClock();
        }
        catch (OperationCanceledException) when (cancellation.IsCancellationRequested) { }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            if (selected != generation) return;
            try
            {
                if (play)
                {
                    if (previous is not null) previous.Play();
                    else standard.Play();
                }
            }
            catch (Exception restartError) when (restartError is not OutOfMemoryException)
            {
                if (previous is not null) RestoreStandardAudio(previous, false);
            }
            Status.Text = Linguagem.T("O processamento de áudio não está disponível neste dispositivo.");
        }
        finally
        {
            opened?.Dispose();
            if (ReferenceEquals(audioOpen, cancellation))
            {
                audioOpen = null;
                AudioMode.IsEnabled = OnlyAudioMode.IsEnabled = true;
                AdvancedAudioPanel.IsEnabled = true;
                if (advancedAudio is not null) audioTicker.Start();
            }
        }
    }

    private void UpdateAudioClock()
    {
        if (advancedAudio is not { } audio) return;
        if (audio.Failure is not null)
        {
            RestoreStandardAudio(audio, false);
            Status.Text = Linguagem.T("O processamento de áudio foi interrompido. A reprodução padrão está disponível.");
            return;
        }
        var playing = audio.IsPlaying;
        AudioMeters.Text = soundMeters && playing && soundSettings.Enabled && audio.StereoEffectsAvailable
            ? $"{Linguagem.T("Pico de áudio")} {audio.Peak:P0} · {Linguagem.T("Nível RMS")} {audio.Rms:P0}" : "";
        var position = audio.Position;
        if (audioOpen is null)
        {
            if (playing && loopStart is { } loop && loopEnd is { } end && position >= end)
            {
                _ = OpenAdvancedAudioAsync(loop, true, audioSettings);
                return;
            }
            if (audio.IsEnded && !playbackEnded)
            {
                if (loopStart is { } a && loopEnd is not null) _ = OpenAdvancedAudioAsync(a, true, audioSettings);
                else if (player?.IsLoopingEnabled == true || AdvanceQueue()) _ = OpenAdvancedAudioAsync(TimeSpan.Zero, true, audioSettings);
                if (!ReferenceEquals(advancedAudio, audio) || audioOpen is not null) return;
            }
        }
        UpdateAudioVisual(audio, position);
        transport?.Command(audio.IsEnded ? PlaybackEvent.Ended : playing ? PlaybackEvent.Playing : PlaybackEvent.Paused);
        transport?.Command(PlaybackEvent.Clock, position.Ticks / 10);
        AudioClock.Text = $"{position:hh\\:mm\\:ss} / {audio.Duration:hh\\:mm\\:ss}";
        AudioPlayGlyph.Glyph = playing ? "\uE769" : "\uE768";
        AutomationProperties.SetName(AudioPlay, Linguagem.T(playing ? "Pausar" : "Reproduzir"));
        ToolTipService.SetToolTip(AudioPlay, Linguagem.T(playing ? "Pausar" : "Reproduzir"));
    }

    private void RestoreStandardAudio(IPlayerProcessedAudio audio, bool play)
    {
        var position = audio.Position;
        var volume = audio.Volume;
        advancedAudio = null;
        audioTicker.Stop();
        DetachVideoFilters();
        Media.SetMediaPlayer(player);
        Media.AreTransportControlsEnabled = true;
        audio.Dispose();
        AdvancedAudioPanel.Visibility = Visibility.Collapsed;
        Media.Visibility = PlaybackOptions.Visibility = Visibility.Visible;
        AudioMode.Content = Linguagem.T("Usar áudio avançado");
        OnlyAudioMode.Content = Linguagem.T("Ouvir só o áudio");
        if (player is not { } standard) return;
        standard.Volume = volume;
        if (volume > 0) standard.IsMuted = false;
        standard.PlaybackSession.Position = position;
        if (play) standard.Play();
        ApplyVideoOptions();
    }

    private void CloseAdvancedAudio()
    {
        audioOpen?.Cancel();
        audioOpen = null;
        audioTicker.Stop();
        if (advancedAudio is PlayerProcessedVideo) Media.SetMediaPlayer(player);
        Media.AreTransportControlsEnabled = true;
        advancedAudio?.Dispose();
        advancedAudio = null;
        audioSettings = new(1.0, PlayerPitchMode.Preserve, 0.0);
        AudioMode.Content = Linguagem.T("Usar áudio avançado");
        AudioMode.IsEnabled = OnlyAudioMode.IsEnabled = false;
        AudioMode.Visibility = OnlyAudioMode.Visibility = AdvancedAudioPanel.Visibility = Visibility.Collapsed;
        AdvancedAudioPanel.IsEnabled = true;
        Array.Clear(transientWaveform);
        AudioSpeed.Value = 1;
        AudioOutputRate.SelectedIndex = 0;
        AudioRateInfo.Text = "";
        AudioPitchMode.SelectedIndex = 0;
        AudioPitch.Value = 0;
    }
}
