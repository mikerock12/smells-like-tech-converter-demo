namespace SmellsLikeTech.Converter.Engine.Image;

/// <summary>Uma área retangular em pixels do documento.</summary>
public readonly record struct CropArea(double Esquerda, double Topo, double Direita, double Base)
{
    public double Largura => Direita - Esquerda;
    public double Altura => Base - Topo;
}

/// <summary>
/// Recorte em forma (retângulo, círculo ou livre), tamanho da imagem e fundo feito da própria foto.
/// Espelho de packages/converter-core/imagem-composicao.mjs (site) e ComposicaoDaImagem.kt
/// (Android), conferido por imagem-composicao-casos.json. Tudo vira o documento .sltimage v2: o
/// círculo é uma máscara radial, o recorte livre uma máscara de pincel invertida que preenche o
/// contorno, e o fundo da foto uma camada de foto comum (id "fundo-…") embaixo de tudo.
/// </summary>
public static class ImageComposition
{
    public const string BackgroundPrefix = "fundo-";

    public static readonly (string Id, string Label)[] Effects =
    [
        ("desfocada", "Desfocada"), ("granulada", "Granulada"), ("negativa", "Negativa"),
        ("estourada", "Estourada"), ("preto-e-branco", "Preto e branco"), ("natural", "Sem efeito"),
    ];

    public static readonly (string Label, double? Ratio)[] CropRatios =
        [("Livre", null), ("1:1", 1), ("4:5", 0.8), ("3:4", 0.75), ("9:16", 9 / 16.0), ("16:9", 16 / 9.0), ("4:3", 4 / 3.0)];
    public static readonly (string Label, double Ratio)[] CanvasRatios =
        [("1:1", 1), ("4:5", 0.8), ("3:4", 0.75), ("9:16", 9 / 16.0), ("16:9", 16 / 9.0), ("4:3", 4 / 3.0)];
    public static readonly (int Width, int Height)[] ReadySizes = [(1080, 1080), (1080, 1350), (1080, 1920), (1920, 1080)];

    public delegate (int Width, int Height)? PhotoSize(string? asset);

    public static bool IsBackground(ImageLayer c) => c.Id.StartsWith(BackgroundPrefix, StringComparison.Ordinal);

    /// <summary>A área inteira dentro da tela, com pelo menos um pixel.</summary>
    public static CropArea Limit(CropArea a, int width, int height)
    {
        var e = Math.Clamp(a.Esquerda, 0, width - 1.0);
        var t = Math.Clamp(a.Topo, 0, height - 1.0);
        return new CropArea(e, t, Math.Clamp(a.Direita, e + 1, width), Math.Clamp(a.Base, t + 1, height));
    }

    private static ImageMask? MoveMask(ImageMask? m, double dx, double dy) => m?.Tipo switch
    {
        "linear" => m with { X0 = m.X0 + dx, Y0 = m.Y0 + dy, X1 = m.X1 + dx, Y1 = m.Y1 + dy },
        "radial" => m with { Cx = m.Cx + dx, Cy = m.Cy + dy },
        "pincel" => m with { Tracos = m.Tracos!.Select(t => t with { Pontos = t.Pontos.Select(p => new[] { p[0] + dx, p[1] + dy }).ToArray() }).ToArray() },
        _ => m,
    };

    /// <summary>Recorta a tela na área (arredondada para pixels inteiros).</summary>
    public static ImageDocument CropRectangle(ImageDocument doc, CropArea area, PhotoSize size)
    {
        var (w, h) = (doc.Canvas.Width, doc.Canvas.Height);
        var a = Limit(area, w, h);
        var left = (int)Math.Floor(a.Esquerda);
        var top = (int)Math.Floor(a.Topo);
        var right = Math.Max(0, w - (int)Math.Ceiling(a.Direita));
        var bottom = Math.Max(0, h - (int)Math.Ceiling(a.Base));
        var novo = doc with
        {
            Canvas = doc.Canvas with { Width = w - left - right, Height = h - top - bottom },
            Layers = doc.Layers.Select(c => c with { X = c.X - left, Y = c.Y - top, Mascara = MoveMask(c.Mascara, -left, -top) }).ToArray(),
        };
        return Cover(novo, size);
    }

