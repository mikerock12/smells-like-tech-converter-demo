using System.Text.RegularExpressions;
using ImageMagick;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Navigation;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Desktop.Services;
using SmellsLikeTech.Converter.Engine.Image;
using Microsoft.Windows.Storage.Pickers;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// Estúdio de imagem no Windows: o mesmo documento .sltimage v2 do site e do Android (camadas de
/// foto, texto e forma, ajustes, curvas, HSL, máscaras, mistura, recorte e perspectiva). Os
/// controles aplicam sozinhos, com uma espera curta antes de redesenhar; arrastar na prévia move
/// a camada ou pinta a máscara.
/// </summary>
public sealed partial class ImagePage : Page
{
    private ImageProject? project;
    private readonly List<ImageDocument> undo = [];
    private readonly List<ImageDocument> redo = [];
    private bool busy;
    private bool loading;
    private string? selectedId;
    private readonly DispatcherQueueTimer timer;
    private readonly Dictionary<string, Slider> adjust = [];
    private readonly NumberBox[] perspective = new NumberBox[8];
    private readonly NumberBox[] maskBoxes = new NumberBox[4];
    private readonly ComboBox[] curves = new ComboBox[4];
    private readonly Slider[,] hsl = new Slider[8, 3];
    private (double X, double Y)? dragStart;
    private ImageLayer? dragOriginal;
    private readonly List<double[]> strokePoints = [];

    private static readonly (string Key, string Label, double Min, double Max, double Step)[] Adjustments =
    [
        ("exposicao", "Exposição (EV)", -4, 4, 0.05), ("brilho", "Brilho", -1, 1, 0.01), ("contraste", "Contraste", 0, 4, 0.01),
        ("realces", "Realces", -1, 1, 0.01), ("sombras", "Sombras", -1, 1, 0.01), ("brancos", "Brancos", -1, 1, 0.01), ("pretos", "Pretos", -1, 1, 0.01),
        ("gama", "Gama", 0.1, 10, 0.01), ("temperatura", "Temperatura", -1, 1, 0.01), ("matiz", "Matiz (verde ↔ magenta)", -1, 1, 0.01),
        ("saturacao", "Saturação", 0, 4, 0.01), ("vibrance", "Vibração", -1, 1, 0.01), ("vinheta", "Vinheta", -1, 1, 0.01),
        ("granulacao", "Granulação", 0, 1, 0.01), ("nitidez", "Nitidez", 0, 2, 0.01), ("desfoque", "Desfoque (px)", 0, 100, 0.5),
    ];
    private static readonly (string Id, string Label, double[][]? Points)[] CurvePresets =
    [
        ("linear", "Linear (sem curva)", null),
        ("contraste", "Contraste em S", [[0, 0], [0.25, 0.18], [0.75, 0.84], [1, 1]]),
        ("suave", "Contraste suave", [[0, 0], [0.25, 0.22], [0.75, 0.79], [1, 1]]),
        ("desbotado", "Desbotado (pretos lavados)", [[0, 0.12], [0.5, 0.52], [1, 0.94]]),
        ("clarear", "Clarear os meios-tons", [[0, 0], [0.5, 0.62], [1, 1]]),
        ("escurecer", "Escurecer os meios-tons", [[0, 0], [0.5, 0.4], [1, 1]]),
    ];
    private static readonly string[] HslNames = ["Vermelho", "Laranja", "Amarelo", "Verde", "Aqua", "Azul", "Roxo", "Magenta"];
    private static readonly string[] BlendLabels = ["Normal", "Multiplicar", "Tela", "Sobrepor", "Escurecer", "Clarear", "Subexposição de cor", "Superexposição de cor",
        "Luz direta", "Luz suave", "Diferença", "Exclusão", "Matiz", "Saturação", "Cor", "Luminosidade"];
    private static readonly string[] ShapeLabels = ["Retângulo", "Elipse", "Linha", "Seta", "Polígono"];

    public ImagePage()
    {
        InitializeComponent();
        timer = DispatcherQueue.GetForCurrentThread().CreateTimer();
        timer.Interval = TimeSpan.FromMilliseconds(300);
        timer.IsRepeating = false;
        timer.Tick += async (_, _) => await Commit();
        BuildControls();
    }

