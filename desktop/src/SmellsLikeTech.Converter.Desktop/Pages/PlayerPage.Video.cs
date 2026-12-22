using Microsoft.UI.Xaml.Automation;
using Microsoft.UI;
using SmellsLikeTech.Converter.Desktop.Controls;
using SmellsLikeTech.Converter.Desktop.Services;
using SmellsLikeTech.Converter.Engine.Image;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.Graphics.Imaging;
using Windows.Media.Editing;
using Windows.Media.Playback;
using Windows.Storage;
using Windows.Storage.Pickers;
using Windows.Storage.Streams;

namespace SmellsLikeTech.Converter.Desktop.Pages;

public sealed partial class PlayerPage
{
    private bool pinnedPlaybackWindow;
    private bool videoCursorHidden;
    private readonly CompositeTransform videoTransform = new();
    private Stretch videoStretch = Stretch.Uniform;
    private double videoRatio;
    private bool compareVideo;
    private bool mirrorVideo;
    private bool cropVideo;
    private bool videoPreviewBusy;
    private readonly Dictionary<int, BitmapImage> videoThumbnails = [];
    private SolidColorBrush? videoBars;
    private PlayerVideoLook videoLook = new();
    private PlayerVideoFilters? videoFilters;
    private MediaPlayer? filterPlayer;
    private MediaPlayer? unavailableFilterPlayer;

    private void ResetVideoOptions()
    {
        videoThumbnails.Clear();
        videoLook = new();
        unavailableFilterPlayer = null;
        DetachVideoFilters();
        VideoViewport.HideCursor(false);
        if (pinnedPlaybackWindow && App.MainWindow?.AppWindow.Presenter is OverlappedPresenter presenter)
            presenter.IsAlwaysOnTop = false;
        pinnedPlaybackWindow = false;
        videoRatio = 0;
        videoCursorHidden = false;
        videoStretch = Stretch.Uniform;
        compareVideo = mirrorVideo = cropVideo = false;
        videoBars = null;
        videoTransform.Rotation = videoTransform.TranslateX = videoTransform.TranslateY = 0;
        videoTransform.ScaleX = videoTransform.ScaleY = 1;
        if (Media is not null) ApplyVideoOptions();
    }

    private void ApplyVideoOptions()
    {
        var fullscreen = Media.IsFullWindow;
        var original = compareVideo || fullscreen;
        var host = VideoViewport;
        Media.RenderTransformOrigin = new Windows.Foundation.Point(.5, .5);
        Media.RenderTransform = original ? null : videoTransform;
        Media.Stretch = original ? Stretch.Uniform : cropVideo ? Stretch.UniformToFill : videoStretch;
        host.Background = original ? null : videoBars;
        var width = host.ActualWidth;
        var height = host.ActualHeight;
        if (!original && videoRatio > 0 && width > 0 && height > 0)
        {
            Media.HorizontalAlignment = HorizontalAlignment.Center;
            Media.VerticalAlignment = VerticalAlignment.Center;
            Media.Width = Math.Min(width, height * videoRatio);
            Media.Height = Math.Min(height, width / videoRatio);
        }
        else
        {
            Media.HorizontalAlignment = HorizontalAlignment.Stretch;
            Media.VerticalAlignment = VerticalAlignment.Stretch;
            Media.Width = Media.Height = double.NaN;
        }
        VideoFiltered.RenderTransformOrigin = Media.RenderTransformOrigin;
        VideoFiltered.RenderTransform = Media.RenderTransform;
        VideoFiltered.Stretch = Media.Stretch;
        VideoFiltered.Width = Media.Width;
        VideoFiltered.Height = Media.Height;
        VideoFiltered.HorizontalAlignment = Media.HorizontalAlignment;
        VideoFiltered.VerticalAlignment = Media.VerticalAlignment;
        ApplyVideoFilters(original);
        host.Clip = width > 0 && height > 0 ? new RectangleGeometry { Rect = new Windows.Foundation.Rect(0, 0, width, height) } : null;
    }

    private void ApplyVideoFilters(bool original)
    {
        var current = advancedAudio is PlayerProcessedVideo video ? video.Player : advancedAudio is null ? player : null;
        if (original || current is null || videoLook == new PlayerVideoLook() ||
            ReferenceEquals(unavailableFilterPlayer, current) || current.PlaybackSession.IsProtected)
        {
            DetachVideoFilters();
            return;
        }
        if (!ReferenceEquals(filterPlayer, current))
        {
            DetachVideoFilters();
            void ReportFailure()
            {
                unavailableFilterPlayer = current;
                DetachVideoFilters();
                Status.Text = Linguagem.T("Filtros avançados de vídeo indisponíveis");
            }
            try
            {
                videoFilters = new PlayerVideoFilters(current, VideoFiltered, ReportFailure);
                filterPlayer = current;
            }
            catch (Exception error) when (error is not OutOfMemoryException)
            {
                ReportFailure();
                return;
            }
        }
        videoFilters?.Update(videoLook);
        if (videoFilters is null) return;
        Media.AreTransportControlsEnabled = false;
        VideoFilterPlay.Visibility = videoFilters is not null && advancedAudio is null ? Visibility.Visible : Visibility.Collapsed;
        UpdateVideoFilterPlay();
    }

