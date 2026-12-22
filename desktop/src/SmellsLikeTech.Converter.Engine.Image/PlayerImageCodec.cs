using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;
using ImageMagick;
using SkiaSharp;
using SmellsLikeTech.Converter.Core.Player;

namespace SmellsLikeTech.Converter.Engine.Image;

public sealed record PlayerImageMetadata
{
    public required string Format { get; init; }
    public uint Width { get; init; }
    public uint Height { get; init; }
    public int? BitDepth { get; init; }
    public bool FloatHdr { get; init; }
    public bool Alpha { get; init; }
    public bool Grayscale { get; init; }
    public bool Animated { get; init; }
    public int FrameCount { get; init; }
    public int Loops { get; init; }
    public int? Orientation { get; init; }
    public string? ColorSpace { get; init; }
    public bool EmbeddedPreview { get; init; }
    public IReadOnlyDictionary<string, string> Exif { get; init; } = new Dictionary<string, string>();
    public string? Xmp { get; init; }
    public string? Iptc { get; init; }
    public string? Icc { get; init; }
    public string? Gps { get; init; }
}

public sealed record PlayerImageFrame(byte[] Png, int DurationMs);
public sealed record PlayerImagePreview(PlayerImageMetadata Metadata, IReadOnlyList<PlayerImageFrame> Frames);

/// <summary>Prévia SDR limitada de formatos técnicos, com metadados locais e original intacto.</summary>
public static class PlayerImageCodec
{
    public const long InputLimit = 64L * 1024 * 1024;
    public const int FrameLimit = 120;
    private static readonly HashSet<string> RawExtensions = new(StringComparer.OrdinalIgnoreCase)
        { ".dng", ".cr2", ".cr3", ".nef", ".arw", ".raf", ".orf", ".rw2", ".pef" };

    public static PlayerImagePreview Decode(string path, CancellationToken token = default)
    {
        var info = new FileInfo(path);
        if (!info.Exists || info.Length is < 1 or > InputLimit) throw new InvalidDataException("A imagem está vazia ou excede 64 MiB.");
        if (Path.GetExtension(path).Equals(".svg", StringComparison.OrdinalIgnoreCase))
        {
            var sanitized = PlayerSvgSanitizer.Sanitize(File.ReadAllText(path, Encoding.UTF8));
            var temporary = Path.Combine(Path.GetTempPath(), Guid.NewGuid().ToString("N") + ".svg");
            try
            {
                File.WriteAllText(temporary, sanitized, new UTF8Encoding(false));
                return DecodeRaster(temporary, token, "SVG · sanitizado");
            }
            finally { File.Delete(temporary); }
        }
        if (Path.GetExtension(path).Equals(".jxl", StringComparison.OrdinalIgnoreCase))
        {
            var tools = JpegXlTools.Find() ?? throw new InvalidDataException("A libjxl não está disponível.");
            var preview = Path.Combine(Path.GetTempPath(), Guid.NewGuid().ToString("N") + ".apng");
            try
            {
                tools.DecodePreview(path, preview, token);
                return DecodeRaster(preview, token, JxlFormat(tools.Info(path, token)), JxlMetadata(tools.Info(path, token)));
            }
            finally { File.Delete(preview); }
        }
        if (RawExtensions.Contains(Path.GetExtension(path)))
        {
            var preview = PlayerRawPreview.Create(path);
            try { return DecodeRaster(preview, token, "RAW · prévia embutida", embeddedPreview: true); }
            finally { File.Delete(preview); }
        }
        return DecodeRaster(path, token);
    }

    private static string JxlFormat(string info)
    {
        if (info.Contains("32-bit float", StringComparison.OrdinalIgnoreCase)) return "JPEG XL · float/HDR";
        if (info.Contains("JPEG XL animation", StringComparison.OrdinalIgnoreCase)) return "JPEG XL · animado";
        return "JPEG XL";
    }

