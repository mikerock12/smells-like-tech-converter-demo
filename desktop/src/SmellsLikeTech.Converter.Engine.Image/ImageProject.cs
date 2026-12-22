using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using ImageMagick;
using SkiaSharp;

namespace SmellsLikeTech.Converter.Engine.Image;

/// <summary>A tela do documento .sltimage v2. <see cref="Fundo"/> nulo é transparente.</summary>
public sealed record ImageFrame(int Width, int Height, string ColorSpace = "sRGB", string PixelFormat = "RGBA8")
{
    [JsonIgnore(Condition = JsonIgnoreCondition.Never)] public string? Fundo { get; init; }
}

public sealed record ImageStroke(string Cor, double Largura);
public sealed record ImageShadow(string Cor, double X, double Y, double Desfoque);
public sealed record ImageBrushStroke(double[][] Pontos, double Raio, double Dureza, bool Apagar);

/// <summary>Máscara: "linear", "radial" ou "pincel"; só os campos do tipo vão para o JSON.</summary>
public sealed record ImageMask(string Tipo, bool Invertida)
{
    public double? X0 { get; init; }
    public double? Y0 { get; init; }
    public double? X1 { get; init; }
    public double? Y1 { get; init; }
    public double? Cx { get; init; }
    public double? Cy { get; init; }
    public double? Rx { get; init; }
    public double? Ry { get; init; }
    public double? Suavidade { get; init; }
    public ImageBrushStroke[]? Tracos { get; init; }
}

public sealed record ImageShape(string Tipo, double Largura, double Altura)
{
    [JsonIgnore(Condition = JsonIgnoreCondition.Never)] public string? Preenchimento { get; init; }
    [JsonIgnore(Condition = JsonIgnoreCondition.Never)] public ImageStroke? Traco { get; init; }
    public double Raio { get; init; }
    [JsonIgnore(Condition = JsonIgnoreCondition.Never)] public double[][]? Pontos { get; init; }
}

/// <summary>Uma camada do documento .sltimage v2 (os nomes são os do JSON do site e do Android).</summary>
public sealed record ImageLayer(string Tipo, string Nome)
{
    public string Id { get; init; } = Guid.NewGuid().ToString();
    public bool Visivel { get; init; } = true;
    public bool Bloqueada { get; init; }
    public double Opacidade { get; init; } = 1;
    public string Mistura { get; init; } = "normal";
    public bool Recorte { get; init; }
    public double X { get; init; }
    public double Y { get; init; }
    public double Escala { get; init; } = 1;
    public double Angulo { get; init; }
    [JsonIgnore(Condition = JsonIgnoreCondition.Never)] public double[]? Perspectiva { get; init; }
    public ImageAdjust Ajustes { get; init; } = new();
    [JsonIgnore(Condition = JsonIgnoreCondition.Never)] public ImageMask? Mascara { get; init; }
    public string? Asset { get; init; }
    public string? Texto { get; init; }
    public string Cor { get; init; } = "#ffffff";
    public double Tamanho { get; init; } = 48;
    public string Fonte { get; init; } = "sans";
    public bool Negrito { get; init; }
    public bool Italico { get; init; }
    public string Alinhamento { get; init; } = "esquerda";
    public double Entrelinha { get; init; } = 1.2;
    public ImageStroke? Contorno { get; init; }
    public ImageShadow? Sombra { get; init; }
    public ImageShape? Forma { get; init; }
    /// <summary>Só na versão 1 (lidos na migração; não são gravados).</summary>
    public double? Exposicao { get; init; }
    public double? Contraste { get; init; }
    public double? Saturacao { get; init; }
}

public sealed record ImageDocument(string Title, ImageFrame Canvas, ImageLayer[] Layers)
{
    public string DocumentId { get; init; } = Guid.NewGuid().ToString();
    public int SchemaVersion { get; init; } = ImageProject.Version;
}

