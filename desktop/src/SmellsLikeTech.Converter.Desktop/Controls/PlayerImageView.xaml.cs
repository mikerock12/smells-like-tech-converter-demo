using System.Runtime.InteropServices.WindowsRuntime;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Shapes;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Engine.Image;
using Windows.Storage;
using Windows.Storage.Pickers;
using Windows.Storage.Streams;

namespace SmellsLikeTech.Converter.Desktop.Controls;

public sealed partial class PlayerImageView : UserControl
{
    public Action? EditRequested { get; set; }
    public Action? ConvertRequested { get; set; }
    private readonly DispatcherQueueTimer timer;
    private readonly PlayerImageTiles tiles = new();
    private readonly ScaleTransform zoomTransform = new() { ScaleX = 1, ScaleY = 1 };
    private readonly RotateTransform rotateTransform = new();
    private readonly TranslateTransform panTransform = new();
    private readonly RectangleGeometry viewportClip = new();
    private PlayerImageMetadata? metadata;
    private IReadOnlyList<PlayerImageFrame> frames = [];
    private int page;
    // zoom é a escala real (1 = 100% dos pixels); relative é o zoom sobre a imagem inteira (1 = cabe na área).
    private double zoom = 1;
    private double relative = 1;
    private double panX;
    private double panY;
    private bool playing;
    private bool loading;
    private int generation;
    private StorageFile? source;
    private WriteableBitmap? bitmap;
    private bool updating;

    public PlayerImageView()
    {
        InitializeComponent();
        timer = DispatcherQueue.CreateTimer();
        timer.IsRepeating = false;
        timer.Tick += (_, _) => NextFrame();
        ImageLayer.RenderTransformOrigin = new Windows.Foundation.Point(.5, .5);
        ImageLayer.RenderTransform = new TransformGroup { Children = { zoomTransform, rotateTransform, panTransform } };
        Viewport.Clip = viewportClip;
        // Minimum já altera Value durante a leitura do XAML, antes de ZoomLabel e Mirror existirem.
        // A seleção inicial de Rate também precisa esperar a criação do timer.
        Zoom.ValueChanged += OnZoom;
        Exposure.ValueChanged += OnEffects;
        Gamma.ValueChanged += OnEffects;
        Temperature.ValueChanged += OnEffects;
        Rate.SelectionChanged += OnRate;
    }

    public async Task OpenAsync(StorageFile file)
    {
        if (loading) return;
        Close();
        loading = true;
        source = file;
        var selected = ++generation;
        Error.Text = "";
        Visibility = Visibility.Visible;
        try
        {
            var preview = await Task.Run(() => PlayerImageCodec.Decode(file.Path));
            if (selected != generation) return;
            metadata = preview.Metadata;
            frames = preview.Frames;
            page = 0;
            relative = 1;
            panX = panY = 0;
            rotateTransform.Angle = 0;
            playing = metadata.Animated;
            AnimationPanel.Visibility = frames.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
            await ShowFrameAsync();
        }
        catch (Exception error) when (error is not OutOfMemoryException) { Error.Text = Linguagem.Andamento(error.Message); }
        finally { loading = false; }
    }

    private async Task<WriteableBitmap> BitmapAsync(byte[] bytes)
    {
        using var stream = new InMemoryRandomAccessStream();
        await stream.WriteAsync(bytes.AsBuffer());
        stream.Seek(0);
        var image = new WriteableBitmap(1, 1);
        await image.SetSourceAsync(stream);
        return image;
    }

    private async Task ShowFrameAsync()
    {
        if (frames.Count == 0) return;
        bitmap = await BitmapAsync(frames[page].Png);
        Picture.Source = bitmap;
        Layout();
        FrameInfo.Text = $"{page + 1} / {frames.Count}{(frames[page].DurationMs > 0 ? $" · {frames[page].DurationMs} ms" : "")}";
        Play.Content = Linguagem.T(playing ? "Pausar" : "Reproduzir");
        Metadata.Text = DescribeMetadata();
        await RenderHistogramAsync();
        await RenderTilesAsync();
        ArmTimer();
    }