    private static Dictionary<string, object?> JxlMetadata(string info)
    {
        var values = new Dictionary<string, object?>();
        var depth = Regex.Match(info, @"(\d+)-bit(?: float)?(?: \(\d+ exponent bits\))? (Grayscale|RGB)(?:\+Alpha)?", RegexOptions.IgnoreCase);
        if (depth.Success)
        {
            values["bitDepth"] = int.Parse(depth.Groups[1].Value, CultureInfo.InvariantCulture);
            values["grayscale"] = depth.Groups[2].Value.Equals("Grayscale", StringComparison.OrdinalIgnoreCase);
            values["alpha"] = info.Contains("+Alpha", StringComparison.OrdinalIgnoreCase);
        }
        values["floatHdr"] = info.Contains("32-bit float", StringComparison.OrdinalIgnoreCase);
        values["animated"] = info.Contains("JPEG XL animation", StringComparison.OrdinalIgnoreCase);
        values["colorSpace"] = info.Contains("Transfer function: PQ", StringComparison.OrdinalIgnoreCase) ? "Rec.2100 PQ" :
            info.Contains("Color space: Grayscale", StringComparison.OrdinalIgnoreCase) ? "Grayscale" : "sRGB";
        values["loops"] = info.Contains("Animation length", StringComparison.OrdinalIgnoreCase) && !info.Contains("(looping)", StringComparison.OrdinalIgnoreCase) ? 1 : 0;
        return values;
    }

    private static PlayerImagePreview DecodeRaster(string path, CancellationToken token, string? format = null, IReadOnlyDictionary<string, object?>? extra = null, bool embeddedPreview = false)
    {
        if (path.EndsWith(".apng", StringComparison.OrdinalIgnoreCase)) return DecodeApng(path, token, format, extra);
        using var images = new MagickImageCollection();
        if (path.EndsWith(".apng", StringComparison.OrdinalIgnoreCase)) images.Read("apng:" + path);
        else if (RawExtensions.Contains(Path.GetExtension(path))) images.Read(path, new MagickReadSettings { Format = MagickFormat.Tiff });
        else images.Read(path);
        if (images.Count is < 1 or > FrameLimit) throw new InvalidDataException("A imagem não tem quadros ou excede 120 páginas/quadros.");
        if (images.Count > 1 && !path.EndsWith(".apng", StringComparison.OrdinalIgnoreCase)) images.Coalesce();
        var frames = new List<PlayerImageFrame>(images.Count);

        uint originalWidth = 0, originalHeight = 0;
        var first = images[0];
        var raw = RawExtensions.Contains(Path.GetExtension(path));
        foreach (var image in images)
        {
            token.ThrowIfCancellationRequested();
            originalWidth = Math.Max(originalWidth, image.Width);
            originalHeight = Math.Max(originalHeight, image.Height);
            if ((ulong)image.Width * image.Height > 128UL * 1024 * 1024) throw new InvalidDataException("A imagem excede 128 megapixels.");
            if (image.Width > 1600 || image.Height > 1600) image.Resize(1600, 1600);
            image.AutoOrient();
            image.ColorSpace = ImageMagick.ColorSpace.sRGB;
            using var output = new MemoryStream();
            image.Depth = 16;
            image.Write(output, MagickFormat.Png);
            frames.Add(new PlayerImageFrame(output.ToArray(), Math.Max(0, (int)image.AnimationDelay * 10)));

        }
        var exif = new Dictionary<string, string>();
        var profile = first.GetExifProfile();
        if (profile is not null)
            foreach (var value in profile.Values.Take(256))
            {
                var text = Convert.ToString(value.GetValue(), CultureInfo.InvariantCulture) ?? "";
                exif[value.Tag.ToString()] = text.Length > 1024 ? text[..1024] : text;
            }
        var xmp = first.GetXmpProfile()?.ToXDocument()?.ToString();
        var iptcProfile = first.GetIptcProfile();
        var iptc = iptcProfile is null ? null : string.Join("\n", iptcProfile.Values.Take(256).Select(value => $"{value.Tag}: {value.Value}"));
        var icc = first.GetColorProfile()?.ToByteArray();
        var metadata = new PlayerImageMetadata
        {
            Format = format ?? first.Format.ToString(),
            Width = originalWidth,
            Height = originalHeight,
            BitDepth = extra?.TryGetValue("bitDepth", out var depth) == true && depth is int bits ? bits : (int)first.Depth,
            FloatHdr = extra?.TryGetValue("floatHdr", out var hdr) == true && hdr is bool floating && floating,
            Alpha = extra?.TryGetValue("alpha", out var alpha) == true && alpha is bool hasAlpha ? hasAlpha : first.HasAlpha,
            Grayscale = extra?.TryGetValue("grayscale", out var gray) == true && gray is bool grayscale && grayscale || first.ColorType == ColorType.Grayscale,
            Animated = extra?.TryGetValue("animated", out var animated) == true && animated is bool motion ? motion : images.Count > 1,
            FrameCount = images.Count,
            Loops = extra?.TryGetValue("loops", out var loops) == true && loops is int count ? count : (int)first.AnimationIterations,
            Orientation = first.Orientation == OrientationType.Undefined ? null : (int)first.Orientation,
            ColorSpace = extra?.TryGetValue("colorSpace", out var color) == true && color is string space ? space : first.ColorSpace.ToString(),
            EmbeddedPreview = raw || embeddedPreview || first.Format == MagickFormat.Psd,
            Exif = exif,
            Xmp = xmp?.Length > 16384 ? xmp[..16384] : xmp,
            Iptc = iptc,
            Icc = icc is null ? null : $"ICC · {icc.Length} bytes",
            Gps = Gps(profile),
        };
        return new PlayerImagePreview(metadata, frames);
    }