    private void DetachVideoFilters()
    {
        var filters = videoFilters;
        videoFilters = null;
        filterPlayer = null;
        if (filters is null) return;
        filters.Dispose();
        Media.AreTransportControlsEnabled = advancedAudio is null;
        VideoFilterPlay.Visibility = Visibility.Collapsed;
    }

    private void UpdateVideoFilterPlay()
    {
        if (VideoFilterPlay.Visibility == Visibility.Visible && player is { } current)
        {
            var tocando = current.PlaybackSession.PlaybackState == MediaPlaybackState.Playing;
            VideoFilterGlyph.Glyph = tocando ? "\uE769" : "\uE768";
            AutomationProperties.SetName(VideoFilterPlay, Linguagem.T(tocando ? "Pausar" : "Reproduzir"));
        }
    }

    private void OnVideoFilterPlay(object sender, RoutedEventArgs args)
    {
        if (player is not { } current || advancedAudio is not null) return;
        if (current.PlaybackSession.PlaybackState == MediaPlaybackState.Playing) current.Pause();
        else current.Play();
        UpdateVideoFilterPlay();
    }

    private void OnVideoViewportSizeChanged(object sender, SizeChangedEventArgs args) => ApplyVideoOptions();

    private void AddVideoOptions(StackPanel content, MediaPlayer media, StorageFile file)
    {
        var ratios = new[]
        {
            ("Original", 0.0, Stretch.Uniform), ("Conter", 0.0, Stretch.Uniform),
            ("Preencher", 0.0, Stretch.UniformToFill), ("Esticar", 0.0, Stretch.Fill),
            ("4:3", 4.0 / 3, Stretch.Uniform), ("16:9", 16.0 / 9, Stretch.Uniform),
            ("16:10", 16.0 / 10, Stretch.Uniform), ("21:9", 21.0 / 9, Stretch.Uniform),
            ("1:1", 1.0, Stretch.Uniform), ("9:16", 9.0 / 16, Stretch.Uniform), ("Proporção personalizada", -1.0, Stretch.Uniform)
        };
        var ratio = new ComboBox { Header = Linguagem.T("Enquadramento"),
            ItemsSource = ratios.Select(item => Linguagem.T(item.Item1)).ToArray() };
        var custom = new NumberBox { Header = Linguagem.T("Proporção personalizada"), Minimum = .25, Maximum = 4,
            Value = videoRatio > 0 ? videoRatio : 16.0 / 9, Visibility = Visibility.Collapsed };
        ratio.SelectedIndex = Array.FindIndex(ratios, item => item.Item2 == videoRatio && item.Item3 == videoStretch);
        if (ratio.SelectedIndex < 0) { ratio.SelectedIndex = ratios.Length - 1; custom.Visibility = Visibility.Visible; }
        void UpdateRatio()
        {
            if (ratio.SelectedIndex < 0) return;
            var (_, value, stretch) = ratios[ratio.SelectedIndex];
            custom.Visibility = value < 0 ? Visibility.Visible : Visibility.Collapsed;
            videoRatio = value < 0 ? double.IsFinite(custom.Value) ? custom.Value : 16.0 / 9 : value;
            videoStretch = stretch;
            ApplyVideoOptions();
        }
        ratio.SelectionChanged += (_, _) => UpdateRatio();
        custom.ValueChanged += (_, _) => UpdateRatio();
        content.Children.Add(ratio);
        content.Children.Add(custom);
        Slider Slider(string label, double low, double high, double change, double value, Action<double> apply)
        {
            var slider = new Slider { Header = Linguagem.T(label), Minimum = low, Maximum = high, StepFrequency = change, Value = value };
            slider.ValueChanged += (_, e) => { apply(e.NewValue); ApplyVideoOptions(); };
            content.Children.Add(slider);
            return slider;
        }
        var zoom = Slider("Zoom", 1, 4, .05, videoTransform.ScaleY, value =>
        {
            videoTransform.ScaleY = value;
            videoTransform.ScaleX = mirrorVideo ? -value : value;
        });
        var x = Slider("Deslocamento horizontal", -500, 500, 5, videoTransform.TranslateX, value => videoTransform.TranslateX = value);
        var y = Slider("Deslocamento vertical", -500, 500, 5, videoTransform.TranslateY, value => videoTransform.TranslateY = value);
        var bars = new ComboBox { Header = Linguagem.T("Cor das barras"), ItemsSource = new[] {
            Linguagem.T("Preto"), Linguagem.T("Branco"), Linguagem.T("Cinza") },
            SelectedIndex = videoBars?.Color == Colors.White ? 1 : videoBars?.Color == Colors.Gray ? 2 : 0 };
        bars.SelectionChanged += (_, _) =>
        {
            videoBars = new SolidColorBrush(bars.SelectedIndex switch { 1 => Colors.White, 2 => Colors.Gray, _ => Colors.Black });
            ApplyVideoOptions();
        };
        content.Children.Add(bars);
        CheckBox Toggle(string title, bool initial, Action<bool> change)
        {
            var toggle = new CheckBox { Content = Linguagem.T(title), IsChecked = initial };
            toggle.Checked += (_, _) => { change(true); ApplyVideoOptions(); };
            toggle.Unchecked += (_, _) => { change(false); ApplyVideoOptions(); };
            return toggle;
        }
        var mirror = Toggle("Espelhar", mirrorVideo, value => { mirrorVideo = value; videoTransform.ScaleX = value ? -zoom.Value : zoom.Value; });
        var crop = Toggle("Recorte visual", cropVideo, value => cropVideo = value);
        var compare = Toggle("Comparar com o original", compareVideo, value => compareVideo = value);
        content.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, Children = { mirror, crop } });
        content.Children.Add(compare);
        var color = new Slider[]
        {
            Slider("Brilho", -.5, .5, .05, videoLook.Brightness, value => videoLook = videoLook with { Brightness = (float)value }),
            Slider("Contraste", -.5, 1.0, .05, videoLook.Contrast, value => videoLook = videoLook with { Contrast = (float)value }),
            Slider("Saturação", 0, 2, .05, videoLook.Saturation, value => videoLook = videoLook with { Saturation = (float)value }),
            Slider("Matiz", -180, 180, 1, videoLook.Hue * 180 / Math.PI, value => videoLook = videoLook with { Hue = (float)(value * Math.PI / 180) }),
            Slider("Gama", .4, 2.5, .05, videoLook.Gamma, value => videoLook = videoLook with { Gamma = (float)value }),
            Slider("Temperatura", -1, 1, .05, videoLook.Temperature, value => videoLook = videoLook with { Temperature = (float)value }),
            Slider("Nitidez", 0, 1, .05, videoLook.Sharpness, value => videoLook = videoLook with { Sharpness = (float)value }),
            Slider("Redução de ruído", 0, 1, .05, videoLook.Noise, value => videoLook = videoLook with { Noise = (float)value }),
        };
        var deinterlace = Toggle("Desentrelaçar", videoLook.Deinterlace, value => videoLook = videoLook with { Deinterlace = value });
        content.Children.Add(deinterlace);
        content.Children.Add(Toggle("Ocultar cursor", videoCursorHidden, value => { videoCursorHidden = value; VideoViewport.HideCursor(value); }));
        content.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, Children = {
            PlaybackButton("Girar 90°", (_, _) => { videoTransform.Rotation = (videoTransform.Rotation + 90) % 360; ApplyVideoOptions(); }),
            PlaybackButton("Restaurar vídeo", (_, _) => {
                ratio.SelectedIndex = 0; zoom.Value = 1; x.Value = y.Value = 0; bars.SelectedIndex = 0;
                mirror.IsChecked = crop.IsChecked = compare.IsChecked = deinterlace.IsChecked = false;
                for (var i = 0; i < color.Length; i++) color[i].Value = i == 2 || i == 4 ? 1 : 0;
                videoTransform.Rotation = 0;
                ApplyVideoOptions();
            })
        } });
        if (App.MainWindow?.AppWindow.Presenter is OverlappedPresenter presenter)
            content.Children.Add(Toggle("Sempre no topo", presenter.IsAlwaysOnTop, value =>
            {
                if (value == presenter.IsAlwaysOnTop) return;
                presenter.IsAlwaysOnTop = value;
                pinnedPlaybackWindow = value;
            }));
        if (media.PlaybackSession.IsProtected) return;
        var thumbnail = new Image { Width = 160, MaxHeight = 160, HorizontalAlignment = HorizontalAlignment.Left };
        content.Children.Add(PlaybackButton("Prévia da posição", async (_, _) =>
        {
            if (videoPreviewBusy || !ReferenceEquals(media, player)) return;
            var position = CurrentPlaybackPosition;
            var key = (int)Math.Min(int.MaxValue, Math.Floor(position.TotalSeconds));
            if (videoThumbnails.TryGetValue(key, out var cached)) { thumbnail.Source = cached; return; }
            videoPreviewBusy = true;
            try
            {
                using var stream = await VideoFrameAsync(media, file, position, 160);
                if (!ReferenceEquals(media, player) || stream is null) return;
                var preview = new BitmapImage();
                await preview.SetSourceAsync(stream);
                if (!ReferenceEquals(media, player)) return;
                if (videoThumbnails.Count >= 12) videoThumbnails.Remove(videoThumbnails.Keys.First());
                thumbnail.Source = videoThumbnails[key] = preview;
            }
            catch (Exception error) when (error is not OutOfMemoryException)
            {
                if (ReferenceEquals(media, player)) Status.Text = Linguagem.T("Não foi possível obter o quadro.");
            }
            finally { videoPreviewBusy = false; }
        }));
        content.Children.Add(thumbnail);
        content.Children.Add(PlaybackButton("Salvar quadro em PNG", async (_, _) => await SaveFrameAsync(media, file)));
        if (JpegXlTools.Find() is { } jxl)
            content.Children.Add(PlaybackButton("Salvar quadro em JPEG XL", async (_, _) => await SaveFrameAsync(media, file, jxl)));
    }

    private async Task<ImageStream?> VideoFrameAsync(MediaPlayer media, StorageFile file, TimeSpan position, int width)
    {
        if (!ReferenceEquals(media, player) || media.PlaybackSession.IsProtected) return null;
        var clip = await MediaClip.CreateFromFileAsync(file);
        if (!ReferenceEquals(media, player)) return null;
        var composition = new MediaComposition();
        composition.Clips.Add(clip);
        var height = Math.Max(1, (int)Math.Round(width * (double)media.PlaybackSession.NaturalVideoHeight /
            Math.Max(1, media.PlaybackSession.NaturalVideoWidth)));
        return await composition.GetThumbnailAsync(position, width, height, VideoFramePrecision.NearestFrame);
    }

    private static async Task EncodeFramePngAsync(SoftwareBitmap bitmap, IRandomAccessStream output)
    {
        var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, output);
        encoder.SetSoftwareBitmap(bitmap);
        await encoder.FlushAsync();
    }

    private static async Task EncodeFrameJxlAsync(SoftwareBitmap bitmap, JpegXlTools codec, StorageFile target)
    {
        var prefix = Path.Combine(Path.GetTempPath(), $"slt-player-{Guid.NewGuid():N}");
        var png = prefix + ".png";
        var jxl = prefix + ".jxl";
        try
        {
            using (var encoded = new InMemoryRandomAccessStream())
            {
                await EncodeFramePngAsync(bitmap, encoded);
                encoded.Seek(0);
                using var source = encoded.AsStreamForRead();
                await using var scratch = File.Create(png);
                await source.CopyToAsync(scratch);
            }
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(30));
            await Task.Run(() => codec.Encode(png, jxl, distance: 0, effort: 3, timeout.Token));
            using var output = await target.OpenAsync(FileAccessMode.ReadWrite);
            output.Size = 0;
            using var destination = output.AsStreamForWrite();
            await using var frame = File.OpenRead(jxl);
            await frame.CopyToAsync(destination);
            await destination.FlushAsync();
        }
        finally
        {
            File.Delete(png);
            File.Delete(jxl);
        }
    }

    private async Task SaveFrameAsync(MediaPlayer media, StorageFile source, JpegXlTools? codec = null)
    {
        if (videoPreviewBusy || !ReferenceEquals(media, player) || media.PlaybackSession.IsProtected || App.MainWindow is not { } window) return;
        videoPreviewBusy = true;
        try
        {
            using var frame = await VideoFrameAsync(media, source, CurrentPlaybackPosition, (int)Math.Min(4096, media.PlaybackSession.NaturalVideoWidth));
            if (frame is null || !ReferenceEquals(media, player)) return;
            var picker = new FileSavePicker { SuggestedFileName = "quadro" };
            if (codec is null) picker.FileTypeChoices.Add("PNG", [".png"]);
            else picker.FileTypeChoices.Add("JPEG XL", [".jxl"]);
            WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(window));
            var target = await picker.PickSaveFileAsync();
            if (target is null || !ReferenceEquals(media, player) || target.IsEqual(source)) return;
            var decoder = await BitmapDecoder.CreateAsync(frame);
            using var bitmap = await decoder.GetSoftwareBitmapAsync();
            if (codec is null)
            {
                using var output = await target.OpenAsync(FileAccessMode.ReadWrite);
                output.Size = 0;
                await EncodeFramePngAsync(bitmap, output);
            }
            else await EncodeFrameJxlAsync(bitmap, codec, target);
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            if (ReferenceEquals(media, player)) Status.Text = Linguagem.T("Não foi possível obter o quadro.");
        }
        finally { videoPreviewBusy = false; }
    }
}