    private void ArmTimer()
    {
        timer.Stop();
        if (!playing || frames.Count < 2) return;
        timer.Interval = TimeSpan.FromMilliseconds(Math.Max(16, (frames[page].DurationMs > 0 ? frames[page].DurationMs : 100) / PlaybackRate));
        timer.Start();
    }

    private double PlaybackRate => RateComboValue(Rate.SelectedIndex);
    private static double RateComboValue(int index) => index switch { 0 => .25, 1 => .5, 3 => 2, 4 => 4, _ => 1 };

    private void NextFrame()
    {
        if (frames.Count < 2) return;
        if (page + 1 < frames.Count) page++;
        else if (Loop.IsChecked == true) page = 0;
        else { playing = false; Play.Content = Linguagem.T("Reproduzir"); return; }
        _ = ShowFrameAsync();
    }

    private void PreviousFrame()
    {
        if (frames.Count == 0) return;
        playing = false;
        page = Math.Max(0, page - 1);
        _ = ShowFrameAsync();
    }

    private void OnPlay(object sender, RoutedEventArgs args)
    {
        playing = !playing;
        Play.Content = Linguagem.T(playing ? "Pausar" : "Reproduzir");
        ArmTimer();
    }

    private void OnPreviousFrame(object sender, RoutedEventArgs args) => PreviousFrame();
    private void OnNextFrame(object sender, RoutedEventArgs args) => NextFrame();
    private void OnRate(object sender, SelectionChangedEventArgs args) => ArmTimer();

    private void OnSlideshow(object sender, RoutedEventArgs args)
    {
        if (Slide.IsChecked != true) return;
        playing = false;
        if (frames.Count < 2) return;
        timer.Stop();
        timer.Interval = TimeSpan.FromSeconds(Math.Clamp(SlideSeconds.Value, 1, 60));
        timer.Start();
    }

    private void OnFit(object sender, RoutedEventArgs args) => FitWhole();

    /// <summary>Volta a mostrar a imagem inteira, centralizada.</summary>
    public void FitWhole()
    {
        relative = 1;
        panX = panY = 0;
        Layout();
    }

    private void OnActualSize(object sender, RoutedEventArgs args) => SetActualZoom(1);

    private void OnZoom(object sender, RoutedEventArgs args)
    {
        if (updating) return;
        SetActualZoom(Zoom.Value);
    }

    /// <summary>Escala em que a imagem cabe inteira na área visível, já com o giro.</summary>
    private double FitScale() => bitmap is null ? 1 :
        PlayerImageZoom.Fit(Viewport.ActualWidth, Viewport.ActualHeight, bitmap.PixelWidth, bitmap.PixelHeight, rotateTransform.Angle);

    private void SetActualZoom(double value)
    {
        var fit = FitScale();
        var next = PlayerImageZoom.AtPoint(relative, panX, panY, 0, 0, Math.Clamp(value, PlayerImageZoom.Minimum, PlayerImageZoom.Maximum) / fit / relative,
            PlayerImageZoom.Minimum / fit, PlayerImageZoom.Maximum / fit);
        (relative, panX, panY) = next;
        Layout();
    }

    /// <summary>Amplia ou reduz em torno de um ponto da área (cursor, dedos), mantendo esse ponto no lugar.</summary>
    private void ZoomAt(Windows.Foundation.Point point, double factor)
    {
        if (bitmap is null || factor == 1) return;
        var fit = FitScale();
        (relative, panX, panY) = PlayerImageZoom.AtPoint(relative, panX, panY,
            point.X - Viewport.ActualWidth / 2, point.Y - Viewport.ActualHeight / 2, factor,
            Math.Min(1, PlayerImageZoom.Minimum / fit), PlayerImageZoom.Maximum / fit);
        Layout();
    }

