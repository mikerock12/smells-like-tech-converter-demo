using System.Collections.ObjectModel;
using System.Runtime.InteropServices;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Navigation;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Desktop.Services;
using Windows.ApplicationModel.DataTransfer;
using Windows.Data.Pdf;
using Windows.Graphics.Imaging;
using Windows.Media.Core;
using Windows.Media.Playback;
using Windows.Storage;
using Windows.Storage.Streams;
using Windows.System;
using PlaybackEvent = SmellsLikeTech.Converter.Desktop.Services.PlayerTransport.Operation;

namespace SmellsLikeTech.Converter.Desktop.Pages;

public sealed partial class PlayerPage : Page
{
    private const int ProbeLimit = 65536;
    private const int QueueLimit = 100;
    private const int PreviewLimit = 64 * 1024 * 1024;
    private readonly ObservableCollection<StorageFile> files = [];
    private MediaPlayer? player;
    private MediaSource? mediaSource;
    private PlayerFfmpegMedia? ffmpegMedia;
    private PlayerTransport? transport;
    private StorageFile? activeFile;
    private PlayerTextDocument? textDocument;
    private string savedText = "";
    private bool restoringSelection;
    private bool savingText;
    private bool confirmingText;
    private PdfDocument? pdf;
    private uint page;
    private int pdfRender;
    private CancellationTokenSource? pdfSearch;
    private int generation;
    private int legacyEncoding;
    private bool settingEncoding;
    private PlayerTextDrafts? drafts;
    private string? draftKey;
    private PlayerTextDraft? recoveredDraft;
    private readonly Microsoft.UI.Dispatching.DispatcherQueueTimer draftTimer;
    private readonly RotateTransform rotation = new();
    private readonly PlayerLocalMetrics localMetrics = new();

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern uint slt_player_abi();

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern uint slt_player_probe(byte[] bytes, nuint length, uint complete);

    public PlayerPage()
    {
        InitializeComponent();
        audioTicker = DispatcherQueue.CreateTimer();
        audioTicker.Interval = TimeSpan.FromMilliseconds(100);
        audioTicker.Tick += (_, _) => Guard(UpdateAudioClock);
        playbackTicker = DispatcherQueue.CreateTimer();
        playbackTicker.Interval = TimeSpan.FromMilliseconds(100);
        playbackTicker.Tick += (_, _) => Guard(UpdatePlayback);
        draftTimer = DispatcherQueue.CreateTimer();
        draftTimer.Interval = TimeSpan.FromMilliseconds(800);
        draftTimer.IsRepeating = false;
        draftTimer.Tick += (_, _) => _ = StoreDraftAsync();
        // Não restaurar nem persistir preferências enquanto o XAML monta os controles.
        TextView.SelectionChanged += OnTextView;
        SubtitleSlot.SelectionChanged += OnSubtitleSlot;
        SubtitleOffset.ValueChanged += OnSubtitleTiming;
        SubtitleScale.ValueChanged += OnSubtitleTiming;
        SubtitleColor.SelectionChanged += OnSubtitleStyle;
        SubtitleSize.ValueChanged += OnSubtitleStyle;
        SubtitleBackground.ValueChanged += OnSubtitleStyle;
        SubtitleLift.ValueChanged += OnSubtitleStyle;
        Queue.ItemsSource = files;
        TextPreview.MaxLength = PlayerTextDocument.ByteLimit;
        Picture.RenderTransformOrigin = new Windows.Foundation.Point(.5, .5);
        Picture.RenderTransform = rotation;
        SetUpEditor();
        InitHandoff();
        ImageView.EditRequested = () => EditVisual(false);
        ImageView.ConvertRequested = () => OnConvert(this, new RoutedEventArgs());
        Technical.LocalMetrics = localMetrics;
        Technical.OpenFile = async file => { Add([file]); Queue.SelectedItem = file; await Task.CompletedTask; };
        InitializePlatformUx();
        InitializeTransport();
        InitializeWindowChrome();
        Status.Text = Linguagem.T("Abra ou arraste seus arquivos");
    }

