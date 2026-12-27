using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Engine.FFmpeg;
using Windows.Storage;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// Legendas do vídeo: duas trilhas sobrepostas (a 1 embaixo, a 2 em cima), lidas pelo núcleo Rust
/// de arquivos externos ou das trilhas de texto do próprio contêiner, com edição e exportação.
/// O arquivo de vídeo nunca é alterado.
/// </summary>
public sealed partial class PlayerPage
{
    private sealed class SubtitleState
    {
        public string Name = "";
        public List<SubtitleCue> Cues = [];
        public SubtitleTiming Timing = SubtitleTiming.None;
        /// <summary>Tradução local: exporta como "-traduzida".</summary>
        public bool Translated;
        /// <summary>Ordem da legenda dentro do arquivo de vídeo, quando veio dele.</summary>
        public int? Embedded;
    }

    private readonly SubtitleState?[] subtitles = new SubtitleState?[2];
    private IReadOnlyList<EmbeddedSubtitle> embedded = [];
    private List<int> visibleCues = [];
    private DispatcherQueueTimer? subtitleTicker;
    private CancellationTokenSource? subtitleWork;
    private bool settingTiming;

    private int Slot => Math.Max(0, SubtitleSlot.SelectedIndex);
    private SubtitleState? Current => subtitles[Slot];

    private void ShowSubtitles(StorageFile file, int selected)
    {
        if (SubtitleEncoding.Items.Count == 0)
        {
            SubtitleEncoding.Items.Add(Linguagem.T("Automática (UTF-8/UTF-16)"));
            foreach (var encoding in PlayerLegacyText.Encodings) SubtitleEncoding.Items.Add(encoding.Name);
            SubtitleEncoding.SelectedIndex = 0;
        }
        SubtitlePanel.Visibility = Visibility.Visible;
        subtitleTicker ??= CreateSubtitleTicker();
        subtitleTicker.Start();
        RefreshSubtitleEditor();
        EmbeddedTracks.ItemsSource = null;
        EmbeddedTracks.IsEnabled = UseEmbedded.IsEnabled = false;
        ForgetSubtitle.Visibility = Visibility.Collapsed;
        if (file.Path.Length != 0)
        {
            _ = ListEmbeddedAsync(file.Path, selected);
            _ = LoadSavedAsync(file.Path, selected);
        }
        PrepareAutoSubtitles();
        PrepareTranslation();
    }

    private DispatcherQueueTimer CreateSubtitleTicker()
    {
        var timer = DispatcherQueue.CreateTimer();
        timer.Interval = TimeSpan.FromMilliseconds(100);
        timer.Tick += (_, _) => Guard(UpdateSubtitleOverlay);
        return timer;
    }

    private void HideSubtitles()
    {
        subtitleWork?.Cancel();
        subtitleWork = null;
        StopAutoSubtitles();
        StopTranslation();
        subtitleTicker?.Stop();
        subtitles[0] = subtitles[1] = null;
        subtitleLibrary.Clear();
        subtitlesShown = true;
        lastNotice = "";
        noticeUntil = 0;
        StageNotice.Visibility = Visibility.Collapsed;
        embedded = [];
        visibleCues = [];
        SubtitlePanel.Visibility = SubtitleTop.Visibility = SubtitleBottom.Visibility = Visibility.Collapsed;
        SubtitleTopText.Text = SubtitleBottomText.Text = SubtitleStatus.Text = "";
        SubtitleCues.ItemsSource = null;
    }

    /// <summary>Traz a legenda salva para este vídeo quando as duas trilhas estão vazias.</summary>
    private async Task LoadSavedAsync(string path, int selected)
    {
        try
        {
            var saved = await Task.Run(() => App.Services.SavedSubtitles.Find(path));
            if (saved is null || selected != generation) return;
            ForgetSubtitle.Visibility = Visibility.Visible;
            if (subtitles.Any(state => state is not null)) return;
            for (var slot = 0; slot < saved.Length; slot++)
                subtitles[slot] = saved[slot] is { } track ? new SubtitleState { Name = track.Name, Cues = [.. track.Cues], Timing = track.Timing, Translated = track.Translated } : null;
            SubtitleSlot.SelectedIndex = subtitles[0] is null ? 1 : 0;
            SubtitleStatus.Text = Linguagem.T("Legenda salva carregada");
            RefreshSubtitleEditor();
            UpdateSubtitleOverlay();
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            App.Services.Log.Error("player_legenda_salva", error.Message, error);
        }
    }