    private string? lastExportedImagePath;

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        var handoff = Services.PlayerHandoffService.Take("image-editor");
        if (handoff is not null && !string.IsNullOrWhiteSpace(handoff.FilePath))
            await Work(() => OpenPathAsync(handoff.FilePath));
        else if (e.Parameter is Windows.Storage.StorageFile { Path.Length: > 0 } fromPlayer)
            await Work(() => OpenPathAsync(fromPlayer.Path));
        else if (e.Parameter is string docId && !string.IsNullOrWhiteSpace(docId))
        {
            var dir = Path.Combine(App.Services.Paths.Root, "imagem", docId);
            if (File.Exists(Path.Combine(dir, "manifest.json")))
            {
                await Work(async () =>
                {
                    project = await Task.Run(() => ImageProject.OpenFromDirectory(dir));
                    undo.Clear();
                    redo.Clear();
                    selectedId = project.Document.Layers.LastOrDefault()?.Id;
                    await Refresh();
                });
            }
        }
    }

    private void BuildControls()
    {
        BlendMode.ItemsSource = BlendLabels;
        AddShape.ItemsSource = ShapeLabels;
        ShapeKind.ItemsSource = ShapeLabels;
        TextFont.ItemsSource = new[] { "Sem serifa", "Com serifa", "Monoespaçada", "Título (pesada)" };
        TextAlign.ItemsSource = new[] { "Esquerda", "Centro", "Direita" };
        MaskKind.ItemsSource = new[] { "Nenhuma", "Gradiente linear", "Gradiente radial", "Pincel" };
        RetouchList.ItemsSource = ImageRetouch.Retouches.Select(r => (r.Grupo == "rosto" ? "Rosto · " : "Maquiagem · ") + r.Rotulo).ToArray();
        MakeupList.ItemsSource = ImageRetouch.Makeups.Select(m => m.Rotulo).ToArray();
        foreach (var (key, label, min, max, step) in Adjustments)
        {
            var s = new Slider { Header = Linguagem.T(label), Minimum = min, Maximum = max, StepFrequency = step };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(s, label);
            Controls.SliderValue.InHeader(s);
            adjust[key] = s;
            AdjustPanel.Children.Add(s);
        }
        string[] corners = ["Sup. esq.", "Sup. dir.", "Inf. dir.", "Inf. esq."];
        PerspectiveGrid.ColumnDefinitions.Add(new ColumnDefinition());
        PerspectiveGrid.ColumnDefinitions.Add(new ColumnDefinition());
        for (var i = 0; i < 8; i++)
        {
            var box = new NumberBox { Header = $"{corners[i / 2]} {(i % 2 == 0 ? "X" : "Y")}", Minimum = -32768, Maximum = 32768, Value = 0, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact };
            if (i % 2 == 0) PerspectiveGrid.RowDefinitions.Add(new RowDefinition());
            Grid.SetRow(box, i / 2);
            Grid.SetColumn(box, i % 2);
            perspective[i] = box;
            PerspectiveGrid.Children.Add(box);
        }
        MaskGrid.ColumnDefinitions.Add(new ColumnDefinition());
        MaskGrid.ColumnDefinitions.Add(new ColumnDefinition());
        MaskGrid.RowDefinitions.Add(new RowDefinition());
        MaskGrid.RowDefinitions.Add(new RowDefinition());
        for (var i = 0; i < 4; i++)
        {
            var box = new NumberBox { Minimum = -65536, Maximum = 65536, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact };
            Grid.SetRow(box, i / 2);
            Grid.SetColumn(box, i % 2);
            maskBoxes[i] = box;
            MaskGrid.Children.Add(box);
        }
        string[] channels = ["Todos os canais", "Canal R", "Canal G", "Canal B"];
        for (var i = 0; i < 4; i++)
        {
            curves[i] = new ComboBox { Header = channels[i], HorizontalAlignment = HorizontalAlignment.Stretch, ItemsSource = CurvePresets.Select(p => p.Label).Append("Personalizada").ToArray() };
            CurvesPanel.Children.Add(curves[i]);
        }
        for (var i = 0; i < 8; i++)
        {
            HslPanel.Children.Add(new TextBlock { Text = HslNames[i], Style = (Style)Application.Current.Resources["BodyStrongTextBlockStyle"] });
            string[] parts = ["Matiz", "Saturação", "Luminância"];
            for (var k = 0; k < 3; k++)
            {
                var s = new Slider { Header = parts[k], Minimum = k == 0 ? -180 : -1, Maximum = k == 0 ? 180 : 1, StepFrequency = k == 0 ? 1 : 0.01 };
                Controls.SliderValue.InHeader(s, k == 0 ? v => $"{v:0}°" : Controls.SliderValue.Percent);
                hsl[i, k] = s;
                HslPanel.Children.Add(s);
            }
        }
        Controls.SliderValue.InHeader(EraserSize, v => $"{v:0} px");
        Controls.SliderValue.InHeader(OpacitySlider, Controls.SliderValue.Percent);
        Controls.SliderValue.InHeader(LayerScale, Controls.SliderValue.Percent);
        Controls.SliderValue.InHeader(Angle, v => $"{v:0}°");
        Controls.SliderValue.InHeader(LineHeight);
        Controls.SliderValue.InHeader(MaskSoftness, Controls.SliderValue.Percent);
        Controls.SliderValue.InHeader(BrushSize, v => $"{v:0} px");
        Controls.SliderValue.InHeader(BrushHardness, Controls.SliderValue.Percent);
        BrushTool.Checked += (_, _) => RemoveTool.IsChecked = false;
        RemoveTool.Checked += (_, _) => BrushTool.IsChecked = false;
        // Toda mudança no painel agenda a aplicação na camada.
        foreach (var s in adjust.Values) s.ValueChanged += (_, _) => Schedule();
        foreach (var b in perspective.Concat(maskBoxes)) b.ValueChanged += (_, _) => Schedule();
        foreach (var c in curves) c.SelectionChanged += (_, _) => Schedule();
        foreach (var s in hsl) s.ValueChanged += (_, _) => Schedule();
        foreach (var s in new[] { OpacitySlider, LayerScale, Angle, LineHeight, MaskSoftness }) s.ValueChanged += (_, _) => Schedule();
        foreach (var b in new[] { PositionX, PositionY, TextSize, OutlineWidth, ShadowX, ShadowY, ShadowBlur, ShapeWidth, ShapeHeight, ShapeRadius, ShapeSides, StrokeWidth }) b.ValueChanged += (_, _) => Schedule();
        foreach (var c in new[] { VisibleLayer, LockedLayer, ClipLayer, TextBold, TextItalic, OutlineOn, ShadowOn, FillOn, StrokeOn, HslOn, MaskInverted })
        { c.Checked += (_, _) => Schedule(); c.Unchecked += (_, _) => Schedule(); }
        foreach (var c in new[] { BlendMode, TextFont, TextAlign, ShapeKind }) c.SelectionChanged += (_, _) => Schedule();
        MaskKind.SelectionChanged += (_, _) => { if (!loading) { ShowMaskFields(MaskKind.SelectedIndex, null); Schedule(); } };
        foreach (var t in new[] { LayerName, Words, TextColor, OutlineColor, ShadowColor, FillColor, StrokeColor }) t.TextChanged += (_, _) => Schedule();
    }

    private void Schedule()
    {
        if (loading || project is null || CurrentLayer() is null) return;
        timer.Stop();
        timer.Start();
    }

    private int CurrentIndex() => project is null || selectedId is null ? -1 : Array.FindIndex(project.Document.Layers, c => c.Id == selectedId);
    private ImageLayer? CurrentLayer() => CurrentIndex() is var i and >= 0 ? project!.Document.Layers[i] : null;

    private async Task Work(Func<Task> action)
    {
        if (busy) return;
        busy = true;
        Toolbar.IsEnabled = Inspector.IsEnabled = CompositionGroup.IsEnabled = false;
        Status.Text = Linguagem.T("Processando…");
        try { await action(); if (Status.Text == Linguagem.T("Processando…")) Status.Text = ""; }
        catch (Exception e) { Status.Text = Linguagem.Andamento(e.Message); }
        finally
        {
            busy = false;
            Toolbar.IsEnabled = true;
            var open = project != null;
            SaveButton.IsEnabled = ExportButton.IsEnabled = AddTextButton.IsEnabled = AddShape.IsEnabled = RotateButton.IsEnabled = CompositionGroup.IsEnabled = open;
            var layer = CurrentLayer();
            Inspector.IsEnabled = UpButton.IsEnabled = DownButton.IsEnabled = DuplicateButton.IsEnabled = DeleteButton.IsEnabled = BrushTool.IsEnabled = layer is not null;
            RemoveTool.IsEnabled = layer?.Tipo == "foto";
            if (!RemoveTool.IsEnabled) RemoveTool.IsChecked = false;
            UndoButton.IsEnabled = undo.Count > 0;
            RedoButton.IsEnabled = redo.Count > 0;
        }
    }

    private async Task Refresh()
    {
        var p = project!;
        var layers = p.Document.Layers;
        loading = true;
        Layers.ItemsSource = layers.Reverse().Select(c => (c.Recorte ? "↳ " : "") + c.Nome + (c.Visivel ? "" : " (oculta)") + (c.Bloqueada ? " 🔒" : "")).ToArray();
        var index = CurrentIndex();
        Layers.SelectedIndex = index < 0 ? -1 : layers.Length - 1 - index;
        loading = false;
        if (index >= 0) LoadLayer(layers[index]);
        BuildComposition();
        var data = await Task.Run(() => p.Render(MagickFormat.Png));
        using var stream = new MemoryStream(data).AsRandomAccessStream();
        var bmp = new BitmapImage();
        await bmp.SetSourceAsync(stream);
        Preview.Source = bmp;
        EmptyText.Visibility = Visibility.Collapsed;
        var snapshot = p;
        var targetDir = Path.Combine(App.Services.Paths.Root, "imagem", snapshot.Document.DocumentId);
        _ = Task.Run(() =>
        {
            try
            {
                snapshot.SaveToDirectory(targetDir);
                App.Services.CloudSync.NotifyProjectSaved();
            }
            catch { }
        });
    }

    private static void Remember(List<ImageDocument> stack, ImageDocument doc)
    {
        if (stack.Count >= 80) stack.RemoveAt(0);
        stack.Add(doc);
    }

    private async Task Change(ImageDocument next)
    {
        var old = project!.Document;
        project.Apply(next);
        Remember(undo, old);
        redo.Clear();
        await Refresh();
    }

    private Task ChangeLayers(ImageLayer[] layers) => Change(project!.Document with { Layers = layers });

    /* ------------------------------------------------------------------ painel ↔ camada */

    private static string Hex(TextBox box, string fallback) =>
        Regex.IsMatch(box.Text.Trim(), @"\A#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?\z") ? box.Text.Trim() : fallback;
    private static double Num(NumberBox box, double fallback) => double.IsFinite(box.Value) ? box.Value : fallback;

    private static double[][] Polygon(int sides) => Enumerable.Range(0, sides).Select(i =>
    {
        var a = -Math.PI / 2 + i * 2 * Math.PI / sides;
        return new[] { 0.5 + 0.5 * Math.Cos(a), 0.5 + 0.5 * Math.Sin(a) };
    }).ToArray();

    private void LoadLayer(ImageLayer c)
    {
        loading = true;
        try
        {
            LayerName.Text = c.Nome;
            VisibleLayer.IsChecked = c.Visivel;
            LockedLayer.IsChecked = c.Bloqueada;
            OpacitySlider.Value = c.Opacidade;
            BlendMode.SelectedIndex = Array.IndexOf(ImageProject.Blends, c.Mistura);
            ClipLayer.IsChecked = c.Recorte;
            PositionX.Value = c.X; PositionY.Value = c.Y; LayerScale.Value = c.Escala; Angle.Value = c.Angulo;
            for (var i = 0; i < 8; i++) perspective[i].Value = c.Perspectiva?[i] ?? 0;
            TextGroup.Visibility = c.Tipo == "texto" ? Visibility.Visible : Visibility.Collapsed;
            ShapeGroup.Visibility = c.Tipo == "forma" ? Visibility.Visible : Visibility.Collapsed;
            RetouchGroup.Visibility = c.Tipo == "foto" ? Visibility.Visible : Visibility.Collapsed;
            if (c.Tipo == "texto")
            {
                Words.Text = c.Texto ?? ""; TextColor.Text = c.Cor; TextSize.Value = c.Tamanho;
                TextFont.SelectedIndex = Array.IndexOf(ImageProject.Fonts, c.Fonte); TextAlign.SelectedIndex = Array.IndexOf(ImageProject.Alignments, c.Alinhamento);
                LineHeight.Value = c.Entrelinha; TextBold.IsChecked = c.Negrito; TextItalic.IsChecked = c.Italico;
                OutlineOn.IsChecked = c.Contorno is not null; OutlineColor.Text = c.Contorno?.Cor ?? "#000000"; OutlineWidth.Value = c.Contorno?.Largura ?? 3;
                ShadowOn.IsChecked = c.Sombra is not null; ShadowColor.Text = c.Sombra?.Cor ?? "#000000";
                ShadowX.Value = c.Sombra?.X ?? 4; ShadowY.Value = c.Sombra?.Y ?? 4; ShadowBlur.Value = c.Sombra?.Desfoque ?? 6;
            }
            if (c.Forma is { } f)
            {
                ShapeKind.SelectedIndex = Array.IndexOf(ImageProject.Shapes, f.Tipo);
                ShapeWidth.Value = f.Largura; ShapeHeight.Value = f.Altura; ShapeRadius.Value = f.Raio; ShapeSides.Value = f.Pontos?.Length ?? 5;
                FillOn.IsChecked = f.Preenchimento is not null; FillColor.Text = f.Preenchimento ?? "#ff7a00";
                StrokeOn.IsChecked = f.Traco is not null; StrokeColor.Text = f.Traco?.Cor ?? "#ffffff"; StrokeWidth.Value = f.Traco?.Largura ?? 4;
            }
            var a = c.Ajustes;
            var values = new Dictionary<string, double>
            {
                ["exposicao"] = a.Exposicao, ["brilho"] = a.Brilho, ["contraste"] = a.Contraste, ["realces"] = a.Realces, ["sombras"] = a.Sombras,
                ["brancos"] = a.Brancos, ["pretos"] = a.Pretos, ["gama"] = a.Gama, ["temperatura"] = a.Temperatura, ["matiz"] = a.Matiz,
                ["saturacao"] = a.Saturacao, ["vibrance"] = a.Vibrance, ["vinheta"] = a.Vinheta, ["granulacao"] = a.Granulacao, ["nitidez"] = a.Nitidez, ["desfoque"] = a.Desfoque,
            };
            foreach (var (k, s) in adjust) s.Value = values[k];
            double[][]?[] cs = [a.Curvas?.Rgb, a.Curvas?.R, a.Curvas?.G, a.Curvas?.B];
            for (var i = 0; i < 4; i++)
            {
                var found = Array.FindIndex(CurvePresets, p => SameCurve(p.Points, cs[i]));
                curves[i].SelectedIndex = found >= 0 ? found : CurvePresets.Length;
            }
            HslOn.IsChecked = a.Hsl is not null;
            for (var i = 0; i < 8; i++)
            {
                hsl[i, 0].Value = a.Hsl?[i].H ?? 0; hsl[i, 1].Value = a.Hsl?[i].S ?? 0; hsl[i, 2].Value = a.Hsl?[i].L ?? 0;
            }
            var mask = c.Mascara;
            MaskKind.SelectedIndex = mask?.Tipo switch { "linear" => 1, "radial" => 2, "pincel" => 3, _ => 0 };
            MaskInverted.IsChecked = mask?.Invertida ?? false;
            MaskSoftness.Value = mask?.Suavidade ?? 0.5;
            ShowMaskFields(MaskKind.SelectedIndex, mask);
        }
        finally { loading = false; }
    }

    private static bool SameCurve(double[][]? a, double[][]? b) =>
        a is null ? b is null : b is not null && a.Length == b.Length && a.Zip(b).All(p => p.First[0] == p.Second[0] && p.First[1] == p.Second[1]);

    private void ShowMaskFields(int kind, ImageMask? m)
    {
        var doc = project!.Document.Canvas;
        string[] headers = kind == 1 ? ["Início X", "Início Y", "Fim X", "Fim Y"] : ["Centro X", "Centro Y", "Raio horizontal", "Raio vertical"];
        double[] values = kind == 1
            ? [m?.X0 ?? 0, m?.Y0 ?? doc.Height / 2.0, m?.X1 ?? doc.Width, m?.Y1 ?? doc.Height / 2.0]
            : [m?.Cx ?? doc.Width / 2.0, m?.Cy ?? doc.Height / 2.0, m?.Rx ?? doc.Width / 3.0, m?.Ry ?? doc.Height / 3.0];
        var was = loading;
        loading = true;
        for (var i = 0; i < 4; i++)
        {
            maskBoxes[i].Header = headers[i];
            maskBoxes[i].Value = values[i];
            maskBoxes[i].Visibility = kind is 1 or 2 ? Visibility.Visible : Visibility.Collapsed;
        }
        MaskSoftness.Visibility = kind == 2 ? Visibility.Visible : Visibility.Collapsed;
        loading = was;
    }

    private ImageLayer BuildLayer(ImageLayer c)
    {
        var p = perspective.Select(b => Num(b, 0)).ToArray();
        var adj = new ImageAdjust
        {
            Exposicao = adjust["exposicao"].Value, Brilho = adjust["brilho"].Value, Contraste = adjust["contraste"].Value, Realces = adjust["realces"].Value,
            Sombras = adjust["sombras"].Value, Brancos = adjust["brancos"].Value, Pretos = adjust["pretos"].Value, Gama = adjust["gama"].Value,
            Temperatura = adjust["temperatura"].Value, Matiz = adjust["matiz"].Value, Saturacao = adjust["saturacao"].Value, Vibrance = adjust["vibrance"].Value,
            Vinheta = adjust["vinheta"].Value, Granulacao = adjust["granulacao"].Value, Nitidez = adjust["nitidez"].Value, Desfoque = adjust["desfoque"].Value,
        };
        double[][]? Curve(int i, double[][]? current) => curves[i].SelectedIndex is var k && k >= 0 && k < CurvePresets.Length ? CurvePresets[k].Points : current;
        var cur = c.Ajustes.Curvas;
        var newCurves = new ImageCurves(Curve(0, cur?.Rgb), Curve(1, cur?.R), Curve(2, cur?.G), Curve(3, cur?.B));
        adj = adj with
        {
            Curvas = newCurves.Rgb is null && newCurves.R is null && newCurves.G is null && newCurves.B is null ? null : newCurves,
            Hsl = HslOn.IsChecked == true ? Enumerable.Range(0, 8).Select(i => new ImageHslBand(hsl[i, 0].Value, hsl[i, 1].Value, hsl[i, 2].Value)).ToArray() : null,
        };
        var canvas = project!.Document.Canvas;
        ImageMask? mask = MaskKind.SelectedIndex switch
        {
            1 => new ImageMask("linear", MaskInverted.IsChecked == true) { X0 = Num(maskBoxes[0], 0), Y0 = Num(maskBoxes[1], 0), X1 = Num(maskBoxes[2], canvas.Width), Y1 = Num(maskBoxes[3], 0) },
            2 => new ImageMask("radial", MaskInverted.IsChecked == true) { Cx = Num(maskBoxes[0], 0), Cy = Num(maskBoxes[1], 0), Rx = Math.Max(1, Num(maskBoxes[2], 1)), Ry = Math.Max(1, Num(maskBoxes[3], 1)), Suavidade = MaskSoftness.Value },
            3 => new ImageMask("pincel", MaskInverted.IsChecked == true) { Tracos = c.Mascara?.Tipo == "pincel" ? c.Mascara.Tracos : [] },
            _ => null,
        };
        var next = c with
        {
            Nome = LayerName.Text.Length > 0 ? LayerName.Text : c.Nome, Visivel = VisibleLayer.IsChecked == true, Bloqueada = LockedLayer.IsChecked == true,
            Opacidade = OpacitySlider.Value, Mistura = BlendMode.SelectedIndex >= 0 ? ImageProject.Blends[BlendMode.SelectedIndex] : "normal",
            Recorte = ClipLayer.IsChecked == true, X = Num(PositionX, c.X), Y = Num(PositionY, c.Y), Escala = Math.Clamp(LayerScale.Value, 0.01, 16),
            Angulo = Angle.Value, Perspectiva = p.All(v => v == 0) ? null : p, Ajustes = adj, Mascara = mask,
        };
        if (c.Tipo == "texto")
            next = next with
            {
                Texto = Words.Text, Cor = Hex(TextColor, c.Cor), Tamanho = Num(TextSize, c.Tamanho),
                Fonte = TextFont.SelectedIndex >= 0 ? ImageProject.Fonts[TextFont.SelectedIndex] : c.Fonte,
                Alinhamento = TextAlign.SelectedIndex >= 0 ? ImageProject.Alignments[TextAlign.SelectedIndex] : c.Alinhamento,
                Entrelinha = LineHeight.Value, Negrito = TextBold.IsChecked == true, Italico = TextItalic.IsChecked == true,
                Contorno = OutlineOn.IsChecked == true ? new ImageStroke(Hex(OutlineColor, "#000000"), Num(OutlineWidth, 3)) : null,
                Sombra = ShadowOn.IsChecked == true ? new ImageShadow(Hex(ShadowColor, "#000000"), Num(ShadowX, 4), Num(ShadowY, 4), Num(ShadowBlur, 6)) : null,
            };
        if (c.Tipo == "forma" && c.Forma is { } f)
        {
            var kind = ShapeKind.SelectedIndex >= 0 ? ImageProject.Shapes[ShapeKind.SelectedIndex] : f.Tipo;
            var sides = (int)Math.Clamp(Num(ShapeSides, 5), 3, 64);
            next = next with
            {
                Forma = f with
                {
                    Tipo = kind, Largura = Num(ShapeWidth, f.Largura), Altura = Num(ShapeHeight, f.Altura), Raio = Num(ShapeRadius, f.Raio),
                    Pontos = kind == "poligono" ? (f.Pontos?.Length == sides ? f.Pontos : Polygon(sides)) : null,
                    Preenchimento = FillOn.IsChecked == true ? Hex(FillColor, "#ff7a00") : null,
                    Traco = StrokeOn.IsChecked == true ? new ImageStroke(Hex(StrokeColor, "#ffffff"), Num(StrokeWidth, 4)) : null,
                },
            };
        }
        return next;
    }

    private Task Commit() => Work(async () =>
    {
        var i = CurrentIndex();
        if (i < 0) return;
        var layers = project!.Document.Layers.ToArray();
        var next = BuildLayer(layers[i]);
        if (System.Text.Json.JsonSerializer.Serialize(next) == System.Text.Json.JsonSerializer.Serialize(layers[i])) return;
        layers[i] = next;
        await ChangeLayers(layers);
    });

    /* ------------------------------------------------------------------ barra */

    private async void OpenClick(object sender, RoutedEventArgs e) => await Work(async () =>
    {
        var picker = new FileOpenPicker(App.MainWindow!.AppWindow.Id) { FileTypeFilter = { ".png", ".jpg", ".jpeg", ".webp", ".jxl", ".sltimage" } };
        var path = (await picker.PickSingleFileAsync())?.Path;
        if (path is null) return;
        await OpenPathAsync(path);
    });

    private async Task OpenPathAsync(string path)
    {
        if (Path.GetExtension(path).Equals(".sltimage", StringComparison.OrdinalIgnoreCase))
        {
            if (project != null && await new ContentDialog { XamlRoot = XamlRoot, Title = Linguagem.T("Abrir outro projeto?"),
                Content = Linguagem.T("Salve o projeto atual para guardar suas alterações."), PrimaryButtonText = Linguagem.T("Abrir outro"), CloseButtonText = Linguagem.T("Voltar") }.ShowAsync() != ContentDialogResult.Primary) return;
            project = await Task.Run(() => { using var f = File.OpenRead(path); return ImageProject.Open(f); });
            undo.Clear();
            redo.Clear();
        }
        else
        {
            if (new FileInfo(path).Length > 64L * 1024 * 1024) throw new IOException("O limite por foto é de 64 MiB.");
            var bytes = await File.ReadAllBytesAsync(path);
            var name = Path.GetFileName(path);
            if (project == null) project = await Task.Run(() => ImageProject.FromPhoto(name, bytes));
            else
            {
                var old = project.Document;
                await Task.Run(() => project.AddPhoto(name, bytes));
                Remember(undo, old);
                redo.Clear();
            }
        }
        selectedId = project.Document.Layers.LastOrDefault()?.Id;
        await Refresh();
    }

    private async Task AddLayer(ImageLayer c)
    {
        var doc = project!.Document;
        var w = c.Forma?.Largura ?? 160;
        var h = c.Forma?.Altura ?? 40;
        var centered = c with { X = Math.Round(doc.Canvas.Width / 2.0 - w / 2), Y = Math.Round(doc.Canvas.Height / 2.0 - h / 2) };
        selectedId = centered.Id;
        await ChangeLayers([.. doc.Layers, centered]);
    }

    private async void AddText(object sender, RoutedEventArgs e) => await Work(() => AddLayer(new ImageLayer("texto", "Texto") { Texto = "Texto" }));

    private async void AddShapeChanged(object sender, SelectionChangedEventArgs e)
    {
        if (AddShape.SelectedIndex < 0 || project is null) return;
        var kind = ImageProject.Shapes[AddShape.SelectedIndex];
        AddShape.SelectedIndex = -1;
        await Work(() => AddLayer(new ImageLayer("forma", ShapeLabels[Array.IndexOf(ImageProject.Shapes, kind)])
        {
            Forma = new ImageShape(kind, 200, kind is "linha" or "seta" ? 0 : 120) { Preenchimento = "#ff7a00", Pontos = kind == "poligono" ? Polygon(5) : null },
        }));
    }

    private async void LayerChanged(object sender, SelectionChangedEventArgs e)
    {
        if (loading || project == null || Layers.SelectedIndex < 0) return;
        if (timer.IsRunning) { timer.Stop(); await Commit(); }
        var layers = project.Document.Layers;
        var c = layers[layers.Length - 1 - Layers.SelectedIndex];
        selectedId = c.Id;
        LoadLayer(c);
        Inspector.IsEnabled = UpButton.IsEnabled = DownButton.IsEnabled = DuplicateButton.IsEnabled = DeleteButton.IsEnabled = BrushTool.IsEnabled = true;
        RemoveTool.IsEnabled = c.Tipo == "foto";
        if (!RemoveTool.IsEnabled) RemoveTool.IsChecked = false;
    }

    private Task Move(int step) => Work(async () =>
    {
        var i = CurrentIndex();
        var layers = project!.Document.Layers.ToArray();
        var next = i + step;
        if (i < 0 || next < 0 || next >= layers.Length) return;
        (layers[i], layers[next]) = (layers[next], layers[i]);
        await ChangeLayers(layers);
    });
    private async void MoveUp(object sender, RoutedEventArgs e) => await Move(1);
    private async void MoveDown(object sender, RoutedEventArgs e) => await Move(-1);

    private async void DuplicateClick(object sender, RoutedEventArgs e) => await Work(async () =>
    {
        var i = CurrentIndex();
        if (i < 0 || project!.Document.Layers.Length >= 64) return;
        var c = project.Document.Layers[i];
        var copy = c with { Id = Guid.NewGuid().ToString(), Nome = c.Nome + " (cópia)", X = c.X + 20, Y = c.Y + 20 };
        var list = project.Document.Layers.ToList();
        list.Insert(i + 1, copy);
        selectedId = copy.Id;
        await ChangeLayers([.. list]);
    });

    private async void DeleteClick(object sender, RoutedEventArgs e) => await Work(async () =>
    {
        var i = CurrentIndex();
        if (i < 0) return;
        selectedId = null;
        await ChangeLayers(project!.Document.Layers.Where((_, k) => k != i).ToArray());
    });

    /// <summary>Põe as camadas do retoque logo acima da foto e deixa o pincel pronto para revelar o efeito.</summary>
    private Task Retouch(Func<ImageLayer, ImageFrame, ImageLayer[]> make) => Work(async () =>
    {
        var i = CurrentIndex();
        if (i < 0 || project!.Document.Layers[i].Tipo != "foto") return;
        var novas = make(project.Document.Layers[i], project.Document.Canvas);
        if (project.Document.Layers.Length + novas.Length > 64) { Status.Text = Linguagem.T("O limite é de 64 camadas."); return; }
        var list = project.Document.Layers.ToList();
        list.InsertRange(i + 1, novas);
        selectedId = novas[^1].Id;
        BrushReveal.IsOn = true;
        BrushTool.IsChecked = true;
        await ChangeLayers([.. list]);
        Status.Text = Linguagem.T("Pinte na prévia onde quer o efeito.");
    });

    private async void RemoveBackgroundClick(object sender, RoutedEventArgs e) => await Work(async () =>
    {
        var c = CurrentLayer();
        if (c is not { Tipo: "foto" }) return;
        var oldDoc = project!.Document;
        Status.Text = Linguagem.T("Removendo o fundo…");
        var (rgba, w, h) = project.PhotoPixels(c.Id);
        await SmellsLikeTech.Converter.Engine.Studio.BackgroundRemover.RemoveRgbaAsync(rgba, w, h, CancellationToken.None);
        project.ReplacePhoto(c.Id, rgba, w, h, keepOriginalBelow: true);
        Remember(undo, oldDoc);
        redo.Clear();
        await Refresh();
        Status.Text = Linguagem.T("Fundo removido. A foto original ficou oculta logo abaixo.");
    });

    private async void RetouchChosen(object sender, SelectionChangedEventArgs e)
    {
        if (RetouchList.SelectedIndex < 0) return;
        var r = ImageRetouch.Retouches[RetouchList.SelectedIndex];
        RetouchList.SelectedIndex = -1;
        await Retouch((photo, canvas) => [ImageRetouch.LayerFor(r.Id, photo, canvas, Guid.NewGuid().ToString())]);
    }

    private async void MakeupChosen(object sender, SelectionChangedEventArgs e)
    {
        if (MakeupList.SelectedIndex < 0) return;
        var m = ImageRetouch.Makeups[MakeupList.SelectedIndex];
        MakeupList.SelectedIndex = -1;
        await Retouch((photo, canvas) => ImageRetouch.MakeupLayers(m.Id, photo, canvas, m.Itens.Select(_ => Guid.NewGuid().ToString()).ToArray()));
    }

    private async void RotateCanvas(object sender, RoutedEventArgs e) => await Work(async () =>
    {
        var old = project!.Document;
        project.RotateCanvas90();
        project.Apply(ImageComposition.Cover(project.Document, project.PhotoSize));
        Remember(undo, old);
        redo.Clear();
        await Refresh();
    });

    private async void ResetPerspective(object sender, RoutedEventArgs e)
    {
        loading = true;
        foreach (var b in perspective) b.Value = 0;
        loading = false;
        await Commit();
    }

    private async void ResetAdjustments(object sender, RoutedEventArgs e)
    {
        var c = CurrentLayer();
        if (c is null) return;
        LoadLayer(c with { Ajustes = new ImageAdjust() });
        await Commit();
    }

    private async void UndoStroke(object sender, RoutedEventArgs e) => await EditStrokes(t => t.Take(Math.Max(0, t.Length - 1)).ToArray());
    private async void ClearStrokes(object sender, RoutedEventArgs e) => await EditStrokes(_ => []);
    private Task EditStrokes(Func<ImageBrushStroke[], ImageBrushStroke[]> edit) => Work(async () =>
    {
        var i = CurrentIndex();
        if (i < 0 || project!.Document.Layers[i].Mascara is not { Tipo: "pincel" } m) return;
        var layers = project.Document.Layers.ToArray();
        layers[i] = layers[i] with { Mascara = m with { Tracos = edit(m.Tracos!) } };
        await ChangeLayers(layers);
    });

    private Task History(List<ImageDocument> from, List<ImageDocument> to) => Work(async () =>
    {
        if (from.Count == 0) return;
        Remember(to, project!.Document);
        project.Apply(from[^1]);
        from.RemoveAt(from.Count - 1);
        if (CurrentIndex() < 0) selectedId = project.Document.Layers.LastOrDefault()?.Id;
        await Refresh();
    });
    private async void Undo(object sender, RoutedEventArgs e) => await History(undo, redo);
    private async void Redo(object sender, RoutedEventArgs e) => await History(redo, undo);
    private async void UndoAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs e)
    {
        if (FocusManager.GetFocusedElement(XamlRoot) is TextBox) return;
        e.Handled = true;
        await History(undo, redo);
    }
    private async void RedoAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs e)
    {
        if (FocusManager.GetFocusedElement(XamlRoot) is TextBox) return;
        e.Handled = true;
        await History(redo, undo);
    }

    /* ------------------------------------------------------------------ arrastar na prévia */

    /// <summary>Posição do ponteiro em pixels do documento (a prévia é Stretch=Uniform).</summary>
    private (double X, double Y)? DocumentPoint(PointerRoutedEventArgs e)
    {
        if (project is null || Preview.ActualWidth <= 0) return null;
        var p = e.GetCurrentPoint(Preview).Position;
        var (w, h) = (project.Document.Canvas.Width, project.Document.Canvas.Height);
        var scale = Math.Min(Preview.ActualWidth / w, Preview.ActualHeight / h);
        var ox = (Preview.ActualWidth - w * scale) / 2;
        var oy = (Preview.ActualHeight - h * scale) / 2;
        return ((p.X - ox) / scale, (p.Y - oy) / scale);
    }

    private void PreviewPressed(object sender, PointerRoutedEventArgs e)
    {
        var c = CurrentLayer();
        if (c is null || c.Bloqueada || busy || DocumentPoint(e) is not { } p) return;
        Preview.CapturePointer(e.Pointer);
        dragStart = p;
        dragOriginal = c;
        strokePoints.Clear();
        if (BrushTool.IsChecked == true || RemoveTool.IsChecked == true) strokePoints.Add([Math.Round(p.X, 1), Math.Round(p.Y, 1)]);
    }

    private void PreviewMoved(object sender, PointerRoutedEventArgs e)
    {
        if (dragStart is not { } s || DocumentPoint(e) is not { } p) return;
        if (BrushTool.IsChecked == true || RemoveTool.IsChecked == true) { strokePoints.Add([Math.Round(p.X, 1), Math.Round(p.Y, 1)]); Status.Text = Linguagem.T("Pincelada: {0} pontos", $"{strokePoints.Count}"); }
        else Status.Text = Linguagem.T("Mover: {0}, {1} px", $"{Math.Round(p.X - s.X)}", $"{Math.Round(p.Y - s.Y)}");
    }

    private async void PreviewReleased(object sender, PointerRoutedEventArgs e)
    {
        if (dragStart is not { } s || dragOriginal is not { } c) return;
        dragStart = null;
        Preview.ReleasePointerCaptures();
        var end = DocumentPoint(e) ?? s;
        await Work(async () =>
        {
            var i = Array.FindIndex(project!.Document.Layers, x => x.Id == c.Id);
            if (i < 0) return;
            var layers = project.Document.Layers.ToArray();
            if (RemoveTool.IsChecked == true)
            {
                if (strokePoints.Count == 0 || c.Tipo != "foto") return;
                var old = project.Document;
                var stroke = new ImageBrushStroke([.. strokePoints], EraserSize.Value, 1, false);
                Status.Text = Linguagem.T("Removendo…");
                await Task.Run(() => project.RemoveObject(c.Id, [stroke]));
                Remember(undo, old);
                redo.Clear();
                await Refresh();
                Status.Text = Linguagem.T("Objeto removido. Desfazer (Ctrl+Z) volta à foto anterior.");
                return;
            }
            if (BrushTool.IsChecked == true)
            {
                if (strokePoints.Count == 0) return;
                // Numa máscara invertida (retoques e maquiagem) o pincel pinta ao contrário.
                var inverted = c.Mascara is { Tipo: "pincel", Invertida: true };
                var stroke = new ImageBrushStroke([.. strokePoints], BrushSize.Value, BrushHardness.Value, ImageRetouch.EraseOnMask(BrushReveal.IsOn == false, inverted));
                var old = c.Mascara?.Tipo == "pincel" ? c.Mascara.Tracos! : [];
                layers[i] = c with { Mascara = new ImageMask("pincel", c.Mascara?.Invertida ?? false) { Tracos = [.. old, stroke] } };
            }
            else
            {
                var (dx, dy) = (Math.Round(end.X - s.X), Math.Round(end.Y - s.Y));
                if (dx == 0 && dy == 0) return;
                layers[i] = c with { X = Math.Clamp(c.X + dx, -32768, 32768), Y = Math.Clamp(c.Y + dy, -32768, 32768) };
            }
            await ChangeLayers(layers);
        });
    }

    /* ------------------------------------------------------------------ salvar e exportar */

    private async void SaveClick(object sender, RoutedEventArgs e) => await Write(true);
    private async void ExportClick(object sender, RoutedEventArgs e) => await Write(false);
    private Task Write(bool editable) => Work(async () =>
    {
        if (!editable && !LicenseGate.CanConvert(out var message)) { Status.Text = Linguagem.Andamento(message); return; }
        var format = (string)Format.SelectedItem;
        var ext = editable ? "sltimage" : format.ToLowerInvariant();
        var enlarge = !editable && EnlargeExport.IsChecked == true;
        // O limite do ampliador vale antes de escolher o arquivo e de desenhar a composição inteira.
        var canvas = project!.Document.Canvas;
        if (enlarge && !SltiUpscaler.Fits(canvas.Width, canvas.Height))
        {
            Status.Text = Linguagem.T("Para ampliar 2×, a imagem pode ter até 4 megapixels antes da ampliação (esta tem {0} × {1} px). Diminua o tamanho da imagem na aba Composição.", canvas.Width, canvas.Height);
            return;
        }
        var upscaler = enlarge ? await SltiModelInstall.LoadAsync() : null;
        var path = await NativeSaveDialog.PickAsync(WinRT.Interop.WindowNative.GetWindowHandle(App.MainWindow),
            editable ? "Salvar projeto" : "Exportar imagem", Path.GetFileNameWithoutExtension(project!.Document.Title) + (enlarge ? "-2x" : ""), ext);
        if (path == null) return;
        var temp = Path.Combine(Path.GetDirectoryName(path)!, Guid.NewGuid().ToString("N") + ".tmp");
        try
        {
            await Task.Run(() =>
            {
                using var dest = new FileStream(temp, FileMode.CreateNew, FileAccess.Write);
                if (editable) project.Save(dest);
                else dest.Write(project.Render(format switch
                {
                    "PNG" => MagickFormat.Png, "JPEG" => MagickFormat.Jpeg, "WebP" => MagickFormat.WebP, _ => MagickFormat.Jxl
                }, upscaler));
            });
            File.Move(temp, path, true);
            Status.Text = Linguagem.T("Salvo em ") + path;
            if (!editable)
            {
                lastExportedImagePath = path;
                OpenExportInPlayerButton.Visibility = Visibility.Visible;
            }
        }
        finally { if (File.Exists(temp)) File.Delete(temp); }
    });

    private async void OnOpenExportInPlayer(object sender, RoutedEventArgs e)
    {
        if (string.IsNullOrWhiteSpace(lastExportedImagePath) || !File.Exists(lastExportedImagePath)) return;
        Services.PlayerHandoffService.OfferReturnToPlayer(lastExportedImagePath, "image");
        if (App.MainWindow is MainWindow main) await main.OpenPlayerAsync([lastExportedImagePath]);
    }
}
