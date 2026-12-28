using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using SmellsLikeTech.Converter.Desktop.Controls;
using SmellsLikeTech.Converter.Engine.Image;
using Windows.Foundation;
using Windows.UI;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// A aba Composição do Estúdio de imagem: recorte desenhado na própria foto (retângulo com alças,
/// círculo ou contorno livre), tamanho da imagem e fundo (transparente, cor do arco-íris ou a própria
/// foto com efeito). Igual ao Android (ComposicaoNoEditor.kt) e ao site (app/editor/imagem/Composicao.tsx);
/// as contas ficam em <see cref="ImageComposition"/>.
/// </summary>
public sealed partial class ImagePage
{
    private string? cropShape;
    private CropArea cropArea;
    private double? cropRatio;
    private int cropWidth, cropHeight;
    private readonly List<double[]> cropOutline = [];
    private string? cropHandle;
    private (double X, double Y) cropLast;
    private bool cropDrawing;
    private int cropStep = 1, sizeStep = 10;
    private (int W, int H)? sizeTarget;
    private readonly TextBlock[] cropValues = new TextBlock[4];
    private TextBlock? cropSizeText;
    private Button? cropApply;

    private static readonly SolidColorBrush White = new(Colors.White);
    private static readonly SolidColorBrush Shade = new(Color.FromArgb(140, 0, 0, 0));
    private static readonly SolidColorBrush Dark = new(Color.FromArgb(255, 28, 28, 34));

    private static Color Parse(string hex)
    {
        var v = Convert.ToInt32(hex.TrimStart('#')[..6], 16);
        return Color.FromArgb(255, (byte)(v >> 16), (byte)(v >> 8), (byte)v);
    }

    /* ------------------------------------------------------------------ painel */

    private static TextBlock Hint(string text) => new()
    {
        Text = Linguagem.T(text), TextWrapping = TextWrapping.Wrap, Style = (Style)Application.Current.Resources["CaptionTextBlockStyle"],
    };

    private static TextBlock Title(string text) => new() { Text = Linguagem.T(text), Style = (Style)Application.Current.Resources["BodyStrongTextBlockStyle"] };

    private static ToggleButton Choice(string label, bool on, Action act, bool enabled = true)
    {
        var b = new ToggleButton { Content = Linguagem.T(label), IsChecked = on, IsEnabled = enabled };
        b.Click += (_, _) => { b.IsChecked = on; act(); };
        return b;
    }

    private static WrapRow Row(params UIElement[] items)
    {
        var row = new WrapRow();
        foreach (var i in items) row.Children.Add(i);
        return row;
    }