    private async void OnSaveSubtitle(object sender, RoutedEventArgs args)
    {
        if (activeFile is not { Path.Length: > 0 } file) return;
        SavedSubtitle?[] tracks = [.. subtitles.Select(state => state is null ? null : new SavedSubtitle(state.Name, [.. state.Cues], state.Timing, state.Translated))];
        await KeepAsync(() => App.Services.SavedSubtitles.Save(file.Path, tracks), Visibility.Visible, "Legenda salva. Ela volta sozinha quando você abrir este vídeo.");
    }

    private async void OnForgetSubtitle(object sender, RoutedEventArgs args)
    {
        if (activeFile is { Path.Length: > 0 } file)
            await KeepAsync(() => App.Services.SavedSubtitles.Forget(file.Path), Visibility.Collapsed, "Legenda salva apagada. A que está aberta continua na tela.");
    }

    private async Task KeepAsync(Action action, Visibility forget, string done)
    {
        var selected = generation;
        try
        {
            await Task.Run(action);
            if (selected != generation) return;
            ForgetSubtitle.Visibility = forget;
            SubtitleStatus.Text = Linguagem.T(done);
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            if (selected == generation) SubtitleStatus.Text = Linguagem.T(error is InvalidDataException ? error.Message : "Não foi possível salvar a legenda.");
        }
    }

    private async Task ListEmbeddedAsync(string path, int selected)
    {
        try
        {
            var found = await App.Services.EmbeddedSubtitles.ListAsync(path, CancellationToken.None);
            if (selected != generation) return;
            embedded = found;
            EmbeddedTracks.ItemsSource = found.Select(track =>
                string.Join(" · ", new[] { $"#{track.Order + 1}", track.Title, track.Language is null or "und" ? null : track.Language, track.Codec,
                    track.Text ? null : Linguagem.T("imagem, sem OCR") }.Where(part => !string.IsNullOrEmpty(part)))).ToList();
            EmbeddedTracks.PlaceholderText = Linguagem.T(found.Count == 0 ? "Sem legendas no arquivo" : "Escolha uma legenda");
            EmbeddedTracks.IsEnabled = UseEmbedded.IsEnabled = found.Any(track => track.Text);
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            if (selected == generation) EmbeddedTracks.PlaceholderText = Linguagem.T("Sem legendas no arquivo");
        }
    }

    private async void OnUseEmbedded(object sender, RoutedEventArgs args)
    {
        var index = EmbeddedTracks.SelectedIndex;
        if (index < 0 || index >= embedded.Count) return;
        await ExtractEmbeddedAsync(embedded[index], Slot);
    }

