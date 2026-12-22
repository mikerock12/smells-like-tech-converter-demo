using System.Buffers.Binary;
using SkiaSharp;

namespace SmellsLikeTech.Converter.Engine.Image;

public sealed record PlayerApngInfo(int Frames, int Loops, IReadOnlyList<int> DurationsMs, uint Width, uint Height)
{
    private sealed record Frame(uint Width, uint Height, uint X, uint Y, int Duration, byte Dispose, byte Blend, List<byte[]> Data);
    private static readonly byte[] Signature = [137, 80, 78, 71, 13, 10, 26, 10];

    private static (byte[] Header, List<(string Type, byte[] Content)> Global, List<Frame> Frames, int Loops) Parse(string path, int limit)
    {
        var bytes = File.ReadAllBytes(path);
        if (bytes.Length < 8 || !bytes.AsSpan(0, 8).SequenceEqual(Signature)) throw new InvalidDataException("PNG inválido.");
        byte[]? header = null;
        var global = new List<(string Type, byte[] Content)>();
        var frames = new List<Frame>();
        var loops = 1;
        uint width = 0, height = 0, x = 0, y = 0;
        int duration = 0;
        byte dispose = 0, blend = 0;
        List<byte[]>? data = null;
        for (var offset = 8; offset + 12 <= bytes.Length;)
        {
            var length = checked((int)BinaryPrimitives.ReadUInt32BigEndian(bytes.AsSpan(offset, 4)));
            var type = System.Text.Encoding.ASCII.GetString(bytes, offset + 4, 4);
            var start = offset + 8;
            if (length < 0 || start + length + 4 > bytes.Length) throw new InvalidDataException("PNG truncado.");
            var content = bytes.AsSpan(start, length).ToArray();
            if (type == "IHDR") header = content;
            else if (type == "acTL" && length == 8) loops = checked((int)BinaryPrimitives.ReadUInt32BigEndian(content.AsSpan(4, 4)));
            else if (type == "fcTL" && length == 26)
            {
                if (data is not null) frames.Add(new Frame(width, height, x, y, duration, dispose, blend, data));
                width = BinaryPrimitives.ReadUInt32BigEndian(content.AsSpan(4, 4));
                height = BinaryPrimitives.ReadUInt32BigEndian(content.AsSpan(8, 4));
                x = BinaryPrimitives.ReadUInt32BigEndian(content.AsSpan(12, 4));
                y = BinaryPrimitives.ReadUInt32BigEndian(content.AsSpan(16, 4));
                var numerator = BinaryPrimitives.ReadUInt16BigEndian(content.AsSpan(20, 2));
                var denominator = BinaryPrimitives.ReadUInt16BigEndian(content.AsSpan(22, 2));
                duration = denominator == 0 ? numerator * 10 : numerator * 1000 / denominator;
                dispose = content[24];
                blend = content[25];
                data = [];
            }
            else if (type == "IDAT") (data ??= []).Add(content);
            else if (type == "fdAT" && length >= 4) (data ??= []).Add(content[4..]);
            else if (type is not ("IEND" or "acTL" or "fcTL" or "fdAT")) global.Add((type, content));
            offset = start + length + 4;
        }
        if (data is not null) frames.Add(new Frame(width, height, x, y, duration, dispose, blend, data));
        if (header is null || header.Length != 13 || frames.Count < 1 || frames.Count > limit) throw new InvalidDataException("APNG inválido ou fora do limite.");
        var canvasWidth = BinaryPrimitives.ReadUInt32BigEndian(header.AsSpan(0, 4));
        var canvasHeight = BinaryPrimitives.ReadUInt32BigEndian(header.AsSpan(4, 4));
        frames = frames.Select(frame => frame.Width == 0 || frame.Height == 0 ? frame with { Width = canvasWidth, Height = canvasHeight } : frame).ToList();
        return (header, global, frames, loops);
    }

    private static uint Crc(ReadOnlySpan<byte> bytes)
    {
        var crc = 0xffffffffU;
        foreach (var value in bytes)
        {
            crc ^= value;
            for (var bit = 0; bit < 8; bit++) crc = (crc >> 1) ^ (0xedb88320U & (uint)-(int)(crc & 1));
        }
        return ~crc;
    }