    /// <summary>Rótulo, −, valor e +.</summary>
    private static Grid Fine(string label, string value, Action minus, Action plus, out TextBlock valueText)
    {
        var g = new Grid { ColumnSpacing = 6 };
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(72) });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var name = new TextBlock { Text = Linguagem.T(label), VerticalAlignment = VerticalAlignment.Center };
        var less = new Button { Content = "−" };
        AutomationProperties.SetName(less, Linguagem.T("Diminuir") + " " + Linguagem.T(label));
        less.Click += (_, _) => minus();
        valueText = new TextBlock { Text = value, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
        var more = new Button { Content = "+" };
        AutomationProperties.SetName(more, Linguagem.T("Aumentar") + " " + Linguagem.T(label));
        more.Click += (_, _) => plus();
        Grid.SetColumn(less, 1); Grid.SetColumn(valueText, 2); Grid.SetColumn(more, 3);
        g.Children.Add(name); g.Children.Add(less); g.Children.Add(valueText); g.Children.Add(more);
        return g;
    }

    private void BuildComposition()
    {
        var panel = CompositionPanel;
        panel.Children.Clear();
        if (project is null) return;
        var doc = project.Document;
        var (w, h) = (doc.Canvas.Width, doc.Canvas.Height);
        AutomationProperties.SetName(Preview, Linguagem.T("Prévia da composição, {0} × {1} px", $"{w}", $"{h}"));
        if (cropShape is not null && (cropWidth != w || cropHeight != h)) cropShape = null;
        panel.Children.Add(Hint("Recorte na foto, mude o tamanho da imagem e escolha o fundo."));
        if (cropShape is null)
        {
            Button Start(string label, string shape)
            {
                var b = new Button { Content = Linguagem.T(label) };
                b.Click += (_, _) => StartCrop(shape);
                return b;
            }
            panel.Children.Add(Row(Start("Recortar em retângulo", "retangulo"), Start("Recortar em círculo", "circulo"), Start("Recortar à mão livre", "livre")));
        }
        else BuildCropControls(panel);
        panel.Children.Add(new Border { Height = 1, Background = new SolidColorBrush(Color.FromArgb(60, 255, 255, 255)) });
        BuildSizeControls(panel, w, h);
        panel.Children.Add(new Border { Height = 1, Background = new SolidColorBrush(Color.FromArgb(60, 255, 255, 255)) });
        BuildBackgroundControls(panel, doc);
        DrawCrop();
    }

    private void StartCrop(string shape)
    {
        if (project is null) return;
        (cropWidth, cropHeight) = (project.Document.Canvas.Width, project.Document.Canvas.Height);
        cropShape = shape;
        cropOutline.Clear();
        cropRatio = shape == "circulo" ? 1 : null;
        cropArea = cropRatio is { } r ? ImageComposition.LockedArea(cropWidth, cropHeight, r) : ImageComposition.InitialArea(cropWidth, cropHeight);
        BuildComposition();
    }

    private void BuildCropControls(StackPanel panel)
    {
        panel.Children.Add(Row(
            Choice(Linguagem.T("Retângulo"), cropShape == "retangulo", () => StartCrop("retangulo")),
            Choice(Linguagem.T("Círculo"), cropShape == "circulo", () => StartCrop("circulo")),
            Choice(Linguagem.T("Livre"), cropShape == "livre", () => StartCrop("livre"))));
        if (cropShape == "livre")
            panel.Children.Add(Hint("Desenhe com o dedo ou o mouse em volta do que deve ficar. Solte para fechar o contorno; desenhe de novo para refazer."));
        else if (cropShape == "circulo")
        {
            panel.Children.Add(Hint("Arraste o círculo para mover e as alças quadradas para mudar o tamanho."));
            panel.Children.Add(Row(
                Choice(Linguagem.T("Círculo perfeito"), cropRatio == 1, () => { cropRatio = 1; cropArea = ImageComposition.LockedArea(cropWidth, cropHeight, 1); BuildComposition(); }),
                Choice(Linguagem.T("Oval"), cropRatio is null, () => { cropRatio = null; BuildComposition(); })));
        }
        else
        {
            panel.Children.Add(Hint("Arraste o quadro para mover e as alças quadradas dos cantos e dos lados para mudar o tamanho."));
            panel.Children.Add(Row(ImageComposition.CropRatios.Select(p => (UIElement)Choice(Linguagem.T(p.Label), cropRatio == p.Ratio, () =>
            {
                cropRatio = p.Ratio;
                if (p.Ratio is { } r) cropArea = ImageComposition.LockedArea(cropWidth, cropHeight, r);
                BuildComposition();
            })).ToArray()));
        }
        if (cropShape != "livre")
        {
            var header = Row(Title("Ajuste fino"));
            foreach (var p in new[] { 1, 10 }) header.Children.Add(Choice($"{p} px", cropStep == p, () => { cropStep = p; BuildComposition(); }));
            panel.Children.Add(header);
            string[] names = ["Esquerda", "Topo", "Direita", "Base"];
            for (var i = 0; i < 4; i++)
            {
                var edge = i;
                // O valor é quanto sai daquela borda; + tira mais.
                var sign = i < 2 ? 1 : -1;
                void Move(int s) { cropRatio = null; cropArea = ImageComposition.Nudge(cropArea, edge, s * cropStep, cropWidth, cropHeight); UpdateCropTexts(); DrawCrop(); }
                panel.Children.Add(Fine(names[i], "", () => Move(-sign), () => Move(sign), out cropValues[i]));
            }
            cropSizeText = Hint("");
            panel.Children.Add(cropSizeText);
        }
        cropApply = new Button { Content = Linguagem.T("Aplicar recorte"), Style = (Style)Application.Current.Resources["AccentButtonStyle"] };
        cropApply.Click += async (_, _) => await ApplyCrop();
        var cancel = new Button { Content = Linguagem.T("Cancelar") };
        cancel.Click += (_, _) => { cropShape = null; BuildComposition(); };
        panel.Children.Add(Row(cropApply, cancel));
        UpdateCropTexts();
    }

    private void UpdateCropTexts()
    {
        if (cropApply is not null) cropApply.IsEnabled = cropShape != "livre" || cropOutline.Count >= 3;
        if (cropShape is null or "livre" || cropValues[0] is null) return;
        double[] values = [cropArea.Esquerda, cropArea.Topo, cropWidth - cropArea.Direita, cropHeight - cropArea.Base];
        for (var i = 0; i < 4; i++) cropValues[i].Text = Linguagem.T("{0} px", $"{Math.Round(values[i])}");
        if (cropSizeText is not null)
            cropSizeText.Text = Linguagem.T("Fica com {0} × {1} px", $"{Math.Round(cropArea.Largura)}", $"{Math.Round(cropArea.Altura)}");
    }

    private Task ApplyCrop() => Work(async () =>
    {
        if (project is null || cropShape is null) return;
        var doc = project.Document;
        var (next, skipped) = cropShape switch
        {
            "retangulo" => (ImageComposition.CropRectangle(doc, cropArea, project.PhotoSize), 0),
            "circulo" => ImageComposition.CropEllipse(doc, cropArea, project.PhotoSize),
            _ => ImageComposition.CropFree(doc, [.. cropOutline], project.PhotoSize),
        };
        cropShape = null;
        await Change(next);
        if (skipped > 0) Status.Text = Linguagem.T("Recortado. {0} camada(s) já tinham máscara e ficaram com a delas.", $"{skipped}");
    });

    private void BuildSizeControls(StackPanel panel, int w, int h)
    {
        if (sizeTarget is not { } t || t == (w, h)) sizeTarget = null;
        var (tw, th) = sizeTarget ?? (w, h);
        panel.Children.Add(Title("Tamanho da imagem"));
        panel.Children.Add(Hint(Linguagem.T("Agora: {0} × {1} px. A foto fica inteira no centro e o que sobra vira fundo.", $"{w}", $"{h}")));
        panel.Children.Add(Row(ImageComposition.CanvasRatios.Select(p =>
        {
            var (nw, nh) = ImageComposition.SizeForRatio(w, h, p.Ratio);
            return (UIElement)Choice(p.Label, Math.Abs((double)w / h - p.Ratio) < 0.005, () => { if ((nw, nh) != (w, h)) _ = Resize(nw, nh); });
        }).ToArray()));
        panel.Children.Add(Row(ImageComposition.ReadySizes.Select(s =>
            (UIElement)Choice($"{s.Width} × {s.Height}", s == (w, h), () => { if (s != (w, h)) _ = Resize(s.Width, s.Height); })).ToArray()));
        var header = Row(Title("Ajuste fino"));
        foreach (var p in new[] { 1, 10, 100 }) header.Children.Add(Choice($"{p} px", sizeStep == p, () => { sizeStep = p; BuildComposition(); }));
        panel.Children.Add(header);
        void Target(int nw, int nh) { sizeTarget = (Math.Clamp(nw, 1, 16384), Math.Clamp(nh, 1, 16384)); BuildComposition(); }
        panel.Children.Add(Fine("Largura", Linguagem.T("{0} px", $"{tw}"), () => Target(tw - sizeStep, th), () => Target(tw + sizeStep, th), out _));
        panel.Children.Add(Fine("Altura", Linguagem.T("{0} px", $"{th}"), () => Target(tw, th - sizeStep), () => Target(tw, th + sizeStep), out _));
        if ((tw, th) != (w, h))
        {
            var apply = new Button { Content = Linguagem.T("Aplicar tamanho"), Style = (Style)Application.Current.Resources["AccentButtonStyle"] };
            apply.Click += async (_, _) => await Resize(tw, th);
            panel.Children.Add(apply);
        }
    }

    private Task Resize(int width, int height) => Work(async () =>
    {
        sizeTarget = null;
        await Change(ImageComposition.Fit(project!.Document, width, height, project.PhotoSize));
    });

    private void BuildBackgroundControls(StackPanel panel, ImageDocument doc)
    {
        var layer = ImageComposition.CurrentBackground(doc);
        var color = doc.Canvas.Fundo;
        var mode = layer is not null ? "foto" : color is not null ? "cor" : "transparente";
        var hasPhoto = ImageComposition.BasePhoto(doc) is not null;
        panel.Children.Add(Title("Fundo"));
        panel.Children.Add(Row(
            Choice(Linguagem.T("Transparente"), mode == "transparente", () => { if (mode != "transparente") _ = SetBackground(null); }),
            Choice(Linguagem.T("Cor"), mode == "cor", () => { if (mode != "cor") _ = SetBackground(color ?? "#ffffff"); }),
            Choice(Linguagem.T("A própria foto"), mode == "foto", () => { if (mode != "foto") _ = SetPhotoBackground("desfocada", 0.6); }, hasPhoto)));
        if (mode == "cor") BuildRainbow(panel, color ?? "#ffffff");
        if (mode != "foto") return;
        var (effect, intensity) = ImageComposition.ReadBackground(layer!) ?? ("desfocada", 0.6);
        panel.Children.Add(Hint("A foto preenche o fundo no formato escolhido, com um efeito."));
        panel.Children.Add(Row(ImageComposition.Effects.Select(e =>
            (UIElement)Choice(Linguagem.T(e.Label), e.Id == effect, () => { if (e.Id != effect) _ = SetPhotoBackground(e.Id, intensity); })).ToArray()));
        var label = Title("");
        void Label(double v) => label.Text = Linguagem.T("Intensidade · {0}%", $"{Math.Round(v * 100)}");
        Label(intensity);
        panel.Children.Add(label);
        var slider = new Slider { Minimum = 0, Maximum = 100, Value = Math.Round(intensity * 100), StepFrequency = 1 };
        AutomationProperties.SetName(slider, Linguagem.T("Intensidade"));
        slider.ValueChanged += (_, e) => Label(e.NewValue / 100);
        void Commit() { if (Math.Abs(slider.Value / 100 - intensity) > 1e-9) _ = SetPhotoBackground(effect, slider.Value / 100); }
        slider.AddHandler(PointerCaptureLostEvent, new PointerEventHandler((_, _) => Commit()), true);
        slider.KeyUp += (_, _) => Commit();
        var g = new Grid { ColumnSpacing = 6 };
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var less = new Button { Content = "−" };
        AutomationProperties.SetName(less, Linguagem.T("Diminuir") + " " + Linguagem.T("Intensidade"));
        less.Click += (_, _) => { slider.Value = Math.Max(0, slider.Value - 5); Commit(); };
        var more = new Button { Content = "+" };
        AutomationProperties.SetName(more, Linguagem.T("Aumentar") + " " + Linguagem.T("Intensidade"));
        more.Click += (_, _) => { slider.Value = Math.Min(100, slider.Value + 5); Commit(); };
        Grid.SetColumn(slider, 1); Grid.SetColumn(more, 2);
        g.Children.Add(less); g.Children.Add(slider); g.Children.Add(more);
        panel.Children.Add(g);
    }

    /// <summary>Escolhe a cor num arco-íris (tom) e numa barra de escuro a claro, com − e + para o ajuste fino.</summary>
    private void BuildRainbow(StackPanel panel, string initial)
    {
        var (hue, light) = ImageComposition.HueAndLight(initial);
        var swatch = new Ellipse { Width = 40, Height = 40, Stroke = White, StrokeThickness = 2, Fill = new SolidColorBrush(Parse(initial)) };
        AutomationProperties.SetName(swatch, Linguagem.T("Cor escolhida"));
        var row = Row(swatch);
        foreach (var (name, hex) in new[] { ("Branco", "#ffffff"), ("Preto", "#000000"), ("Cinza", "#808080") })
        {
            var content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
            content.Children.Add(new Ellipse { Width = 14, Height = 14, Fill = new SolidColorBrush(Parse(hex)), Stroke = new SolidColorBrush(Colors.Gray) });
            content.Children.Add(new TextBlock { Text = Linguagem.T(name) });
            var b = new Button { Content = content };
            AutomationProperties.SetName(b, Linguagem.T(name));
            b.Click += (_, _) => _ = SetBackground(hex);
            row.Children.Add(b);
        }
        panel.Children.Add(row);
        TextBlock? hueText = null, lightText = null;
        Border? lightBar = null;
        void Show()
        {
            swatch.Fill = new SolidColorBrush(Parse(ImageComposition.RainbowColor(hue, light)));
            if (hueText is not null) hueText.Text = $"{Math.Round(hue)}°";
            if (lightText is not null) lightText.Text = $"{Math.Round(light * 100)}";
            if (lightBar is not null) lightBar.Background = LightBrush(hue);
        }
        void Send()
        {
            var color = ImageComposition.RainbowColor(hue, light);
            if (!string.Equals(color, initial, StringComparison.OrdinalIgnoreCase)) _ = SetBackground(color);
        }
        panel.Children.Add(Title("Cor"));
        var rainbow = new LinearGradientBrush { StartPoint = new Point(0, 0), EndPoint = new Point(1, 0) };
        for (var i = 0; i <= 12; i++) rainbow.GradientStops.Add(new GradientStop { Color = Parse(ImageComposition.RainbowColor(i * 30, 0)), Offset = i / 12.0 });
        panel.Children.Add(ColorBar("Arco-íris: toque ou arraste para escolher a cor", rainbow, hue / 360, v => { hue = v * 360; Show(); }, Send, out _));
        panel.Children.Add(Fine("Tom", $"{Math.Round(hue)}°", () => { hue = (hue - 1 + 360) % 360; Show(); Send(); }, () => { hue = (hue + 1) % 360; Show(); Send(); }, out hueText));
        panel.Children.Add(Title("Claro ou escuro"));
        panel.Children.Add(ColorBar("Do escuro ao claro: toque ou arraste", LightBrush(hue), (light + 1) / 2, v => { light = v * 2 - 1; Show(); }, Send, out lightBar));
        panel.Children.Add(Fine("Luz", $"{Math.Round(light * 100)}", () => { light = Math.Max(-1, light - 0.02); Show(); Send(); },
            () => { light = Math.Min(1, light + 0.02); Show(); Send(); }, out lightText));
    }

    private static LinearGradientBrush LightBrush(double hue)
    {
        var b = new LinearGradientBrush { StartPoint = new Point(0, 0), EndPoint = new Point(1, 0) };
        b.GradientStops.Add(new GradientStop { Color = Colors.Black, Offset = 0 });
        b.GradientStops.Add(new GradientStop { Color = Parse(ImageComposition.RainbowColor(hue, 0)), Offset = 0.5 });
        b.GradientStops.Add(new GradientStop { Color = Colors.White, Offset = 1 });
        return b;
    }

    /// <summary>Uma barra de cores para tocar ou arrastar (valor de 0 a 1); aplica ao soltar.</summary>
    private static Grid ColorBar(string description, Brush fill, double value, Action<double> change, Action release, out Border bar)
    {
        var grid = new Grid { Height = 36 };
        bar = new Border { CornerRadius = new CornerRadius(8), Background = fill, BorderBrush = new SolidColorBrush(Color.FromArgb(128, 255, 255, 255)), BorderThickness = new Thickness(1) };
        var marker = new Rectangle { Width = 4, Fill = White, Stroke = new SolidColorBrush(Colors.Black), StrokeThickness = 1, HorizontalAlignment = HorizontalAlignment.Left, IsHitTestVisible = false };
        grid.Children.Add(bar);
        grid.Children.Add(marker);
        AutomationProperties.SetName(grid, Linguagem.T(description));
        var current = Math.Clamp(value, 0, 1);
        void Place() => marker.Margin = new Thickness(Math.Max(0, current * grid.ActualWidth - 2), 0, 0, 0);
        grid.SizeChanged += (_, _) => Place();
        double Read(PointerRoutedEventArgs e) => Math.Clamp(e.GetCurrentPoint(grid).Position.X / Math.Max(1, grid.ActualWidth), 0, 1);
        var pressed = false;
        grid.PointerPressed += (_, e) => { pressed = grid.CapturePointer(e.Pointer); current = Read(e); Place(); change(current); };
        grid.PointerMoved += (_, e) => { if (!pressed) return; current = Read(e); Place(); change(current); };
        grid.PointerReleased += (_, e) => { if (!pressed) return; pressed = false; grid.ReleasePointerCapture(e.Pointer); current = Read(e); Place(); change(current); release(); };
        grid.PointerCanceled += (_, _) => pressed = false;
        return grid;
    }

    private Task SetBackground(string? color) => Work(async () =>
    {
        var doc = ImageComposition.WithoutPhotoBackground(project!.Document);
        await Change(doc with { Canvas = doc.Canvas with { Fundo = color } });
    });

    private Task SetPhotoBackground(string effect, double intensity) => Work(async () =>
    {
        var doc = project!.Document;
        // Mantém o id da camada de fundo ao trocar o efeito (a seleção continua nela).
        var id = ImageComposition.CurrentBackground(doc)?.Id[ImageComposition.BackgroundPrefix.Length..] ?? Guid.NewGuid().ToString();
        await Change(ImageComposition.PhotoBackground(doc, effect, intensity, project.PhotoSize, id));
    });

    /* ------------------------------------------------------------------ quadro de recorte na prévia */

    /// <summary>Escala e origem da imagem dentro de <see cref="CropOverlay"/> (a prévia é Stretch=Uniform).</summary>
    private (double Scale, double X, double Y)? CropFrame()
    {
        if (project is null || Preview.ActualWidth <= 0) return null;
        var (w, h) = (project.Document.Canvas.Width, project.Document.Canvas.Height);
        var scale = Math.Min(Preview.ActualWidth / w, Preview.ActualHeight / h);
        var origin = Preview.TransformToVisual(CropOverlay).TransformPoint(new Point(0, 0));
        return (scale, origin.X + (Preview.ActualWidth - w * scale) / 2, origin.Y + (Preview.ActualHeight - h * scale) / 2);
    }

    private void PreviewSizeChanged(object sender, SizeChangedEventArgs e) => DrawCrop();

    private void DrawCrop()
    {
        CropOverlay.Children.Clear();
        CropOverlay.Visibility = cropShape is null ? Visibility.Collapsed : Visibility.Visible;
        if (cropShape is null || CropFrame() is not { } f) return;
        Point P(double x, double y) => new(f.X + x * f.Scale, f.Y + y * f.Scale);
        var a = cropArea;
        var screen = new Rect(P(a.Esquerda, a.Topo), P(a.Direita, a.Base));
        var shade = new GeometryGroup { FillRule = FillRule.EvenOdd };
        shade.Children.Add(new RectangleGeometry { Rect = new Rect(P(0, 0), P(cropWidth, cropHeight)) });
        if (cropShape == "circulo")
            shade.Children.Add(new EllipseGeometry { Center = new Point(screen.X + screen.Width / 2, screen.Y + screen.Height / 2), RadiusX = screen.Width / 2, RadiusY = screen.Height / 2 });
        else if (cropShape == "livre")
        {
            if (cropOutline.Count >= 3)
            {
                var figure = new PathFigure { StartPoint = P(cropOutline[0][0], cropOutline[0][1]), IsClosed = true };
                foreach (var q in cropOutline.Skip(1)) figure.Segments.Add(new LineSegment { Point = P(q[0], q[1]) });
                var path = new PathGeometry();
                path.Figures.Add(figure);
                shade.Children.Add(path);
            }
        }
        else shade.Children.Add(new RectangleGeometry { Rect = screen });
        CropOverlay.Children.Add(new Microsoft.UI.Xaml.Shapes.Path { Data = shade, Fill = Shade, IsHitTestVisible = false });
        if (cropShape == "livre")
        {
            if (cropOutline.Count >= 2)
            {
                var line = new Polyline { Stroke = White, StrokeThickness = 2, IsHitTestVisible = false };
                foreach (var q in cropOutline) line.Points.Add(P(q[0], q[1]));
                CropOverlay.Children.Add(line);
            }
            return;
        }
        Shape Outline(Shape s) { s.Width = screen.Width; s.Height = screen.Height; Canvas.SetLeft(s, screen.X); Canvas.SetTop(s, screen.Y); s.IsHitTestVisible = false; return s; }
        if (cropShape == "circulo")
        {
            CropOverlay.Children.Add(Outline(new Ellipse { Stroke = White, StrokeThickness = 2 }));
            CropOverlay.Children.Add(Outline(new Rectangle { Stroke = new SolidColorBrush(Color.FromArgb(115, 255, 255, 255)), StrokeThickness = 1 }));
        }
        else
        {
            CropOverlay.Children.Add(Outline(new Rectangle { Stroke = White, StrokeThickness = 2 }));
            for (var k = 1; k <= 2; k++)
            {
                var guide = new SolidColorBrush(Color.FromArgb(100, 255, 255, 255));
                var x = screen.X + screen.Width * k / 3;
                var y = screen.Y + screen.Height * k / 3;
                CropOverlay.Children.Add(new Line { X1 = x, X2 = x, Y1 = screen.Top, Y2 = screen.Bottom, Stroke = guide, IsHitTestVisible = false });
                CropOverlay.Children.Add(new Line { X1 = screen.Left, X2 = screen.Right, Y1 = y, Y2 = y, Stroke = guide, IsHitTestVisible = false });
            }
        }
        var handles = Handles(a);
        for (var i = 0; i < handles.Length; i++)
        {
            var size = i < 4 ? 14.0 : 10.5;
            var c = P(handles[i].X, handles[i].Y);
            var r = new Rectangle { Width = size, Height = size, Fill = White, Stroke = Dark, StrokeThickness = 1, IsHitTestVisible = false };
            Canvas.SetLeft(r, c.X - size / 2); Canvas.SetTop(r, c.Y - size / 2);
            CropOverlay.Children.Add(r);
        }
    }

    private static (string Name, double X, double Y)[] Handles(CropArea a) =>
    [
        ("no", a.Esquerda, a.Topo), ("ne", a.Direita, a.Topo), ("so", a.Esquerda, a.Base), ("se", a.Direita, a.Base),
        ("n", (a.Esquerda + a.Direita) / 2, a.Topo), ("s", (a.Esquerda + a.Direita) / 2, a.Base),
        ("o", a.Esquerda, (a.Topo + a.Base) / 2), ("l", a.Direita, (a.Topo + a.Base) / 2),
    ];

    private (double X, double Y)? CropPoint(PointerRoutedEventArgs e)
    {
        if (CropFrame() is not { } f) return null;
        var p = e.GetCurrentPoint(CropOverlay).Position;
        return (Math.Clamp((p.X - f.X) / f.Scale, 0, cropWidth), Math.Clamp((p.Y - f.Y) / f.Scale, 0, cropHeight));
    }

    private void CropPressed(object sender, PointerRoutedEventArgs e)
    {
        if (cropShape is null || busy || CropPoint(e) is not { } p || CropFrame() is not { } f) return;
        CropOverlay.CapturePointer(e.Pointer);
        if (cropShape == "livre")
        {
            cropDrawing = true;
            cropOutline.Clear();
            cropOutline.Add([p.X, p.Y]);
            DrawCrop();
            return;
        }
        var reach = 22 / f.Scale;
        var near = Handles(cropArea).Select(hd => (hd.Name, D: Math.Sqrt(Math.Pow(hd.X - p.X, 2) + Math.Pow(hd.Y - p.Y, 2)))).MinBy(x => x.D);
        cropHandle = near.D <= reach ? near.Name
            : p.X >= cropArea.Esquerda && p.X <= cropArea.Direita && p.Y >= cropArea.Topo && p.Y <= cropArea.Base ? "mover" : null;
        cropLast = p;
    }

    private void CropMoved(object sender, PointerRoutedEventArgs e)
    {
        if (CropPoint(e) is not { } p || CropFrame() is not { } f) return;
        if (cropDrawing)
        {
            var last = cropOutline[^1];
            if (Math.Sqrt(Math.Pow(p.X - last[0], 2) + Math.Pow(p.Y - last[1], 2)) >= 2 / f.Scale && cropOutline.Count < 1500)
            {
                cropOutline.Add([p.X, p.Y]);
                DrawCrop();
            }
            return;
        }
        if (cropHandle is null) return;
        cropArea = ImageComposition.DragHandle(cropArea, cropHandle, p.X - cropLast.X, p.Y - cropLast.Y, cropWidth, cropHeight, cropRatio);
        cropLast = p;
        UpdateCropTexts();
        DrawCrop();
    }

    private void CropReleased(object sender, PointerRoutedEventArgs e)
    {
        CropOverlay.ReleasePointerCaptures();
        cropHandle = null;
        if (cropDrawing) { cropDrawing = false; UpdateCropTexts(); DrawCrop(); }
    }
}