    protected override void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        _ = RestoreOrMergeSessionAsync(e.Parameter as IReadOnlyList<string>);
    }

    protected override void OnNavigatingFrom(NavigatingCancelEventArgs e)
    {
        base.OnNavigatingFrom(e);
        if (!NeedsTextDecision) return;
        e.Cancel = true;
        Status.Text = Linguagem.T("Salve uma cópia do texto ou escolha descartar as alterações antes de sair.");
    }

    internal async Task AddPathsAsync(IReadOnlyList<string> paths, bool fromPicker = false, bool play = false)
    {
        var available = QueueLimit - files.Count;
        if (available <= 0)
        {
            Status.Text = Linguagem.T("A fila está cheia. Feche uma aba para abrir outro arquivo.");
            return;
        }
        var authorized = new List<StorageFile>();
        foreach (var path in paths.Take(fromPicker ? available : Math.Min(32, available)))
        {
            try { authorized.Add(await StorageFile.GetFileFromPathAsync(path)); }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException or ArgumentException or COMException) { }
        }
        if (authorized.Count == 0) Status.Text = Linguagem.T("Nenhum arquivo pôde ser aberto.");
        else Add(authorized, fromPicker);
    }

    private void Add(IEnumerable<StorageFile> selected, bool selectFirst = false)
    {
        var first = files.Count;
        foreach (var file in selected.Take(QueueLimit - first)) files.Add(file);
        if ((selectFirst || Queue.SelectedIndex < 0) && files.Count > first) Queue.SelectedIndex = first;
    }

    private async void OnPick(object sender, RoutedEventArgs args)
    {
        if (!OpenFiles.IsEnabled || App.MainWindow is not { } window) return;
        OpenFiles.IsEnabled = false;
        try
        {
            var paths = NativeFileDialog.PickFiles(WinRT.Interop.WindowNative.GetWindowHandle(window),
                Linguagem.T("Abrir arquivos"), [new(Linguagem.T("Todos os arquivos"), [])]);
            if (paths.Count > 0) await AddPathsAsync(paths, fromPicker: true);
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            Status.Text = Linguagem.T("Nenhum arquivo pôde ser aberto.");
            App.Services.Log.Error("player_open_files", Status.Text, error);
        }
        finally { OpenFiles.IsEnabled = true; }
    }

    private void OnDragOver(object sender, DragEventArgs args)
    {
        if (args.DataView.Contains(StandardDataFormats.StorageItems)) args.AcceptedOperation = DataPackageOperation.Copy;
    }

    private async void OnDrop(object sender, DragEventArgs args)
    {
        if (args.DataView.Contains(StandardDataFormats.StorageItems)) Add((await args.DataView.GetStorageItemsAsync()).OfType<StorageFile>());
    }

    private async void OnSelect(object sender, SelectionChangedEventArgs args)
    {
        if (restoringSelection) return;
        var requested = Queue.SelectedItem as StorageFile;
        if (requested != activeFile && StashActiveText()) RefreshQueueLabels();
        else if (savingText || HasUnsavedText)
        {
            restoringSelection = true;
            try
            {
                Queue.SelectedItem = activeFile;
                if (!await ConfirmLeaveTextAsync()) return;
            }
            finally { restoringSelection = false; }
            Queue.SelectedItem = requested;
            return;
        }
        legacyEncoding = 0;
        await OpenFileAsync(requested);
    }

    private async void OnTextEncoding(object sender, SelectionChangedEventArgs args)
    {
        if (settingEncoding || activeFile is not { } file) return;
        var chosen = TextEncoding.SelectedIndex <= 0 ? 0 : PlayerLegacyText.Encodings[TextEncoding.SelectedIndex - 1].Id;
        if (chosen == legacyEncoding) return;
        if ((savingText || HasUnsavedText) && !await ConfirmActiveTextAsync())
        {
            ShowEncoding(legacyEncoding);
            return;
        }
        legacyEncoding = chosen;
        await OpenFileAsync(file);
    }

    private void ShowEncoding(int encoding)
    {
        settingEncoding = true;
        try
        {
            TextEncoding.SelectedIndex = encoding == 0 ? 0 : 1 + Array.FindIndex(PlayerLegacyText.Encodings, e => e.Id == encoding);
            TextEncoding.Visibility = Visibility.Visible;
        }
        finally { settingEncoding = false; }
    }

    private async Task OpenFileAsync(StorageFile? requested)
    {
        Close();
        if (requested is not { } file)
        {
            ShowRecents();
            return;
        }
        activeFile = file;
        InfoButton.Visibility = ShareButton.Visibility = Visibility.Visible;
        RecentsPanel.Visibility = Visibility.Collapsed;
        localMetrics.BeginOpen();
        var selected = generation;
        // Abriu, tocou: música e vídeo começam sozinhos, como em qualquer tocador.
        var playAfterOpen = true;
        Status.Text = file.Name;
        try
        {
            await PreviewMedia.SettledAsync();
            if (selected != generation) return;
            using var stream = await file.OpenReadAsync();
            if (slt_player_abi() != 1) throw new InvalidOperationException("Player ABI");
            var bytes = new byte[(int)Math.Min((ulong)ProbeLimit, stream.Size)];
            using var input = stream.AsStreamForRead();
            await input.ReadExactlyAsync(bytes);
            var format = bytes.Length > 0 ? slt_player_probe(bytes, (nuint)bytes.Length, (uint)(stream.Size == (ulong)bytes.Length ? 1 : 0)) : 0;
            if (selected != generation) return;
            Convert.IsEnabled = file.Path.Length != 0;
            var legacy = legacyEncoding != 0 && stream.Size <= PlayerTextDocument.ByteLimit;
            switch (legacy ? 4 : format >> 8)
            {
                case 1:
                case 2:
                    PlayerFfmpegMedia? hdr = null;
                    if (format >> 8 == 2)
                    {
                        try { hdr = await PlayerFfmpegMedia.OpenHdrAsync(file.Path, CancellationToken.None); }
                        catch (Exception e) when (e is not OutOfMemoryException) { App.Services.Log.Error("player_hdr", file.Name, e); }
                        if (selected != generation) { hdr?.Dispose(); return; }
                    }
                    OpenMedia(file, selected, format >> 8 == 1, playAfterOpen, hdr);
                    if (format >> 8 == 1 && file.Path.Length != 0) EditMusic.Visibility = Visibility.Visible;
                    if (format >> 8 == 2 && file.Path.Length != 0) EditVideo.Visibility = Visibility.Visible;
                    break;
                case 3 when stream.Size <= PreviewLimit:
                    if (file.Path.Length != 0) EditImage.Visibility = EditVideo.Visibility = Visibility.Visible;
                    await ImageView.OpenAsync(file);
                    break;
                case 4 when stream.Size <= PlayerTextDocument.ByteLimit:
                    if (file.Path.Length != 0 && Path.GetExtension(file.Path).ToLowerInvariant() is ".txt" or ".md" or ".markdown")
                        EditDocument.Visibility = Visibility.Visible;
                    input.Position = 0;
                    var content = new byte[(int)stream.Size];
                    await input.ReadExactlyAsync(content);
                    var encoding = legacyEncoding;
                    var exact = true;
                    var document = await Task.Run(() => legacy
                        ? PlayerTextDocument.OpenLegacy(content, bytes =>
                        {
                            var (decoded, preserved) = PlayerLegacyText.Read(encoding, bytes);
                            exact = preserved;
                            return decoded;
                        }, text => PlayerLegacyText.Encode(encoding, text))
                        : PlayerTextDocument.Open(content, format));
                    if (selected != generation) return;
                    textDocument = document;
                    textExact = exact;
                    TextPreview.Text = document.Text;
                    savedText = TextPreview.Text;
                    TextPreview.IsReadOnly = document.MixedLineEndings || !exact;
                    TextPreview.Visibility = SaveText.Visibility = Visibility.Visible;
                    SaveOriginal.Visibility = file.Path.Length != 0 && !TextPreview.IsReadOnly ? Visibility.Visible : Visibility.Collapsed;
                    RememberStamp(file);
                    ShowEncoding(legacyEncoding);
                    ShowTextTools(file.Name);
                    PrepareViews(file.Name);
                    if (document.MixedLineEndings)
                        Status.Text = Linguagem.T("Texto somente para leitura porque contém quebras de linha diferentes. A cópia preserva os bytes.");
                    else if (!exact)
                        Status.Text = Linguagem.T("Arquivo somente leitura porque esta codificação não devolveria os mesmos bytes ao salvar.");
                    else if (stashes.ContainsKey(file)) RestoreStash(file);
                    else await OfferDraftAsync(file, stream.Size, selected);
                    RefreshQueueLabels();
                    break;
                case 4 when !legacy:
                    await OpenLargeTextAsync(file, selected);
                    break;
                case 5 when stream.Size <= PreviewLimit:
                    var doc = await PdfDocument.LoadFromFileAsync(file);
                    if (selected != generation) return;
                    pdf = doc;
                    PdfSearch.Visibility = PdfPageText.Visibility = PrintPdf.Visibility = Visibility.Visible;
                    if (file.Path.Length != 0) EditDocument.Visibility = Visibility.Visible;
                    await ShowPdfAsync(0);
                    break;
                case 6 when stream.Size <= PlayerDocumentReader.InputLimit:
                    input.Position = 0;
                    var documentBytes = new byte[(int)stream.Size];
                    await input.ReadExactlyAsync(documentBytes);
                    if (selected != generation) return;
                    var preview = await Task.Run(() => PlayerDocumentReader.Read(documentBytes));
                    if (selected != generation) return;
                    if (preview is null)
                    {
                        Status.Text = Linguagem.T("Não foi possível abrir a prévia deste documento.");
                        break;
                    }
                    if (file.Path.Length != 0) EditDocument.Visibility = Visibility.Visible;
                    TextPreview.IsReadOnly = true;
                    TextPreview.Text = preview;
                    TextPreview.Visibility = Visibility.Visible;
                    Status.Text = Linguagem.T("Prévia de texto. A apresentação pode diferir do documento original.");
                    break;
                case 6:
                    Status.Text = Linguagem.T("A prévia de documento abre arquivos de até 16 MiB.");
                    break;
                case 0 when file.Path.Length != 0 && await PlayerFfmpegMedia.ProbeAsync(file.Path, CancellationToken.None) is { } probed
                    && (probed.HasVideo || probed.HasAudio):
                    // Assinatura que o núcleo não conhece, mas o FFmpeg lê: abre como mídia.
                    if (selected != generation) return;
                    OpenMedia(file, selected, !probed.HasVideo, playAfterOpen);
                    (probed.HasVideo ? EditVideo : EditMusic).Visibility = Visibility.Visible;
                    break;
                default:
                    Status.Text = Linguagem.T("Não há prévia para este formato ou tamanho de arquivo.");
                    if (stream.Size <= PlayerTextDocument.ByteLimit) ShowEncoding(0);
                    break;
            }
            localMetrics.FinishOpen();
            localMetrics.Update(0, 0, (ulong)GC.GetTotalMemory(false), false);
            RememberRecent(file);
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            if (selected != generation) return;
            Status.Text = Linguagem.T(legacyEncoding != 0 && e is InvalidDataException
                ? "Os bytes do arquivo não são válidos nesta codificação."
                : "Não foi possível abrir o arquivo.");
            if (legacyEncoding != 0) ShowEncoding(legacyEncoding);
        }
    }

    private void OpenMedia(StorageFile file, int selected, bool audioOnly, bool playAfterOpen, PlayerFfmpegMedia? reserve = null)
    {
        standardIsVideo = !audioOnly;
        Media.Visibility = Visibility.Visible;
        AudioMode.Visibility = file.Path.Length != 0 ? Visibility.Visible : Visibility.Collapsed;
        OnlyAudioMode.Visibility = !audioOnly && file.Path.Length != 0 ? Visibility.Visible : Visibility.Collapsed;
        AudioMode.Content = Linguagem.T("Usar áudio avançado");
        OnlyAudioMode.Content = Linguagem.T("Ouvir só o áudio");
        ffmpegMedia = reserve;
        mediaSource = reserve is null ? MediaSource.CreateFromStorageFile(file) : MediaSource.CreateFromMediaStreamSource(reserve.Source);
        var item = new MediaPlaybackItem(mediaSource);
        var metadata = item.GetDisplayProperties();
        metadata.Type = audioOnly ? Windows.Media.MediaPlaybackType.Music : Windows.Media.MediaPlaybackType.Video;
        if (audioOnly) metadata.MusicProperties.Title = file.DisplayName;
        else metadata.VideoProperties.Title = file.DisplayName;
        item.ApplyDisplayProperties(metadata);
        var session = new PlayerTransport();
        transport = session;
        player = new MediaPlayer { AutoPlay = false };
        var playback = player.PlaybackSession;
        var lastPosition = TimeSpan.Zero;
        var lastClock = System.Diagnostics.Stopwatch.GetTimestamp();
        playback.PositionChanged += (_, _) => Ui(() =>
        {
            if (selected != generation) return;
            var now = System.Diagnostics.Stopwatch.GetTimestamp();
            var expected = TimeSpan.FromSeconds((now - lastClock) / (double)System.Diagnostics.Stopwatch.Frequency) + TimeSpan.FromSeconds(1);
            if ((playback.Position - lastPosition).Duration() > expected) localMetrics.BeginSeek();
            lastPosition = playback.Position;
            lastClock = now;
        });
        var opened = false;
        player.MediaOpened += (_, _) => Ui(() =>
        {
            if (selected != generation) return;
            opened = true;
            // O Windows abriu, mas não achou nada para tocar: o FFmpeg tenta (como o LAV no MPC-HC).
            if (reserve is null && file.Path.Length != 0 && item.AudioTracks.Count == 0 && item.VideoTracks.Count == 0)
            {
                _ = OpenWithFfmpegAsync(file, selected, playAfterOpen);
                return;
            }
            if (item.VideoTracks.Count == 0 && standardIsVideo)
            {
                // Contêiner de vídeo só com som (MKA, WMA em ASF): vira música.
                standardIsVideo = false;
                EditVideo.Visibility = Visibility.Collapsed;
                if (file.Path.Length != 0) EditMusic.Visibility = Visibility.Visible;
                HideSubtitles();
            }
            session.Command(PlaybackEvent.Ready, playback.NaturalDuration.Ticks / 10);
            AudioMode.IsEnabled = OnlyAudioMode.IsEnabled = file.Path.Length != 0 && !playback.IsProtected &&
                item.AudioTracks.Count > 0 && playback.NaturalDuration > TimeSpan.Zero;
            if (reserve is { Info.HasVideo: true }) AudioMode.IsEnabled = false;
            UpdateTransportState(session, playback, file.Name);
            if (player is { } current) OpenPlayback(file, current, playAfterOpen);
        });
        playback.PlaybackStateChanged += (_, _) => Ui(() =>
        {
            if (selected == generation && advancedAudio is null) UpdateTransportState(session, playback, file.Name);
        });
        playback.SeekCompleted += (_, _) => Ui(() =>
        {
            if (selected != generation) return;
            localMetrics.FinishSeek();
            session.Command(PlaybackEvent.Clock, playback.Position.Ticks / 10);
            var size = file.Path.Length > 0 && File.Exists(file.Path) ? (ulong)new FileInfo(file.Path).Length : 0;
            localMetrics.Update(0, (ulong)Math.Max(0, (1 - Buffered(playback)) * size), (ulong)GC.GetTotalMemory(false), false);
        });
        player.MediaFailed += (_, _) => Ui(() =>
        {
            if (selected != generation) return;
            opened = true;
            if (reserve is null && file.Path.Length != 0)
            {
                _ = OpenWithFfmpegAsync(file, selected, playAfterOpen);
                return;
            }
            if (session.Command(PlaybackEvent.Failed) == 0)
                Status.Text = Linguagem.T("Nem o Windows nem o FFmpeg conseguiram decodificar esta mídia.");
        });
        player.MediaEnded += (_, _) => Ui(() =>
        {
            if (selected == generation && session.Command(PlaybackEvent.Ended) == 0 && player is { } current)
                FinishPlayback(current);
        });
        Media.SetMediaPlayer(player);
        player.Source = item;
        AttachPlaybackItemForHandoff(item);
        if (!audioOnly) ShowSubtitles(file, selected);
        RefreshStage();
        // Um decodificador do Windows que não responde não prende o Player: passa ao FFmpeg.
        if (reserve is null && file.Path.Length != 0) _ = WatchOpenAsync();
        async Task WatchOpenAsync()
        {
            await Task.Delay(TimeSpan.FromSeconds(10));
            if (!opened && selected == generation) await OpenWithFfmpegAsync(file, selected, playAfterOpen);
        }
    }

    /// <summary>Troca a mídia aberta pelo núcleo de reserva do FFmpeg, mantendo a fila e a aba.</summary>
    private async Task OpenWithFfmpegAsync(StorageFile file, int selected, bool playAfterOpen, int audioTrack = 0)
    {
        if (ffmpegMedia is not null || selected != generation) return;
        Status.Text = Linguagem.T("Abrindo com o FFmpeg…");
        PlayerFfmpegMedia? reserve = null;
        try { reserve = await PlayerFfmpegMedia.OpenAsync(file.Path, audioTrack, CancellationToken.None); }
        catch (Exception error) when (error is not OutOfMemoryException) { App.Services.Log.Error("player_ffmpeg", file.Name, error); }
        if (selected != generation || ffmpegMedia is not null)
        {
            reserve?.Dispose();
            return;
        }
        if (reserve is null)
        {
            Status.Text = PlayerFfmpegMedia.Tools() is null
                ? Linguagem.T("O Windows não abriu este arquivo. Com o FFmpeg instalado (Configurações → Motores), o Player abre quase qualquer formato.")
                : Linguagem.T("Nem o Windows nem o FFmpeg conseguiram decodificar esta mídia.");
            return;
        }
        ClosePlayback();
        if (player is { } previous)
        {
            PreviewMedia.Close(Media, previous, mediaSource);
            mediaSource = null;
        }
        player = null;
        activePlaybackItem = null;
        transport?.Command(PlaybackEvent.Close);
        transport?.Dispose();
        transport = null;
        mediaSource?.Dispose();
        mediaSource = null;
        await PreviewMedia.SettledAsync();
        if (selected != generation || player is not null)
        {
            reserve.Dispose();
            return;
        }
        OpenMedia(file, selected, !reserve.Info.HasVideo, playAfterOpen, reserve);
        EditVideo.Visibility = reserve.Info.HasVideo ? Visibility.Visible : Visibility.Collapsed;
        EditMusic.Visibility = reserve.Info.HasVideo ? Visibility.Collapsed : Visibility.Visible;
    }

    /// <summary>
    /// Retorno de chamada na thread da interface que nunca derruba o Player: uma exceção ali
    /// encerrava o processo sem passar por Application.UnhandledException (0xc000027b).
    /// </summary>
    private bool Ui(Action action) => DispatcherQueue.TryEnqueue(() => Guard(action));

    /// <summary>Quanto já foi lido, de 0 a 1. Alguns formatos locais (FLAC, por exemplo) não têm essa medida e o Windows lança uma exceção.</summary>
    private static double Buffered(MediaPlaybackSession session)
    {
        try { return session.BufferingProgress; }
        catch (Exception error) when (error is InvalidCastException or COMException) { return 1; }
    }

    /// <summary>O mesmo para os tiques dos relógios da página.</summary>
    private static void Guard(Action action)
    {
        try { action(); }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            try { App.Services.Log.Error("player_ui", error.Message, error); } catch (Exception) { }
        }
    }

    private void UpdateTransportState(PlayerTransport session, MediaPlaybackSession playback, string name)
    {
        var operation = playback.PlaybackState switch
        {
            MediaPlaybackState.Buffering => PlaybackEvent.Buffering,
            MediaPlaybackState.Paused => PlaybackEvent.Paused,
            MediaPlaybackState.Playing => PlaybackEvent.Playing,
            _ => PlaybackEvent.State,
        };
        if (session.Command(operation) == 0 || operation == PlaybackEvent.State && session.Command(PlaybackEvent.State) == 2)
        {
            Status.Text = operation == PlaybackEvent.Buffering ? $"{name} · {Linguagem.T("Carregando mídia…")}" : name;
        }
    }

    private async Task OpenJxl(StorageFile file, int selected)
    {
        var codec = Engine.Image.JpegXlTools.Find() ?? throw new InvalidOperationException("JPEG XL");
        var directory = await StorageFolder.GetFolderFromPathAsync(Path.GetTempPath());
        var temporary = await directory.CreateFileAsync("slt-player.png", CreationCollisionOption.GenerateUniqueName);
        try
        {
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(15));
            await Task.Run(() => codec.Decode(file.Path, temporary.Path, 8, timeout.Token));
            if (selected != generation) return;
            using var png = await temporary.OpenReadAsync();
            await OpenImage(png, selected);
            if (selected == generation) Status.Text = $"{file.Name} · JPEG XL (8 bit)";
        }
        finally { await temporary.DeleteAsync(StorageDeleteOption.PermanentDelete); }
    }

    private async Task OpenImage(IRandomAccessStream stream, int selected, int? pdfSelection = null)
    {
        var decoder = await BitmapDecoder.CreateAsync(stream);
        if ((ulong)decoder.PixelWidth * decoder.PixelHeight > 32 * 1024 * 1024) throw new InvalidDataException();
        stream.Seek(0);
        var image = new BitmapImage { DecodePixelWidth = (int)Math.Min(decoder.PixelWidth, 2160u) };
        await image.SetSourceAsync(stream);
        if (selected != generation || pdfSelection is int render && render != pdfRender) return;
        Picture.Source = image;
        Picture.Visibility = Rotate.Visibility = Visibility.Visible;
    }

    private async Task ShowPdfAsync(uint number)
    {
        if (pdf is not { } doc || number >= doc.PageCount) return;
        page = number;
        var selected = generation;
        var render = ++pdfRender;
        using var current = doc.GetPage(number);
        using var bitmap = new InMemoryRandomAccessStream();
        var scale = 1600 / Math.Max(current.Size.Width, current.Size.Height);
        await current.RenderToStreamAsync(bitmap, new PdfPageRenderOptions
        {
            DestinationWidth = (uint)Math.Max(1, current.Size.Width * scale),
            DestinationHeight = (uint)Math.Max(1, current.Size.Height * scale),
        });
        if (selected != generation || render != pdfRender) return;
        await OpenImage(bitmap, selected, render);
        if (selected != generation || render != pdfRender) return;
        Previous.Visibility = Next.Visibility = Visibility.Visible;
        Previous.IsEnabled = number > 0;
        Next.IsEnabled = number + 1 < doc.PageCount;
        Status.Text = $"PDF · {number + 1} / {doc.PageCount}";
        if (PdfPageText.IsChecked == true) await ShowPdfTextAsync();
        else await LoadPdfGlyphsAsync(selected, render, (int)number + 1);
    }

    private async Task TurnPageAsync(uint number)
    {
        try { await ShowPdfAsync(number); }
        catch (Exception e) when (e is not OutOfMemoryException) { Status.Text = Linguagem.T("Não foi possível renderizar esta página."); }
    }

    private async void OnPrevious(object sender, RoutedEventArgs args) { if (page > 0) await TurnPageAsync(page - 1); }
    private async void OnNext(object sender, RoutedEventArgs args) => await TurnPageAsync(page + 1);
    private async void OnPdfResult(object sender, SelectionChangedEventArgs args)
    {
        if (PdfResults.SelectedItem is int number) await TurnPageAsync((uint)(number - 1));
    }

    private async void OnFindPdfText(object sender, RoutedEventArgs args) => await FindPdfTextAsync();

    private async void OnPdfQueryKeyDown(object sender, KeyRoutedEventArgs args)
    {
        if (args.Key != VirtualKey.Enter) return;
        args.Handled = true;
        await FindPdfTextAsync();
    }

    private void OnCancelPdfSearch(object sender, RoutedEventArgs args) => pdfSearch?.Cancel();

    private async Task FindPdfTextAsync()
    {
        var query = PdfQuery.Text.Trim();
        if (query.Length == 0 || pdf is null || activeFile is not { } file || pdfSearch is not null) return;
        using var search = new CancellationTokenSource();
        pdfSearch = search;
        FindPdfText.IsEnabled = false;
        CancelPdfSearch.Visibility = Visibility.Visible;
        PdfResults.Visibility = Visibility.Collapsed;
        PdfResults.ItemsSource = null;
        PdfSearchStatus.Text = "";
        try
        {
            using var fileStream = await file.OpenReadAsync();
            if (fileStream.Size > PreviewLimit) throw new IOException();
            using var stream = fileStream.AsStreamForRead();
            var matches = await Task.Run(() => Engine.Documents.PdfReader.FindPages(stream, query, search.Token), search.Token);
            if (search.IsCancellationRequested) return;
            PdfResults.ItemsSource = matches;
            PdfResults.Visibility = matches.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
            if (matches.Count > 0) PdfResults.SelectedIndex = 0;
            else PdfSearchStatus.Text = Linguagem.T("Nenhum resultado");
        }
        catch (OperationCanceledException) when (search.IsCancellationRequested) { }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            if (!search.IsCancellationRequested) PdfSearchStatus.Text = Linguagem.T("Não foi possível buscar no PDF.");
        }
        finally
        {
            if (pdfSearch == search)
            {
                pdfSearch = null;
                CancelPdfSearch.Visibility = Visibility.Collapsed;
                FindPdfText.IsEnabled = true;
            }
        }
    }
    private async void OnRotate(object sender, RoutedEventArgs args)
    {
        rotation.Angle = (rotation.Angle + 90) % 360;
        // A seleção acompanha só a página na posição original.
        if (pdf is null) return;
        if (rotation.Angle == 0) await LoadPdfGlyphsAsync(generation, pdfRender, (int)page + 1);
        else ClearPdfSelectionLayer();
    }
    internal bool HasUnsavedText => textDocument is not null && savedText != TextPreview.Text;
    internal bool NeedsTextDecision => savingText || HasUnsavedText || stashes.Count > 0;

    /// <summary>Asks about the active text and then about edits kept for other files of the queue.</summary>
    internal async Task<bool> ConfirmLeaveTextAsync()
    {
        if (!await ConfirmActiveTextAsync()) return false;
        if (stashes.Count == 0) return true;
        var dialog = new ContentDialog
        {
            XamlRoot = XamlRoot,
            Title = Linguagem.T("Alterações no texto"),
            Content = Linguagem.T("Outros arquivos da fila têm alterações não salvas. Descartar essas alterações?"),
            PrimaryButtonText = Linguagem.T("Descartar alterações"),
            CloseButtonText = Linguagem.T("Continuar editando"),
            DefaultButton = ContentDialogButton.Close,
        };
        confirmingText = true;
        try
        {
            if (await dialog.ShowAsync() != ContentDialogResult.Primary) return false;
            stashes.Clear();
            RefreshQueueLabels();
            return true;
        }
        finally { confirmingText = false; }
    }

    private async Task<bool> ConfirmActiveTextAsync()
    {
        if (savingText || confirmingText) return false;
        if (!HasUnsavedText) return true;
        var dialog = new ContentDialog
        {
            XamlRoot = XamlRoot,
            Title = Linguagem.T("Alterações no texto"),
            PrimaryButtonText = Linguagem.T("Salvar cópia do texto"),
            SecondaryButtonText = Linguagem.T("Descartar alterações"),
            CloseButtonText = Linguagem.T("Continuar editando"),
            DefaultButton = ContentDialogButton.Close
        };
        confirmingText = true;
        try
        {
            var result = await dialog.ShowAsync();
            if (result == ContentDialogResult.Primary) return await SaveTextCopyAsync();
            if (result != ContentDialogResult.Secondary) return false;
            savedText = TextPreview.Text;
            ForgetDraft();
            RefreshQueueLabels();
            return true;
        }
        finally { confirmingText = false; }
    }

    private async void OnSaveText(object sender, RoutedEventArgs args) => await SaveTextCopyAsync();

    private PlayerTextDrafts Drafts => drafts ??= new(Path.Combine(App.Services.Paths.Root, "player", "rascunhos"));

    /// <summary>Procura um rascunho de recuperação deste arquivo e oferece restaurá-lo, sem aplicá-lo sozinho.</summary>
    private async Task OfferDraftAsync(StorageFile file, ulong size, int selected)
    {
        try
        {
            var modified = (await file.GetBasicPropertiesAsync()).DateModified;
            if (selected != generation) return;
            var key = PlayerTextDrafts.Key(file.Name, (long)size, modified, legacyEncoding);
            var opened = savedText;
            var found = await Task.Run(() => Drafts.Recover(key, opened, DateTimeOffset.UtcNow));
            if (selected != generation) return;
            draftKey = key;
            if (found is null) return;
            recoveredDraft = found;
            RestoreDraft.Visibility = DiscardDraft.Visibility = Visibility.Visible;
            Status.Text = $"{Linguagem.T("Rascunho de recuperação encontrado")} · {found.SavedAt.ToLocalTime():g}";
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            App.Services.Log.Error("player_draft_read_failed", Linguagem.T("Não foi possível ler o rascunho de recuperação."), error);
        }
    }

    private void OnTextChanged(object sender, TextChangedEventArgs args)
    {
        TrackTextChange();
        UpdateGutter();
        RefreshQueueLabels();
        if (draftKey is null || textDocument is null) return;
        draftTimer.Stop();
        draftTimer.Start();
    }

    private Task StoreDraftAsync()
    {
        draftTimer.Stop();
        if (draftKey is not { } key || activeFile is not { } file) return Task.CompletedTask;
        var text = TextPreview.Text;
        var unchanged = text == savedText;
        var store = Drafts;
        return Task.Run(() =>
        {
            try
            {
                if (unchanged) store.Delete(key);
                else store.Save(new PlayerTextDraft(key, file.Name, text, DateTimeOffset.UtcNow));
            }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException)
            {
                App.Services.Log.Error("player_draft_write_failed", Linguagem.T("Não foi possível guardar o rascunho de recuperação."), error);
            }
        });
    }

    private void ForgetDraft()
    {
        draftTimer.Stop();
        if (draftKey is { } key) Drafts.Delete(key);
        HideDraftOffer();
    }

    private void HideDraftOffer()
    {
        recoveredDraft = null;
        RestoreDraft.Visibility = DiscardDraft.Visibility = Visibility.Collapsed;
    }

    private void OnRestoreDraft(object sender, RoutedEventArgs args)
    {
        if (recoveredDraft is not { } draft || textDocument is null) return;
        ApplyText(draft.Text);
        HideDraftOffer();
        Status.Text = Linguagem.T("Rascunho restaurado. Salve uma cópia para guardá-lo em arquivo.");
    }

    private void OnDiscardDraft(object sender, RoutedEventArgs args)
    {
        if (HasUnsavedText) HideDraftOffer();
        else ForgetDraft();
        Status.Text = activeFile?.Name ?? "";
    }

    private async Task<bool> SaveTextCopyAsync()
    {
        if (savingText || textDocument is not { } document || activeFile is not { } file || App.MainWindow is not { } window) return false;
        savingText = true;
        SaveText.IsEnabled = false;
        TextPreview.IsReadOnly = true;
        var edited = TextPreview.Text;
        StorageFile? temporary = null;
        try
        {
            if (!await ReviewChangesAsync(edited)) return false;
            var bytes = await Task.Run(() => document.SaveCopy(edited));
            if (FileDialogs.PickOutputFolder(window) is not { } path) return false;
            var folder = await StorageFolder.GetFolderFromPathAsync(path);
            temporary = await folder.CreateFileAsync($".slt-texto-{Guid.NewGuid():N}.tmp", CreationCollisionOption.FailIfExists);
            await FileIO.WriteBytesAsync(temporary, bytes);
            await temporary.RenameAsync(file.Name, NameCollisionOption.GenerateUniqueName);
            Status.Text = $"{Linguagem.T("Cópia salva")} · {temporary.Name}";
            temporary = null;
            savedText = edited;
            if (TextPreview.Text == edited) ForgetDraft();
            RefreshQueueLabels();
            return true;
        }
        catch (Exception exception) when (exception is not OutOfMemoryException)
        {
            Status.Text = Linguagem.T(exception is System.Text.EncoderFallbackException
                ? "Esta codificação não representa todos os caracteres do texto."
                : "Não foi possível salvar a cópia do texto.");
            return false;
        }
        finally
        {
            if (temporary is not null)
            {
                try { await temporary.DeleteAsync(StorageDeleteOption.PermanentDelete); }
                catch (Exception error) when (error is not OutOfMemoryException) { }
            }
            TextPreview.IsReadOnly = document.MixedLineEndings || !textExact;
            SaveText.IsEnabled = true;
            savingText = false;
        }
    }

    private async void OnConvert(object sender, RoutedEventArgs args)
    {
        if (Queue.SelectedItem is StorageFile { Path.Length: > 0 } other && App.MainWindow is not MainWindow)
        {
            if (await ConfirmLeaveTextAsync()) SendToLauncher(LaunchRequest.Convert, other.Path);
            return;
        }
        if (Queue.SelectedItem is StorageFile { Path.Length: > 0 } file && App.MainWindow is MainWindow window &&
            await ConfirmLeaveTextAsync())
        {
            PrepareHandoffAndRemember("converter", file, PlayerSessionStore.InferMediaKind(file.Name));
            window.ShowBatch([file.Path]);
        }
    }

    /// <summary>Dubla o arquivo aberto; pronta, a versão dublada entra na fila do Player.</summary>
    private async void OnDub(object sender, RoutedEventArgs args)
    {
        if (activeFile is not { Path.Length: > 0 } file || SendToLauncher(LaunchRequest.Dub, file.Path) || App.MainWindow is not MainWindow window) return;
        try
        {
            if (await window.DubAsync(file.Path) is not { } id) return;
            Status.Text = Linguagem.T("Dublando em segundo plano. O vídeo dublado entra nesta lista quando ficar pronto.");
            void Watch(object? _, Core.Jobs.JobSnapshot job)
            {
                if (job.Id != id || job.Status is not (Core.Jobs.JobStatus.Completed or Core.Jobs.JobStatus.Failed or Core.Jobs.JobStatus.Cancelled)) return;
                App.Services.Queue.JobChanged -= Watch;
                if (job.Status == Core.Jobs.JobStatus.Completed && job.OutputFiles is [{ } output, ..])
                    Ui(async () => { if (IsLoaded) await AddPathsAsync([output]); });
            }
            App.Services.Queue.JobChanged += Watch;
        }
        catch (Core.ConversionException error) { Status.Text = Linguagem.T(error.Message); }
    }

    private async void OnEditMusic(object sender, RoutedEventArgs args)
    {
        if (Queue.SelectedItem is StorageFile { Path.Length: > 0 } other && SendToLauncher(LaunchRequest.Music, other.Path)) return;
        if (Queue.SelectedItem is StorageFile { Path.Length: > 0 } file && App.MainWindow is MainWindow window)
        {
            PrepareHandoffAndRemember("music-studio", file, "audio");
            await window.EditPlayerAudioAsync(file.Path);
        }
    }

    private void OnEditImage(object sender, RoutedEventArgs args) => EditVisual(false);

    /// <summary>Abre o documento no editor de documentos (janela própria, o mesmo editor do site).</summary>
    private void OnEditDocument(object sender, RoutedEventArgs args)
    {
        if (Queue.SelectedItem is StorageFile { Path.Length: > 0 } file) new DocumentEditorWindow(file.Path).Activate();
    }
    private void OnEditVideo(object sender, RoutedEventArgs args) => EditVisual(true);

    private void EditVisual(bool asVideo)
    {
        if (Queue.SelectedItem is StorageFile { Path.Length: > 0 } other
            && SendToLauncher(asVideo ? LaunchRequest.Video : LaunchRequest.Image, other.Path)) return;
        if (Queue.SelectedItem is StorageFile file && App.MainWindow is MainWindow window)
        {
            PrepareHandoffAndRemember(asVideo ? "video-studio" : "image-editor", file, asVideo ? "video" : "image");
            window.EditPlayerVisual(file, asVideo);
        }
    }

    private void OnUnload(object sender, RoutedEventArgs args)
    {
        DetachShare();
        SavePlayerSession();
        if (fullScreen) SetFullScreen(false);
        ShowControls();
        Close();
        if (printManager is not null) printManager.PrintTaskRequested -= OnPrintTaskRequested;
        printManager = null;
    }

    private void Close()
    {
        if (draftTimer.IsRunning) _ = StoreDraftAsync();
        draftKey = null;
        HideDraftOffer();
        HideTextTools();
        HideViews();
        HideLargeText();
        ++generation;
        ++pageTextRequest;
        printPages.Clear();
        PdfText.Text = "";
        PdfText.Visibility = PdfPageText.Visibility = PrintPdf.Visibility = SaveOriginal.Visibility = Visibility.Collapsed;
        PdfPageText.IsChecked = false;
        textExact = true;
        openedStamp = null;
        ClosePlayback();
        CloseAdvancedAudio();
        HideSubtitles();
        if (player is { } previous)
        {
            PreviewMedia.Close(Media, previous, mediaSource);
            mediaSource = null;
        }
        player = null;
        activePlaybackItem = null;
        RefreshStage();
        HandoffBar.SetMediaMode(false);
        transport?.Command(PlaybackEvent.Close);
        transport?.Dispose();
        transport = null;
        mediaSource?.Dispose();
        mediaSource = null;
        ffmpegMedia?.Dispose();
        ffmpegMedia = null;
        pdf = null;
        pdfSearch?.Cancel();
        pdfSearch = null;
        PdfSearch.Visibility = CancelPdfSearch.Visibility = PdfResults.Visibility = Visibility.Collapsed;
        PdfResults.ItemsSource = null;
        PdfQuery.Text = PdfSearchStatus.Text = "";
        FindPdfText.IsEnabled = true;
        textDocument = null;
        activeFile = null;
        InfoButton.Visibility = ShareButton.Visibility = Visibility.Collapsed;
        DetachShare();
        TextEncoding.Visibility = Visibility.Collapsed;
        savedText = "";
        ImageView.Close();
        Picture.Source = null;
        ClearPdfSelectionLayer();
        TextPreview.Text = "";
        rotation.Angle = 0;
        Convert.IsEnabled = false;
        Picture.Visibility = TextPreview.Visibility = Media.Visibility = Visibility.Collapsed;
        Previous.Visibility = Next.Visibility = Rotate.Visibility = EditMusic.Visibility = SaveText.Visibility = Visibility.Collapsed;
        EditImage.Visibility = EditVideo.Visibility = EditDocument.Visibility = Visibility.Collapsed;
    }
}