    private static void Chunk(Stream output, string type, byte[] content)
    {
        Span<byte> number = stackalloc byte[4];
        BinaryPrimitives.WriteUInt32BigEndian(number, (uint)content.Length);
        output.Write(number);
        var name = System.Text.Encoding.ASCII.GetBytes(type);
        output.Write(name);
        output.Write(content);
        BinaryPrimitives.WriteUInt32BigEndian(number, Crc([.. name, .. content]));
        output.Write(number);
    }

    private static byte[] Standalone(byte[] header, List<(string Type, byte[] Content)> global, Frame frame)
    {
        var dimensions = (byte[])header.Clone();
        BinaryPrimitives.WriteUInt32BigEndian(dimensions.AsSpan(0, 4), frame.Width);
        BinaryPrimitives.WriteUInt32BigEndian(dimensions.AsSpan(4, 4), frame.Height);
        using var png = new MemoryStream();
        png.Write(Signature);
        Chunk(png, "IHDR", dimensions);
        foreach (var entry in global) Chunk(png, entry.Type, entry.Content);
        foreach (var data in frame.Data) Chunk(png, "IDAT", data);
        Chunk(png, "IEND", []);
        return png.ToArray();
    }

    public static IReadOnlyList<PlayerImageFrame> DecodeFrames(string path, CancellationToken token) =>
        [.. EnumerateFrames(path, PlayerImageCodec.FrameLimit, token)];

    /// <summary>Os quadros já compostos na tela inteira, um de cada vez.</summary>
    public static IEnumerable<PlayerImageFrame> EnumerateFrames(string path, int limit, CancellationToken token)
    {
        var (header, global, frames, _) = Parse(path, limit);
        var canvasWidth = checked((int)BinaryPrimitives.ReadUInt32BigEndian(header.AsSpan(0, 4)));
        var canvasHeight = checked((int)BinaryPrimitives.ReadUInt32BigEndian(header.AsSpan(4, 4)));
        if ((long)canvasWidth * canvasHeight > 128L * 1024 * 1024) throw new InvalidDataException("A animação excede 128 megapixels.");
        using var canvas = new SKBitmap(new SKImageInfo(canvasWidth, canvasHeight, SKColorType.Rgba8888, SKAlphaType.Unpremul));
        canvas.Erase(SKColors.Transparent);
        SKBitmap? previous = null;
        byte previousDispose = 0;
        var previousArea = SKRect.Empty;
        foreach (var frame in frames)
        {
            token.ThrowIfCancellationRequested();
            // "Fundo" limpa só a área do quadro anterior, não a tela toda.
            if (previousDispose == 1) Clear(canvas, previousArea);
            else if (previousDispose == 2 && previous is not null) previous.CopyTo(canvas);
            previous?.Dispose();
            previous = null;
            if (frame.Dispose == 2) previous = canvas.Copy();
            using var decoded = SKBitmap.Decode(Standalone(header, global, frame)) ?? throw new InvalidDataException("Quadro APNG inválido.");
            if (frame.X + frame.Width > (uint)canvasWidth || frame.Y + frame.Height > (uint)canvasHeight) throw new InvalidDataException("Quadro fora do canvas APNG.");
            var area = new SKRect(frame.X, frame.Y, frame.X + frame.Width, frame.Y + frame.Height);
            if (frame.Blend == 0) Clear(canvas, area);
            using (var painter = new SKCanvas(canvas)) painter.DrawBitmap(decoded, frame.X, frame.Y);
            using var image = SKImage.FromBitmap(canvas);
            using var png = image.Encode(SKEncodedImageFormat.Png, 100);
            previousDispose = frame.Dispose;
            previousArea = area;
            yield return new PlayerImageFrame(png.ToArray(), frame.Duration);
        }
        previous?.Dispose();
    }

    private static void Clear(SKBitmap canvas, SKRect area)
    {
        using var painter = new SKCanvas(canvas);
        painter.ClipRect(area);
        painter.Clear(SKColors.Transparent);
    }

    public static PlayerApngInfo Read(string path) => Read(path, PlayerImageCodec.FrameLimit);

    public static PlayerApngInfo Read(string path, int limit)
    {
        var (header, _, frames, loops) = Parse(path, limit);
        return new PlayerApngInfo(frames.Count, loops, frames.Select(frame => frame.Duration).ToArray(),
            BinaryPrimitives.ReadUInt32BigEndian(header.AsSpan(0, 4)), BinaryPrimitives.ReadUInt32BigEndian(header.AsSpan(4, 4)));
    }
}