    private static (ImageDocument Doc, int Skipped) Mask(ImageDocument doc, ImageMask mask)
    {
        var skipped = 0;
        var layers = doc.Layers.Select(c =>
        {
            if (IsBackground(c)) return c;
            if (c.Mascara is not null) { skipped++; return c; }
            return c with { Mascara = mask };
        }).ToArray();
        var novo = doc with { Layers = layers };
        ImageProject.CheckDocument(novo);
        return (novo, skipped);
    }

    /// <summary>Recorta no retângulo que envolve a elipse e põe nela uma máscara radial em cada camada.</summary>
    public static (ImageDocument Doc, int Skipped) CropEllipse(ImageDocument doc, CropArea area, PhotoSize size)
    {
        var novo = CropRectangle(doc, area, size);
        double w = novo.Canvas.Width, h = novo.Canvas.Height;
        return Mask(novo, new ImageMask("radial", false) { Cx = w / 2, Cy = h / 2, Rx = Math.Max(1, w / 2), Ry = Math.Max(1, h / 2), Suavidade = 0 });
    }

    private static double R1(double v) => Math.Round(v * 10, MidpointRounding.AwayFromZero) / 10;

    /// <summary>
    /// Preenche o polígono com traços horizontais de pincel (apagando; a máscara é invertida, então o
    /// que foi apagado é o que aparece). O raio cresce até caber nos limites do formato.
    /// </summary>
    public static ImageBrushStroke[] FillStrokes(IReadOnlyList<double[]> polygon, int width, int height)
    {
        var radius = Math.Max(1, height / 240.0);
        while (true)
        {
            var strokes = new List<ImageBrushStroke>();
            for (var y = radius; y <= height - radius * 0.5; y += radius)
            {
                var cuts = new List<double>();
                for (var i = 0; i < polygon.Count; i++)
                {
                    var a = polygon[i];
                    var b = polygon[(i + 1) % polygon.Count];
                    if ((a[1] <= y && b[1] > y) || (b[1] <= y && a[1] > y)) cuts.Add(a[0] + (y - a[1]) / (b[1] - a[1]) * (b[0] - a[0]));
                }
                cuts.Sort();
                for (var k = 0; k + 1 < cuts.Count; k += 2)
                {
                    var x0 = Math.Clamp(cuts[k], 0, width);
                    var x1 = Math.Clamp(cuts[k + 1], 0, width);
                    if (x1 - x0 > 2 * radius) { x0 += radius; x1 -= radius; } else { var m = (x0 + x1) / 2; x0 = m; x1 = m; }
                    strokes.Add(new ImageBrushStroke([[R1(x0), R1(y)], [R1(x1), R1(y)]], Math.Round(radius * 100, MidpointRounding.AwayFromZero) / 100, 1, true));
                }
            }
            if (strokes.Count <= 480 || radius >= 2048) return [.. strokes];
            radius *= 1.5;
        }
    }

    /// <summary>Recorta no contorno desenhado com o mouse ou o dedo (pontos em pixels do documento).</summary>
    public static (ImageDocument Doc, int Skipped) CropFree(ImageDocument doc, IReadOnlyList<double[]> outline, PhotoSize size)
    {
        if (outline.Count < 3) throw new InvalidDataException("Desenhe uma volta em torno da área que fica.");
        var area = Limit(new CropArea(outline.Min(p => p[0]), outline.Min(p => p[1]), outline.Max(p => p[0]), outline.Max(p => p[1])),
            doc.Canvas.Width, doc.Canvas.Height);
        var novo = CropRectangle(doc, area, size);
        var dx = Math.Floor(area.Esquerda);
        var dy = Math.Floor(area.Topo);
        var local = outline.Select(p => new[] { p[0] - dx, p[1] - dy }).ToArray();
        return Mask(novo, new ImageMask("pincel", true) { Tracos = FillStrokes(local, novo.Canvas.Width, novo.Canvas.Height) });
    }

    private static int RoundInt(double v) => (int)Math.Round(v, MidpointRounding.AwayFromZero);