    private void OnWheel(object sender, PointerRoutedEventArgs args)
    {
        var point = args.GetCurrentPoint(Viewport);
        ZoomAt(point.Position, PlayerImageZoom.WheelFactor(point.Properties.MouseWheelDelta / 120.0));
        args.Handled = true;
    }

    private void OnManipulation(object sender, ManipulationDeltaRoutedEventArgs args)
    {
        if (bitmap is null) return;
        if (args.Delta.Scale is > 0 and not 1) ZoomAt(args.Position, args.Delta.Scale);
        if (relative > 1)
        {
            panX += args.Delta.Translation.X;
            panY += args.Delta.Translation.Y;
            Layout();
        }
        args.Handled = true;
    }

    private void OnDoubleTapped(object sender, DoubleTappedRoutedEventArgs args)
    {
        if (bitmap is null) return;
        if (relative > 1.001) FitWhole();
        else ZoomAt(args.GetPosition(Viewport), Math.Max(2, 1 / FitScale()) / relative);
        args.Handled = true;
    }

    private void OnViewportSizeChanged(object sender, SizeChangedEventArgs args) => Layout();

    /// <summary>Esconde as barras do visualizador para a imagem ocupar a tela cheia inteira.</summary>
    public void SetFullScreen(bool value)
    {
        var bars = value ? Visibility.Collapsed : Visibility.Visible;
        ViewTools.Visibility = EffectTools.Visibility = PixelInfo.Visibility = Histogram.Visibility = MetadataPanel.Visibility = ActionTools.Visibility = bars;
        AnimationPanel.Visibility = !value && frames.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
        Root.RowSpacing = value ? 0 : 8;
        // Ao entrar ou sair da tela cheia, a imagem volta a aparecer inteira.
        FitWhole();
    }

    private void ApplyZoom() => Layout();

    /// <summary>Põe a imagem no centro da área com o zoom, o giro, o espelho e o deslocamento atuais.</summary>
    private void Layout()
    {
        if (updating) return;
        updating = true;
        var width = Viewport.ActualWidth;
        var height = Viewport.ActualHeight;
        viewportClip.Rect = new Windows.Foundation.Rect(0, 0, Math.Max(0, width), Math.Max(0, height));
        if (bitmap is not null)
        {
            zoom = FitScale() * relative;
            ImageLayer.Width = bitmap.PixelWidth;
            ImageLayer.Height = bitmap.PixelHeight;
            TilesCanvas.Width = bitmap.PixelWidth;
            TilesCanvas.Height = bitmap.PixelHeight;
            Canvas.SetLeft(ImageLayer, (width - bitmap.PixelWidth) / 2);
            Canvas.SetTop(ImageLayer, (height - bitmap.PixelHeight) / 2);
            zoomTransform.ScaleX = zoom * (Mirror.IsChecked == true ? -1 : 1);
            zoomTransform.ScaleY = zoom;
            panTransform.X = panX;
            panTransform.Y = panY;
            Zoom.Value = Math.Clamp(zoom, Zoom.Minimum, Zoom.Maximum);
        }
        ZoomLabel.Text = $"{Math.Round(zoom * 100)}%";
        updating = false;
        _ = RenderTilesAsync();
    }

    private void OnRotate(object sender, RoutedEventArgs args)
    {
        rotateTransform.Angle = (rotateTransform.Angle + 90) % 360;
        FitWhole();
    }
    private void OnMirror(object sender, RoutedEventArgs args) => ApplyZoom();
    private void OnChecker(object sender, RoutedEventArgs args) => Stage.Background = new SolidColorBrush(Checker.IsChecked == true ? Microsoft.UI.Colors.Gray : Microsoft.UI.Colors.Black);
    private void OnGrid(object sender, RoutedEventArgs args) { }

    private void OnMagnify(object sender, RoutedEventArgs args)
    {
        Magnifier.Visibility = Magnify.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        PixelInfo.Text = "";
    }

