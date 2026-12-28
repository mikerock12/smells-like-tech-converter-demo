using Microsoft.UI;
using Microsoft.UI.Input;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Core.Music;
using SmellsLikeTech.Converter.Desktop.Services;
using SmellsLikeTech.Converter.Engine.Music;
using Windows.Foundation;
using Windows.UI;
using Path = System.IO.Path;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// Criação musical no Windows: gravação multipista ouvindo as outras faixas (WASAPI), mixer,
/// efeitos, separação por IA e exportação. Mesmo projeto (.sltmusic) e mesmo mixer do site
/// e do Android (Core/Music). A licença vale como no resto do app: teste de 7 dias, depois a
/// chave; nada de limite de projetos, faixas ou exportações.
/// </summary>
public sealed partial class MusicPage : Page
{
    private const int Rate = MusicRules.DefaultSampleRate;
    private const double HeaderWidth = 276;
    private const double RulerHeight = 36;
    private const double RowHeight = 136;
    private const double MinTimelineHeight = 200;
    private const double MaxTimelineHeight = 1800;
    private double timelineHeight = 360;
    private uint? resizePointerId;
    private double resizeOriginY;
    private double resizeStartHeight;

    private MusicAudioEngine? engine;
    private MusicProject? project;
    private readonly Stack<string> undo = new();
    private readonly Stack<string> redo = new();
    private string? mergeKey;
    private DateTime mergeAt;
    private readonly Dictionary<string, float[]> peaks = [];
    private readonly DispatcherTimer timer = new() { Interval = TimeSpan.FromMilliseconds(33) };
    private DispatcherTimer? saveTimer;
    private string? selectedTrack;
    private string? selectedClip;
    private string effectsTarget = "master";
    private double zoom = 60;
    private bool snap = true;
    private bool dirty;
    /// <summary>"Salvo neste computador" / "Salvando…" / "Alterações não salvas": atualizado a cada mudança e salvamento.</summary>
    private TextBlock? saveStatusText;
    private DateTime? lastSavedAt;
    private bool leaveConfirmed;
    private CancellationTokenSource? work;
    private CancellationTokenSource? prepareWork;
    private readonly Dictionary<string, IMusicSource> transformedSources = [];
    private readonly Dictionary<string, MusicAnalysis> analyses = [];
    private IReadOnlyList<MusicNative.PluginInfo>? cachedVstPlugins;

    // Elementos atualizados pelo relógio.
    private TextBlock? positionText;
    private TextBlock? timeText;
    private Rectangle? playhead;
    private Canvas? lanesCanvas;
    private ScrollViewer? lanesScroll;
    private ScrollViewer? timelineScroll;
    private Button? playButton;
    private Button? recordButton;
    private readonly Dictionary<string, ProgressBar> trackMeters = [];
    private readonly Dictionary<string, (Rectangle L, Rectangle R)> stripMeters = [];

    public MusicPage()
    {
        InitializeComponent();
        SetupTimelineResizer();
        timer.Tick += (_, _) => Tick();
        Loaded += (_, _) => ShowStart();
        Loaded += (_, _) => WatchDubs(true);
        Unloaded += (_, _) => { WatchDubs(false); Close(); };
    }

    private void SetupTimelineResizer()
    {
        TimelineGrid.Height = timelineHeight;
        TimelineResizeHandle.PointerPressed += (_, e) =>
        {
            var pt = e.GetCurrentPoint(this);
            if (!pt.Properties.IsLeftButtonPressed || resizePointerId is not null) return;
            if (!TimelineResizeHandle.CapturePointer(e.Pointer)) return;
            resizePointerId = e.Pointer.PointerId;
            resizeOriginY = pt.Position.Y;
            resizeStartHeight = TimelineGrid.Height;
            e.Handled = true;
        };
        TimelineResizeHandle.PointerMoved += (_, e) =>
        {
            if (resizePointerId != e.Pointer.PointerId) return;
            var y = e.GetCurrentPoint(this).Position.Y;
            SetTimelineHeight(resizeStartHeight + (y - resizeOriginY));
            e.Handled = true;
        };
        TimelineResizeHandle.PointerReleased += (_, e) =>
        {
            if (resizePointerId != e.Pointer.PointerId) return;
            resizePointerId = null;
            TimelineResizeHandle.ReleasePointerCapture(e.Pointer);
            e.Handled = true;
        };
        TimelineResizeHandle.PointerCaptureLost += (_, _) => resizePointerId = null;
    }

    private void SetTimelineHeight(double height)
    {
        timelineHeight = Math.Clamp(Math.Round(height), MinTimelineHeight, MaxTimelineHeight);
        TimelineGrid.Height = timelineHeight;
    }

    private void OnTimelineShrinkClick(object sender, RoutedEventArgs e) => SetTimelineHeight(timelineHeight - RowHeight);

    private void OnTimelineGrowClick(object sender, RoutedEventArgs e) => SetTimelineHeight(timelineHeight + RowHeight);

    private void OnTimelineFitClick(object sender, RoutedEventArgs e)
    {
        var visibleCount = Math.Max(1, project?.Tracks.Count(t => t.Hidden != true) ?? 1);
        SetTimelineHeight(RulerHeight + visibleCount * RowHeight + 28);
    }

    private static MusicLibrary Library => App.Services.MusicLibrary;
    private static MusicTools Tools => App.Services.MusicTools;

    private static bool CanUseMusic(out string message)
    {
        if (!App.IsRockPrecisionStudio) return LicenseGate.CanConvert(out message);
        message = string.Empty;
        return true;
    }

    /// <summary>Saindo da página com gravação: para e guarda a tomada.</summary>
    private async void Close()
    {
        timer.Stop();
        CloseVst3Configuration();
        if (project is not null)
        {
            if (App.Services.Settings.MusicAutoSave) SaveNow();
            else if (dirty && !leaveConfirmed && await AskToSave() == ContentDialogResult.Primary) SaveNow();
        }
        prepareWork?.Cancel();
        engine?.Dispose();
        engine = null;
    }

    private async Task<ContentDialogResult> AskToSave() => await new ContentDialog
    {
        Title = Linguagem.T("Salvar o projeto?"),
        Content = Linguagem.T("Suas últimas alterações ainda não foram salvas neste computador."),
        PrimaryButtonText = Linguagem.T("Salvar e sair"),
        SecondaryButtonText = Linguagem.T("Sair sem salvar"),
        CloseButtonText = Linguagem.T("Continuar editando"),
        XamlRoot = XamlRoot ?? App.MainWindow?.Content?.XamlRoot
    }.ShowAsync();

    public bool HasUnsavedChanges => project is not null && dirty && !App.Services.Settings.MusicAutoSave;

    public async Task<bool> ConfirmLeaveAsync()
    {
        if (project is null) return true;
        if (App.Services.Settings.MusicAutoSave) { SaveNow(); return true; }
        if (!dirty) return true;
        var choice = await AskToSave();
        if (choice == ContentDialogResult.None) return false;
        if (choice == ContentDialogResult.Primary) SaveNow();
        leaveConfirmed = true;
        return true;
    }

    // ==================== tela inicial ====================