    /// <summary>Largura e altura na proporção (largura ÷ altura) que contêm a tela atual sem cortar.</summary>
    public static (int Width, int Height) SizeForRatio(int width, int height, double ratio) =>
        (double)width / height < ratio ? (Math.Max(1, RoundInt(height * ratio)), height) : (width, Math.Max(1, RoundInt(width / ratio)));

    private static ImageMask ScaleMask(ImageMask m, double f, double dx, double dy) => m.Tipo switch
    {
        "linear" => m with { X0 = m.X0 * f + dx, X1 = m.X1 * f + dx, Y0 = m.Y0 * f + dy, Y1 = m.Y1 * f + dy },
        "radial" => m with { Cx = m.Cx * f + dx, Cy = m.Cy * f + dy, Rx = Math.Max(1, m.Rx!.Value * f), Ry = Math.Max(1, m.Ry!.Value * f) },
        _ => m with { Tracos = m.Tracos!.Select(t => t with { Raio = Math.Clamp(t.Raio * f, 1, 2048), Pontos = t.Pontos.Select(p => new[] { p[0] * f + dx, p[1] * f + dy }).ToArray() }).ToArray() },
    };

    /// <summary>
    /// Muda a tela para largura × altura: o conteúdo é reduzido ou ampliado para caber inteiro e fica
    /// no centro; o espaço que sobra é o fundo (cor, transparência ou a camada de fundo da foto).
    /// </summary>
    public static ImageDocument Fit(ImageDocument doc, int width, int height, PhotoSize size)
    {
        if (width is < 1 or > 16384 || height is < 1 or > 16384) throw new InvalidDataException("Escolha um tamanho entre 1 e 16384 pixels.");
        double w = doc.Canvas.Width, h = doc.Canvas.Height;
        var f = Math.Min(width / w, height / h);
        var dx = (width - w * f) / 2;
        var dy = (height - h * f) / 2;
        // A perspectiva fica no espaço da camada, que a escala já leva junto.
        var novo = doc with
        {
            Canvas = doc.Canvas with { Width = width, Height = height },
            Layers = doc.Layers.Select(c => c with
            {
                X = Math.Clamp(c.X * f + dx, -32768, 32768), Y = Math.Clamp(c.Y * f + dy, -32768, 32768),
                Escala = Math.Clamp(c.Escala * f, 0.01, 16), Mascara = c.Mascara is null ? null : ScaleMask(c.Mascara, f, dx, dy),
            }).ToArray(),
        };
        return Cover(novo, size);
    }

    /// <summary>Refaz a posição das camadas de fundo para cobrirem a tela inteira, sem distorcer.</summary>
    public static ImageDocument Cover(ImageDocument doc, PhotoSize size)
    {
        double w = doc.Canvas.Width, h = doc.Canvas.Height;
        var novo = doc with
        {
            Layers = doc.Layers.Select(c =>
            {
                if (!IsBackground(c) || size(c.Asset) is not { } s) return c;
                var e = Math.Clamp(Math.Max(w / s.Width, h / s.Height), 0.01, 16);
                return c with { Escala = e, Angulo = 0, Perspectiva = null, Mascara = null, X = (w - s.Width * e) / 2, Y = (h - s.Height * e) / 2 };
            }).ToArray(),
        };
        return ImageProject.CheckDocument(novo);
    }

    /// <summary>Os ajustes de cada efeito; intensidade de 0 a 1. O desfoque acompanha o tamanho da tela.</summary>
    public static ImageAdjust EffectAdjustments(string effect, double intensity, int longestSide)
    {
        var i = Math.Clamp(intensity, 0, 1);
        var blur = Math.Clamp(longestSide / 1000.0 * 6, 2, 40);
        var a = new ImageAdjust();
        return effect switch
        {
            "desfocada" => a with { Desfoque = Math.Clamp(longestSide / 1000.0 * 30 * (0.2 + i), 2, 100) },
            "granulada" => a with { Granulacao = 0.25 + 0.75 * i, Desfoque = blur },
            "negativa" => a with { Curvas = new ImageCurves(Rgb: [[0, 1], [1, 0]]), Desfoque = blur * i },
            "estourada" => a with { Exposicao = 0.6 + 2.4 * i, Contraste = 1.2 + 0.6 * i, Desfoque = blur },
            "preto-e-branco" => a with { Saturacao = 0, Contraste = 1 + 0.4 * i, Desfoque = blur * i },
            _ => a with { Desfoque = blur * i },
        };
    }