    private async void OnPixel(object sender, PointerRoutedEventArgs args)
    {
        if (Magnify.IsChecked != true || bitmap is null) return;
        var point = args.GetCurrentPoint(Picture).Position;
        var x = Math.Clamp((int)point.X, 0, bitmap.PixelWidth - 1);
        var y = Math.Clamp((int)point.Y, 0, bitmap.PixelHeight - 1);
        using var stream = bitmap.PixelBuffer.AsStream();
        stream.Position = (long)(y * bitmap.PixelWidth + x) * 4;
        var bgra = new byte[4];
        await stream.ReadExactlyAsync(bgra);
        var hex = $"#{bgra[2]:X2}{bgra[1]:X2}{bgra[0]:X2}";
        PixelInfo.Text = MagnifierText.Text = $"x={x}, y={y} · BGRA({bgra[2]}, {bgra[1]}, {bgra[0]}, {bgra[3]}) · {hex} · {metadata?.ColorSpace ?? "sRGB"}";
    }

    private async Task RenderHistogramAsync()
    {
        if (bitmap is null) return;
        var red = new uint[256];
        var green = new uint[256];
        var blue = new uint[256];
        using var stream = bitmap.PixelBuffer.AsStream();
        var bytes = new byte[bitmap.PixelWidth * bitmap.PixelHeight * 4];
        await stream.ReadExactlyAsync(bytes);
        for (var index = 0; index < bytes.Length; index += 4) { blue[bytes[index]]++; green[bytes[index + 1]]++; red[bytes[index + 2]]++; }
        Histogram.Children.Clear();
        DrawBins(red, new SolidColorBrush(Microsoft.UI.Colors.Red), 0);
        DrawBins(green, new SolidColorBrush(Microsoft.UI.Colors.Lime), 1);
        DrawBins(blue, new SolidColorBrush(Microsoft.UI.Colors.DeepSkyBlue), 2);
    }

    private void DrawBins(uint[] bins, Brush brush, int channel)
    {
        var max = Math.Max(1U, bins.Max());
        for (var index = 0; index < bins.Length; index++)
        {
            var height = bins[index] / (double)max * Histogram.Height;
            var bar = new Rectangle { Width = 2, Height = height, Fill = brush, Opacity = .55 };
            Canvas.SetLeft(bar, index * 2);
            Canvas.SetTop(bar, Histogram.Height - height);
            Histogram.Children.Add(bar);
        }
    }

    private async Task RenderTilesAsync()
    {
        if (metadata is null || bitmap is null || zoom < 2 || (long)metadata.Width * metadata.Height <= 16L * 1024 * 1024 || Compare.IsChecked == true)
        {
            TilesCanvas.Children.Clear();
            TilesCanvas.Visibility = Visibility.Collapsed;
            Picture.Visibility = Visibility.Visible;
            return;
        }
        var selected = generation;
        Picture.Visibility = Visibility.Collapsed;
        TilesCanvas.Visibility = Visibility.Visible;
        TilesCanvas.Children.Clear();
        var centerX = (int)(bitmap.PixelWidth / 2.0 - panX / zoom);
        var centerY = (int)(bitmap.PixelHeight / 2.0 - panY / zoom);
        var tileX = Math.Max(0, centerX / PlayerImageTiles.Size - 1);
        var tileY = Math.Max(0, centerY / PlayerImageTiles.Size - 1);
        for (var y = tileY; y <= tileY + 2; y++)
        for (var x = tileX; x <= tileX + 2; x++)
        {
            if (x * PlayerImageTiles.Size >= bitmap.PixelWidth || y * PlayerImageTiles.Size >= bitmap.PixelHeight) continue;
            var width = Math.Min(PlayerImageTiles.Size, bitmap.PixelWidth - x * PlayerImageTiles.Size);
            var height = Math.Min(PlayerImageTiles.Size, bitmap.PixelHeight - y * PlayerImageTiles.Size);
            var bytes = await Task.Run(() => tiles.Get(frames[page].Png, x * PlayerImageTiles.Size, y * PlayerImageTiles.Size, width, height));
            if (selected != generation) return;
            var tile = new Image { Source = await BitmapAsync(bytes), Width = PlayerImageTiles.Size, Height = PlayerImageTiles.Size, Stretch = Microsoft.UI.Xaml.Media.Stretch.Fill };
            Canvas.SetLeft(tile, x * PlayerImageTiles.Size);
            Canvas.SetTop(tile, y * PlayerImageTiles.Size);
            TilesCanvas.Children.Add(tile);
        }
    }

