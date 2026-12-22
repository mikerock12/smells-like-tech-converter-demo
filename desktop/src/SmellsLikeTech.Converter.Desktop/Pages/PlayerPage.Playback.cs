using System.Globalization;
using System.Security.Cryptography;
using System.Runtime.InteropServices;
using SmellsLikeTech.Converter.Desktop.Services;
using System.Text;
using System.Text.Json;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Windows.Media.Playback;
using Windows.Storage;

namespace SmellsLikeTech.Converter.Desktop.Pages;

public sealed partial class PlayerPage
{
    private static readonly double[] PlaybackRates = [.25, .5, .75, 1, 1.25, 1.5, 1.75, 2, 2.5, 3, 3.5, 4];
    private readonly DispatcherQueueTimer playbackTicker;
    private readonly string playbackMemoryPath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "SmellsLikeTech", "player-playback.json");
    private Dictionary<string, PlaybackMemory>? playbackMemory;
    private string? playbackKey;
    private TimeSpan? loopStart;
    private TimeSpan? loopEnd;
    private bool repeatQueue;
    private bool shuffleQueue;
    private bool standardIsVideo;
    private bool playbackEnded;
    private long nextPlaybackSave;
    private int skipSeconds = 10;
    private sealed record PlaybackMemory(double Position, double[] Marks, long Touched);

    private PlaybackMemory Memory
    {
        get
        {
            playbackMemory ??= ReadPlaybackMemory();
            return playbackKey is { } key && playbackMemory.TryGetValue(key, out var entry) && entry is { Marks: not null }
                ? entry : new(0, [], 0);
        }
    }

    private Dictionary<string, PlaybackMemory> ReadPlaybackMemory()
    {
        try
        {
            var file = new FileInfo(playbackMemoryPath);
            if (file.Exists && file.Length <= 512 * 1024)
                return JsonSerializer.Deserialize<Dictionary<string, PlaybackMemory>>(File.ReadAllText(file.FullName)) ?? [];
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or JsonException) { }
        return [];
    }

    private void OpenPlayback(StorageFile file, MediaPlayer current, bool playAfterOpen)
    {
        if (!string.IsNullOrEmpty(file.Path))
            playbackKey = ConvertPathKey(file.Path);
        var session = current.PlaybackSession;
        if (current.Source is MediaPlaybackItem item) PreferAudioLanguage(item);
        var position = pendingRestorePositionUs is > 0 ? pendingRestorePositionUs.Value / 1_000_000.0 : Memory.Position;
        pendingRestorePositionUs = null;
        current.Volume = playerState.Preferences.Volume;
        try { session.PlaybackRate = playerState.Preferences.Tempo; }
        catch (Exception) { /* O dispositivo pode limitar as velocidades permitidas. */ }
        if (session.CanSeek && double.IsFinite(position) && position > 0 && position < session.NaturalDuration.TotalSeconds)
            session.Position = TimeSpan.FromSeconds(position);
        PlaybackOptions.IsEnabled = true;
        playbackTicker.Start();
        if (playAfterOpen) current.Play();
    }

    private static void PreferAudioLanguage(MediaPlaybackItem item)
    {
        var culture = CultureInfo.CurrentUICulture;
        var tracks = item.AudioTracks;
        for (var index = 0; index < tracks.Count; index++)
        {
            var code = tracks[index].Language?.Split('-')[0];
            if (string.IsNullOrEmpty(code) ||
                (!code.Equals(culture.TwoLetterISOLanguageName, StringComparison.OrdinalIgnoreCase) &&
                 !code.Equals(culture.ThreeLetterISOLanguageName, StringComparison.OrdinalIgnoreCase))) continue;
            try { tracks.SelectedIndex = index; }
            catch (Exception error) when (error is COMException or ArgumentException) { }
            return;
        }
    }

    private static string ConvertPathKey(string path) =>
        System.Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(path.ToUpperInvariant())));

    private void SavePlaybackMemory(double? position = null, double[]? marks = null)
    {
        if (playbackKey is not { } key) return;
        var prior = Memory;
        var seconds = position ?? (playbackEnded ? 0 : advancedAudio?.Position.TotalSeconds ?? player?.PlaybackSession.Position.TotalSeconds ?? prior.Position);
        if (position is null && seconds == prior.Position && marks is null) return;
        playbackMemory![key] = new(seconds, marks ?? prior.Marks, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
        foreach (var old in playbackMemory.OrderByDescending(entry => entry.Value?.Touched ?? 0).Skip(100).ToArray())
            playbackMemory.Remove(old.Key);
        var temp = playbackMemoryPath + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(playbackMemoryPath)!);
            File.WriteAllText(temp, JsonSerializer.Serialize(playbackMemory));
            File.Move(temp, playbackMemoryPath, true);
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        finally
        {
            try { File.Delete(temp); }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        }
    }

    private void ClosePlayback()
    {
        if (playbackKey is not null) SavePlaybackMemory();
        playbackTicker.Stop();
        ResetVideoOptions();
        playbackKey = null;
        playbackEnded = false;
        loopStart = loopEnd = null;
        nextPlaybackSave = 0;
        PlaybackOptions.IsEnabled = false;
        PlaybackOptions.Visibility = Visibility.Collapsed;
        PlaybackOptions.Flyout?.Hide();
    }

    private void UpdatePlayback()
    {
        if (player is not { } media || audioOpen is not null) return;
        var playback = media.PlaybackSession;
        UpdateVideoFilterPlay();
        if (advancedAudio is null && playback.PlaybackState == MediaPlaybackState.Playing)
        {
            playbackEnded = false;
            if (loopStart is { } a && loopEnd is { } b && playback.CanSeek && playback.Position >= b)
                playback.Position = a;
        }
        var now = Environment.TickCount64;
        if (now < nextPlaybackSave) return;
        nextPlaybackSave = now + 5000;
        SavePlaybackMemory();
    }

    private void FinishPlayback(MediaPlayer current)
    {
        if (loopStart is { } a && loopEnd is not null && current.PlaybackSession.CanSeek)
        {
            current.PlaybackSession.Position = a;
            current.Play();
            return;
        }
        if (AdvanceQueue())
        {
            current.PlaybackSession.Position = TimeSpan.Zero;
            current.Play();
        }
    }

    // Devolve true quando a repetição da fila precisa reiniciar o item atual.
    private bool AdvanceQueue()
    {
        playbackEnded = true;
        SavePlaybackMemory(0);
        var index = Queue.SelectedIndex;
        if (index < 0) return false;
        var next = index + 1;
        if (shuffleQueue && files.Count > 1)
        {
            next = Random.Shared.Next(files.Count - 1);
            if (next >= index) next++;
        }
        if (next >= files.Count)
        {
            if (!repeatQueue) return false;
            next = 0;
        }
        if (next == index) return true;
        Queue.SelectedIndex = next;
        return false;
    }

    private static Button PlaybackButton(string title, RoutedEventHandler click)
    {
        var button = new Button { Content = Linguagem.T(title) };
        button.Click += click;
        return button;
    }

    private void OnPlaybackOptions(object sender, RoutedEventArgs args)
    {
        if (player is not { } media || activeFile is not { } file || audioOpen is not null) return;
        var playback = media.PlaybackSession;
        var content = new StackPanel { Spacing = 8, MaxWidth = 480 };
        var speed = new ComboBox { Header = Linguagem.T("Velocidade") };
        foreach (var rate in PlaybackRates)
            speed.Items.Add(new ComboBoxItem { Content = rate.ToString("0.##", CultureInfo.CurrentCulture) + "×", Tag = rate });
        speed.SelectedIndex = Array.IndexOf(PlaybackRates, playback.PlaybackRate);
        var fine = new Slider { Header = Linguagem.T("Ajuste fino de velocidade"), Minimum = .25, Maximum = 4, StepFrequency = .05, Value = playback.PlaybackRate };
        var warning = new TextBlock { TextWrapping = TextWrapping.Wrap };
        void ShowWarning() => warning.Text = fine.Value is .25 or 4 ? Linguagem.T("A qualidade do áudio pode cair nesta velocidade.") : "";
        speed.SelectionChanged += (_, _) => { if (speed.SelectedItem is ComboBoxItem { Tag: double rate }) fine.Value = rate; };
        fine.ValueChanged += (_, _) =>
        {
            if (!ReferenceEquals(player, media)) return;
            try { playback.PlaybackRate = fine.Value; }
            catch (Exception error) when (error is not OutOfMemoryException)
            {
                Status.Text = Linguagem.T("Este dispositivo recusou o ajuste de reprodução.");
            }
            ShowWarning();
        };
        ShowWarning();
        if (advancedAudio is null)
        {
            content.Children.Add(speed);
            content.Children.Add(fine);
            content.Children.Add(warning);
        }

        void Seek(TimeSpan destination)
        {
            if (ReferenceEquals(player, media)) _ = SeekPlaybackAsync(destination);
        }

        var interval = new ComboBox { Header = Linguagem.T("Intervalo de avanço e retrocesso"), ItemsSource = new[] {5, 10, 30}, SelectedItem = skipSeconds };
        var back = PlaybackButton($"−{skipSeconds} s", (_, _) => Seek(CurrentPlaybackPosition - TimeSpan.FromSeconds(skipSeconds)));
        var forward = PlaybackButton($"+{skipSeconds} s", (_, _) => Seek(CurrentPlaybackPosition + TimeSpan.FromSeconds(skipSeconds)));
        interval.SelectionChanged += (_, _) =>
        {
            if (interval.SelectedItem is not int seconds) return;
            skipSeconds = seconds;
            back.Content = $"−{seconds} s";
            forward.Content = $"+{seconds} s";
        };
        content.Children.Add(interval);
        content.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, Children = { back, forward } });
        var repeat = new CheckBox { Content = Linguagem.T("Repetir"), IsChecked = media.IsLoopingEnabled };
        var all = new CheckBox { Content = Linguagem.T("Repetir fila"), IsChecked = repeatQueue };
        var shuffle = new CheckBox { Content = Linguagem.T("Fila aleatória"), IsChecked = shuffleQueue };
        var a = PlaybackButton("A", (_, _) => { });
        var b = PlaybackButton("B", (_, _) => { });
        void UpdateLoop()
        {
            a.Content = $"A {loopStart?.ToString(@"mm\:ss\.fff")}";
            b.Content = $"B {loopEnd?.ToString(@"mm\:ss\.fff")}";
            b.IsEnabled = loopStart is not null;
        }
        a.Click += (_, _) => { repeat.IsChecked = false; loopStart = CurrentPlaybackPosition; loopEnd = null; UpdateLoop(); };
        b.Click += (_, _) => { if (loopStart < CurrentPlaybackPosition) loopEnd = CurrentPlaybackPosition; UpdateLoop(); };
        repeat.Checked += (_, _) => { media.IsLoopingEnabled = true; loopStart = loopEnd = null; UpdateLoop(); };
        repeat.Unchecked += (_, _) => media.IsLoopingEnabled = false;
        all.Checked += (_, _) => repeatQueue = true;
        all.Unchecked += (_, _) => repeatQueue = false;
        shuffle.Checked += (_, _) => shuffleQueue = true;
        shuffle.Unchecked += (_, _) => shuffleQueue = false;
        content.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, Children = { repeat, all, shuffle } });
        UpdateLoop();
        content.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, Children = { a, b,
            PlaybackButton("Limpar intervalo", (_, _) => { loopStart = loopEnd = null; UpdateLoop(); }) } });
        var marksPanel = new StackPanel { Spacing = 4 };
        var add = PlaybackButton("Adicionar marcador", (_, _) => { });
        void UpdateMarks()
        {
            marksPanel.Children.Clear();
            var marks = Memory.Marks.Where(value => double.IsFinite(value) && value >= 0 && value <= playback.NaturalDuration.TotalSeconds).Take(32).ToArray();
            add.IsEnabled = playbackKey is not null && marks.Length < 32;
            foreach (var mark in marks)
            {
                var time = TimeSpan.FromSeconds(mark);
                marksPanel.Children.Add(new StackPanel { Spacing = 8, Orientation = Orientation.Horizontal, Children = {
                    PlaybackButton(time.ToString(@"mm\:ss\.fff"), (_, _) => Seek(time)),
                    PlaybackButton("Remover marcador", (_, _) => { SavePlaybackMemory(marks: marks.Where(value => value != mark).ToArray()); UpdateMarks(); })
                } });
            }
        }
        add.Click += (_, _) =>
        {
            SavePlaybackMemory(marks: Memory.Marks.Append(Math.Round(CurrentPlaybackPosition.TotalSeconds, 3)).Distinct().Order().Take(32).ToArray());
            UpdateMarks();
        };
        content.Children.Add(add);
        content.Children.Add(marksPanel);
        UpdateMarks();
        if (media.Source is MediaPlaybackItem item)
        {
            AddPlaybackTracks(content, item, media);
            if (item.VideoTracks.Count > 0 && advancedAudio is not PlayerAdvancedAudio)
            {
                content.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, Children = {
                    PlaybackButton("Quadro anterior", (_, _) => StepFrame(media, false)),
                    PlaybackButton("Próximo quadro", (_, _) => StepFrame(media, true)),
                } });
                AddVideoOptions(content, media, file);
                _ = ReadChaptersAsync(file, media, content);
            }
        }
        var flyout = new Flyout { Content = new ScrollViewer { MaxHeight = 520, Content = content } };
        PlaybackOptions.Flyout = flyout;
        flyout.Closed += (_, _) => { if (PlaybackOptions.Flyout == flyout) PlaybackOptions.Flyout = null; };
        flyout.ShowAt(PlaybackOptions);
    }

    private void AddPlaybackTracks(StackPanel content, MediaPlaybackItem item, MediaPlayer media)
    {
        var video = item.VideoTracks;
        var audio = item.AudioTracks;
        var stats = new TextBlock { TextWrapping = TextWrapping.Wrap };
        PlayerVideoColor? containerColor = null;
        int colorTrack = -1;
        async Task LoadColor()
        {
            var index = video.SelectedIndex;
            if (index < 0 || activeFile is not { Path.Length: > 0 } file) return;
            var color = await Task.Run(() => PlayerVideoColor.Read(file.Path, index));
            if (!ReferenceEquals(player, media) || index != video.SelectedIndex) return;
            containerColor = color;
            colorTrack = index;
            Stats();
        }
        void Stats()
        {
            var parts = new List<string>();
            if (video.SelectedIndex >= 0 && video.SelectedIndex < video.Count)
            {
                var properties = video[video.SelectedIndex].GetEncodingProperties();
                parts.Add($"{properties.Subtype} · {properties.Width} × {properties.Height}");
                if (properties.FrameRate.Denominator > 0)
                    parts.Add($"{(double)properties.FrameRate.Numerator / properties.FrameRate.Denominator:0.##} fps");
                if (properties.Bitrate > 0) parts.Add($"{properties.Bitrate / 1000} kb/s");
                var metadata = colorTrack == video.SelectedIndex ? containerColor : null;
                var fallback = metadata?.MediaFoundationValues();
                uint Attribute(string guid, int index) => properties.Properties.TryGetValue(Guid.Parse(guid), out var raw) && raw is uint value && value != 0
                    ? value : fallback?[index] ?? 0;
                var transfer = Attribute("5fb0fce9-be5c-4935-a811-ec838f8eed93", 0);
                var color = new[]
                {
                    transfer switch { 15 => metadata?.Mastering == true ? "HDR10 (PQ)" : "PQ (ST 2084)", 16 => "HLG", _ => null },
                    Attribute("dbfbe4d7-0740-4ee0-8192-850ab0e21935", 1) switch { 2 => "BT.709", 4 or 5 => "BT.601", 9 => "BT.2020", _ => null },
                    Attribute("3e23d450-2c75-4d25-a00e-b91670d12327", 2) switch { 1 => "YCbCr BT.709", 2 => "YCbCr BT.601", 4 or 5 => "YCbCr BT.2020", _ => null },
                    Attribute("c21b8ee5-b956-4071-8daf-325edf5cab11", 3) switch { 1 => Linguagem.T("Faixa completa"), 2 => Linguagem.T("Faixa limitada"), _ => null },
                };
                parts.AddRange(color.OfType<string>());
                if (transfer is 15 or 16)
                    parts.Add(Linguagem.T(videoFilters is not null ? "Saída dos filtros em SDR" : "Saída gerenciada pelo Windows"));
            }
            if (audio.SelectedIndex >= 0 && audio.SelectedIndex < audio.Count)
            {
                var properties = audio[audio.SelectedIndex].GetEncodingProperties();
                parts.Add($"{properties.Subtype} · {properties.SampleRate} Hz");
            }
            parts.Add($"{Linguagem.T("Buffer")} {media.PlaybackSession.BufferingProgress:P0}");
            stats.Text = string.Join(" · ", parts);
        }
        void Tracks(string title, int count, int selected, Func<int, string> language, Func<int, Task> select)
        {
            if (count < 2) return;
            var choices = new ComboBox { Header = Linguagem.T(title), ItemsSource = Enumerable.Range(0, count)
                .Select(index => $"{index + 1} · {language(index)}").ToArray(), SelectedIndex = selected };
            choices.SelectionChanged += async (_, _) =>
            {
                if (choices.SelectedIndex < 0 || audioOpen is not null || !ReferenceEquals(player, media)) return;
                choices.IsEnabled = false;
                try { await select(choices.SelectedIndex); Stats(); }
                catch (Exception error) when (error is COMException or ArgumentException)
                {
                    stats.Text = Linguagem.T("Este dispositivo recusou a seleção da trilha.");
                }
                finally { choices.IsEnabled = true; }
            };
            content.Children.Add(choices);
        }
        if (advancedAudio is not PlayerAdvancedAudio)
            Tracks("Trilha de vídeo", video.Count, video.SelectedIndex, index => video[index].Language, async index =>
            {
                if (advancedAudio is { } processed)
                    await OpenAdvancedAudioAsync(processed.Position, processed.IsPlaying, audioSettings with { VideoTrack = index });
                if (ReferenceEquals(player, media) && (advancedAudio is null || audioSettings.VideoTrack == index))
                {
                    video.SelectedIndex = index;
                    await LoadColor();
                }
            });
        Tracks("Trilha de áudio", audio.Count, audio.SelectedIndex, index => audio[index].Language, async index =>
        {
            if (advancedAudio is { } processed)
                await OpenAdvancedAudioAsync(processed.Position, processed.IsPlaying, audioSettings with { AudioTrack = index });
            if (ReferenceEquals(player, media) && (advancedAudio is null || audioSettings.AudioTrack == index)) audio.SelectedIndex = index;
        });
        Stats();
        content.Children.Add(stats);
        _ = LoadColor();
    }

    private void StepFrame(MediaPlayer media, bool forward)
    {
        try
        {
            if (advancedAudio is PlayerProcessedVideo video)
            {
                video.Pause();
                media = video.Player;
            }
            else media.Pause();
            if (forward) media.StepForwardOneFrame();
            else media.StepBackwardOneFrame();
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            Status.Text = Linguagem.T("Não foi possível avançar neste arquivo.");
        }
    }
}