    private async Task ExtractEmbeddedAsync(EmbeddedSubtitle track, int slot)
    {
        if (activeFile is not { Path.Length: > 0 } file) return;
        if (!track.Text)
        {
            SubtitleStatus.Text = Linguagem.T("Legendas em imagem (PGS/VobSub) não viram texto sem OCR.");
            return;
        }
        var selected = generation;
        subtitleWork?.Cancel();
        var work = subtitleWork = new CancellationTokenSource();
        UseEmbedded.IsEnabled = false;
        SubtitleStatus.Text = Linguagem.T("Extraindo a legenda do arquivo…");
        try
        {
            var bytes = await App.Services.EmbeddedSubtitles.ExtractAsync(file.Path, track,
                Path.Combine(App.Services.Paths.Temp, "player-legendas"), work.Token);
            if (selected != generation) return;
            var name = $"{file.DisplayName} · {EmbeddedLabel(track)}";
            LoadSubtitle(slot, await Task.Run(() => PlayerSubtitles.Read(name, bytes)), track.Order);
        }
        catch (OperationCanceledException) { }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            if (selected == generation) SubtitleStatus.Text = Linguagem.T(error is InvalidDataException ? error.Message : "O FFmpeg não conseguiu extrair esta legenda.");
        }
        finally
        {
            if (selected == generation) UseEmbedded.IsEnabled = embedded.Any(item => item.Text);
        }
    }

    private async void OnOpenSubtitle(object sender, RoutedEventArgs args)
    {
        if (App.MainWindow is not { } window) return;
        var (slot, selected) = (Slot, generation);
        var encoding = SubtitleEncoding.SelectedIndex <= 0 ? 0 : PlayerLegacyText.Encodings[SubtitleEncoding.SelectedIndex - 1].Id;
        try
        {
            var path = NativeFileDialog.PickFile(WinRT.Interop.WindowNative.GetWindowHandle(window),
                Linguagem.T("Abrir legenda"), [new(Linguagem.T("Legenda"), ["srt", "vtt", "ass", "ssa", "ttml", "dfxp", "xml"])]);
            if (path is null || selected != generation) return;
            var file = await StorageFile.GetFileFromPathAsync(path);
            var properties = await file.GetBasicPropertiesAsync();
            if (properties.Size > PlayerSubtitles.MaxBytes) throw new InvalidDataException("Legendas externas têm limite de 4 MiB por trilha.");
            var buffer = await FileIO.ReadBufferAsync(file);
            var bytes = new byte[buffer.Length];
            using (var reader = Windows.Storage.Streams.DataReader.FromBuffer(buffer)) reader.ReadBytes(bytes);
            var track = await Task.Run(() => PlayerSubtitles.Read(file.Name, bytes, encoding));
            if (selected == generation) LoadSubtitle(slot, track);
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            if (selected == generation) SubtitleStatus.Text = Linguagem.T(error is InvalidDataException ? error.Message : "Não foi possível ler a legenda.");
        }
    }

    private void LoadSubtitle(int slot, PlayerSubtitles.Track track, int? order = null)
    {
        RememberSubtitles();
        subtitles[slot] = new SubtitleState { Name = track.Name, Cues = [.. track.Cues], Embedded = order };
        subtitlesShown = true;
        SubtitleSlot.SelectedIndex = slot;
        SubtitleStatus.Text = $"{track.Name} · {track.Cues.Count} {Linguagem.T("trechos")}";
        RefreshSubtitleEditor();
        UpdateSubtitleOverlay();
    }

    private void OnRemoveSubtitle(object sender, RoutedEventArgs args)
    {
        if (subtitles[Slot] is { } removed) subtitleLibrary.Remove(removed);
        subtitles[Slot] = null;
        SubtitleStatus.Text = "";
        RefreshSubtitleEditor();
        UpdateSubtitleOverlay();
    }

    private void OnSubtitleSlot(object sender, SelectionChangedEventArgs args)
    {
        if (SubtitlePanel is not null) RefreshSubtitleEditor();
    }

    private void RefreshSubtitleEditor()
    {
        var state = Current;
        var has = state is not null;
        RemoveSubtitle.IsEnabled = SubtitleOffset.IsEnabled = SubtitleScale.IsEnabled = has;
        SaveSubtitle.IsEnabled = subtitles.Any(track => track is not null);
        ExportSrt.IsEnabled = ExportVtt.IsEnabled = ExportAss.IsEnabled = has;
        SubtitleEditor.Visibility = has ? Visibility.Visible : Visibility.Collapsed;
        RefreshTranslation();
        settingTiming = true;
        try
        {
            SubtitleOffset.Value = has ? state!.Timing.OffsetUs / 1000.0 : 0;
            SubtitleScale.Value = has ? state!.Timing.Scale : 1;
        }
        finally { settingTiming = false; }
        RefreshCueList();
    }

    private void RefreshCueList(int select = -1)
    {
        if (Current is not { } state)
        {
            visibleCues = [];
            SubtitleCues.ItemsSource = null;
            return;
        }
        visibleCues = SubtitleSearch.Text.Trim().Length == 0
            ? Enumerable.Range(0, state.Cues.Count).ToList()
            : [.. PlayerSubtitles.Search(state.Cues, SubtitleSearch.Text)];
        SubtitleCues.ItemsSource = visibleCues.Select(index =>
        {
            var cue = state.Cues[index];
            return $"{PlayerSubtitles.Clock(cue.Start)} → {PlayerSubtitles.Clock(cue.End)} · {cue.Text.Replace('\n', ' ')}";
        }).ToList();
        var position = visibleCues.IndexOf(select);
        if (position >= 0) SubtitleCues.SelectedIndex = position;
    }

    private void OnSubtitleSearch(object sender, TextChangedEventArgs args) => RefreshCueList();

    private int SelectedCue
    {
        get
        {
            var index = SubtitleCues.SelectedIndex;
            return index >= 0 && index < visibleCues.Count ? visibleCues[index] : -1;
        }
    }

    private void OnSubtitleCue(object sender, SelectionChangedEventArgs args)
    {
        var index = SelectedCue;
        if (Current is not { } state || index < 0) return;
        var cue = state.Cues[index];
        CueStart.Text = PlayerSubtitles.Clock(cue.Start);
        CueEnd.Text = PlayerSubtitles.Clock(cue.End);
        CueText.Text = cue.Text.Replace("\n", "\r");
    }

    private SubtitleCue? DraftCue()
    {
        var start = PlayerSubtitles.ParseClock(CueStart.Text);
        var end = PlayerSubtitles.ParseClock(CueEnd.Text);
        if (start is null || end is null)
        {
            SubtitleStatus.Text = Linguagem.T("Use o tempo no formato h:mm:ss.mmm.");
            return null;
        }
        return new SubtitleCue(start.Value, end.Value, CueText.Text.Replace("\r\n", "\n").Replace('\r', '\n'));
    }

    private void EditCues(Func<SubtitleState, (List<SubtitleCue> Cues, int Selected)> change)
    {
        if (Current is not { } state) return;
        try
        {
            var (cues, selected) = change(state);
            state.Cues = cues;
            SubtitleStatus.Text = Linguagem.T("Legenda alterada. Salve para este vídeo ou exporte uma cópia.");
            RefreshCueList(selected);
            UpdateSubtitleOverlay();
        }
        catch (ArgumentException error) { SubtitleStatus.Text = Linguagem.T(error.Message); }
    }

    private void OnApplyCue(object sender, RoutedEventArgs args)
    {
        var index = SelectedCue;
        if (index >= 0 && DraftCue() is { } cue) EditCues(state => PlayerSubtitles.Change(state.Cues, index, cue));
    }

    private void OnSplitCue(object sender, RoutedEventArgs args)
    {
        var index = SelectedCue;
        if (index < 0 || DraftCue() is not { } cue || player is null || Current is not { } current) return;
        var at = current.Timing.Revert(CurrentPlaybackPosition.Ticks / 10);
        var cursor = CueText.Text[..Math.Min(CueText.SelectionStart, CueText.Text.Length)].Replace("\r\n", "\n").Length;
        EditCues(state => PlayerSubtitles.Change(state.Cues, index, cue, at, cursor));
    }

    private void OnMergeCue(object sender, RoutedEventArgs args)
    {
        var index = SelectedCue;
        if (index >= 0) EditCues(state => PlayerSubtitles.Merge(state.Cues, index));
    }

    private async void OnSeekCue(object sender, RoutedEventArgs args)
    {
        var index = SelectedCue;
        if (Current is not { } state || index < 0 || player is null) return;
        var shown = Math.Max(0, state.Timing.Apply(state.Cues[index].Start));
        await SeekPlaybackAsync(TimeSpan.FromTicks(shown * 10));
    }

    private void OnSubtitleTiming(NumberBox sender, NumberBoxValueChangedEventArgs args)
    {
        if (settingTiming || Current is not { } state) return;
        var offset = double.IsFinite(SubtitleOffset.Value) ? SubtitleOffset.Value : 0;
        var scale = double.IsFinite(SubtitleScale.Value) && SubtitleScale.Value > 0 ? SubtitleScale.Value : 1;
        state.Timing = new SubtitleTiming((long)Math.Round(offset * 1000), scale);
        UpdateSubtitleOverlay();
    }

    private async void OnExportSubtitle(object sender, RoutedEventArgs args)
    {
        if (Current is not { } state || App.MainWindow is not { } window || sender is not Button { Tag: string tag }) return;
        var format = byte.Parse(tag, System.Globalization.CultureInfo.InvariantCulture);
        var extension = format switch { PlayerSubtitles.Vtt => "vtt", PlayerSubtitles.Ass => "ass", _ => "srt" };
        try
        {
            var body = PlayerSubtitles.Write(state.Cues, state.Timing, format);
            // A legenda automática sai com nome próprio, para não se confundir com a legenda original.
            var suffix = state.Translated ? "traduzida"
                : state.Name.EndsWith(Linguagem.T("Legenda automática") + ".srt", StringComparison.Ordinal) ? "legenda-automatica" : "editada";
            var name = $"{Path.GetFileNameWithoutExtension(state.Name.Split(" · ")[0])}-{suffix}.{extension}";
            var path = await NativeSaveDialog.PickAsync(WinRT.Interop.WindowNative.GetWindowHandle(window), Linguagem.T("Legenda"), name, extension);
            if (path is null) return;
            await File.WriteAllTextAsync(path, body, new System.Text.UTF8Encoding(false));
            SubtitleStatus.Text = $"{Linguagem.T("Legenda exportada")} · {Path.GetFileName(path)}";
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            SubtitleStatus.Text = Linguagem.T(error is InvalidDataException ? error.Message : "Não foi possível exportar a legenda.");
        }
    }

    private void UpdateSubtitleOverlay()
    {
        var time = CurrentPlaybackPosition.Ticks / 10;
        Show(subtitles[0], SubtitleBottom, SubtitleBottomText);
        Show(subtitles[1], SubtitleTop, SubtitleTopText);

        void Show(SubtitleState? state, Border border, TextBlock text)
        {
            var visible = state is null || !subtitlesShown ? [] : PlayerSubtitles.Active(state.Cues, state.Timing, time);
            var value = string.Join("\n", visible.Select(cue => cue.Text));
            if (text.Text != value) text.Text = value;
            border.Visibility = value.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
        }
    }
}