    private void ShowStart()
    {
        EditorView.Visibility = Visibility.Collapsed;
        StartView.Visibility = Visibility.Visible;
        StartPanel.Children.Clear();
        StartPanel.Children.Add(new TextBlock { Text = Linguagem.T("CRIAÇÃO MUSICAL"), Style = (Style)Application.Current.Resources["SectionTitleStyle"] });
        StartPanel.Children.Add(new TextBlock { Text = Linguagem.T("Grave, mixe e separe faixas"), FontSize = 28, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        StartPanel.Children.Add(Muted("Grave uma faixa ouvindo as outras, importe áudios, separe voz, bateria e baixo por IA, aplique efeitos e exporte em WAV, FLAC, MP3, AAC ou Opus. Tudo fica neste computador. Use fones com fio ou uma interface de áudio: com fone Bluetooth o atraso varia e a gravação sai fora do tempo."));
        if (!CanUseMusic(out var license)) StartPanel.Children.Add(new InfoBar { IsOpen = true, Severity = InfoBarSeverity.Warning, Message = license, IsClosable = false });
        else if (!string.IsNullOrEmpty(license)) StartPanel.Children.Add(Muted(license));
        StartPanel.Children.Add(new TextBlock { Text = Linguagem.T("COMEÇAR UM PROJETO"), Style = (Style)Application.Current.Resources["SectionTitleStyle"] });
        var templates = new VariableSizedWrapGrid { Orientation = Orientation.Horizontal, ItemWidth = 260 };
        foreach (var template in MusicRules.Templates)
        {
            var tracks = string.Join(", ", template.Tracks.Select(name => Linguagem.T(name)));
            var buses = string.Join(", ", template.Buses.Select(name => Linguagem.T(name)));
            var button = Card(template.Label, tracks + (buses.Length > 0 ? " · " + Linguagem.T("barramentos: {0}", buses) : ""));
            AutomationProperties.SetName(button, Linguagem.T("Modelo {0}", Linguagem.T(template.Label)));
            button.Click += (_, _) => Create(template.Id);
            templates.Children.Add(button);
        }

        var open = Card("Abrir um .sltmusic", "Projeto salvo no site, no Windows ou no Android.");
        AutomationProperties.SetName(open, Linguagem.T("Abrir projeto .sltmusic"));
        open.Click += (_, _) => OpenArchive();
        templates.Children.Add(open);
        StartPanel.Children.Add(templates);
        var autoSave = new ToggleSwitch { Header = Linguagem.T("Salvar automaticamente"), OnContent = Linguagem.T("Ativado"), OffContent = Linguagem.T("Desativado"), IsOn = App.Services.Settings.MusicAutoSave };
        ToolTipService.SetToolTip(autoSave, Linguagem.T("Desligado: pergunta se você quer salvar ao sair do projeto."));
        autoSave.Toggled += async (_, _) => await App.Services.ApplySettingsAsync(App.Services.Settings with { MusicAutoSave = autoSave.IsOn }, CancellationToken.None);
        StartPanel.Children.Add(autoSave);
        var saved = Library.List();
        if (saved.Count > 0)
        {
            StartPanel.Children.Add(new TextBlock { Text = Linguagem.T("PROJETOS NESTE COMPUTADOR"), Style = (Style)Application.Current.Resources["SectionTitleStyle"] });
            // Pesquisa: sem acentos nem maiúsculas, todas as palavras (a mesma regra do SLT Cloud).
            var search = new TextBox { PlaceholderText = Linguagem.T("Pesquisar projetos"), Text = projectSearch, MaxWidth = 420, HorizontalAlignment = HorizontalAlignment.Left };
            AutomationProperties.SetName(search, Linguagem.T("Pesquisar projetos"));
            StartPanel.Children.Add(search);
            var list = new VariableSizedWrapGrid { Orientation = Orientation.Horizontal, ItemWidth = 260 };
            var empty = Muted(Linguagem.T("Nenhum projeto com esse nome."));
            void Fill()
            {
                list.Children.Clear();
                var shown = saved.Where(i => SmellsLikeTech.Converter.Core.CloudSync.CloudSyncDuplicates.MatchesProjectSearch(i.Title, projectSearch)).ToList();
                empty.Visibility = shown.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
                foreach (var item in shown)
                {
                    var button = Card(item.Title, $"{item.Tracks} {(item.Tracks == 1 ? "faixa" : "faixas")} · {item.Updated:g}");
                    AutomationProperties.SetName(button, Linguagem.T("Abrir {0}", $"{item.Title}"));
                    button.Click += (_, _) => Open(Library.Load(item.Id));
                    var delete = new MenuFlyoutItem { Text = Linguagem.T("Excluir…") };
                    delete.Click += async (_, _) => await DeleteSavedAsync(item.Id, item.Title);
                    button.ContextFlyout = new MenuFlyout { Items = { delete } };
                    list.Children.Add(button);
                }
            }
            search.TextChanged += (_, _) => { projectSearch = search.Text; Fill(); };
            Fill();
            StartPanel.Children.Add(empty);
            StartPanel.Children.Add(list);
        }
    }

    private string projectSearch = "";

    /// <summary>
    /// Excluir pela lista do estúdio, vinculado ao SLT Cloud: "Só deste PC" (o projeto continua na nuvem e nos outros
    /// aparelhos) ou "Do SLT Cloud também" (Lixeira de 90 dias). Projeto que nunca foi à nuvem só sai deste PC.
    /// </summary>
    private async Task DeleteSavedAsync(string id, string title)
    {
        var svc = App.Services.CloudSync;
        var cloud = await Task.Run(() => { try { return svc.FindActiveProject(id); } catch { return null; } });
        var inCloud = cloud is { InCloud: true };
        var dlg = new ContentDialog
        {
            Title = Linguagem.T("Excluir \"{0}\"?", title),
            Content = new TextBlock
            {
                TextWrapping = TextWrapping.Wrap,
                Text = inCloud
                    ? Linguagem.T("Só deste PC: apaga a cópia daqui e mantém o projeto no SLT Cloud e nos outros aparelhos. Do SLT Cloud também: vai para a Lixeira por 90 dias e sai de todos os aparelhos.")
                    : Linguagem.T("Apagar “{0}” e as gravações dele deste computador? Ele ainda não está no SLT Cloud: não dá para desfazer.", title),
            },
            PrimaryButtonText = inCloud ? Linguagem.T("Do SLT Cloud também") : Linguagem.T("Excluir deste PC"),
            SecondaryButtonText = inCloud ? Linguagem.T("Só deste PC") : "",
            CloseButtonText = Linguagem.T("Cancelar"),
            DefaultButton = ContentDialogButton.Close,
            XamlRoot = XamlRoot,
        };
        var result = await dlg.ShowAsync();
        if (result == ContentDialogResult.None) return;
        try
        {
            if (inCloud && result == ContentDialogResult.Secondary)
            {
                if (!svc.RemoveFromDevice(id))
                {
                    Status(Linguagem.T("\"{0}\" ainda tem alterações sem enviar. Sincronize antes de tirar só deste PC.", title), InfoBarSeverity.Warning);
                    return;
                }
                Status(Linguagem.T("\"{0}\" saiu deste PC e continua guardado no SLT Cloud.", title), InfoBarSeverity.Success);
            }
            else if (result == ContentDialogResult.Primary)
            {
                if (cloud is not null) svc.MoveToTrashAndRemoveLocal(id);
                if (inCloud)
                {
                    if (svc.CurrentSession is not null) svc.StartAutomaticSync();
                    Status(Linguagem.T("\"{0}\" foi para a Lixeira do SLT Cloud (90 dias) e sai de todos os aparelhos na próxima sincronização.", title), InfoBarSeverity.Informational);
                }
            }
            if (Directory.Exists(Path.Combine(App.Services.Paths.Root, "musica", id))) Library.Delete(id);
        }
        catch (Exception e)
        {
            Status(Linguagem.T("Não foi possível excluir: {0}", e.Message), InfoBarSeverity.Error);
        }
        ShowStart();
    }

    private static TextBlock Muted(string text) => new() { Text = Linguagem.T(text), TextWrapping = TextWrapping.Wrap, Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"], FontSize = 13 };

    private static Button Card(string title, string detail) => new()
    {
        Margin = new Thickness(0, 0, 10, 10),
        HorizontalAlignment = HorizontalAlignment.Stretch,
        HorizontalContentAlignment = HorizontalAlignment.Left,
        Padding = new Thickness(14),
        Content = new StackPanel { Spacing = 4, Children = { new TextBlock { Text = Linguagem.T(title), FontWeight = Microsoft.UI.Text.FontWeights.SemiBold }, new TextBlock { Text = Linguagem.T(detail), TextWrapping = TextWrapping.Wrap, FontSize = 12, Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"] } } }
    };

    private void Create(string templateId)
    {
        if (!CanUseMusic(out var message))
        {
            ShowStart();
            return;
        }

        var template = MusicRules.Templates.First(t => t.Id == templateId);
        var p = MusicRules.FromTemplate(templateId, $"musica-{DateTime.Now:yyyyMMddHHmmss}-{Random.Shared.Next(1000):000}", template.Id == "vazio" ? "Nova música" : template.Label, Rate);
        if (App.Services.Settings.MusicAutoSave) Library.Save(p);
        Open(p);
        dirty = !App.Services.Settings.MusicAutoSave;
        if (dirty) BuildHeader();
        if (!string.IsNullOrEmpty(message)) Status(message, InfoBarSeverity.Informational);
    }

    private void OpenArchive()
    {
        var path = NativeFileDialog.PickFile(WinRT.Interop.WindowNative.GetWindowHandle(App.MainWindow), "Abrir projeto musical", [new("Projeto musical", ["sltmusic", "zip"])]);
        if (path is null) return;
        try
        {
            var temp = Path.Combine(Path.GetTempPath(), $"sltmusic-{Guid.NewGuid():N}");
            var opened = MusicArchive.Open(path, temp);
            var folder = Library.Folder(opened.Id);
            Directory.CreateDirectory(Path.Combine(folder, "midias"));
            foreach (var file in Directory.EnumerateFiles(Path.Combine(temp, "midias"))) File.Move(file, Path.Combine(folder, "midias", Path.GetFileName(file)), true);
            Directory.Delete(temp, true);
            Library.Save(opened);
            Open(opened);
        }
        catch (Exception e) when (e is IOException or Core.ConversionException or InvalidDataException or System.Text.Json.JsonException)
        {
            StartPanel.Children.Insert(0, new InfoBar { IsOpen = true, Severity = InfoBarSeverity.Error, Message = e.Message });
        }
    }

    // ==================== projeto ====================

    private void Open(MusicProject p)
    {
        project = p;
        dirty = false;
        undo.Clear();
        redo.Clear();
        selectedTrack = p.Tracks.FirstOrDefault()?.Id;
        selectedClip = null;
        selectedTracks.Clear();
        region = null;
        clipboardClip = null;
        lanesScroll = timelineScroll = null;
        waveWork?.Cancel();
        trackWaves.Clear();
        waveSignatures.Clear();
        StartView.Visibility = Visibility.Collapsed;
        EditorView.Visibility = Visibility.Visible;
        try
        {
            engine ??= new MusicAudioEngine(Rate);
            engine.Start();
        }
        catch (Exception e) when (e is System.Runtime.InteropServices.COMException or InvalidOperationException)
        {
            Status(Linguagem.T("Não foi possível abrir a saída de áudio: {0}", Linguagem.Andamento(e.Message)), InfoBarSeverity.Error);
        }

        foreach (var media in p.Media) LoadMedia(media);
        engine?.SetProject(p);
        PrepareTransforms(p);
        BuildHeader();
        BuildTransport();
        BuildTimeline();
        BuildPanels();
        timer.Start();
        ClaimDubs();
        var loose = Library.LooseMedia(p);
        if (loose.Count > 0)
        {
            var recover = new Button { Content = Linguagem.T("Recuperar") };
            recover.Click += (_, _) => RecoverLoose(loose);
            StatusBar.ActionButton = recover;
            Status($"{loose.Count} {(loose.Count == 1 ? "tomada ficou gravada" : "tomadas ficaram gravadas")} sem entrar no projeto (o aplicativo fechou no meio).", InfoBarSeverity.Warning);
        }
    }

    private void LoadMedia(MusicMedia media)
    {
        var path = Library.MediaPath(project!.Id, media.Id);
        if (!File.Exists(path)) return;
        engine?.SetSource(media.Id, new MappedWavSource(path));
        _ = MappedWavSource.WarmAsync(path);
        _ = Task.Run(() =>
        {
            using var source = new MappedWavSource(path);
            var columns = (int)((source.Frames + 255) / 256);
            var result = new float[columns * 2];
            var buffer = new float[256];
            for (var k = 0; k < columns; k++)
            {
                float min = 0, max = 0;
                for (var c = 0; c < source.Channels; c++)
                {
                    source.Copy(c, k * 256L, 256, buffer);
                    foreach (var v in buffer)
                    {
                        if (v < min) min = v;
                        if (v > max) max = v;
                    }
                }

                result[k * 2] = min;
                result[k * 2 + 1] = max;
            }

            return result;
        }).ContinueWith(t =>
        {
            if (t.IsCompletedSuccessfully) DispatcherQueue.TryEnqueue(() => { peaks[media.Id] = t.Result; BuildLanes(); ScheduleWaves(); });
        }, TaskScheduler.Default);
    }

    private void RecoverLoose(IReadOnlyList<(string Id, long Frames, int Channels)> loose)
    {
        Edit(p =>
        {
            var track = MusicRules.NewTrack($"faixa-{Guid.NewGuid():N}"[..20], "Tomadas recuperadas", p.Tracks.Count);
            foreach (var (id, frames, channels) in loose)
            {
                p.Media.Add(new MusicMedia { Id = id, Name = $"{id}.wav", SampleRate = p.SampleRate, Channels = channels, Frames = Math.Max(1, frames) });
                track.Clips.Add(new MusicClip { Id = $"clipe-{Guid.NewGuid():N}"[..22], Media = id, Duration = Math.Max(1, frames), Name = "Recuperada" });
            }

            p.Tracks.Add(track);
        });
        foreach (var (id, _, _) in loose) LoadMedia(project!.Media.First(m => m.Id == id));
        StatusBar.ActionButton = null;
        Status("As tomadas recuperadas estão numa faixa nova, no começo do projeto.", InfoBarSeverity.Success);
    }

    /// <summary>Toda edição passa aqui: guarda o passo, toca e aplica a preferência de salvamento.</summary>
    private void Edit(Action<MusicProject> change, string? merge = null, bool rebuild = true)
    {
        if (project is null) return;
        var now = DateTime.UtcNow;
        if (!(merge is not null && merge == mergeKey && (now - mergeAt).TotalMilliseconds < 800))
        {
            undo.Push(project.ToJson());
            if (undo.Count > 200) TrimUndo();
        }

        mergeKey = merge;
        mergeAt = now;
        redo.Clear();
        change(project);
        Applied(rebuild);
    }

    private void TrimUndo()
    {
        var keep = undo.Take(150).Reverse().ToList();
        undo.Clear();
        foreach (var item in keep) undo.Push(item);
    }

    private void Applied(bool rebuild)
    {
        dirty = true;
        leaveConfirmed = false;
        engine?.SetProject(project!);
        PrepareTransforms(project!);
        ScheduleWaves();
        if (App.Services.Settings.MusicAutoSave)
        {
            saveTimer ??= CreateSaveTimer();
            saveTimer.Stop();
            saveTimer.Start();
        }
        else saveTimer?.Stop();
        UpdateSaveStatus();
        if (rebuild)
        {
            BuildTimeline();
            BuildPanels();
            BuildHeader();
        }
    }

    private DispatcherTimer CreateSaveTimer()
    {
        var t = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(700) };
        t.Tick += (_, _) =>
        {
            t.Stop();
            SaveNow();
        };
        return t;
    }

    private void SaveNow()
    {
        try
        {
            if (project is not null)
            {
                Library.Save(project);
                // Com "A cada alteração" no SLT Cloud, envia só o que mudou, em segundo plano.
                App.Services.CloudSync.NotifyProjectSaved();
                lastSavedAt = DateTime.Now;
            }
            dirty = false;
            UpdateSaveStatus();
        }
        catch (IOException e)
        {
            Status(Linguagem.T("Não salvou: {0}", Linguagem.Andamento(e.Message)), InfoBarSeverity.Error);
        }
    }

    private async void PrepareTransforms(MusicProject p)
    {
        prepareWork?.Cancel();
        var clips = p.Tracks.SelectMany(t => t.Clips).Where(MusicTransform.IsTransformed).GroupBy(MusicTransform.SourceKey).Select(g => g.First()).ToList();
        if (clips.Count == 0) return;
        prepareWork = new CancellationTokenSource();
        var token = prepareWork.Token;
        try
        {
            await Task.Delay(250, token);
            var prepared = await Task.Run(() => clips.Select(clip =>
            {
                var key = MusicTransform.SourceKey(clip);
                if (transformedSources.TryGetValue(key, out var cached)) return (Key: key, Source: cached);
                using var original = new MappedWavSource(Library.MediaPath(p.Id, clip.Media));
                var channels = MusicTransform.ReadAll(original);
                return (Key: key, Source: (IMusicSource)new MemoryMusicSource(MusicTransform.Transform(channels, p.SampleRate, clip.Speed ?? 1, clip.Semitones ?? 0, clip.PreservePitch ?? true)));
            }).ToList(), token);
            if (token.IsCancellationRequested) return;
            foreach (var (key, source) in prepared)
            {
                transformedSources[key] = source;
                engine?.SetSource(key, source);
            }

            ScheduleWaves();
        }
        catch (OperationCanceledException) { }
        catch (Exception e) when (e is IOException or Core.ConversionException)
        {
            Status(Linguagem.T("Não foi possível preparar tempo e tom: {0}", Linguagem.Andamento(e.Message)), InfoBarSeverity.Error);
        }
    }

    private void Undo()
    {
        if (project is null || undo.Count == 0) return;
        redo.Push(project.ToJson());
        project = MusicProject.Parse(undo.Pop());
        mergeKey = null;
        Applied(true);
    }

    private void Redo()
    {
        if (project is null || redo.Count == 0) return;
        undo.Push(project.ToJson());
        project = MusicProject.Parse(redo.Pop());
        mergeKey = null;
        Applied(true);
    }

    private void Status(string message, InfoBarSeverity severity)
    {
        StatusBar.Message = Linguagem.Andamento(message);
        StatusBar.Severity = severity;
        StatusBar.IsOpen = true;
    }

    private static string NewId(string prefix) => $"{prefix}-{Guid.NewGuid():N}"[..Math.Min(prefix.Length + 17, 40)];

    private async Task<bool> Confirm(string message)
    {
        var dialog = new ContentDialog { Title = Linguagem.T("Confirmar"), Content = Linguagem.Andamento(message), PrimaryButtonText = Linguagem.T("Sim"), CloseButtonText = Linguagem.T("Não"), XamlRoot = XamlRoot };
        return await dialog.ShowAsync() == ContentDialogResult.Primary;
    }

    // ==================== cabeçalho e transporte ====================

    private void BuildHeader()
    {
        HeaderPanel.Children.Clear();
        var back = new Button { Content = Linguagem.T("← Projetos") };
        AutomationProperties.SetName(back, Linguagem.T("Voltar aos projetos"));
        back.Click += async (_, _) =>
        {
            engine?.Stop();
            if (!App.Services.Settings.MusicAutoSave && dirty)
            {
                var choice = await AskToSave();
                if (choice == ContentDialogResult.None) { timer.Start(); return; }
                if (choice == ContentDialogResult.Primary) SaveNow();
            }
            else if (App.Services.Settings.MusicAutoSave) SaveNow();
            timer.Stop();
            project = null;
            ShowStart();
        };
        var title = new TextBox { Text = project!.Title, Width = 280, MaxLength = 80 };
        AutomationProperties.SetName(title, Linguagem.T("Nome do projeto"));
        title.TextChanged += (_, _) => Edit(p => p.Title = title.Text, "titulo", false);
        var undoButton = new Button { Content = Linguagem.T("↶ Desfazer"), IsEnabled = undo.Count > 0 };
        undoButton.Click += (_, _) => Undo();
        var redoButton = new Button { Content = Linguagem.T("↷ Refazer"), IsEnabled = redo.Count > 0 };
        redoButton.Click += (_, _) => Redo();
        var import = new Button { Content = Linguagem.T("Importar áudio") };
        AutomationProperties.SetName(import, Linguagem.T("Importar áudio"));
        import.Click += async (_, _) => await ImportAsync();
        var save = new Button { Content = Linguagem.T("Salvar .sltmusic") };
        save.Click += (_, _) => SaveArchive();
        HeaderPanel.Children.Add(back);
        HeaderPanel.Children.Add(title);
        HeaderPanel.Children.Add(undoButton);
        HeaderPanel.Children.Add(redoButton);
        HeaderPanel.Children.Add(import);
        HeaderPanel.Children.Add(save);
        var autoSave = new ToggleSwitch { OnContent = Linguagem.T("Salvar automaticamente"), OffContent = Linguagem.T("Perguntar ao sair"), IsOn = App.Services.Settings.MusicAutoSave };
        autoSave.Toggled += async (_, _) =>
        {
            await App.Services.ApplySettingsAsync(App.Services.Settings with { MusicAutoSave = autoSave.IsOn }, CancellationToken.None);
            if (autoSave.IsOn) { SaveNow(); BuildHeader(); }
        };
        HeaderPanel.Children.Add(autoSave);
        saveStatusText = new TextBlock { VerticalAlignment = VerticalAlignment.Center, Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"], FontSize = 12 };
        HeaderPanel.Children.Add(saveStatusText);
        UpdateSaveStatus();
    }

    /// <summary>
    /// Com o salvamento automático, uma alteração mostra "Salvando…" até o salvamento (0,7 s depois) e
    /// então "Salvo neste computador"; só fica "Alterações não salvas" quando o automático está desligado.
    /// </summary>
    private void UpdateSaveStatus()
    {
        if (saveStatusText is null) return;
        saveStatusText.Text = !dirty
            ? lastSavedAt is { } when ? Linguagem.T("Salvo neste computador às {0}", when.ToString("HH:mm")) : Linguagem.T("Salvo neste computador")
            : App.Services.Settings.MusicAutoSave ? Linguagem.T("Salvando…") : Linguagem.T("Alterações não salvas");
    }

    private async Task ImportAsync()
    {
        var files = NativeFileDialog.PickFiles(WinRT.Interop.WindowNative.GetWindowHandle(App.MainWindow), "Importar áudio", [new("Áudio", ["wav", "mp3", "flac", "m4a", "aac", "ogg", "opus", "wma", "aiff", "aif"])]);
        await ImportFilesAsync(files);
    }

    /// <summary>Cada arquivo vira uma faixa nova, no cursor. O original não é tocado.</summary>
    public async Task ImportFilesAsync(IReadOnlyList<string> files)
    {
        if (project is null) return;
        var handoff = Services.PlayerHandoffService.Take("music-studio");
        foreach (var file in files)
        {
            Status(Linguagem.T("Importando {0}…", Path.GetFileName(file)), InfoBarSeverity.Informational);
            try
            {
                var mediaId = NewId("midia");
                var (frames, channels) = await Tools.ImportAsync(file, Library.MediaPath(project.Id, mediaId), project.SampleRate, CancellationToken.None);
                var start = engine?.Position ?? 0;
                var clamped = handoff is not null && string.Equals(handoff.FilePath, file, StringComparison.OrdinalIgnoreCase)
                    ? handoff.Selection?.ClampToDuration((double)frames / project.SampleRate)
                    : null;
                var sourceStart = clamped is { } c ? Math.Clamp((long)Math.Round(c.StartSeconds * project.SampleRate), 0, Math.Max(0, frames - 1)) : 0L;
                var clipDuration = clamped is { } c2
                    ? Math.Clamp((long)Math.Round((c2.EndSeconds - c2.StartSeconds) * project.SampleRate), 1, Math.Max(1, frames - sourceStart))
                    : frames;
                var media = new MusicMedia { Id = mediaId, Name = Path.GetFileName(file), SampleRate = project.SampleRate, Channels = channels, Frames = frames, Origin = Path.GetFileName(file) };
                Edit(p =>
                {
                    p.Media.Add(media);
                    var name = Path.GetFileNameWithoutExtension(file);
                    var track = MusicRules.NewTrack(NewId("faixa"), name.Length > 60 ? name[..60] : name, p.Tracks.Count);
                    track.Clips.Add(new MusicClip { Id = NewId("clipe"), Media = mediaId, Start = start, SourceStart = sourceStart, Duration = clipDuration, Name = track.Name });
                    p.Tracks.Add(track);
                });
                LoadMedia(media);
                StatusBar.IsOpen = false;
            }
            catch (Exception e) when (e is Core.ConversionException or IOException)
            {
                Status(Linguagem.T("Não deu para importar {0}: {1}", Path.GetFileName(file), Linguagem.Andamento(e.Message)), InfoBarSeverity.Error);
            }
        }
    }

    private void SaveArchive()
    {
        if (project is null) return;
        try
        {
            SaveNow();
            var folder = Path.Combine(App.Services.OutputDirectory, "Criação musical");
            Directory.CreateDirectory(folder);
            var path = Path.Combine(folder, $"{string.Concat(project.Title.Split(Path.GetInvalidFileNameChars()))}.sltmusic");
            MusicArchive.Save(project, m => Library.MediaPath(project.Id, m.Id), path);
            Status(Linguagem.T("Projeto salvo em {0}", path), InfoBarSeverity.Success);
        }
        catch (Exception e) when (e is IOException or Core.ConversionException)
        {
            Status(e.Message, InfoBarSeverity.Error);
        }
    }

    private void BuildTransport()
    {
        TransportPanel.Children.Clear();
        Button Jump(string text, string name, string action)
        {
            var button = new Button { Content = Linguagem.T(text), MinWidth = 40, Padding = new Thickness(8, 4, 8, 4) };
            AutomationProperties.SetName(button, name);
            ToolTipService.SetToolTip(button, name);
            button.Click += (_, _) => SeekTo(action);
            return button;
        }

        var start = Jump("⏮", "Voltar ao início", "inicio");
        var back = Jump("−15", "Recuar 15 segundos", "voltar");
        var forward = Jump("+15", "Avançar 15 segundos", "avancar");
        var end = Jump("⏭", "Ir para os 15 segundos finais", "final");
        // A barra move todas as faixas juntas e se adapta proporcionalmente à largura disponível.
        seekBar = new Slider { Minimum = 0, Maximum = 1000, MinWidth = 140, HorizontalAlignment = HorizontalAlignment.Stretch, VerticalAlignment = VerticalAlignment.Center, IsThumbToolTipEnabled = false };
        AutomationProperties.SetName(seekBar, Linguagem.T("Posição de todas as faixas"));
        seekBar.ValueChanged += (_, e) => { if (!updatingSeekBar) SeekTo("barra", e.NewValue / 1000); };
        playButton = new Button { Content = "▶", Style = (Style)Application.Current.Resources["BrandActionButtonStyle"], MinWidth = 46 };
        AutomationProperties.SetName(playButton, Linguagem.T("Tocar"));
        playButton.Click += (_, _) => PlayOrStop();
        recordButton = new Button { Content = Linguagem.T("● REC"), Foreground = new SolidColorBrush(Color.FromArgb(255, 255, 77, 77)) };
        AutomationProperties.SetName(recordButton, Linguagem.T("Gravar"));
        recordButton.Click += async (_, _) =>
        {
            if (engine?.IsRecording == true) engine.Stop();
            else await RecordAsync();
        };
        var loop = new ToggleButton { Content = Linguagem.T("⟲ Loop"), IsChecked = project!.Loop.Enabled, VerticalAlignment = VerticalAlignment.Bottom };
        loop.Click += (_, _) => Edit(p =>
        {
            if (p.Loop.End <= p.Loop.Start)
            {
                p.Loop.Start = 0;
                p.Loop.End = Math.Max(MusicRules.Round(MusicRules.FramesPerBar(p) * 4), MusicRules.DurationInFrames(p));
            }

            p.Loop.Enabled = loop.IsChecked == true;
        });
        var metronome = new ToggleButton { Content = Linguagem.T("♩ Metrônomo"), IsChecked = project.Metronome.Enabled, VerticalAlignment = VerticalAlignment.Bottom };
        metronome.Click += (_, _) => Edit(p => p.Metronome.Enabled = metronome.IsChecked == true, rebuild: false);
        var countIn = new ComboBox { Header = Linguagem.T("Contagem"), ItemsSource = new[] { "sem", "1 compasso", "2 compassos" }, SelectedIndex = (int)Math.Clamp(project.CountIn, 0, 2), MinWidth = 120 };
        countIn.SelectionChanged += (_, _) => Edit(p => p.CountIn = countIn.SelectedIndex, rebuild: false);
        var bpm = new NumberBox { Header = Linguagem.T("BPM"), Minimum = MusicRules.MinBpm, Maximum = MusicRules.MaxBpm, Value = project.Bpm, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact, Width = 100 };
        bpm.ValueChanged += (_, e) => { if (!double.IsNaN(e.NewValue)) Edit(p => p.Bpm = e.NewValue, "bpm"); };
        string[] meters = ["2/4", "3/4", "4/4", "5/4", "6/8", "7/8", "12/8"];
        var meter = new ComboBox { Header = Linguagem.T("Compasso"), ItemsSource = meters, SelectedItem = $"{project.Meter[0]}/{project.Meter[1]}", MinWidth = 86 };
        meter.SelectionChanged += (_, _) =>
        {
            var parts = ((string)meter.SelectedItem).Split('/');
            Edit(p => p.Meter = [int.Parse(parts[0]), int.Parse(parts[1])]);
        };
        positionText = new TextBlock { FontFamily = new FontFamily("Consolas"), FontSize = 18, FontWeight = Microsoft.UI.Text.FontWeights.Bold, HorizontalAlignment = HorizontalAlignment.Right };
        AutomationProperties.SetName(positionText, Linguagem.T("Posição"));
        timeText = new TextBlock { FontFamily = new FontFamily("Consolas"), FontSize = 11, Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"], HorizontalAlignment = HorizontalAlignment.Right };

        var zoomSlider = new Slider { Minimum = 10, Maximum = 400, Value = zoom, Width = 130, VerticalAlignment = VerticalAlignment.Center };
        AutomationProperties.SetName(zoomSlider, Linguagem.T("Zoom"));
        zoomSlider.ValueChanged += (_, e) => { zoom = e.NewValue; BuildLanes(); };
        var zoomOut = new Button { Content = "−", Padding = new Thickness(7, 2, 7, 2), VerticalAlignment = VerticalAlignment.Center };
        AutomationProperties.SetName(zoomOut, Linguagem.T("Diminuir zoom"));
        zoomOut.Click += (_, _) => { zoomSlider.Value = Math.Clamp(zoomSlider.Value - 20, zoomSlider.Minimum, zoomSlider.Maximum); };
        var zoomIn = new Button { Content = "+", Padding = new Thickness(7, 2, 7, 2), VerticalAlignment = VerticalAlignment.Center };
        AutomationProperties.SetName(zoomIn, Linguagem.T("Aumentar zoom"));
        zoomIn.Click += (_, _) => { zoomSlider.Value = Math.Clamp(zoomSlider.Value + 20, zoomSlider.Minimum, zoomSlider.Maximum); };
        var zoomBlock = new StackPanel
        {
            Spacing = 2,
            VerticalAlignment = VerticalAlignment.Bottom,
            Children =
            {
                new TextBlock { Text = Linguagem.T("Zoom"), FontSize = 12, Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"] },
                new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4, Children = { zoomOut, zoomSlider, zoomIn } },
            },
        };
        var snapBox = new CheckBox { Content = Linguagem.T("Encaixar nas batidas"), IsChecked = snap, MinWidth = 0, VerticalAlignment = VerticalAlignment.Bottom };
        snapBox.Click += (_, _) => snap = snapBox.IsChecked == true;
        var followBox = new CheckBox { Content = Linguagem.T("Acompanhar a reprodução"), IsChecked = followPlayhead, MinWidth = 0, VerticalAlignment = VerticalAlignment.Bottom };
        followBox.Click += (_, _) => followPlayhead = followBox.IsChecked == true;

        // Linha 1: controles de transporte + barra de posição proporcional + gravação + relógio
        var row1 = new Grid { ColumnSpacing = 8 };
        row1.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        row1.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        row1.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        row1.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var navButtons = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6, VerticalAlignment = VerticalAlignment.Center, Children = { start, back, playButton, forward, end } };
        var clockPanel = new StackPanel { VerticalAlignment = VerticalAlignment.Center, MinWidth = 88, Children = { positionText, timeText } };
        Grid.SetColumn(navButtons, 0);
        Grid.SetColumn(seekBar, 1);
        Grid.SetColumn(recordButton, 2);
        Grid.SetColumn(clockPanel, 3);
        row1.Children.Add(navButtons);
        row1.Children.Add(seekBar);
        row1.Children.Add(recordButton);
        row1.Children.Add(clockPanel);

        // Linha 2: ritmo, contagem, BPM, compasso, zoom sempre alcançável e encaixe na grade
        var row2 = new Grid { ColumnSpacing = 12 };
        row2.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        row2.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var rhythmGroup = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, VerticalAlignment = VerticalAlignment.Bottom, Children = { loop, metronome, countIn, bpm, meter } };
        var viewGroup = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 12, VerticalAlignment = VerticalAlignment.Bottom, Children = { zoomBlock, snapBox, followBox } };
        Grid.SetColumn(rhythmGroup, 0);
        Grid.SetColumn(viewGroup, 1);
        row2.Children.Add(rhythmGroup);
        row2.Children.Add(viewGroup);

        TransportPanel.Children.Add(row1);
        TransportPanel.Children.Add(row2);
    }

    private Slider? seekBar;
    private bool updatingSeekBar;

    private void PlayOrStop()
    {
        if (engine is null || project is null) return;
        if (engine.Playing) engine.Stop();
        // Parado no fim: tocar de novo recomeça do início.
        else engine.Play(MusicRules.ReachedEnd(project, engine.Position) ? 0 : engine.Position, project.Metronome.Enabled);
    }

    /// <summary>⏮, −15 s, +15 s, 15 s finais e a barra (MusicRules.Seek), tocando ou não; nunca durante a gravação.</summary>
    private void SeekTo(string action, double fraction = 0)
    {
        if (engine is null || project is null || engine.IsRecording) return;
        engine.Seek(MusicRules.Seek(project, engine.Position, action, fraction));
    }

    private async Task RecordAsync()
    {
        if (engine is null || project is null || engine.Playing) return;
        if (!CanUseMusic(out var license))
        {
            Status(license, InfoBarSeverity.Warning);
            return;
        }

        var armed = project.Tracks.Where(t => t.Arm).ToList();
        if (armed.Count != 1)
        {
            Status(armed.Count == 0 ? "Arme uma faixa (botão REC da faixa) antes de gravar." : "Grava uma faixa por vez: deixe só uma armada.", InfoBarSeverity.Warning);
            return;
        }

        if (engine.Input is null)
        {
            Status("Escolha a entrada de áudio na aba Gravação antes de gravar.", InfoBarSeverity.Warning);
            Panels.SelectedIndex = 2;
            return;
        }

        var track = armed[0];
        var latency = project.Latency.Measured ? project.Latency : new MusicLatency { Input = engine.Input.LatencyFrames, Output = engine.OutputLatencyFrames, Adjust = project.Latency.Adjust };
        var forPlan = project.Clone();
        forPlan.Latency = latency;
        var plan = MusicRules.RecordingPlan(forPlan, engine.Position);
        var mediaId = NewId("tomada");
        var channels = track.InputChannels == 2 && engine.Input.Channels >= 2 ? 2 : 1;
        var writer = new StreamingWavWriter(Library.MediaPath(project.Id, mediaId), channels, Rate);
        var queue = new System.Collections.Concurrent.BlockingCollection<float[]>();
        var writing = Task.Run(() =>
        {
            foreach (var part in queue.GetConsumingEnumerable()) writer.WriteInterleaved(part);
        });
        recordButton!.Content = Linguagem.T("■ Parar");
        Status(Linguagem.T("Gravando em {0}: a tomada vai direto para o disco.", track.Name), InfoBarSeverity.Informational);
        var take = await engine.RecordAsync(plan, channels, project.Metronome.Enabled, queue.Add);
        queue.CompleteAdding();
        await writing;
        writer.Dispose();
        recordButton.Content = Linguagem.T("● REC");
        var clip = MusicRules.ClipFromTake(forPlan, NewId("clipe"), mediaId, take.AlignedFrame, writer.Frames, plan);
        if (clip is null)
        {
            Status("A gravação parou antes do ponto de entrada: nada foi acrescentado (o arquivo ficou guardado).", InfoBarSeverity.Warning);
            return;
        }

        var media = new MusicMedia { Id = mediaId, Name = $"{track.Name} — tomada.wav", SampleRate = Rate, Channels = channels, Frames = writer.Frames };
        Edit(p =>
        {
            p.Latency = latency;
            p.Media.Add(media);
            var t = p.Tracks.First(x => x.Id == track.Id);
            clip.Name = $"Tomada {t.Clips.Count + 1}";
            MusicRules.AddTake(t, clip);
        });
        LoadMedia(media);
        StatusBar.IsOpen = false;
    }

    private void Tick()
    {
        if (engine is null || project is null || positionText is null) return;
        var position = engine.Position;
        // Todas as faixas acabaram: o player para e volta ao início (sem loop e sem gravação).
        if (engine.Playing && MusicRules.ReachedEnd(project, position, engine.IsRecording))
        {
            engine.Stop();
            engine.Seek(0);
            position = 0;
        }

        if (seekBar is not null)
        {
            var duration = MusicRules.DurationInFrames(project);
            updatingSeekBar = true;
            seekBar.IsEnabled = duration > 0 && !engine.IsRecording;
            seekBar.Value = duration > 0 ? Math.Round(Math.Min(1, position / (double)duration) * 1000) : 0;
            updatingSeekBar = false;
        }

        positionText.Text = MusicRules.Position(project, position).Text;
        timeText!.Text = MusicRules.TimeOfFrame(project, position);
        playButton!.Content = engine.Playing ? "⏹" : "▶";
        AutomationProperties.SetName(playButton, engine.Playing ? "Parar" : "Tocar");
        if (playhead is not null) Canvas.SetLeft(playhead, X(position));
        FollowPlayhead(position);
        var meters = engine.Meters;
        foreach (var (id, bar) in trackMeters) bar.Value = meters.TryGetValue(id, out var m) ? Level(Math.Max(m[0], m[1])) : 0;
        foreach (var (id, (l, r)) in stripMeters)
        {
            l.Height = (meters.TryGetValue(id, out var m) ? Level(m[0]) : 0) * 1.3;
            r.Height = (meters.TryGetValue(id, out var n) ? Level(n[1]) : 0) * 1.3;
        }
    }

    private static double Level(float peak) => Math.Clamp((20 * Math.Log10(peak + 1e-9) + 60) / 60 * 100, 0, 100);

    private double X(long frame) => frame / (double)Rate * zoom;

    private long Snap(double frame)
    {
        if (!snap) return Math.Max(0, (long)Math.Round(frame));
        var beat = MusicRules.FramesPerBeat(project!);
        return Math.Max(0, MusicRules.BeatFrame(project!, (long)Math.Round(frame / beat)));
    }

    // ==================== linha do tempo ====================

    private void BuildTimeline()
    {
        var previousX = lanesScroll?.HorizontalOffset ?? 0;
        var previousY = timelineScroll?.VerticalOffset ?? 0;
        TimelineGrid.Children.Clear();
        TimelineGrid.ColumnDefinitions.Clear();
        TimelineGrid.RowDefinitions.Clear();
        TimelineGrid.RowDefinitions.Add(new RowDefinition());
        TimelineGrid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        var rows = new Grid { VerticalAlignment = VerticalAlignment.Top, ColumnDefinitions = { new ColumnDefinition { Width = new GridLength(HeaderWidth) }, new ColumnDefinition() } };
        trackMeters.Clear();
        headerHighlights.Clear();
        var headers = new StackPanel { VerticalAlignment = VerticalAlignment.Top };
        var add = new Button { Content = Linguagem.T("+ Faixa"), Margin = new Thickness(6, 0, 6, 0), Height = 24, Padding = new Thickness(8, 0, 8, 0), VerticalAlignment = VerticalAlignment.Center };
        AutomationProperties.SetName(add, Linguagem.T("Nova faixa"));
        add.Click += (_, _) => Edit(p => p.Tracks.Add(MusicRules.NewTrack(NewId("faixa"), $"Faixa {p.Tracks.Count + 1}", p.Tracks.Count)));
        headers.Children.Add(new Border
        {
            Height = RulerHeight,
            MinHeight = RulerHeight,
            MaxHeight = RulerHeight,
            VerticalAlignment = VerticalAlignment.Top,
            Background = (Brush)Application.Current.Resources["BrandSurfaceAltBrush"],
            BorderBrush = (Brush)Application.Current.Resources["BrandStrokeBrush"],
            BorderThickness = new Thickness(0, 0, 1, 1),
            Child = add,
        });
        foreach (var track in project!.Tracks.Where(t => t.Hidden != true)) headers.Children.Add(TrackHeader(track));
        lanesCanvas = new Canvas { HorizontalAlignment = HorizontalAlignment.Left, VerticalAlignment = VerticalAlignment.Top };
        var horizontal = new ScrollViewer
        {
            Content = lanesCanvas,
            VerticalAlignment = VerticalAlignment.Top,
            VerticalContentAlignment = VerticalAlignment.Top,
            HorizontalContentAlignment = HorizontalAlignment.Left,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Hidden,
            HorizontalScrollMode = ScrollMode.Enabled,
            VerticalScrollBarVisibility = ScrollBarVisibility.Disabled,
            VerticalScrollMode = ScrollMode.Disabled,
        };
        var vertical = new ScrollViewer { Content = rows, VerticalContentAlignment = VerticalAlignment.Top, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled, HorizontalScrollMode = ScrollMode.Disabled, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
        lanesScroll = horizontal;
        timelineScroll = vertical;
        lanesCanvas.PointerWheelChanged += (_, e) =>
        {
            var wheel = e.GetCurrentPoint(lanesCanvas).Properties;
            if (wheel.IsHorizontalMouseWheel) return;
            vertical.ChangeView(null, Math.Clamp(vertical.VerticalOffset - wheel.MouseWheelDelta, 0, vertical.ScrollableHeight), null, true);
            e.Handled = true;
        };
        rows.Children.Add(headers);
        rows.Children.Add(Column1(horizontal));
        TimelineGrid.Children.Add(vertical);
        // IndicatorMode padrão (None) deixa a barra invisível: a barra fica sempre à vista, com as setas.
        var scrollbar = new ScrollBar { Orientation = Orientation.Horizontal, Margin = new Thickness(HeaderWidth, 2, 16, 2), SmallChange = 32, IndicatorMode = ScrollingIndicatorMode.MouseIndicator, MinHeight = 16 };
        AutomationProperties.SetName(scrollbar, Linguagem.T("Rolar a linha do tempo"));
        Grid.SetRow(scrollbar, 1);
        TimelineGrid.Children.Add(scrollbar);
        void UpdateScrollbar()
        {
            scrollbar.Maximum = horizontal.ScrollableWidth;
            scrollbar.ViewportSize = scrollbar.LargeChange = horizontal.ViewportWidth;
            scrollbar.Value = horizontal.HorizontalOffset;
        }
        horizontal.SizeChanged += (_, _) => UpdateScrollbar();
        horizontal.ViewChanged += (_, _) => UpdateScrollbar();
        scrollbar.Scroll += (_, e) => horizontal.ChangeView(e.NewValue, null, null, true);
        horizontal.Loaded += (_, _) =>
        {
            horizontal.ChangeView(previousX, null, null, true);
            vertical.ChangeView(null, previousY, null, true);
            UpdateScrollbar();
        };
        BuildLanes();
        BuildClipPanel();
    }

    private UIElement TrackHeader(MusicTrack track)
    {
        var color = ParseColor(track.Color);
        var panel = new StackPanel
        {
            Spacing = 2,
            Padding = new Thickness(8, 4, 8, 4),
            Height = RowHeight,
            MinHeight = RowHeight,
            MaxHeight = RowHeight,
            VerticalAlignment = VerticalAlignment.Top,
            BorderThickness = new Thickness(4, 0, 1, 1),
            BorderBrush = new SolidColorBrush(color),
            Background = TrackBackground(track.Id),
        };
        headerHighlights[track.Id] = panel;
        AutomationProperties.SetName(panel, Linguagem.T("Faixa {0}", $"{track.Name}"));
        var name = new TextBox { Text = track.Name, MaxLength = 60, Padding = new Thickness(4, 2, 4, 2), MinHeight = 26 };
        AutomationProperties.SetName(name, Linguagem.T("Nome da faixa {0}", $"{track.Name}"));
        name.TextChanged += (_, _) => Edit(p => Track(p, track.Id).Name = name.Text, $"nome-{track.Id}", false);
        name.GotFocus += (_, _) => { if (track.Id != selectedTrack && !CtrlDown()) SelectTrack(track.Id); };
        var more = new Button { Content = "⋯", Padding = new Thickness(8, 0, 8, 0) };
        AutomationProperties.SetName(more, Linguagem.T("Mais ações de {0}", $"{track.Name}"));
        more.Flyout = TrackMenu(track, () => name.Focus(FocusState.Programmatic));
        panel.ContextFlyout = TrackMenu(track, () => name.Focus(FocusState.Programmatic));
        var row1 = new Grid { ColumnDefinitions = { new ColumnDefinition(), new ColumnDefinition { Width = GridLength.Auto } } };
        Grid.SetColumn(more, 1);
        row1.Children.Add(name);
        row1.Children.Add(more);
        ToggleButton Mini(string text, bool on, string label, Action<MusicTrack, bool> set, bool rebuild = false)
        {
            var b = new ToggleButton { Content = Linguagem.T(text), IsChecked = on, Padding = new Thickness(6, 1, 6, 1), MinWidth = 34, FontSize = 11 };
            AutomationProperties.SetName(b, $"{label} {track.Name}");
            b.Click += (_, _) => Edit(p => set(Track(p, track.Id), b.IsChecked == true), rebuild: rebuild);
            return b;
        }

        var meter = new ProgressBar { Width = 60, Maximum = 100, VerticalAlignment = VerticalAlignment.Center };
        trackMeters[track.Id] = meter;
        var row2 = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 3 };
        row2.Children.Add(Mini("REC", track.Arm, "Armar", (t, v) =>
        {
            foreach (var other in project!.Tracks) other.Arm = false;
            t.Arm = v;
        }, true));
        row2.Children.Add(Mini("MON", track.Monitor, "Monitorar", (t, v) => t.Monitor = v));
        row2.Children.Add(Mini("S", track.Solo, "Solo", (t, v) => t.Solo = v));
        row2.Children.Add(Mini("M", track.Mute, "Mudo", (t, v) => t.Mute = v));
        var fx = new Button { Content = track.Effects.Count > 0 ? $"FX {track.Effects.Count}" : "FX", Padding = new Thickness(6, 1, 6, 1), FontSize = 11 };
        fx.Click += (_, _) => { effectsTarget = track.Id; BuildPanels(); Panels.SelectedIndex = 1; };
        row2.Children.Add(fx);
        row2.Children.Add(meter);
        var volume = new Slider { Minimum = 0, Maximum = 100, StepFrequency = 1, Value = MusicRules.VolumePercent(track.GainDb) };
        volume.ValueChanged += (_, e) => Edit(p => Track(p, track.Id).GainDb = MusicRules.VolumeDb(e.NewValue), $"vol-{track.Id}", false);
        var pan = new Slider { Minimum = -100, Maximum = 100, Value = track.Pan };
        pan.ValueChanged += (_, e) => Edit(p => Track(p, track.Id).Pan = e.NewValue, $"pan-{track.Id}", false);
        var volumeText = new TextBlock { Text = Linguagem.T("Vol {0}", $"{MusicRules.VolumePercent(track.GainDb)}"), FontSize = 11, VerticalAlignment = VerticalAlignment.Center };
        var panText = new TextBlock { Text = MusicRules.PanText(track.Pan), FontSize = 11, VerticalAlignment = VerticalAlignment.Center };
        volume.ValueChanged += (_, e) => volumeText.Text = Linguagem.T("Vol {0}", $"{Math.Round(e.NewValue)}");
        pan.ValueChanged += (_, e) => panText.Text = MusicRules.PanText(e.NewValue);
        var row3 = new StackPanel { Spacing = 0, Children = {
            new Grid { ColumnDefinitions = { new ColumnDefinition { Width = new GridLength(68) }, new ColumnDefinition() }, Children = { volumeText, Column1(Fine(volume, 1, false, $"volume de {track.Name}")) } },
            new Grid { ColumnDefinitions = { new ColumnDefinition { Width = new GridLength(100) }, new ColumnDefinition() }, Children = { panText, Column1(Fine(pan, MusicRules.StepPan, false, $"pan de {track.Name}")) } },
        } };
        panel.Children.Add(row1);
        panel.Children.Add(row2);
        panel.Children.Add(row3);
        panel.Tapped += (_, e) =>
        {
            if (IsEditingControl(e.OriginalSource as DependencyObject)) return;
            lanesScroll?.Focus(FocusState.Pointer);
            SelectTrack(track.Id, CtrlDown());
            BuildLanes();
            BuildClipPanel();
        };
        return panel;
    }

    private MenuFlyout TrackMenu(MusicTrack track, Action? rename = null, string? clipId = null)
    {
        var menu = new MenuFlyout();
        void Item(string text, Action action)
        {
            var item = new MenuFlyoutItem { Text = Linguagem.T(text) };
            item.Click += (_, _) => action();
            menu.Items.Add(item);
        }

        var targets = track.Clips.Where(c => clipId is null || clipId == c.Id).Select(c =>
        {
            var media = project!.Media.Find(m => m.Id == c.Media);
            var restored = media?.Restoration is not null;
            var target = restored ? media!.Origin : project.Media.Find(m => m.Origin == media?.Id && m.Restoration is not null)?.Id;
            return (Clip: c, Target: target, Restored: restored);
        }).Where(x => x.Target is not null).ToArray();
        foreach (var (clip, target, restored) in targets)
        {
            var suffix = targets.Length > 1 ? $" · {clip.Name ?? "Clipe"}" : "";
            Item($"Alternar para versão {(restored ? "bruta" : "restaurada")}{suffix}", () =>
                Edit(p => Track(p, track.Id).Clips.Find(c => c.Id == clip.Id)!.Media = target!));
        }
        if (targets.Length > 0) menu.Items.Add(new MenuFlyoutSeparator());
        Item(track.Mute ? "Desmutar faixa" : "Mutar faixa", () => Edit(p => Track(p, track.Id).Mute = !track.Mute));
        Item(track.Solo ? "Desativar solo" : "Ouvir em solo", () => Edit(p => Track(p, track.Id).Solo = !track.Solo));
        if (rename is not null) Item("Renomear faixa", rename);
        Item("Propriedades", () =>
        {
            selectedTrack = track.Id;
            selectedClip = clipId ?? track.Clips.FirstOrDefault()?.Id;
            BuildLanes();
            BuildClipPanel();
        });
        Item("Duplicar", () => Edit(p =>
        {
            var i = p.Tracks.FindIndex(t => t.Id == track.Id);
            var copy = MusicProject.Parse(p.ToJson()).Tracks[i];
            copy.Id = NewId("faixa");
            copy.Name = $"{track.Name} (cópia)";
            copy.Arm = false;
            copy.Solo = false;
            foreach (var c in copy.Clips) c.Id = NewId("clipe");
            p.Tracks.Insert(i + 1, copy);
        }));
        Item("Mover para cima", () => Edit(p => Move(p, track.Id, -1)));
        Item("Mover para baixo", () => Edit(p => Move(p, track.Id, 1)));
        Item("Filtros e efeitos", () => { effectsTarget = track.Id; BuildPanels(); Panels.SelectedIndex = 1; });
        Item("Criar barramento para ela", () => Edit(p =>
        {
            var bus = new MusicBus { Id = NewId("bus"), Name = $"Bus {track.Name}" };
            p.Buses.Add(bus);
            Track(p, track.Id).Output = bus.Id;
        }));
        Item("Exportar só esta faixa", () => { selectedTrack = track.Id; BuildPanels(); Panels.SelectedIndex = 5; });
        Item("Ocultar", () => Edit(p => Track(p, track.Id).Hidden = true));
        Item("Remover", async () =>
        {
            if (await Confirm($"Remover a faixa “{track.Name}”? As gravações continuam guardadas e voltam com Desfazer.")) Edit(p => p.Tracks.RemoveAll(t => t.Id == track.Id));
        });
        var hidden = project!.Tracks.Where(t => t.Hidden == true).ToList();
        if (hidden.Count > 0)
        {
            menu.Items.Add(new MenuFlyoutSeparator());
            foreach (var h in hidden) Item($"Mostrar {h.Name}", () => Edit(p => Track(p, h.Id).Hidden = false));
        }

        return menu;
    }

    private static void Move(MusicProject p, string id, int delta)
    {
        var i = p.Tracks.FindIndex(t => t.Id == id);
        var j = i + delta;
        if (j < 0 || j >= p.Tracks.Count) return;
        (p.Tracks[i], p.Tracks[j]) = (p.Tracks[j], p.Tracks[i]);
    }

    private static MusicTrack Track(MusicProject p, string id) => p.Tracks.First(t => t.Id == id);

    private static Color ParseColor(string? hex)
    {
        if (hex is not { Length: 7 }) return Color.FromArgb(255, 255, 122, 24);
        return Color.FromArgb(255, Convert.ToByte(hex[1..3], 16), Convert.ToByte(hex[3..5], 16), Convert.ToByte(hex[5..7], 16));
    }

    private void BuildLanes()
    {
        if (lanesCanvas is null || project is null) return;
        lanesCanvas.Children.Clear();
        rangeOverlay = null;
        var total = Math.Max(MusicRules.DurationInFrames(project) + Rate * 30L, Rate * 60L);
        var width = X(total);
        var visible = project.Tracks.Where(t => t.Hidden != true).ToList();
        lanesCanvas.Width = width;
        lanesCanvas.Height = RulerHeight + visible.Count * RowHeight;
        // Régua: compassos (alinhada pixel-a-pixel com o cabeçalho "+ Faixa" de altura RulerHeight).
        var ruler = new Canvas { Width = width, Height = RulerHeight, Background = (Brush)Application.Current.Resources["BrandSurfaceAltBrush"] };
        Canvas.SetTop(ruler, 0);
        Canvas.SetLeft(ruler, 0);
        var rulerBottomBorder = new Rectangle { Width = width, Height = 1, Fill = (Brush)Application.Current.Resources["BrandStrokeBrush"], IsHitTestVisible = false };
        Canvas.SetTop(rulerBottomBorder, RulerHeight - 1);
        ruler.Children.Add(rulerBottomBorder);
        AutomationProperties.SetName(ruler, Linguagem.T("Régua"));
        var perBar = MusicRules.FramesPerBar(project);
        var step = Math.Max(1, (int)Math.Ceiling(40 / X((long)perBar)));
        for (var i = 0; i * perBar < total; i += step)
        {
            var label = new TextBlock { Text = (i + 1).ToString(System.Globalization.CultureInfo.InvariantCulture), FontSize = 11, Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"] };
            Canvas.SetLeft(label, X((long)(i * perBar)) + 3);
            Canvas.SetTop(label, 10);
            ruler.Children.Add(label);
            var line = new Rectangle { Width = 1, Height = 36, Fill = (Brush)Application.Current.Resources["BrandStrokeBrush"] };
            Canvas.SetLeft(line, X((long)(i * perBar)));
            ruler.Children.Add(line);
        }

        if (project.Loop.End > project.Loop.Start)
        {
            var loop = new Rectangle { Width = X(project.Loop.End - project.Loop.Start), Height = 36, Fill = new SolidColorBrush(Color.FromArgb(project.Loop.Enabled ? (byte)64 : (byte)24, 255, 193, 7)) };
            Canvas.SetLeft(loop, X(project.Loop.Start));
            ruler.Children.Insert(0, loop);
        }

        ruler.PointerPressed += (_, e) => engine?.Seek(Snap(e.GetCurrentPoint(ruler).Position.X / zoom * Rate));
        lanesCanvas.Children.Add(ruler);
        for (var r = 0; r < visible.Count; r++)
        {
            var track = visible[r];
            var top = RulerHeight + r * RowHeight;
            var lane = new Rectangle { Width = width, Height = RowHeight - 1, Fill = new SolidColorBrush(Color.FromArgb(track.Mute ? (byte)10 : (byte)18, 255, 255, 255)) };
            lane.ContextFlyout = TrackMenu(track);
            Canvas.SetTop(lane, top);
            lane.PointerPressed += (_, e) =>
            {
                var ponto = e.GetCurrentPoint(lanesCanvas);
                if (ponto.Properties.IsRightButtonPressed) return;
                lanesScroll?.Focus(FocusState.Pointer);
                SelectTrack(track.Id, CtrlDown());
                BuildLanes();
                BuildClipPanel();
                if (!CtrlDown()) engine?.Seek(Snap(ponto.Position.X / zoom * Rate));
            };
            lanesCanvas.Children.Add(lane);
            foreach (var clip in track.Clips) lanesCanvas.Children.Add(ClipView(track, clip, top));
        }

        playhead = new Rectangle { Width = 2, Height = lanesCanvas.Height, Fill = (Brush)Application.Current.Resources["BrandOrangeBrush"], IsHitTestVisible = false };
        Canvas.SetLeft(playhead, X(engine?.Position ?? 0));
        lanesCanvas.Children.Add(playhead);
        UpdateRangeOverlay();
    }

    private Border ClipView(MusicTrack track, MusicClip clip, double top)
    {
        var color = ParseColor(track.Color);
        var width = Math.Max(3, X(clip.Duration));
        var grid = new Grid();
        // A onda como soa (volume, pan, ganho do clipe e efeitos); acima de 0 dBFS ela fica vermelha.
        var clipped = ClipWavePoints(track, clip, width, RowHeight - 30, out var highs, out var lows);
        if (highs.Count > 0)
        {
            var points = new PointCollection();
            foreach (var point in highs) points.Add(point);
            for (var i = lows.Count - 1; i >= 0; i--) points.Add(lows[i]);
            var fill = clipped ? Color.FromArgb(255, 255, 77, 77) : color;
            grid.Children.Add(new Polygon { Points = points, Fill = new SolidColorBrush(fill), Opacity = track.Mute ? 0.4 : 1, Margin = new Thickness(0, 16, 0, 0) });
        }

        grid.Children.Add(new TextBlock { Text = (clip.Name ?? "Clipe") + (clip.Mute ? " (mudo)" : ""), FontSize = 11, Margin = new Thickness(4, 1, 0, 0) });
        var border = new Border
        {
            Width = width,
            Height = RowHeight - 12,
            CornerRadius = new CornerRadius(6),
            BorderThickness = new Thickness(clip.Id == selectedClip ? 2 : 1),
            BorderBrush = clip.Id == selectedClip ? new SolidColorBrush(Colors.White) : new SolidColorBrush(color),
            Background = new SolidColorBrush(Color.FromArgb(20, 255, 255, 255)),
            Opacity = clip.Mute ? 0.4 : 1,
            Child = grid,
            ContextFlyout = TrackMenu(track, clipId: clip.Id),
        };
        AutomationProperties.SetName(border, Linguagem.T("Clipe {0}", $"{clip.Name ?? clip.Id}"));
        Canvas.SetLeft(border, X(clip.Start));
        Canvas.SetTop(border, top + 6);
        BindClipPointer(border, track, clip, top);
        return border;
    }

    private static FrameworkElement Column1(FrameworkElement element)
    {
        Grid.SetColumn(element, 1);
        return element;
    }

    private void BuildClipPanel()
    {
        ClipPanel.Children.Clear();
        if (project is null) return;
        var track = project.Tracks.FirstOrDefault(t => t.Clips.Any(c => c.Id == selectedClip));
        var clip = track?.Clips.First(c => c.Id == selectedClip);
        if (track is null || clip is null)
        {
            var selected = project.Tracks.FirstOrDefault(t => t.Id == selectedTrack);
            if (selected is null) return;
            ClipPanel.Children.Add(new TextBlock { Text = selected.Name, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, VerticalAlignment = VerticalAlignment.Center });
            var left = new NumberBox { Header = Linguagem.T("Ajuste L (dB)"), Minimum = MusicRules.MinTrimDb, Maximum = MusicRules.MaxTrimDb, Value = selected.LeftTrimDb, SmallChange = 0.5, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact };
            left.ValueChanged += (_, e) => { if (!double.IsNaN(e.NewValue)) Edit(p => Track(p, selected.Id).LeftTrimDb = e.NewValue, "ajL", false); };
            var right = new NumberBox { Header = Linguagem.T("Ajuste R (dB)"), Minimum = MusicRules.MinTrimDb, Maximum = MusicRules.MaxTrimDb, Value = selected.RightTrimDb, SmallChange = 0.5, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact };
            right.ValueChanged += (_, e) => { if (!double.IsNaN(e.NewValue)) Edit(p => Track(p, selected.Id).RightTrimDb = e.NewValue, "ajR", false); };
            var input = new ComboBox { Header = Linguagem.T("Entrada"), ItemsSource = new[] { "Mono", "Estéreo" }, SelectedIndex = selected.InputChannels == 2 ? 1 : 0 };
            input.SelectionChanged += (_, _) => Edit(p => Track(p, selected.Id).InputChannels = input.SelectedIndex + 1, rebuild: false);
            ClipPanel.Children.Add(left);
            ClipPanel.Children.Add(right);
            ClipPanel.Children.Add(input);
            ClipPanel.Children.Add(new TextBlock { Text = Linguagem.T("O pan move a faixa no estéreo; o ajuste L/R corrige o nível de cada canal sozinho."), VerticalAlignment = VerticalAlignment.Center, Foreground = (Brush)Application.Current.Resources["BrandTextMutedBrush"], FontSize = 12 });
            return;
        }

        if (region is { } range && range.Track == track.Id && range.Clip == clip.Id && range.Start >= clip.Start && range.End <= clip.End)
        {
            AddRangeControls(track, clip, range);
            return;
        }
        void ClipEdit(Action<MusicClip> change, string? merge = null) => Edit(p => change(p.Tracks.First(t => t.Id == track.Id).Clips.First(c => c.Id == clip.Id)), merge);
        ClipPanel.Children.Add(new TextBlock { Text = clip.Name ?? "Clipe", FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, VerticalAlignment = VerticalAlignment.Center });
        var start = new NumberBox { Header = Linguagem.T("Início (s)"), Value = Math.Round(clip.Start / (double)Rate, 3), Minimum = 0, SmallChange = 0.01, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact };
        start.ValueChanged += (_, e) => { if (!double.IsNaN(e.NewValue)) ClipEdit(c => c.Start = Math.Max(0, MusicRules.Round(e.NewValue * Rate)), "inicio"); };
        var gain = new NumberBox { Header = Linguagem.T("Ganho (dB)"), Value = clip.GainDb, Minimum = -60, Maximum = 24, SmallChange = 0.5, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact };
        gain.ValueChanged += (_, e) => { if (!double.IsNaN(e.NewValue)) ClipEdit(c => c.GainDb = e.NewValue, "ganho"); };
        var fadeIn = new NumberBox { Header = Linguagem.T("Entrada suave (ms)"), Value = Math.Round(clip.FadeIn * 1000.0 / Rate), Minimum = 0, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact };
        fadeIn.ValueChanged += (_, e) => { if (!double.IsNaN(e.NewValue)) ClipEdit(c => c.FadeIn = Math.Min(c.Duration - c.FadeOut, MusicRules.Round(e.NewValue / 1000 * Rate)), "fadein"); };
        var fadeOut = new NumberBox { Header = Linguagem.T("Saída suave (ms)"), Value = Math.Round(clip.FadeOut * 1000.0 / Rate), Minimum = 0, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact };
        fadeOut.ValueChanged += (_, e) => { if (!double.IsNaN(e.NewValue)) ClipEdit(c => c.FadeOut = Math.Min(c.Duration - c.FadeIn, MusicRules.Round(e.NewValue / 1000 * Rate)), "fadeout"); };
        var active = new CheckBox { Content = Linguagem.T("Tomada ativa"), IsChecked = !clip.Mute };
        active.Click += (_, _) => ClipEdit(c => c.Mute = active.IsChecked != true);
        var split = new Button { Content = Linguagem.T("Dividir no cursor") };
        split.Click += (_, _) => Split(track.Id, clip.Id);
        var remove = new Button { Content = Linguagem.T("Remover clipe") };
        remove.Click += (_, _) =>
        {
            selectedClip = null;
            Edit(p => p.Tracks.First(t => t.Id == track.Id).Clips.RemoveAll(c => c.Id == clip.Id));
        };
        var noise = new Button { Content = Linguagem.T("Reduzir ruído deste clipe") };
        ToolTipService.SetToolTip(noise, Linguagem.T("Para gravações com chiado, ventilador ou ar-condicionado ao fundo: aprende o ruído nos trechos mais silenciosos e o tira do clipe todo. Numa música já mixada quase nunca ajuda. A original fica guardada (Desfazer volta)."));
        noise.Click += async (_, _) =>
        {
            noise.IsEnabled = false;
            Status("Reduzindo o ruído do clipe…", InfoBarSeverity.Informational);
            try
            {
                var mediaId = NewId("limpa");
                await MusicTools.ReduceNoiseAsync(Library.MediaPath(project.Id, clip.Media), Library.MediaPath(project.Id, mediaId), Rate, CancellationToken.None);
                using var wav = new MappedWavSource(Library.MediaPath(project.Id, mediaId));
                var media = new MusicMedia { Id = mediaId, Name = "Sem ruído.wav", SampleRate = Rate, Channels = 2, Frames = wav.Frames, Origin = clip.Media };
                Edit(p =>
                {
                    p.Media.Add(media);
                    var c = p.Tracks.First(t => t.Id == track.Id).Clips.First(x => x.Id == clip.Id);
                    c.Media = mediaId;
                    c.Name = $"{c.Name ?? "Clipe"} (sem ruído)";
                });
                LoadMedia(media);
                Status("Ruído reduzido neste clipe. A gravação original continua guardada: Desfazer volta para ela.", InfoBarSeverity.Success);
            }
            catch (Exception e) when (e is IOException or Core.ConversionException)
            {
                Status(e.Message, InfoBarSeverity.Error);
            }
            finally
            {
                noise.IsEnabled = true;
            }
        };
        // Restaurador (experimental): diagnóstico, plano e reparo do núcleo; a versão restaurada
        // entra como mídia derivada com o volume do original, e o menu da faixa alterna A/B.
        var restoreIds = AudioRestoration.Profiles.Where(p => p.Id != "manual").Select(p => p.Id).Append("lossy+ia").ToList();
        var restoreProfile = new ComboBox { ItemsSource = AudioRestoration.Profiles.Where(p => p.Id != "manual").Select(p => p.Label).Append("MP3/AAC + IA (Apollo, baixa 74 MB; lento)").ToList(), SelectedIndex = 0, MinWidth = 220 };
        AutomationProperties.SetName(restoreProfile, Linguagem.T("Tipo de gravação para restaurar"));
        var restoreAudio = new Button { Content = Linguagem.T("Restaurar áudio (experimental)"), IsEnabled = MusicNative.HasAudioRestoration };
        ToolTipService.SetToolTip(restoreAudio, Linguagem.T("Analisa o clipe e trata só o que encontrar (zumbido, estalos, recorte, chiado), neste computador. Cria uma versão restaurada com o mesmo volume; o menu da faixa alterna original/restaurada. Não recria o que a gravação perdeu."));
        restoreAudio.Click += async (_, _) =>
        {
            restoreAudio.IsEnabled = false;
            var profileId = restoreIds[Math.Max(0, restoreProfile.SelectedIndex)];
            using var background = BackgroundWork.Begin("Restaurando o áudio");
            try
            {
                var mediaId = NewId("restaurada");
                // "lossy+ia": MP3/AAC com o reparo de compressão por IA (Apollo).
                var options = profileId == "lossy+ia"
                    ? AudioRestoration.ReadOptions("""{"perfil":"lossy","intensidade":35,"formato":"wav-32f","ia":true}""")
                    : AudioRestoration.ReadOptions($$"""{"perfil":"{{profileId}}","intensidade":35,"formato":"wav-32f"}""");
                var result = await Tools.RestoreAudioAsync(Library.MediaPath(project.Id, clip.Media), Library.MediaPath(project.Id, mediaId), options,
                    new Progress<(string Stage, double Fraction)>(p => { Status($"{p.Stage}… {Math.Floor(p.Fraction * 100)}%", InfoBarSeverity.Informational); background.Report(p.Fraction); }),
                    CancellationToken.None, levelMatch: true, rate: Rate, http: App.Services.Http);
                if (result.Plan.NoChange)
                {
                    File.Delete(Library.MediaPath(project.Id, mediaId));
                    Status($"{AudioRestoration.Summary(result.Diagnosis, result.Measure)}. {AudioRestoration.WarningText(result.Plan.Warnings[^1])}", InfoBarSeverity.Informational);
                    return;
                }
                using var wav = new MappedWavSource(Library.MediaPath(project.Id, mediaId));
                var origem = project.Media.FirstOrDefault(m => m.Id == clip.Media);
                var media = new MusicMedia
                {
                    Id = mediaId, Name = $"{Path.GetFileNameWithoutExtension(origem?.Name ?? "Clipe")} restaurada.wav", SampleRate = Rate, Channels = wav.Channels, Frames = wav.Frames, Origin = clip.Media,
                    Restoration = new MusicRestoration(35, AudioRestoration.Version) { Kind = "restaurador", Profile = profileId },
                };
                Edit(p =>
                {
                    p.Media.Add(media);
                    p.Tracks.First(t => t.Id == track.Id).Clips.First(x => x.Id == clip.Id).Media = mediaId;
                });
                LoadMedia(media);
                var steps = string.Join(", ", result.Plan.Steps.Select(st => AudioRestoration.StepLabel(st.Id)));
                Status(Linguagem.T("Restaurado ({0}). {1}. Volume igualado ao do clipe; o menu da faixa alterna original/restaurada e Desfazer volta.", steps, AudioRestoration.WhatWasDone(result.Plan, result.PreReport, result.PostReport, result.Stats?.Clicks ?? 0)), InfoBarSeverity.Success);
            }
            catch (Exception e) when (e is IOException or Core.ConversionException or PlatformNotSupportedException)
            {
                Status(e.Message, InfoBarSeverity.Error);
            }
            finally
            {
                restoreAudio.IsEnabled = MusicNative.HasAudioRestoration;
            }
        };
        foreach (var element in new UIElement[] { start, gain, fadeIn, fadeOut, active, split, noise, restoreProfile, restoreAudio, remove }) ClipPanel.Children.Add(element);
    }

    private void Split(string trackId, string clipId)
    {
        var cut = engine?.Position ?? 0;
        Edit(p =>
        {
            var t = p.Tracks.First(x => x.Id == trackId);
            var c = t.Clips.First(x => x.Id == clipId);
            if (cut <= c.Start || cut >= c.Start + c.Duration) return;
            var left = cut - c.Start;
            var b = c.Copy();
            b.Id = NewId("clipe");
            b.Start = cut;
            b.SourceStart = c.SourceStart + MusicRules.Round(left * (c.Speed ?? 1));
            b.Duration = c.Duration - left;
            b.FadeIn = 0;
            b.FadeOut = Math.Min(c.FadeOut, b.Duration);
            c.Duration = left;
            c.FadeOut = 0;
            c.FadeIn = Math.Min(c.FadeIn, left);
            t.Clips.Insert(t.Clips.IndexOf(c) + 1, b);
        });
    }

    /// <summary>Atalhos: espaço toca/para, R grava, Ctrl+Z/Ctrl+Y.</summary>
    protected override void OnKeyDown(Microsoft.UI.Xaml.Input.KeyRoutedEventArgs e)
    {
        if (project is not null && !IsEditingControl(e.OriginalSource as DependencyObject))
        {
            var ctrl = InputKeyboardSource.GetKeyStateForCurrentThread(Windows.System.VirtualKey.Control).HasFlag(Windows.UI.Core.CoreVirtualKeyStates.Down);
            if (HandleTimelineKey(e.Key, ctrl))
            {
                e.Handled = true;
                return;
            }
            switch (e.Key)
            {
                case Windows.System.VirtualKey.Space:
                    PlayOrStop();
                    e.Handled = true;
                    return;
                case Windows.System.VirtualKey.Z when ctrl:
                    Undo();
                    e.Handled = true;
                    return;
                case Windows.System.VirtualKey.Y when ctrl:
                    Redo();
                    e.Handled = true;
                    return;
                case Windows.System.VirtualKey.Home:
                    SeekTo("inicio");
                    e.Handled = true;
                    return;
                case Windows.System.VirtualKey.End:
                    SeekTo("final");
                    e.Handled = true;
                    return;
                case Windows.System.VirtualKey.Left when !ctrl && e.OriginalSource is not Slider:
                    SeekTo("voltar");
                    e.Handled = true;
                    return;
                case Windows.System.VirtualKey.Right when !ctrl && e.OriginalSource is not Slider:
                    SeekTo("avancar");
                    e.Handled = true;
                    return;
                case Windows.System.VirtualKey.R when !ctrl:
                    _ = RecordAsync();
                    e.Handled = true;
                    return;
            }
        }

        base.OnKeyDown(e);
    }
}