    /// <summary>A foto que vira fundo: a de baixo que não é fundo (normalmente a foto original).</summary>
    public static string? BasePhoto(ImageDocument doc) =>
        doc.Layers.FirstOrDefault(c => c.Tipo == "foto" && !IsBackground(c) && !string.IsNullOrEmpty(c.Asset))?.Asset;

    public static ImageLayer? CurrentBackground(ImageDocument doc) => doc.Layers.FirstOrDefault(IsBackground);

    public static ImageDocument WithoutPhotoBackground(ImageDocument doc) => doc with { Layers = doc.Layers.Where(c => !IsBackground(c)).ToArray() };

    /// <summary>Põe (ou troca) a camada de fundo feita da própria foto, embaixo de tudo.</summary>
    public static ImageDocument PhotoBackground(ImageDocument doc, string effect, double intensity, PhotoSize size, string id)
    {
        var novo = WithoutPhotoBackground(doc);
        var asset = BasePhoto(novo) ?? throw new InvalidDataException("Abra uma foto para usar como fundo.");
        if (novo.Layers.Length >= 64) throw new InvalidDataException("O limite é de 64 camadas.");
        var label = Effects.FirstOrDefault(e => e.Id == effect).Label ?? "Sem efeito";
        var fullId = BackgroundPrefix + id;
        var layer = new ImageLayer("foto", $"Fundo: {label} {RoundInt(intensity * 100)}%")
        {
            Id = fullId.Length > 36 ? fullId[..36] : fullId,
            Asset = asset,
            Bloqueada = true,
            Ajustes = EffectAdjustments(effect, intensity, Math.Max(novo.Canvas.Width, novo.Canvas.Height)),
        };
        return Cover(novo with { Layers = [layer, .. novo.Layers] }, size);
    }

    /// <summary>Efeito e intensidade guardados no nome da camada de fundo ("Fundo: Desfocada 60%").</summary>
    public static (string Effect, double Intensity)? ReadBackground(ImageLayer c)
    {
        var name = c.Nome.StartsWith("Fundo: ", StringComparison.Ordinal) ? c.Nome["Fundo: ".Length..] : c.Nome;
        foreach (var (id, label) in Effects)
        {
            if (!name.StartsWith(label, StringComparison.Ordinal)) continue;
            var rest = name[label.Length..].Trim().TrimEnd('%');
            return (id, int.TryParse(rest, out var n) ? n / 100.0 : 0.6);
        }
        return null;
    }

    /* ---- cor do fundo pelo arco-íris ---- */

    /// <summary>Matiz (0–360) e luz (-1 escuro … 0 cor pura … 1 claro) → #rrggbb.</summary>
    public static string RainbowColor(double hue, double light)
    {
        var h = ((hue % 360) + 360) % 360 / 60;
        var x = 1 - Math.Abs(h % 2 - 1);
        var (r, g, b) = Math.Min(5, (int)Math.Floor(h)) switch
        {
            0 => (1.0, x, 0.0), 1 => (x, 1.0, 0.0), 2 => (0.0, 1.0, x), 3 => (0.0, x, 1.0), 4 => (x, 0.0, 1.0), _ => (1.0, 0.0, x),
        };
        var l = Math.Clamp(light, -1, 1);
        int Channel(double v) => Math.Clamp(RoundInt((l >= 0 ? v + (1 - v) * l : v * (1 + l)) * 255), 0, 255);
        return $"#{Channel(r):x2}{Channel(g):x2}{Channel(b):x2}";
    }

    /// <summary>O inverso aproximado de <see cref="RainbowColor"/>, para o seletor abrir na cor atual.</summary>
    public static (double Hue, double Light) HueAndLight(string color)
    {
        var v = Convert.ToInt32(color.TrimStart('#')[..6], 16);
        double r = ((v >> 16) & 255) / 255.0, g = ((v >> 8) & 255) / 255.0, b = (v & 255) / 255.0;
        var mx = Math.Max(r, Math.Max(g, b));
        var mn = Math.Min(r, Math.Min(g, b));
        var d = mx - mn;
        var hue = d < 1e-9 ? 0 : mx == r ? 60 * (((g - b) / d) % 6) : mx == g ? 60 * ((b - r) / d + 2) : 60 * ((r - g) / d + 4);
        hue = (hue + 360) % 360;
        var light = d < 1e-9 ? mx * 2 - 1 : mx >= 0.999 ? mn : mn <= 0.001 ? mx - 1 : mn - (1 - mx);
        return (hue, Math.Clamp(light, -1, 1));
    }