/// <summary>
/// O projeto .sltimage (ZIP sem compressão com mimetype, manifest.json e assets/&lt;sha256&gt;),
/// versão 2, igual ao do site (lib/image-editor/projeto.ts) e do Android. Abre a versão 1
/// migrando. O desenho segue docs/image-editor/ADR-RENDER.md: transformação, perspectiva,
/// ajustes (ImageAdjustments, a mesma conta do JS), máscara, recorte e mistura pelo Skia.
/// </summary>
public sealed class ImageProject
{
    public const string Mime = "application/vnd.smellsliketech.image-project+zip";
    public const int Version = 2;
    private const int MiB = 1024 * 1024;
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web)
    {
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull
    };
    public static readonly string[] Blends = ["normal", "multiply", "screen", "overlay", "darken", "lighten", "color-dodge", "color-burn",
        "hard-light", "soft-light", "difference", "exclusion", "hue", "saturation", "color", "luminosity"];
    public static readonly string[] Shapes = ["retangulo", "elipse", "linha", "seta", "poligono"];
    public static readonly string[] Fonts = ["sans", "serif", "mono", "display"];
    public static readonly string[] Alignments = ["esquerda", "centro", "direita"];

    private readonly Dictionary<string, byte[]> assets = [];
    private readonly Dictionary<string, ImageFrame> sizes = [];
    public ImageDocument Document { get; private set; }
    private ImageProject(ImageDocument doc) => Document = doc;

    private static void Check(bool valid, string what = "estrutura")
    {
        if (!valid) throw new InvalidDataException($"Documento de imagem incompatível: {what}.");
    }
    private static bool Dimension(long w, long h) => w is > 0 and <= 16384 && h is > 0 and <= 16384 && w * h <= 16 * MiB;
    private static bool Id(string? id) => id is not null && Regex.IsMatch(id, @"\A[a-zA-Z0-9-]{1,64}\z");
    private static bool Color(string? c) => c is not null && Regex.IsMatch(c, @"\A#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?\z");
    private static bool In(double v, double min, double max) => double.IsFinite(v) && v >= min && v <= max;

    /// <summary>Versão 1 → 2: os três ajustes vão para <see cref="ImageLayer.Ajustes"/>.</summary>
    public static ImageDocument Migrate(ImageDocument doc)
    {
        if (doc.SchemaVersion == Version) return doc with { Layers = doc.Layers.Select(c => c with { Exposicao = null, Contraste = null, Saturacao = null, Ajustes = c.Ajustes ?? new() }).ToArray() };
        Check(doc.SchemaVersion == 1, "versão");
        return doc with
        {
            SchemaVersion = Version,
            Layers = doc.Layers.Select(c => c with
            {
                Ajustes = new ImageAdjust { Exposicao = c.Exposicao ?? 0, Contraste = c.Contraste ?? 1, Saturacao = c.Saturacao ?? 1 },
                Exposicao = null, Contraste = null, Saturacao = null,
            }).ToArray(),
        };
    }

    private static bool ValidAdjust(ImageAdjust? a)
    {
        if (a is null) return false;
        if (!(In(a.Exposicao, -4, 4) && In(a.Brilho, -1, 1) && In(a.Contraste, 0, 4) && In(a.Saturacao, 0, 4) && In(a.Vibrance, -1, 1) &&
              In(a.Temperatura, -1, 1) && In(a.Matiz, -1, 1) && In(a.Realces, -1, 1) && In(a.Sombras, -1, 1) && In(a.Brancos, -1, 1) &&
              In(a.Pretos, -1, 1) && In(a.Gama, 0.1, 10) && In(a.Vinheta, -1, 1) && In(a.Granulacao, 0, 1) && In(a.Nitidez, 0, 2) && In(a.Desfoque, 0, 100))) return false;
        if (a.Curvas is { } curvas)
            foreach (var pontos in new[] { curvas.Rgb, curvas.R, curvas.G, curvas.B })
            {
                if (pontos is null) continue;
                if (pontos.Length is < 2 or > 16) return false;
                var previous = -1.0;
                foreach (var p in pontos)
                {
                    if (p is not { Length: 2 } || !In(p[0], 0, 1) || !In(p[1], 0, 1) || p[0] <= previous) return false;
                    previous = p[0];
                }
            }
        if (a.Hsl is { } hsl && (hsl.Length != ImageAdjustments.HslCenters.Length || hsl.Any(f => f is null || !In(f.H, -180, 180) || !In(f.S, -1, 1) || !In(f.L, -1, 1)))) return false;
        return true;
    }

    private static bool ValidMask(ImageMask? m, ImageFrame canvas)
    {
        if (m is null) return true;
        double side = 4.0 * Math.Max(canvas.Width, canvas.Height);
        bool P(double? v) => v is { } x && In(x, -side, side);
        return m.Tipo switch
        {
            "linear" => P(m.X0) && P(m.Y0) && P(m.X1) && P(m.Y1),
            "radial" => P(m.Cx) && P(m.Cy) && m.Rx is { } rx && In(rx, 1, side) && m.Ry is { } ry && In(ry, 1, side) && m.Suavidade is { } s && In(s, 0, 1),
            "pincel" => m.Tracos is { Length: <= 512 } t && t.Sum(x => (long)(x?.Pontos?.Length ?? 0)) <= 20000 &&
                t.All(x => x is not null && In(x.Raio, 1, 2048) && In(x.Dureza, 0, 1) && x.Pontos is not null && x.Pontos.All(p => p is { Length: 2 } && P(p[0]) && P(p[1]))),
            _ => false,
        };
    }

    private static void Validate(ImageDocument doc)
    {
        Check(doc.SchemaVersion == Version, "versão");
        Check(Id(doc.DocumentId) && doc.Title is { Length: <= 512 }, "identificação");
        Check(doc.Canvas is { ColorSpace: "sRGB", PixelFormat: "RGBA8" or "RGBA16" } && Dimension(doc.Canvas.Width, doc.Canvas.Height) &&
            (doc.Canvas.Fundo is null || Color(doc.Canvas.Fundo)), "tela");
        Check(doc.Layers is { Length: <= 64 }, "camadas");
        var seen = new HashSet<string>();
        foreach (var c in doc.Layers)
        {
            Check(c is not null && Id(c.Id) && seen.Add(c.Id) && c.Nome is { Length: <= 512 } && c.Tipo is "foto" or "texto" or "forma", "camada");
            Check(Blends.Contains(c!.Mistura) && In(c.Opacidade, 0, 1) && In(c.X, -32768, 32768) && In(c.Y, -32768, 32768) &&
                In(c.Escala, 0.01, 16) && In(c.Angulo, -360, 360), $"transformação de {c.Nome}");
            Check(c.Perspectiva is null || c.Perspectiva is { Length: 8 } p && p.All(v => In(v, -32768, 32768)), "perspectiva");
            Check(ValidAdjust(c.Ajustes), $"ajustes de {c.Nome}");
            Check(ValidMask(c.Mascara, doc.Canvas), $"máscara de {c.Nome}");
            if (c.Tipo == "foto") Check(Regex.IsMatch(c.Asset ?? "", @"\A[a-f0-9]{64}\z"), "foto");
            if (c.Tipo == "texto")
                Check(c.Texto is { Length: <= 4096 } && Color(c.Cor) && In(c.Tamanho, 1, 4096) && Fonts.Contains(c.Fonte) && Alignments.Contains(c.Alinhamento) &&
                    In(c.Entrelinha, 0.5, 4) && (c.Contorno is null || Color(c.Contorno.Cor) && In(c.Contorno.Largura, 0, 256)) &&
                    (c.Sombra is null || Color(c.Sombra.Cor) && In(c.Sombra.X, -512, 512) && In(c.Sombra.Y, -512, 512) && In(c.Sombra.Desfoque, 0, 256)), "texto");
            if (c.Tipo == "forma")
                Check(c.Forma is { } f && Shapes.Contains(f.Tipo) && In(f.Largura, 1, 32768) && In(f.Altura, 0, 32768) && In(f.Raio, 0, 16384) &&
                    (f.Preenchimento is null || Color(f.Preenchimento)) && (f.Traco is null || Color(f.Traco.Cor) && In(f.Traco.Largura, 0.5, 512)) &&
                    (f.Pontos is null || f.Pontos.Length is >= 3 and <= 256 && f.Pontos.All(q => q is { Length: 2 } && In(q[0], 0, 1) && In(q[1], 0, 1))) &&
                    (f.Tipo != "poligono" || f.Pontos is not null), "forma");
        }
    }

    /// <summary>Confere um documento pelas mesmas regras do site e do Android (lança se não servir).</summary>
    public static ImageDocument CheckDocument(ImageDocument doc) { Validate(doc); return doc; }

    /// <summary>O documento no JSON do manifest.json (o mesmo formato do site e do Android).</summary>
    public static string ToJson(ImageDocument doc) => JsonSerializer.Serialize(doc, Json);
    public static ImageDocument ParseDocument(string json) => Migrate(JsonSerializer.Deserialize<ImageDocument>(json, Json) ?? throw new InvalidDataException());

    /// <summary>Largura e altura originais de uma foto do projeto, ou nulo se não estiver carregada.</summary>
    public (int Width, int Height)? PhotoSize(string? asset) =>
        asset is not null && sizes.TryGetValue(asset, out var s) ? (s.Width, s.Height) : null;

    public void Apply(ImageDocument doc)
    {
        Validate(doc);
        Check(doc.Layers.All(c => c.Tipo != "foto" || assets.ContainsKey(c.Asset!)), "foto ausente");
        Document = doc;
    }

    public void Crop(int left, int top, int right, int bottom)
    {
        var frame = Document.Canvas;
        if (left < 0 || top < 0 || right < 0 || bottom < 0 ||
            (long)left + right >= frame.Width || (long)top + bottom >= frame.Height)
            throw new InvalidDataException("As margens devem deixar pelo menos um pixel de largura e altura.");
        Apply(Document with
        {
            Canvas = frame with { Width = frame.Width - left - right, Height = frame.Height - top - bottom },
            Layers = Document.Layers.Select(c => c with { X = c.X - left, Y = c.Y - top, Mascara = MoveMask(c.Mascara, -left, -top) }).ToArray()
        });
    }

    private static ImageMask? MoveMask(ImageMask? m, double dx, double dy) => m?.Tipo switch
    {
        "linear" => m with { X0 = m.X0 + dx, Y0 = m.Y0 + dy, X1 = m.X1 + dx, Y1 = m.Y1 + dy },
        "radial" => m with { Cx = m.Cx + dx, Cy = m.Cy + dy },
        "pincel" => m with { Tracos = m.Tracos!.Select(t => t with { Pontos = t.Pontos.Select(p => new[] { p[0] + dx, p[1] + dy }).ToArray() }).ToArray() },
        _ => m,
    };

    /// <summary>Gira a tela inteira 90° no sentido horário (as camadas giram em torno do centro).</summary>
    public void RotateCanvas90()
    {
        var h = Document.Canvas.Height;
        double[] Turn(double x, double y) => [h - y, x];
        ImageMask? TurnMask(ImageMask? m) => m?.Tipo switch
        {
            "linear" => m with { X0 = Turn(m.X0!.Value, m.Y0!.Value)[0], Y0 = Turn(m.X0.Value, m.Y0.Value)[1], X1 = Turn(m.X1!.Value, m.Y1!.Value)[0], Y1 = Turn(m.X1.Value, m.Y1.Value)[1] },
            "radial" => m with { Cx = Turn(m.Cx!.Value, m.Cy!.Value)[0], Cy = Turn(m.Cx.Value, m.Cy.Value)[1], Rx = m.Ry, Ry = m.Rx },
            "pincel" => m with { Tracos = m.Tracos!.Select(t => t with { Pontos = t.Pontos.Select(p => Turn(p[0], p[1])).ToArray() }).ToArray() },
            _ => m,
        };
        Apply(Document with
        {
            Canvas = Document.Canvas with { Width = Document.Canvas.Height, Height = Document.Canvas.Width },
            Layers = Document.Layers.Select(c =>
            {
                var p = Turn(c.X, c.Y);
                var angle = c.Angulo + 90;
                if (angle > 360) angle -= 360;
                return c with { X = p[0], Y = p[1], Angulo = angle, Mascara = TurnMask(c.Mascara) };
            }).ToArray(),
        });
    }

    /// <summary>Os pixels (RGBA8 sem pré-multiplicar) da foto de uma camada, no tamanho original dela.</summary>
    public (byte[] Rgba, int Width, int Height) PhotoPixels(string layerId)
    {
        var layer = Document.Layers.FirstOrDefault(c => c.Id == layerId);
        Check(layer is { Tipo: "foto" }, "camada de foto");
        using var source = new MagickImage(assets[layer!.Asset!]);
        source.ColorSpace = ColorSpace.sRGB;
        using var pixels = source.GetPixelsUnsafe();
        return (pixels.ToByteArray("RGBA") ?? throw new InvalidDataException("foto"), (int)source.Width, (int)source.Height);
    }

    /// <summary>
    /// Troca a foto da camada por outros pixels (do mesmo tamanho). Com <paramref name="keepOriginalBelow"/>,
    /// a foto original continua numa camada oculta logo abaixo.
    /// </summary>
    public void ReplacePhoto(string layerId, byte[] rgba, int width, int height, bool keepOriginalBelow = false)
    {
        var index = Array.FindIndex(Document.Layers, c => c.Id == layerId);
        Check(index >= 0 && Document.Layers[index].Tipo == "foto" && rgba.Length == width * height * 4, "camada de foto");
        Check(!keepOriginalBelow || Document.Layers.Length < 64, "camadas");
        using var result = new MagickImage(rgba, new MagickReadSettings { Width = (uint)width, Height = (uint)height, Depth = 8, Format = MagickFormat.Rgba });
        var (id, _) = Import(result.ToByteArray(MagickFormat.Png));
        var layer = Document.Layers[index];
        var layers = Document.Layers.ToList();
        layers[index] = layer with { Asset = id };
        if (keepOriginalBelow) layers.Insert(index, layer with { Id = Guid.NewGuid().ToString(), Nome = $"{layer.Nome} (original)", Visivel = false });
        Apply(Document with { Layers = [.. layers] });
    }

    /// <summary>
    /// "Remover objeto": a área pintada (pixels do documento) volta para os pixels da foto da
    /// camada pela matriz dela e é preenchida pelo núcleo nativo (slt_image_inpaint, Telea), a
    /// mesma função do site e do Android. A foto nova entra no projeto; a antiga fica para o desfazer.
    /// </summary>
    public void RemoveObject(string layerId, IReadOnlyList<ImageBrushStroke> strokes, int radius = 5, int grow = 2)
    {
        var index = Array.FindIndex(Document.Layers, c => c.Id == layerId);
        Check(index >= 0 && Document.Layers[index].Tipo == "foto" && strokes.Count > 0, "camada de foto");
        var layer = Document.Layers[index];
        var (w, h) = (Document.Canvas.Width, Document.Canvas.Height);
        using var area = NewBitmap(w, h);
        using (var canvas = new SKCanvas(area))
        using (var paint = new SKPaint { IsAntialias = true, Color = SKColors.White, Style = SKPaintStyle.Stroke, StrokeCap = SKStrokeCap.Round, StrokeJoin = SKStrokeJoin.Round })
        {
            canvas.Clear(SKColors.Transparent);
            foreach (var t in strokes)
            {
                paint.StrokeWidth = (float)(2 * t.Raio);
                if (t.Pontos.Length == 1) { paint.Style = SKPaintStyle.Fill; canvas.DrawCircle((float)t.Pontos[0][0], (float)t.Pontos[0][1], (float)t.Raio, paint); paint.Style = SKPaintStyle.Stroke; continue; }
                using var path = new SKPath();
                path.MoveTo((float)t.Pontos[0][0], (float)t.Pontos[0][1]);
                foreach (var p in t.Pontos.Skip(1)) path.LineTo((float)p[0], (float)p[1]);
                canvas.DrawPath(path, paint);
            }
        }
        var painted = area.GetPixelSpan().ToArray();
        using var source = new MagickImage(assets[layer.Asset!]);
        source.ColorSpace = ColorSpace.sRGB;
        var (pw, ph) = ((int)source.Width, (int)source.Height);
        byte[] rgba;
        using (var pixels = source.GetPixelsUnsafe()) rgba = pixels.ToByteArray("RGBA") ?? throw new InvalidDataException("foto");
        var matrix = LayerMatrix(layer, new Raster(null!, 0, 0, pw, ph));
        var mask = new byte[pw * ph];
        var any = false;
        for (var y = 0; y < ph; y++)
            for (var x = 0; x < pw; x++)
            {
                var q = matrix.MapPoint(x + 0.5f, y + 0.5f);
                var (tx, ty) = ((int)Math.Floor(q.X), (int)Math.Floor(q.Y));
                if (tx < 0 || ty < 0 || tx >= w || ty >= h || painted[(ty * w + tx) * 4 + 3] < 128) continue;
                mask[y * pw + x] = 1;
                any = true;
            }
        if (!any) throw new InvalidDataException("A área pintada não cobre a foto desta camada.");
        for (var step = 0; step < grow; step++)
        {
            var next = (byte[])mask.Clone();
            for (var y = 0; y < ph; y++)
                for (var x = 0; x < pw; x++)
                    if (mask[y * pw + x] == 0 && ((x > 0 && mask[y * pw + x - 1] != 0) || (x + 1 < pw && mask[y * pw + x + 1] != 0) ||
                        (y > 0 && mask[(y - 1) * pw + x] != 0) || (y + 1 < ph && mask[(y + 1) * pw + x] != 0))) next[y * pw + x] = 1;
            mask = next;
        }
        SmellsLikeTech.Converter.Core.Music.MusicNative.Inpaint(rgba, pw, ph, mask, radius);
        ReplacePhoto(layer.Id, rgba, pw, ph);
    }

    private (string Id, ImageFrame Frame) Import(byte[] bytes)
    {
        Check(bytes.Length is > 0 and <= 64 * MiB, "tamanho da foto");
        var id = Convert.ToHexStringLower(SHA256.HashData(bytes));
        if (sizes.TryGetValue(id, out var existing)) return (id, existing);
        var info = new MagickImageInfo(bytes);
        Check(info.Format is MagickFormat.Png or MagickFormat.Jpeg or MagickFormat.WebP or MagickFormat.Jxl, "formato da foto");
        Check(Dimension(info.Width, info.Height), "tamanho da foto");
        var size = new ImageFrame((int)info.Width, (int)info.Height);
        Check(assets.Values.Sum(b => (long)b.Length) + bytes.Length <= 127 * MiB &&
            sizes.Values.Sum(s => (long)s.Width * s.Height) + (long)size.Width * size.Height <= 32 * MiB, "memória do editor");
        assets.Add(id, bytes);
        sizes.Add(id, size);
        return (id, size);
    }

    public static ImageProject FromPhoto(string name, byte[] bytes)
    {
        var p = new ImageProject(new ImageDocument(name, new(1, 1), []));
        p.AddPhoto(name, bytes, true);
        return p;
    }

    public void AddPhoto(string name, byte[] bytes, bool usePhotoSize = false)
    {
        Check(Document.Layers.Length < 64 && name.Length <= 512, "camadas");
        var (id, frame) = Import(bytes);
        Apply(Document with
        {
            Canvas = usePhotoSize ? frame with { Fundo = Document.Canvas.Fundo } : Document.Canvas,
            Layers = [.. Document.Layers, new ImageLayer("foto", name) { Asset = id }]
        });
    }

    public static ImageProject Open(Stream input)
    {
        Check(input.CanSeek && input.Length <= 128 * MiB, "tamanho do projeto");
        using var zip = new ZipArchive(input, ZipArchiveMode.Read, true);
        Check(zip.Entries.Count <= 66, "entradas");
        var entries = new Dictionary<string, ZipArchiveEntry>();
        long total = 0;
        foreach (var e in zip.Entries)
        {
            var limit = e.FullName switch
            {
                "mimetype" => Mime.Length, "manifest.json" => 2 * MiB,
                _ when Regex.IsMatch(e.FullName, @"\Aassets/[a-f0-9]{64}\z") => 64 * MiB, _ => -1
            };
            Check(e.Length <= limit && e.Length == e.CompressedLength && (total += e.Length) <= 128 * MiB && entries.TryAdd(e.FullName, e), "entrada");
        }
        byte[] Read(string name)
        {
            if (!entries.TryGetValue(name, out var entry)) throw new InvalidDataException("Entrada ausente no projeto.");
            using var stream = entry.Open();
            var data = new byte[(int)entry.Length];
            stream.ReadExactly(data);
            Check(stream.ReadByte() == -1, "entrada");
            return data;
        }
        Check(Encoding.UTF8.GetString(Read("mimetype")) == Mime, "mimetype");
        var doc = Migrate(JsonSerializer.Deserialize<ImageDocument>(Read("manifest.json"), Json) ?? throw new InvalidDataException());
        Validate(doc);
        var project = new ImageProject(doc);
        foreach (var id in doc.Layers.Where(c => c.Tipo == "foto").Select(c => c.Asset!).Distinct())
            Check(project.Import(Read("assets/" + id)).Id == id, "foto corrompida");
        return project;
    }

    public void Save(Stream output)
    {
        using var zip = new ZipArchive(output, ZipArchiveMode.Create, true);
        void Write(string name, byte[] bytes)
        {
            using var dest = zip.CreateEntry(name, CompressionLevel.NoCompression).Open();
            dest.Write(bytes);
        }
        Write("mimetype", Encoding.UTF8.GetBytes(Mime));
        Write("manifest.json", JsonSerializer.SerializeToUtf8Bytes(Document, Json));
        foreach (var id in Document.Layers.Where(c => c.Tipo == "foto").Select(c => c.Asset!).Distinct())
            Write("assets/" + id, assets[id]);
    }

    /// <summary>Grava o projeto em pasta local (`manifest.json` + `assets/&lt;sha256&gt;`) para biblioteca e SLT Cloud.</summary>
    public void SaveToDirectory(string directory)
    {
        Directory.CreateDirectory(directory);
        var assetsDir = Path.Combine(directory, "assets");
        Directory.CreateDirectory(assetsDir);
        foreach (var id in Document.Layers.Where(c => c.Tipo == "foto").Select(c => c.Asset!).Distinct())
        {
            var dest = Path.Combine(assetsDir, id);
            if (!File.Exists(dest))
            {
                var tmp = $"{dest}.{Guid.NewGuid():N}.tmp";
                File.WriteAllBytes(tmp, assets[id]);
                File.Move(tmp, dest, overwrite: true);
            }
        }
        var mfPath = Path.Combine(directory, "manifest.json");
        var mfTmp = $"{mfPath}.{Guid.NewGuid():N}.tmp";
        File.WriteAllBytes(mfTmp, JsonSerializer.SerializeToUtf8Bytes(Document, Json));
        File.Move(mfTmp, mfPath, overwrite: true);
    }

    /// <summary>Abre um projeto salvo em pasta local (`manifest.json` + `assets/&lt;sha256&gt;`).</summary>
    public static ImageProject OpenFromDirectory(string directory)
    {
        var mfPath = Path.Combine(directory, "manifest.json");
        if (!File.Exists(mfPath)) throw new FileNotFoundException("Projeto de imagem não encontrado.", mfPath);
        var doc = Migrate(JsonSerializer.Deserialize<ImageDocument>(File.ReadAllBytes(mfPath), Json) ?? throw new InvalidDataException());
        Validate(doc);
        var project = new ImageProject(doc);
        var assetsDir = Path.Combine(directory, "assets");
        foreach (var id in doc.Layers.Where(c => c.Tipo == "foto").Select(c => c.Asset!).Distinct())
        {
            var assetPath = Path.Combine(assetsDir, id);
            if (!File.Exists(assetPath)) throw new FileNotFoundException("Uma foto do projeto está ausente.", assetPath);
            Check(project.Import(File.ReadAllBytes(assetPath)).Id == id, "foto corrompida");
        }
        return project;
    }

    /* ------------------------------------------------------------------ desenho */

    private sealed record Raster(SKBitmap Bitmap, double OriginX, double OriginY, double Width, double Height) : IDisposable
    {
        public void Dispose() => Bitmap.Dispose();
    }

    private static SKColor Parse(string hex) => SKColor.Parse(hex);

    /// <summary>As famílias genéricas do ADR-RENDER, com os nomes que o Windows tem.</summary>
    public static SKTypeface Typeface(ImageLayer c)
    {
        var family = c.Fonte switch { "serif" => "Times New Roman", "mono" => "Consolas", _ => "Arial" };
        var weight = c.Fonte == "display" ? SKFontStyleWeight.Black : c.Negrito ? SKFontStyleWeight.Bold : SKFontStyleWeight.Normal;
        return SKTypeface.FromFamilyName(family, weight, SKFontStyleWidth.Normal, c.Italico ? SKFontStyleSlant.Italic : SKFontStyleSlant.Upright) ?? SKTypeface.Default;
    }

    private static SKBitmap NewBitmap(double w, double h) =>
        new(new SKImageInfo(Math.Max(1, (int)Math.Ceiling(w)), Math.Max(1, (int)Math.Ceiling(h)), SKColorType.Rgba8888, SKAlphaType.Premul));

    private static Raster TextRaster(ImageLayer c)
    {
        using var typeface = Typeface(c);
        using var font = new SKFont(typeface, (float)c.Tamanho);
        var lines = (c.Texto ?? "").Split('\n');
        var width = Math.Max(1, lines.Max(l => (double)font.MeasureText(l)));
        var lineHeight = c.Tamanho * c.Entrelinha;
        var height = lines.Length * lineHeight;
        var shadow = c.Sombra is { } s ? Math.Max(Math.Abs(s.X), Math.Abs(s.Y)) + 2 * s.Desfoque : 0;
        var m = Math.Ceiling((c.Contorno?.Largura ?? 0) + shadow + 2);
        var bitmap = NewBitmap(width + 2 * m, height + 2 * m);
        using var canvas = new SKCanvas(bitmap);
        canvas.Clear(SKColors.Transparent);
        using var fill = new SKPaint { IsAntialias = true, Color = Parse(c.Cor) };
        using var stroke = c.Contorno is { Largura: > 0 } o ? new SKPaint { IsAntialias = true, Style = SKPaintStyle.Stroke, StrokeWidth = (float)(o.Largura * 2), Color = Parse(o.Cor), StrokeJoin = SKStrokeJoin.Round } : null;
        // O Canvas 2D mede o desfoque da sombra como 2σ: aqui σ = desfoque / 2.
        using var shadowFilter = c.Sombra is { } sh ? SKImageFilter.CreateDropShadow((float)sh.X, (float)sh.Y, (float)(sh.Desfoque / 2), (float)(sh.Desfoque / 2), Parse(sh.Cor)) : null;
        fill.ImageFilter = shadowFilter;
        if (stroke is not null) stroke.ImageFilter = shadowFilter;
        for (var i = 0; i < lines.Length; i++)
        {
            var w = font.MeasureText(lines[i]);
            var x = m + (c.Alinhamento == "centro" ? (width - w) / 2 : c.Alinhamento == "direita" ? width - w : 0);
            // textBaseline "top" do Canvas: o topo da linha fica no ascendente da fonte.
            var y = m + i * lineHeight - font.Metrics.Ascent;
            if (stroke is not null) canvas.DrawText(lines[i], (float)x, (float)y, SKTextAlign.Left, font, stroke);
            canvas.DrawText(lines[i], (float)x, (float)y, SKTextAlign.Left, font, fill);
        }
        return new Raster(bitmap, -m, -m, width, height);
    }

    private static ImageStroke? ShapeStroke(ImageLayer c)
    {
        var f = c.Forma!;
        if (f.Traco is not null) return f.Traco;
        return f.Tipo is "linha" or "seta" ? new ImageStroke(f.Preenchimento ?? c.Cor, 4) : null;
    }

    public static (double Length, double Half) ArrowHead(double width)
    {
        var length = Math.Max(12, 4 * width);
        return (length, length * 0.6);
    }

    private static Raster ShapeRaster(ImageLayer c)
    {
        var f = c.Forma!;
        var stroke = ShapeStroke(c);
        var head = f.Tipo == "seta" ? ArrowHead(stroke?.Largura ?? 4).Length : 0;
        var m = Math.Ceiling((stroke?.Largura ?? 0) / 2 + head + 2);
        var bitmap = NewBitmap(f.Largura + 2 * m, f.Altura + 2 * m);
        using var canvas = new SKCanvas(bitmap);
        canvas.Clear(SKColors.Transparent);
        canvas.Translate((float)m, (float)m);
        using var path = new SKPath();
        switch (f.Tipo)
        {
            case "retangulo":
                var r = (float)Math.Min(f.Raio, Math.Min(f.Largura / 2, f.Altura / 2));
                path.AddRoundRect(new SKRect(0, 0, (float)f.Largura, (float)f.Altura), r, r);
                break;
            case "elipse": path.AddOval(new SKRect(0, 0, (float)f.Largura, (float)f.Altura)); break;
            case "poligono":
                var pts = f.Pontos!;
                path.MoveTo((float)(pts[0][0] * f.Largura), (float)(pts[0][1] * f.Altura));
                foreach (var p in pts.Skip(1)) path.LineTo((float)(p[0] * f.Largura), (float)(p[1] * f.Altura));
                path.Close();
                break;
            default: path.MoveTo(0, 0); path.LineTo((float)f.Largura, (float)f.Altura); break;
        }
        if (f.Preenchimento is not null && f.Tipo is not ("linha" or "seta"))
        {
            using var paint = new SKPaint { IsAntialias = true, Color = Parse(f.Preenchimento) };
            canvas.DrawPath(path, paint);
        }
        if (stroke is not null)
        {
            using var paint = new SKPaint { IsAntialias = true, Style = SKPaintStyle.Stroke, StrokeWidth = (float)stroke.Largura, Color = Parse(stroke.Cor), StrokeJoin = SKStrokeJoin.Round, StrokeCap = SKStrokeCap.Round };
            canvas.DrawPath(path, paint);
            if (f.Tipo == "seta")
            {
                var (length, half) = ArrowHead(stroke.Largura);
                canvas.Save();
                canvas.Translate((float)f.Largura, (float)f.Altura);
                canvas.RotateRadians((float)Math.Atan2(f.Altura, f.Largura));
                using var tip = new SKPath();
                tip.MoveTo(0, 0);
                tip.LineTo((float)-length, (float)half);
                tip.LineTo((float)-length, (float)-half);
                tip.Close();
                using var tipPaint = new SKPaint { IsAntialias = true, Color = Parse(stroke.Cor) };
                canvas.DrawPath(tip, tipPaint);
                canvas.Restore();
            }
        }
        return new Raster(bitmap, -m, -m, f.Largura, f.Altura);
    }

    /// <summary>O σ máximo, em pixels, de um desfoque feito na cópia reduzida da foto.</summary>
    private const double ReducedSigma = 8;

    private Raster? PhotoRaster(ImageLayer c)
    {
        if (c.Asset is null || !assets.TryGetValue(c.Asset, out var bytes)) return null;
        using var source = new MagickImage(bytes);
        source.ColorSpace = ColorSpace.sRGB;
        var w = (int)source.Width;
        var h = (int)source.Height;
        // Q16-HDRI: ToByteArray(Rgba) sai em 16 bits; a coleção de pixels entrega 8 bits por canal.
        using var pixels = source.GetPixelsUnsafe();
        var rgba = pixels.ToByteArray("RGBA") ?? throw new InvalidDataException("foto");
        if (rgba.Length != w * h * 4) throw new InvalidDataException("foto");
        var bitmap = new SKBitmap(new SKImageInfo(w, h, SKColorType.Rgba8888, SKAlphaType.Unpremul));
        System.Runtime.InteropServices.Marshal.Copy(rgba, 0, bitmap.GetPixels(), rgba.Length);
        return new Raster(bitmap, 0, 0, w, h);
    }

    /// <summary>O conteúdo da camada com os ajustes, no tamanho dela (antes da transformação).</summary>
    private Raster? LayerRaster(ImageLayer c)
    {
        var r = c.Tipo switch { "foto" => PhotoRaster(c), "texto" => TextRaster(c), _ => ShapeRaster(c) };
        if (r is null || c.Ajustes.IsNeutral) return r;
        // Os ajustes trabalham sem pré-multiplicar, como o ImageData do navegador.
        var info = new SKImageInfo(r.Bitmap.Width, r.Bitmap.Height, SKColorType.Rgba8888, SKAlphaType.Unpremul);
        var plain = new SKBitmap(info);
        using (var image = SKImage.FromBitmap(r.Bitmap)) image.ReadPixels(info, plain.GetPixels(), info.RowBytes, 0, 0);
        // Um desfoque forte (o fundo desfocado da composição) já apaga os detalhes finos: a foto é
        // desfocada numa cópia reduzida, com σ de até 8 pixels, e volta ao tamanho com filtro, como no
        // Android e no site. Grão e nitidez precisam do tamanho real.
        var sigma = c.Ajustes.Desfoque / 2;
        if (c.Tipo == "foto" && sigma > ReducedSigma && c.Ajustes.Granulacao == 0 && c.Ajustes.Nitidez == 0)
        {
            var scale = ReducedSigma / sigma;
            var small = new SKImageInfo(Math.Max(1, (int)Math.Round(info.Width * scale)), Math.Max(1, (int)Math.Round(info.Height * scale)), SKColorType.Rgba8888, SKAlphaType.Unpremul);
            var sampling = new SKSamplingOptions(SKFilterMode.Linear, SKMipmapMode.Linear);
            using var reduced = plain.Resize(small, sampling);
            var data = new byte[small.BytesSize];
            System.Runtime.InteropServices.Marshal.Copy(reduced.GetPixels(), data, 0, data.Length);
            ImageAdjustments.Apply(data, small.Width, small.Height, c.Ajustes with { Desfoque = c.Ajustes.Desfoque * small.Width / info.Width }, ImageAdjustments.SeedOf(c.Id));
            System.Runtime.InteropServices.Marshal.Copy(data, 0, reduced.GetPixels(), data.Length);
            var back = reduced.Resize(info, new SKSamplingOptions(SKFilterMode.Linear, SKMipmapMode.None));
            plain.Dispose();
            r.Dispose();
            return r with { Bitmap = back };
        }
        var buffer = new byte[info.BytesSize];
        System.Runtime.InteropServices.Marshal.Copy(plain.GetPixels(), buffer, 0, buffer.Length);
        ImageAdjustments.Apply(buffer, info.Width, info.Height, c.Ajustes, ImageAdjustments.SeedOf(c.Id));
        System.Runtime.InteropServices.Marshal.Copy(buffer, 0, plain.GetPixels(), buffer.Length);
        r.Dispose();
        return r with { Bitmap = plain };
    }

    /// <summary>Pixel do raster → tela: translação · rotação · escala · perspectiva · origem.</summary>
    private static SKMatrix LayerMatrix(ImageLayer c, Raster r)
    {
        var rad = c.Angulo * Math.PI / 180;
        var cos = Math.Cos(rad) * c.Escala;
        var sin = Math.Sin(rad) * c.Escala;
        double[] affine = [cos, -sin, c.X, sin, cos, c.Y, 0, 0, 1];
        double[] persp = c.Perspectiva is { } p ? ImageAdjustments.Homography(r.Width, r.Height, ImageAdjustments.PerspectiveCorners(r.Width, r.Height, p)) : [1, 0, 0, 0, 1, 0, 0, 0, 1];
        double[] origin = [1, 0, r.OriginX, 0, 1, r.OriginY, 0, 0, 1];
        var m = Multiply(Multiply(affine, persp), origin);
        return new SKMatrix((float)m[0], (float)m[1], (float)m[2], (float)m[3], (float)m[4], (float)m[5], (float)m[6], (float)m[7], (float)m[8]);
    }

    private static double[] Multiply(double[] a, double[] b) =>
    [
        a[0] * b[0] + a[1] * b[3] + a[2] * b[6], a[0] * b[1] + a[1] * b[4] + a[2] * b[7], a[0] * b[2] + a[1] * b[5] + a[2] * b[8],
        a[3] * b[0] + a[4] * b[3] + a[5] * b[6], a[3] * b[1] + a[4] * b[4] + a[5] * b[7], a[3] * b[2] + a[4] * b[5] + a[5] * b[8],
        a[6] * b[0] + a[7] * b[3] + a[8] * b[6], a[6] * b[1] + a[7] * b[4] + a[8] * b[7], a[6] * b[2] + a[7] * b[5] + a[8] * b[8],
    ];

    /// <summary>A máscara (cobertura no alfa) no tamanho da tela.</summary>
    private static SKBitmap MaskBitmap(ImageMask m, int w, int h)
    {
        var bitmap = NewBitmap(w, h);
        using var canvas = new SKCanvas(bitmap);
        if (m.Tipo == "pincel")
        {
            canvas.Clear(SKColors.White);
            foreach (var t in m.Tracos!)
            {
                var step = Math.Max(1, t.Raio * 0.25);
                using var paint = new SKPaint { IsAntialias = true, BlendMode = t.Apagar ? SKBlendMode.DstOut : SKBlendMode.SrcOver };
                void Dab(double x, double y)
                {
                    using var shader = SKShader.CreateRadialGradient(new SKPoint((float)x, (float)y), (float)t.Raio,
                        [SKColors.White, SKColors.White.WithAlpha(0)], [(float)t.Dureza, 1], SKShaderTileMode.Clamp);
                    paint.Shader = shader;
                    canvas.DrawCircle((float)x, (float)y, (float)t.Raio, paint);
                }
                for (var i = 0; i < t.Pontos.Length; i++)
                {
                    var (x, y) = (t.Pontos[i][0], t.Pontos[i][1]);
                    if (i == 0) { Dab(x, y); continue; }
                    var (ax, ay) = (t.Pontos[i - 1][0], t.Pontos[i - 1][1]);
                    var steps = Math.Max(1, (int)Math.Ceiling(Math.Sqrt((x - ax) * (x - ax) + (y - ay) * (y - ay)) / step));
                    for (var s = 1; s <= steps; s++) Dab(ax + (x - ax) * s / steps, ay + (y - ay) * s / steps);
                }
            }
            if (m.Invertida)
            {
                using var xor = new SKPaint { Color = SKColors.White, BlendMode = SKBlendMode.Xor };
                canvas.DrawRect(0, 0, w, h, xor);
            }
            return bitmap;
        }
        var pixels = new byte[w * h * 4];
        for (var y = 0; y < h; y++)
            for (var x = 0; x < w; x++)
            {
                var a = (byte)Math.Floor(ImageAdjustments.GradientCoverage(m, x + 0.5, y + 0.5) * 255 + 0.5);
                var o = (y * w + x) * 4;
                // Pré-multiplicado: branco com alfa a vira (a, a, a, a).
                pixels[o] = pixels[o + 1] = pixels[o + 2] = pixels[o + 3] = a;
            }
        System.Runtime.InteropServices.Marshal.Copy(pixels, 0, bitmap.GetPixels(), pixels.Length);
        return bitmap;
    }

    private static SKBlendMode Blend(string mode) => mode switch
    {
        "multiply" => SKBlendMode.Multiply, "screen" => SKBlendMode.Screen, "overlay" => SKBlendMode.Overlay, "darken" => SKBlendMode.Darken,
        "lighten" => SKBlendMode.Lighten, "color-dodge" => SKBlendMode.ColorDodge, "color-burn" => SKBlendMode.ColorBurn,
        "hard-light" => SKBlendMode.HardLight, "soft-light" => SKBlendMode.SoftLight, "difference" => SKBlendMode.Difference,
        "exclusion" => SKBlendMode.Exclusion, "hue" => SKBlendMode.Hue, "saturation" => SKBlendMode.Saturation, "color" => SKBlendMode.Color,
        "luminosity" => SKBlendMode.Luminosity, _ => SKBlendMode.SrcOver,
    };

    /// <summary>A camada posta na tela (transformada e com a máscara), antes da opacidade e da mistura.</summary>
    private SKBitmap? LayerOnCanvas(ImageLayer c, int w, int h)
    {
        using var r = LayerRaster(c);
        if (r is null) return null;
        var bitmap = NewBitmap(w, h);
        using var canvas = new SKCanvas(bitmap);
        canvas.Clear(SKColors.Transparent);
        canvas.SetMatrix(LayerMatrix(c, r));
        using (var image = SKImage.FromBitmap(r.Bitmap))
        using (var paint = new SKPaint { IsAntialias = true })
            canvas.DrawImage(image, 0, 0, new SKSamplingOptions(SKFilterMode.Linear, SKMipmapMode.Linear), paint);
        canvas.ResetMatrix();
        if (c.Mascara is { } m)
        {
            using var mask = MaskBitmap(m, w, h);
            using var paint = new SKPaint { BlendMode = SKBlendMode.DstIn };
            canvas.DrawBitmap(mask, 0, 0, paint);
        }
        return bitmap;
    }

    /// <summary>A composição inteira em RGBA8 pré-multiplicado.</summary>
    public SKBitmap Compose()
    {
        var (w, h) = (Document.Canvas.Width, Document.Canvas.Height);
        var result = NewBitmap(w, h);
        using var canvas = new SKCanvas(result);
        canvas.Clear(SKColors.Transparent);
        if (Document.Canvas.Fundo is { } fundo) canvas.Clear(Parse(fundo));
        SKBitmap? baseLayer = null;
        var owned = new List<SKBitmap>();
        try
        {
            foreach (var c in Document.Layers)
            {
                var layer = LayerOnCanvas(c, w, h);
                if (layer is not null) owned.Add(layer);
                if (!c.Recorte) baseLayer = layer;
                if (!c.Visivel || layer is null) continue;
                var draw = layer;
                if (c.Recorte)
                {
                    // Recorte: só aparece onde a camada de base (a primeira abaixo sem recorte) tem alfa.
                    draw = NewBitmap(w, h);
                    owned.Add(draw);
                    using var clip = new SKCanvas(draw);
                    clip.Clear(SKColors.Transparent);
                    clip.DrawBitmap(layer, 0, 0);
                    if (baseLayer is not null) { using var dstIn = new SKPaint { BlendMode = SKBlendMode.DstIn }; clip.DrawBitmap(baseLayer, 0, 0, dstIn); }
                    else clip.Clear(SKColors.Transparent);
                }
                using var paint = new SKPaint { BlendMode = Blend(c.Mistura), Color = SKColors.White.WithAlpha((byte)Math.Floor(c.Opacidade * 255 + 0.5)) };
                canvas.DrawBitmap(draw, 0, 0, paint);
            }
        }
        finally
        {
            foreach (var b in owned) b.Dispose();
        }
        return result;
    }

    public byte[] Render(MagickFormat format, SltiUpscaler? upscaler = null)
    {
        using var bitmap = Compose();
        using var enlarged = upscaler?.Apply(bitmap);
        using var png = (enlarged ?? bitmap).Encode(SKEncodedImageFormat.Png, 100);
        if (format == MagickFormat.Png) return png.ToArray();
        using var result = new MagickImage(png.ToArray()) { Quality = 100 };
        if (format == MagickFormat.Jxl) result.Depth = 8;
        return result.ToByteArray(format);
    }
}
