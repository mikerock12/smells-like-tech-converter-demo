using System.IO.Compression;
using System.Text.Json;

namespace SmellsLikeTech.Converter.Engine.Image;

public static class PlayerImageBundle
{
    public const long OutputLimit = 64L * 1024 * 1024;

    public static async Task WriteAsync(Stream output, PlayerImagePreview preview, CancellationToken token = default)
    {
        using var archive = new ZipArchive(output, ZipArchiveMode.Create, leaveOpen: true);
        var manifest = new
        {
            schema = "slt.player.image-preview.v1",
            format = preview.Metadata.Format,
            width = preview.Metadata.Width,
            height = preview.Metadata.Height,
            bitDepth = preview.Metadata.BitDepth,
            floatHdr = preview.Metadata.FloatHdr,
            alpha = preview.Metadata.Alpha,
            grayscale = preview.Metadata.Grayscale,
            animated = preview.Metadata.Animated,
            frameCount = preview.Metadata.FrameCount,
            loops = preview.Metadata.Loops,
            orientation = preview.Metadata.Orientation,
            colorSpace = preview.Metadata.ColorSpace,
            embeddedPreview = preview.Metadata.EmbeddedPreview,
            exif = preview.Metadata.Exif,
            xmp = preview.Metadata.Xmp,
            iptc = preview.Metadata.Iptc,
            icc = preview.Metadata.Icc,
            gps = preview.Metadata.Gps,
            durationsMs = preview.Frames.Select(frame => frame.DurationMs).ToArray(),
            files = preview.Frames.Select((frame, index) => $"frame-{index:D3}.png").ToArray(),
        };
        var entry = archive.CreateEntry("manifest.json", CompressionLevel.NoCompression);
        await using (var writer = new StreamWriter(entry.Open()))
            await writer.WriteAsync(JsonSerializer.Serialize(manifest).AsMemory(), token);
        foreach (var (frame, index) in preview.Frames.Select((frame, index) => (frame, index)))
        {
            token.ThrowIfCancellationRequested();
            var image = archive.CreateEntry($"frame-{index:D3}.png", CompressionLevel.NoCompression);
            await using var stream = image.Open();
            await stream.WriteAsync(frame.Png, token);
            if (output.Length > OutputLimit) throw new InvalidDataException("A prévia excede 64 MiB.");
        }
    }
}