    private static PlayerImagePreview DecodeApng(string path, CancellationToken token, string? format, IReadOnlyDictionary<string, object?>? extra)
    {
        var animation = PlayerApngInfo.Read(path);
        var frames = PlayerApngInfo.DecodeFrames(path, token).Select(frame =>
        {
            using var bitmap = SKBitmap.Decode(frame.Png) ?? throw new InvalidDataException("Quadro APNG inválido.");
            if (bitmap.Width <= 1600 && bitmap.Height <= 1600) return frame;
            var scale = Math.Min(1600f / bitmap.Width, 1600f / bitmap.Height);
            using var output = bitmap.Resize(new SKImageInfo(Math.Max(1, (int)(bitmap.Width * scale)), Math.Max(1, (int)(bitmap.Height * scale)), SKColorType.Rgba8888, SKAlphaType.Unpremul), new SKSamplingOptions(SKFilterMode.Linear, SKMipmapMode.Nearest));
            using var image = SKImage.FromBitmap(output);
            using var data = image.Encode(SKEncodedImageFormat.Png, 100);
            return new PlayerImageFrame(data.ToArray(), frame.DurationMs);
        }).ToArray();
        var metadata = new PlayerImageMetadata
        {
            Format = format ?? "APNG",
            Width = animation.Width,
            Height = animation.Height,
            BitDepth = extra?.TryGetValue("bitDepth", out var depth) == true && depth is int bits ? bits : 8,
            FloatHdr = extra?.TryGetValue("floatHdr", out var hdr) == true && hdr is bool floating && floating,
            Alpha = extra?.TryGetValue("alpha", out var alpha) == true && alpha is bool hasAlpha ? hasAlpha : true,
            Grayscale = extra?.TryGetValue("grayscale", out var gray) == true && gray is bool grayscale && grayscale,
            Animated = animation.Frames > 1,
            FrameCount = animation.Frames,
            Loops = extra?.TryGetValue("loops", out var loops) == true && loops is int count ? count : animation.Loops,
            ColorSpace = extra?.TryGetValue("colorSpace", out var color) == true && color is string space ? space : "sRGB",
            EmbeddedPreview = false,
        };
        return new PlayerImagePreview(metadata, frames);
    }

    private static string? Gps(IExifProfile? profile)
    {
        if (profile is null) return null;
        var latitude = profile.GetValue(ExifTag.GPSLatitude)?.ToString();
        var longitude = profile.GetValue(ExifTag.GPSLongitude)?.ToString();
        if (latitude is null || longitude is null) return null;
        return $"{latitude} {profile.GetValue(ExifTag.GPSLatitudeRef)}, {longitude} {profile.GetValue(ExifTag.GPSLongitudeRef)}";
    }
}