    /* ---- o quadro de recorte na tela (igual ao Android e ao site) ---- */

    public static CropArea InitialArea(int width, int height) => new(width * 0.1, height * 0.1, width * 0.9, height * 0.9);

    /// <summary>A maior área na proporção que cabe na tela, com folga de 10%, no centro.</summary>
    public static CropArea LockedArea(int width, int height, double ratio)
    {
        var (w, h) = (double)width / height > ratio ? (height * ratio, (double)height) : (width, width / ratio);
        var lw = w * 0.9;
        var lh = h * 0.9;
        return new CropArea((width - lw) / 2, (height - lh) / 2, (width + lw) / 2, (height + lh) / 2);
    }

    /// <summary>Ajuste fino: move uma borda (0 esquerda, 1 topo, 2 direita, 3 base) em <paramref name="step"/> px.</summary>
    public static CropArea Nudge(CropArea a, int edge, double step, int width, int height) => edge switch
    {
        0 => a with { Esquerda = Math.Clamp(a.Esquerda + step, 0, a.Direita - 1) },
        1 => a with { Topo = Math.Clamp(a.Topo + step, 0, a.Base - 1) },
        2 => a with { Direita = Math.Clamp(a.Direita + step, a.Esquerda + 1, width) },
        _ => a with { Base = Math.Clamp(a.Base + step, a.Topo + 1, height) },
    };

    /// <summary>
    /// A nova área depois de arrastar uma alça ("mover", "no", "ne", "so", "se", "n", "s", "o", "l") em
    /// (dx, dy) px do documento, presa à tela e à proporção travada (largura ÷ altura, ou nula).
    /// </summary>
    public static CropArea DragHandle(CropArea a, string handle, double dx, double dy, int width, int height, double? ratio)
    {
        var minimum = Math.Max(8, Math.Min(width, height) * 0.02);
        if (handle == "mover")
        {
            var mx = Math.Clamp(dx, -a.Esquerda, width - a.Direita);
            var my = Math.Clamp(dy, -a.Topo, height - a.Base);
            return new CropArea(a.Esquerda + mx, a.Topo + my, a.Direita + mx, a.Base + my);
        }
        double l = a.Esquerda, t = a.Topo, r = a.Direita, b = a.Base;
        if (handle is "no" or "so" or "o") l = Math.Clamp(l + dx, 0, r - minimum);
        if (handle is "ne" or "se" or "l") r = Math.Clamp(r + dx, l + minimum, width);
        if (handle is "no" or "ne" or "n") t = Math.Clamp(t + dy, 0, b - minimum);
        if (handle is "so" or "se" or "s") b = Math.Clamp(b + dy, t + minimum, height);
        if (ratio is not { } q) return new CropArea(l, t, r, b);
        var horizontal = handle is "o" or "l" || (handle is not ("n" or "s") && Math.Abs(dx) >= Math.Abs(dy));
        if (horizontal)
        {
            var nh = (r - l) / q;
            if (handle is "no" or "ne") t = b - nh;
            else if (handle is "so" or "se") b = t + nh;
            else { var m = (a.Topo + a.Base) / 2; t = m - nh / 2; b = m + nh / 2; }
        }
        else
        {
            var nw = (b - t) * q;
            if (handle is "no" or "so") l = r - nw;
            else if (handle is "ne" or "se") r = l + nw;
            else { var m = (a.Esquerda + a.Direita) / 2; l = m - nw / 2; r = m + nw / 2; }
        }
        if (l < -0.5 || t < -0.5 || r > width + 0.5 || b > height + 0.5 || r - l < minimum || b - t < minimum) return a;
        return new CropArea(Math.Max(0, l), Math.Max(0, t), Math.Min(width, r), Math.Min(height, b));
    }
}