    private async void OnCompare(object sender, RoutedEventArgs args)
    {
        if (Compare.IsChecked == true)
        {
            Picture.Visibility = Visibility.Collapsed;
            OriginalPicture.Source = bitmap;
            AdjustedPicture.Source = bitmap;
            OriginalPicture.Visibility = AdjustedPicture.Visibility = Visibility.Visible;
            await ApplyEffectsAsync();
        }
        else
        {
            OriginalPicture.Visibility = AdjustedPicture.Visibility = Visibility.Collapsed;
            Picture.Visibility = Visibility.Visible;
        }
        await RenderTilesAsync();
    }

    private async void OnEffects(object sender, RoutedEventArgs args) => await ApplyEffectsAsync();

    private async Task ApplyEffectsAsync()
    {
        if (Compare.IsChecked != true || frames.Count == 0) return;
        var selected = generation;
        var adjusted = await Task.Run(() => PlayerImageEffects.Apply(frames[page].Png, Exposure.Value, Gamma.Value, Temperature.Value));
        if (selected != generation) return;
        AdjustedPicture.Source = await BitmapAsync(adjusted);
    }

    private string DescribeMetadata()
    {
        if (metadata is null) return "";
        return $"{metadata.Format}\n{metadata.Width} × {metadata.Height} · {metadata.BitDepth} bits" +
            (metadata.FloatHdr ? " · float/HDR · prévia SDR com tone mapping" : "") +
            $"\nAlfa: {metadata.Alpha} · Tons de cinza: {metadata.Grayscale} · Quadros: {metadata.FrameCount}" +
            $"\nEspaço de cor: {metadata.ColorSpace} · Orientação: {metadata.Orientation} · ICC: {metadata.Icc}" +
            (metadata.EmbeddedPreview ? "\nPrévia embutida: sim" : "") +
            (metadata.Exif.Count > 0 ? $"\nEXIF: {string.Join("; ", metadata.Exif.Select(pair => $"{pair.Key}={pair.Value}"))}" : "") +
            (metadata.Xmp is not null ? $"\nXMP: {metadata.Xmp}" : "") +
            (metadata.Iptc is not null ? $"\nIPTC: {metadata.Iptc}" : "") +
            (metadata.Gps is not null ? $"\nGPS: {metadata.Gps}" : "");
    }

    private async void OnExport(object sender, RoutedEventArgs args)
    {
        if (source is null || App.MainWindow is not { } window) return;
        var picker = new FileSavePicker { SuggestedFileName = source.Name };
        picker.FileTypeChoices.Add(source.FileType, [System.IO.Path.GetExtension(source.Name)]);
        WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(window));
        if (await picker.PickSaveFileAsync() is not { } destination) return;
        await Task.Run(() => PlayerImageExporter.ExportCopy(source.Path, destination.Path, RemoveMetadata.IsChecked == true));
    }

    private void OnEdit(object sender, RoutedEventArgs args) => EditRequested?.Invoke();
    private void OnConvert(object sender, RoutedEventArgs args) => ConvertRequested?.Invoke();

    public void Close()
    {
        generation++;
        timer.Stop();
        tiles.Clear();
        source = null;
        metadata = null;
        frames = [];
        bitmap = null;
        Picture.Source = OriginalPicture.Source = AdjustedPicture.Source = null;
        TilesCanvas.Children.Clear();
        Histogram.Children.Clear();
        Metadata.Text = PixelInfo.Text = Error.Text = "";
        Visibility = Visibility.Collapsed;
        loading = false;
    }
}
